
package app.template.extension;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Automatic summaries for Morphe's already-resolved feed cards. No playback or clicks. */
public final class YouTubeHomeRecaps {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    // All slot state and overlays are main-thread only; an in-flight result is keyed by video ID.
    private static final Map<ViewGroup, Slot> CARDS = new WeakHashMap<>();
    private static WeakReference<ViewGroup> decorRef = new WeakReference<>(null);
    private static boolean busy;
    private static long nextStart;
    private static String activeId;
    private static final long DWELL_MS = 700L, FAILURE_RETRY_MS = 120_000L;
    private static final Runnable TICK = YouTubeHomeRecaps::update;
    private static Method nav, search, back, player, knownId, thumbnailBottom;
    private static boolean reflectionReady;
    private static final ViewTreeObserver.OnPreDrawListener PRE_DRAW = () -> {
        update();
        return true;
    };

    private static class Slot {
        String id;
        String pendingCount = "";
        TextView badge;
        long visibleSince, retryAt;
        YouTubeAiTldrExtension.HomeResult result;
        int left, top, width;
        Slot(String id) { this.id = id; }
    }

    private YouTubeHomeRecaps() {}

    // Inserted at entry of Morphe's FeedVideoActionsPatch.onCardLaidOut.
    public static void onCardLaidOut(ViewGroup host, String videoId, boolean textsDrawn) {
        try {
            if (host == null) return;
            if (Looper.myLooper() != Looper.getMainLooper()) {
                MAIN.post(() -> onCardLaidOut(host, videoId, textsDrawn));
                return;
            }
            Slot old = CARDS.get(host);
            if (videoId == null || !videoId.matches("[A-Za-z0-9_-]{11}")) {
                if (old != null) { removeBadge(old); CARDS.remove(host); }
                return;
            }
            if (!textsDrawn && (old == null || !videoId.equals(old.id))) return;
            if (old == null || !videoId.equals(old.id)) {
                if (old != null) removeBadge(old);
                CARDS.put(host, new Slot(videoId));
            }
            Activity act = YouTubeAiTldrExtension.getTopActivity();
            if (act == null || act.isFinishing() || act.getWindow() == null) return;
            View root = act.getWindow().getDecorView();
            if (!(root instanceof ViewGroup)) return;
            ViewGroup decor = (ViewGroup) root;
            if (decorRef.get() != decor) {
                ViewGroup previous = decorRef.get();
                if (previous != null && previous.getViewTreeObserver().isAlive())
                    previous.getViewTreeObserver().removeOnPreDrawListener(PRE_DRAW);
                for (Slot slot : CARDS.values()) removeBadge(slot);
                decorRef = new WeakReference<>(decor);
                decor.getViewTreeObserver().addOnPreDrawListener(PRE_DRAW);
            }
            schedule(0);
        } catch (Throwable ignored) { /* Never disrupt the feed. */ }
    }

    private static void initReflection() throws Exception {
        if (reflectionReady) return;
        Class<?> navigation = Class.forName("app.morphe.extension.youtube.shared.NavigationBar");
        nav = Class.forName("app.morphe.extension.youtube.shared.NavigationBar$NavigationButton")
                .getMethod("getSelectedNavigationButton");
        search = navigation.getMethod("isSearchBarActive");
        back = navigation.getMethod("isBackButtonVisible");
        player = Class.forName("app.morphe.extension.youtube.shared.PlayerType").getMethod("getCurrent");
        Class<?> cards = Class.forName("app.morphe.extension.youtube.patches.utils.FeedVideoCardsPatch");
        knownId = cards.getMethod("getKnownCardVideoId", ViewGroup.class);
        thumbnailBottom = cards.getMethod("getThumbnailBottom", ViewGroup.class);
        reflectionReady = true;
    }

    private static boolean homeVisible() {
        try {
            initReflection();
            Object n = nav.invoke(null), p = player.invoke(null);
            if (!(n instanceof Enum) || !"HOME".equals(((Enum<?>) n).name()) || !(p instanceof Enum)) return false;
            if (Boolean.TRUE.equals(search.invoke(null)) || Boolean.TRUE.equals(back.invoke(null))) return false;
            String state = ((Enum<?>) p).name();
            return "NONE".equals(state) || "HIDDEN".equals(state) || "INLINE_MINIMAL".equals(state);
        } catch (Throwable ignored) { return false; }
    }

    private static void schedule(long delay) {
        MAIN.removeCallbacks(TICK);
        MAIN.postDelayed(TICK, delay);
    }

    private static void update() {
        try {
            Activity act = YouTubeAiTldrExtension.getTopActivity();
            ViewGroup decor = decorRef.get();
            if (act == null || decor == null || act.getWindow() == null || act.getWindow().getDecorView() != decor
                    || !decor.isShown() || !homeVisible() || !YouTubeAiTldrExtension.homeEnabled(act)) {
                for (Slot slot : CARDS.values()) { removeBadge(slot); slot.visibleSince = 0; }
                return;
            }
            long now = SystemClock.uptimeMillis();
            Slot candidate = null;
            Rect visible = new Rect();
            int[] rootPos = new int[2]; decor.getLocationOnScreen(rootPos);
            for (Map.Entry<ViewGroup, Slot> e : new ArrayList<>(CARDS.entrySet())) {
                ViewGroup host = e.getKey(); Slot slot = e.getValue();
                if (host == null || !host.isAttachedToWindow()) {
                    removeBadge(slot); if (host != null) CARDS.remove(host); continue;
                }
                String resolved = (String) knownId.invoke(null, host);
                boolean shown = host.isShown() && slot.id.equals(resolved)
                        && host.getWidth() >= decor.getWidth() / 2 && host.getGlobalVisibleRect(visible)
                        && visible.height() >= Math.min(host.getHeight() / 3, dp(act, 120));
                if (!shown) { removeBadge(slot); slot.visibleSince = 0; continue; }
                if (slot.visibleSince == 0) slot.visibleSince = now;
                if (slot.result == null) slot.result = YouTubeAiTldrExtension.readHomeResult(act, slot.id);
                if ((slot.result == null || !slot.result.complete) && slot.retryAt <= now && now - slot.visibleSince >= DWELL_MS
                        && (candidate == null || slot.visibleSince < candidate.visibleSince)) candidate = slot;
                int[] pos = new int[2]; host.getLocationOnScreen(pos);
                int thumbBottom = (Integer) thumbnailBottom.invoke(null, host);
                // Place the label inside the upper thumbnail, not on its count/duration or action row.
                int left = pos[0] - rootPos[0] + dp(act, 8);
                int top = pos[1] - rootPos[1] + dp(act, 8);
                int width = Math.min(host.getWidth() - dp(act, 72), dp(act, 300));
                int screenTop = top + rootPos[1];
                if (width < dp(act, 120) || thumbBottom < dp(act, 100)
                        || screenTop < visible.top || screenTop + dp(act, 90) > visible.bottom) {
                    removeBadge(slot); continue;
                }
                String label;
                if (slot.result != null) {
                    String count = slot.result.count.isEmpty() ? "Comment count unavailable" : slot.result.count;
                    label = count + "\n" + (slot.result.summary.isEmpty() ? slot.result.status : preview(slot.result.summary));
                } else if (slot.id.equals(activeId)) label = (slot.pendingCount.isEmpty() ? "Comments" : slot.pendingCount) + " · loading recap…";
                else if (slot.retryAt > now) label = "Recap temporarily unavailable";
                else label = "Comments · recap queued";
                showBadge(act, decor, host, slot, label, left, top, width);
            }
            if (!busy && candidate != null) {
                if (now >= nextStart) start(act, candidate);
                else schedule(nextStart - now);
            } else if (!busy && !CARDS.isEmpty()) schedule(DWELL_MS);
        } catch (Throwable ignored) { /* Fail closed instead of mismatching a video. */ }
    }

    static void publishCount(String id, String count) {
        MAIN.post(() -> {
            if (!id.equals(activeId)) return;
            for (Slot slot : CARDS.values()) if (id.equals(slot.id)) slot.pendingCount = count;
            schedule(0);
        });
    }

    private static void start(Activity act, Slot s) {
        busy = true; activeId = s.id;
        final String id = s.id;
        final android.content.Context app = act.getApplicationContext();
        WORK.execute(() -> {
            YouTubeAiTldrExtension.HomeResult result;
            try { result = YouTubeAiTldrExtension.loadHomeResult(app, id); }
            catch (Throwable ignored) { result = null; }
            final YouTubeAiTldrExtension.HomeResult ready = result;
            MAIN.post(() -> {
                busy = false; activeId = null;
                nextStart = SystemClock.uptimeMillis() + 850L;
                for (Slot slot : CARDS.values()) if (id.equals(slot.id)) {
                    slot.result = ready;
                    if (ready == null || !ready.complete) slot.retryAt = SystemClock.uptimeMillis() + FAILURE_RETRY_MS;
                }
                schedule(0);
            });
        });
    }

    private static void showBadge(Activity act, ViewGroup decor, ViewGroup host, Slot slot, String text, int left, int top, int width) {
        if (slot.badge == null) {
            TextView b = new TextView(act);
            b.setTextColor(Color.WHITE); b.setTextSize(12);
            b.setMaxLines(4); b.setEllipsize(TextUtils.TruncateAt.END);
            b.setPadding(dp(act, 7), dp(act, 5), dp(act, 7), dp(act, 5));
            GradientDrawable bg = new GradientDrawable(); bg.setColor(0xE6222222);
            bg.setCornerRadius(dp(act, 8)); b.setBackground(bg); b.setElevation(dp(act, 8));
            b.setContentDescription("YouTube comment recap");
            WeakReference<ViewGroup> ref = new WeakReference<>(host);
            b.setOnClickListener(v -> {
                ViewGroup current = ref.get();
                if (current == null || CARDS.get(current) != slot || !homeVisible()) return;
                try {
                    if (!slot.id.equals(knownId.invoke(null, current))) return;
                    if (slot.result != null && !slot.result.summary.isEmpty())
                        YouTubeAiTldrExtension.showHomeResult(act, slot.id, slot.result);
                    else if (slot.result == null || !slot.result.complete) {
                        slot.retryAt = 0; slot.result = null; slot.visibleSince = 1; schedule(0);
                    }
                } catch (Throwable ignored) {}
            });
            slot.badge = b; slot.left = -1;
            decor.addView(b, new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (!text.contentEquals(slot.badge.getText())) slot.badge.setText(text);
        if (slot.left != left || slot.top != top || slot.width != width) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = left; lp.topMargin = top;
            slot.badge.setLayoutParams(lp); slot.left = left; slot.top = top; slot.width = width;
        }
    }

    static String preview(String value) {
        String text = value.replace("**", "").replaceAll("[\\r\\n]+", " ").trim();
        return text.length() > 270 ? text.substring(0, 267) + "…" : text;
    }

    private static void removeBadge(Slot s) {
        if (s.badge == null) return;
        if (s.badge.getParent() instanceof ViewGroup) ((ViewGroup) s.badge.getParent()).removeView(s.badge);
        s.badge = null;
    }

    private static int dp(Activity a, int d) { return Math.round(d * a.getResources().getDisplayMetrics().density); }
}
