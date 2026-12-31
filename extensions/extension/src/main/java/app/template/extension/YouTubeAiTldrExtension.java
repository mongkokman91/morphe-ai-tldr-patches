package app.template.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.text.InputType;
import android.text.Spanned;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Native in-app AI TL;DR comment recap for YouTube Morphe.
 * Hooks VideoInformation.setVideoId(String) — zero Litho UI fragility!
 * Fetches top comments via YouTube's public youtubei/v1/next endpoint (zero auth, zero 403)
 * and summarizes with a fast automatic fallback chain:
 *   gemini-3.5-flash-lite -> gemma-3-27b-it -> qwen-phone.
 * Hydrogen and Helium remain opt-in watch-page models, never automatic Home tiers.
 */
@SuppressWarnings("unused")
public final class YouTubeAiTldrExtension {
    private static final String TAG = "YouTubeAiTldr";
    private static final String PATCH_VERSION = "v1.2.1";
    private static final String PREFS = "morphe_youtube_ai_tldr";
    private static final String KEY_GEMINI_API = "gemini_api_key";
    private static final String KEY_GEMINI_MODEL = "gemini_model";
    private static final String KEY_FAST_MODEL_MIGRATED = "migrated_fast_model_v121";
    private static final String KEY_PHONE_KEY = "qwen_phone_key";
    private static final String KEY_AUTO_OPEN = "auto_open_recap";
    private static final String KEY_MIGRATED_MANUAL_PILL = "migrated_manual_pill_v112";
    private static final String KEY_CACHE_PREFIX = "cache_v3_";
    private static final String KEY_CACHE_TS_PREFIX = "cache_v3_ts_";

    private static final long CACHE_TTL_MS = 24L * 60L * 60L * 1000L; // 24 hours
    private static final int MAX_PROMPT_CHARS = 14000;
    private static final int MAX_COMMENTS = 40;
    private static final String DEFAULT_MODEL = YouTubeModelRouting.DEFAULT;
    private static final String[] MODELS = YouTubeModelRouting.choices();

    private static synchronized String primaryModel(SharedPreferences sp) {
        String saved = sp.getString(KEY_GEMINI_MODEL, DEFAULT_MODEL);
        boolean migrated = sp.getBoolean(KEY_FAST_MODEL_MIGRATED, false);
        String selected = YouTubeModelRouting.migrate(saved, migrated);
        if (!migrated || !selected.equals(saved)) {
            sp.edit().putString(KEY_GEMINI_MODEL, selected)
                    .putBoolean(KEY_FAST_MODEL_MIGRATED, true).apply();
        }
        return selected;
    }

    private static final String YT_NEXT_URL = "https://www.youtube.com/youtubei/v1/next?prettyPrint=false";
    private static final String YT_CLIENT_VERSION = "2.20250301.00.00";
    private static final String PHONE_API_URL = "http://127.0.0.1:37354/v1/chat/completions";
    private static final String PHONE_PAIR_URL = "http://127.0.0.1:37355/pair/youtube";

    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{11}$");
    private static final Pattern COMMENT_TOKEN_PATTERN = Pattern.compile("comments-section.{0,1500}\"token\":\"([^\"]+)\"");
    private static final Pattern HEX48 = Pattern.compile("^[0-9a-f]{48}$");
    private static final Pattern DIGITS8 = Pattern.compile("^[0-9]{8}$");

    private static final ExecutorService RECAP_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile String sLastVideoId = null;
    private static volatile View sActivePill = null;
    private static volatile String sActivePillVideoId = null;
    private static Runnable sPendingPillTask = null;
    private static volatile String sLastRunSummary = "No recap run yet.";

    private static final String SYSTEM_PROMPT =
            "You write rich, insightful, easy-to-skim YouTube comment recaps for people reading on a phone.\n\n" +
            "Rules:\n" +
            "- Use only the supplied video title and Top comments. Never invent facts, numbers, timestamps, or steps.\n" +
            "- Skip generic reactions ('great video!', 'first!', 'who is watching in 2026').\n" +
            "- Prioritize substance: concrete facts, numbers, viewer corrections, disagreements, real-world experiences, practical tips, timestamps, caveats, and standout anecdotes/trivia.\n\n" +
            "Format (plain text with simple markdown):\n" +
            "Start with a strong 2-sentence overview & consensus (**bold the core takeaway**).\n" +
            "Then write 4-6 well-developed bullet points (`- **Theme:** detailed specific points, examples, numbers, or viewer debate`). Give enough detail that the reader learns everything worthwhile from the comments without opening them.";

    private YouTubeAiTldrExtension() {}

    /**
     * Called from Lapp/morphe/extension/youtube/patches/VideoInformation;->setVideoId(Ljava/lang/String;)V
     */
    public static void onVideoId(String videoId) {
        try {
            if (videoId == null || !VIDEO_ID_PATTERN.matcher(videoId).matches()) return;
            final boolean sameVideo = videoId.equals(sLastVideoId);
            if (sameVideo && isPillAttachedTo(videoId, getTopActivity())) return;
            sLastVideoId = videoId;
            if (!sameVideo) Log.i(TAG, "onVideoId: " + videoId);

            final String vid = videoId;
            MAIN.post(() -> {
                if (sPendingPillTask != null) {
                    MAIN.removeCallbacks(sPendingPillTask);
                    sPendingPillTask = null;
                }
                final Runnable task = () -> {
                    sPendingPillTask = null;
                    if (!vid.equals(sLastVideoId)) return;
                    Activity act = getTopActivity();
                    if (act == null || act.isFinishing() || act.getWindow() == null) return;
                    SharedPreferences sp = prefs(act);
                    // One-time UX migration: don't hijack newly opened videos with a modal popup.
                    if (!sp.getBoolean(KEY_MIGRATED_MANUAL_PILL, false)) {
                        sp.edit()
                                .putBoolean(KEY_AUTO_OPEN, false)
                                .putBoolean(KEY_MIGRATED_MANUAL_PILL, true)
                                .apply();
                    }
                    String cached = getCachedRecap(sp, vid);
                    boolean hasKey = !sp.getString(KEY_GEMINI_API, "").trim().isEmpty()
                            || !sp.getString(KEY_PHONE_KEY, "").trim().isEmpty();
                    boolean autoOpen = sp.getBoolean(KEY_AUTO_OPEN, false);

                    // Always render the reopen pill so users can reopen after closing auto-opened recaps.
                    showPill(act, vid, cached != null ? "⚡ TL;DR ✓" : "⚡ TL;DR", !hasKey);
                    if (!sameVideo && autoOpen && hasKey) {
                        startRecap(act, vid, false);
                    }
                };
                sPendingPillTask = task;
                MAIN.postDelayed(task, 900L);
            });
        } catch (Throwable t) {
            Log.e(TAG, "onVideoId err", t);
        }
    }

    private static boolean isPillAttachedTo(String videoId, Activity act) {
        View p = sActivePill;
        if (p == null || act == null || !videoId.equals(sActivePillVideoId)) return false;
        if (p.getContext() != act) return false;
        return p.getParent() != null && p.isAttachedToWindow();
    }

    private static void showPill(Activity act, String videoId, String text, boolean needsSetup) {
        try {
            removePill();
            ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#CC141414"));
            bg.setCornerRadius(dp(act, 20));
            bg.setStroke(dp(act, 1), Color.parseColor(needsSetup ? "#777777" : "#D93838"));

            TextView pill = new TextView(act);
            pill.setText(text);
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            pill.setTypeface(null, Typeface.BOLD);
            pill.setPadding(dp(act, 13), dp(act, 7), dp(act, 13), dp(act, 7));
            pill.setBackground(bg);
            pill.setElevation(dp(act, 10));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START
            );
            lp.leftMargin = dp(act, 14);
            lp.bottomMargin = dp(act, 138);

            pill.setOnClickListener(v -> {
                if (needsSetup) {
                    showSettingsDialog(act, () -> startRecap(act, videoId, false));
                } else {
                    startRecap(act, videoId, false);
                }
            });
            pill.setOnLongClickListener(v -> {
                showSettingsDialog(act, null);
                return true;
            });

            decor.addView(pill, lp);
            pill.bringToFront();
            sActivePill = pill;
            sActivePillVideoId = videoId;
        } catch (Throwable t) {
            Log.w(TAG, "showPill err: " + t.getMessage());
        }
    }

    private static void removePill() {
        try {
            View old = sActivePill;
            sActivePill = null;
            sActivePillVideoId = null;
            if (old != null && old.getParent() instanceof ViewGroup) {
                ((ViewGroup) old.getParent()).removeView(old);
            }
        } catch (Throwable ignored) {}
    }

    private static void startRecap(Activity act, String videoId, boolean forceRefresh) {
        SharedPreferences sp = prefs(act);
        String geminiKey = sp.getString(KEY_GEMINI_API, "").trim();
        String phoneKey = sp.getString(KEY_PHONE_KEY, "").trim();

        if (geminiKey.isEmpty() && phoneKey.isEmpty()) {
            showSettingsDialog(act, () -> startRecap(act, videoId, forceRefresh));
            return;
        }

        if (!forceRefresh) {
            String cached = getCachedRecap(sp, videoId);
            if (cached != null) {
                showResultDialog(act, videoId, "Comment TL;DR (cached)",
                        "Source: 24h on-device cache · video " + videoId + " · tap INFO for details", cached);
                return;
            }
        }

        TextView loadingView = new TextView(act);
        int pad = dp(act, 20);
        loadingView.setPadding(pad, dp(act, 14), pad, dp(act, 14));
        loadingView.setText("Fetching top YouTube comments...");
        loadingView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        AlertDialog loading = new AlertDialog.Builder(act)
                .setTitle("AI TL;DR")
                .setView(loadingView)
                .setNegativeButton("Cancel", null)
                .create();
        loading.show();

        RECAP_EXECUTOR.execute(() -> {
            try {
                final long startMs = System.currentTimeMillis();
                List<String> comments = fetchTopComments(videoId);
                if (comments.isEmpty()) {
                    showError(act, loading, videoId, "Comments are disabled or unavailable for this video.");
                    return;
                }
                String videoTitle = videoId.equals(sLastVideoId) ? readVideoTitle() : "";
                StringBuilder pb = new StringBuilder();
                if (!videoTitle.isEmpty()) {
                    pb.append("Video title: ").append(videoTitle).append('\n');
                }
                pb.append("YouTube video ID: ").append(videoId).append('\n');
                pb.append("Top comments (").append(comments.size()).append("):\n");
                for (String c : comments) {
                    if (pb.length() + c.length() > MAX_PROMPT_CHARS) break;
                    pb.append("- ").append(c).append('\n');
                }
                String prompt = pb.toString();

                String modelUsed = null;
                String summary = null;
                String lastErr = null;
                final List<String> tierLog = new ArrayList<>();

                if (!geminiKey.isEmpty()) {
                    List<String> chain = YouTubeModelRouting.chain(primaryModel(sp), false);
                    for (String candidate : chain) {
                        try {
                            final String labelModel = candidate;
                            final String note = tierLog.isEmpty()
                                    ? "Sending " + comments.size() + " top comments to " + labelModel + "..."
                                    : tierLog.get(tierLog.size() - 1) + "\nTrying " + labelModel + "...";
                            MAIN.post(() -> loadingView.setText(note));
                            summary = callGemini(geminiKey, candidate, prompt);
                            if (summary != null && !summary.trim().isEmpty()) {
                                modelUsed = candidate;
                                break;
                            }
                        } catch (Exception e) {
                            lastErr = candidate + ": " + e.getMessage();
                            tierLog.add(candidate + " failed (" + shortErr(e.getMessage()) + ")");
                            Log.w(TAG, "Tier failed: " + lastErr);
                        }
                    }
                }

                if ((summary == null || summary.trim().isEmpty()) && HEX48.matcher(phoneKey).matches()) {
                    try {
                        MAIN.post(() -> loadingView.setText("Trying local qwen-phone..."));
                        summary = callQwenPhone(phoneKey, prompt);
                        modelUsed = "qwen-phone";
                    } catch (Exception e) {
                        lastErr = (lastErr == null ? "" : lastErr + " | ") + "qwen-phone: " + e.getMessage();
                        tierLog.add("qwen-phone failed (" + shortErr(e.getMessage()) + ")");
                    }
                }

                if (summary == null || summary.trim().isEmpty()) {
                    sLastRunSummary = "Failed on " + videoId + ": " + (lastErr != null ? lastErr : "no key");
                    showError(act, loading, videoId, "All models failed.\n" + (lastErr != null ? lastErr : "Check API key or qwen-phone."));
                    return;
                }

                final String finalSummary = summary.trim();
                final String elapsed = String.format(java.util.Locale.US, "%.1fs", (System.currentTimeMillis() - startMs) / 1000.0);
                final String header = "TL;DR (" + comments.size() + " comments)";
                final String metaLine = "Source: " + comments.size() + " top comments"
                        + (!videoTitle.isEmpty() ? " + title" : "")
                        + " · Model: " + modelUsed + " · " + elapsed
                        + " · " + finalSummary.length() + " chars"
                        + (!tierLog.isEmpty() ? " · Fallback: " + String.join(", ", tierLog) : "");
                sLastRunSummary = header + "\n" + metaLine;
                sp.edit()
                        .putString(KEY_CACHE_PREFIX + videoId, finalSummary)
                        .putLong(KEY_CACHE_TS_PREFIX + videoId, System.currentTimeMillis())
                        .apply();

                MAIN.post(() -> {
                    safeDismiss(loading);
                    if (videoId.equals(sActivePillVideoId) && sActivePill instanceof TextView) {
                        ((TextView) sActivePill).setText("⚡ TL;DR ✓");
                    }
                    showResultDialog(act, videoId, header, metaLine, finalSummary);
                });
            } catch (Throwable t) {
                Log.e(TAG, "Recap error", t);
                showError(act, loading, videoId, "Error: " + t.getMessage());
            }
        });
    }


    // Separate Home cache: never substitutes a sampled comment count for the actual count.
    private static final String HOME_PREF = "auto_home_recaps";
    private static final String HOME_CACHE = "home_recap_v1_";

    static final class HomeResult {
        final String count, summary, status, model;
        final int sampled;
        final boolean complete;
        HomeResult(String count, String summary, String status, String model, int sampled, boolean complete) {
            this.count = count; this.summary = summary; this.status = status;
            this.model = model; this.sampled = sampled; this.complete = complete;
        }
    }

    static boolean homeEnabled(Context ctx) {
        return prefs(ctx).getBoolean(HOME_PREF, true);
    }

    static HomeResult readHomeResult(Context ctx, String id) {
        try {
            String raw = prefs(ctx).getString(HOME_CACHE + id, null);
            if (raw == null) return null;
            JSONObject o = new JSONObject(raw);
            if (System.currentTimeMillis() - o.optLong("ts", 0) > CACHE_TTL_MS) return null;
            return new HomeResult(o.optString("count"), o.optString("summary"), o.optString("status"),
                    o.optString("model"), o.optInt("sampled"), true);
        } catch (Exception ignored) { return null; }
    }

    private static void storeHomeResult(Context ctx, String id, HomeResult result) throws Exception {
        if (!result.complete) return;
        SharedPreferences sp = prefs(ctx);
        JSONObject o = new JSONObject().put("ts", System.currentTimeMillis()).put("count", result.count)
                .put("summary", result.summary).put("status", result.status)
                .put("model", result.model).put("sampled", result.sampled);
        // Keep at most 160 Home results; do not clear the user's keys or watch-page cache.
        SharedPreferences.Editor ed = sp.edit();
        java.util.List<String> cacheKeys = new ArrayList<>();
        for (String key : sp.getAll().keySet()) if (key.startsWith(HOME_CACHE) && !key.equals(HOME_CACHE + id)) cacheKeys.add(key);
        if (cacheKeys.size() >= 160) {
            cacheKeys.sort((a, b) -> Long.compare(homeCacheTime(sp, a), homeCacheTime(sp, b)));
            for (int i = 0; i < cacheKeys.size() - 159; i++) ed.remove(cacheKeys.get(i));
        }
        ed.putString(HOME_CACHE + id, o.toString()).apply();
    }

    private static long homeCacheTime(SharedPreferences sp, String key) {
        try { return new JSONObject(sp.getString(key, "")).optLong("ts", 0); }
        catch (Exception ignored) { return 0; }
    }

    static HomeResult loadHomeResult(Context ctx, String id) throws Exception {
        if (!VIDEO_ID_PATTERN.matcher(id).matches() || !homeEnabled(ctx)) return null;
        HomeResult existing = readHomeResult(ctx, id);
        if (existing != null) return existing;
        SharedPreferences sp = prefs(ctx);
        final String geminiKey = sp.getString(KEY_GEMINI_API, "").trim();
        final String phoneKey = sp.getString(KEY_PHONE_KEY, "").trim();
        CommentBundle data = fetchCommentBundle(id);
        String count = data.count;
        YouTubeHomeRecaps.publishCount(id, count);
        if (data.comments.isEmpty()) {
            HomeResult result = new HomeResult(count, "", "Comments unavailable", "", 0, !count.isEmpty() && count.startsWith("0 "));
            storeHomeResult(ctx, id, result);
            return result;
        }
        if (geminiKey.isEmpty() && !HEX48.matcher(phoneKey).matches())
            return new HomeResult(count, "", "Set up TL;DR to generate recaps", "", data.comments.size(), false);
        StringBuilder pb = new StringBuilder("Video ID: ").append(id).append('\n');
        if (!data.title.isEmpty()) pb.append("Video title: ").append(data.title).append('\n');
        pb.append("Top comments:").append('\n');
        int sampled = 0;
        for (String c : data.comments) {
            if (pb.length() + c.length() > MAX_PROMPT_CHARS) break;
            pb.append("- ").append(c).append('\n'); sampled++;
        }
        String summary = null, model = "";
        if (!geminiKey.isEmpty()) {
            List<String> chain = YouTubeModelRouting.chain(primaryModel(sp), true);
            for (String candidate : chain) {
                try {
                    summary = callGemini(geminiKey, candidate, pb.toString());
                    if (summary != null && !summary.trim().isEmpty()) { model = candidate; break; }
                } catch (Exception e) { Log.w(TAG, "Home tier failed: " + candidate + ": " + shortErr(e.getMessage())); }
            }
        }
        if ((summary == null || summary.trim().isEmpty()) && HEX48.matcher(phoneKey).matches()) {
            try { summary = callQwenPhone(phoneKey, pb.toString()); model = "qwen-phone"; }
            catch (Exception ignored) {}
        }
        if (summary == null || summary.trim().isEmpty())
            return new HomeResult(count, "", "Recap unavailable · tap to retry", "", data.comments.size(), false);
        HomeResult result = new HomeResult(count, summary.trim(), "", model, sampled, true);
        storeHomeResult(ctx, id, result);
        return result;
    }

    static void showHomeResult(Activity act, String id, HomeResult result) {
        if (!result.summary.isEmpty()) showResultDialog(act, id, "Home comment TL;DR",
                (result.count.isEmpty() ? "Total count unavailable" : result.count)
                        + " · " + result.sampled + " sampled · " + result.model, result.summary);
    }

    private static final class CommentBundle {
        final List<String> comments = new ArrayList<>();
        String count = "", title = "";
    }

    // Only use explicitly named count fields in known YouTube comment headers; preserve abbreviated totals.
    static String extractCommentCount(Object node, int depth) {
        if (node == null || depth > 28) return "";
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String found = extractCommentCount(a.opt(i), depth + 1);
                if (!found.isEmpty()) return found;
            }
        } else if (node instanceof JSONObject) {
            JSONObject object = (JSONObject) node;
            JSONObject panel = object.optJSONObject("engagementPanelTitleHeaderRenderer");
            if (panel != null && "Comments".equalsIgnoreCase(readText(panel.opt("title")).trim())) {
                String display = normalizeCount(readText(panel.opt("contextualInfo")));
                if (!display.isEmpty()) return display;
            }
            for (String header : new String[]{"commentsHeaderRenderer", "commentsEntryPointHeaderRenderer"}) {
                JSONObject h = object.optJSONObject(header);
                if (h == null) continue;
                for (String key : new String[]{"countText", "commentCount", "commentsCount"}) {
                    String display = normalizeCount(readText(h.opt(key)));
                    if (!display.isEmpty()) return display;
                }
            }
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                Object child = object.opt(keys.next());
                if (!(child instanceof JSONObject) && !(child instanceof JSONArray)) continue;
                String found = extractCommentCount(child, depth + 1);
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }

    private static String findVideoTitle(Object node, int depth) {
        if (node == null || depth > 24) return "";
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String found = findVideoTitle(a.opt(i), depth + 1);
                if (!found.isEmpty()) return found;
            }
        } else if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            JSONObject primary = obj.optJSONObject("videoPrimaryInfoRenderer");
            if (primary != null) return readText(primary.opt("title"));
            java.util.Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                Object child = obj.opt(keys.next());
                if (!(child instanceof JSONObject) && !(child instanceof JSONArray)) continue;
                String found = findVideoTitle(child, depth + 1);
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }

    private static String readText(Object value) {
        if (value instanceof String) return (String) value;
        if (!(value instanceof JSONObject)) return "";
        JSONObject object = (JSONObject) value;
        String simple = object.optString("simpleText", "");
        if (!simple.isEmpty()) return simple;
        JSONArray runs = object.optJSONArray("runs");
        StringBuilder text = new StringBuilder();
        if (runs != null) for (int i = 0; i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run != null) text.append(run.optString("text"));
        }
        return text.toString();
    }

    static String normalizeCount(String value) {
        String s = value.trim().replaceAll("\\s+", " ");
        if (!s.matches("(?i)^[0-9][0-9,.]*(?:\\s?[KMB])?(?:\\s+comments?)?$")) return "";
        return s.toLowerCase(java.util.Locale.US).endsWith("comment") || s.toLowerCase(java.util.Locale.US).endsWith("comments")
                ? s : s + " comments";
    }

    private static String readVideoTitle() {
        try {
            Class<?> vi = Class.forName("app.morphe.extension.youtube.patches.VideoInformation");
            Object t = vi.getMethod("getVideoTitle").invoke(null);
            return t != null ? t.toString().trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static List<String> fetchTopComments(String videoId) throws Exception {
        return fetchCommentBundle(videoId).comments;
    }

    private static CommentBundle fetchCommentBundle(String videoId) throws Exception {
        CommentBundle result = new CommentBundle();
        List<String> out = result.comments;
        // Step 1: get comments continuation token from youtubei/v1/next
        String req1 = "{\"context\":{\"client\":{\"clientName\":\"WEB\",\"clientVersion\":\""
                + YT_CLIENT_VERSION + "\",\"hl\":\"en\",\"gl\":\"US\"}},\"videoId\":\"" + videoId + "\"}";
        String body1 = postJson(YT_NEXT_URL, req1, 8000, 10000);
        try {
            JSONObject first = new JSONObject(body1);
            result.count = extractCommentCount(first, 0);
            JSONObject details = first.optJSONObject("videoDetails");
            if (details != null) result.title = details.optString("title", "");
            if (result.title.isEmpty()) result.title = findVideoTitle(first, 0);
        } catch (Exception ignored) {}
        Matcher tm = COMMENT_TOKEN_PATTERN.matcher(body1);
        if (!tm.find()) {
            Log.w(TAG, "No comments continuation token for " + videoId);
            return result;
        }
        String token = tm.group(1);

        Set<String> seen = new LinkedHashSet<>();
        // Fetch up to 2 pages (~40 top comments) for much richer, substantive recaps
        for (int page = 0; page < 2 && token != null && out.size() < MAX_COMMENTS; page++) {
            String req = "{\"context\":{\"client\":{\"clientName\":\"WEB\",\"clientVersion\":\""
                    + YT_CLIENT_VERSION + "\",\"hl\":\"en\",\"gl\":\"US\"}},\"continuation\":\"" + token + "\"}";
            String body = postJson(YT_NEXT_URL, req, 8000, 10000);
            JSONObject root = new JSONObject(body);
            String total = extractCommentCount(root, 0);
            if (!total.isEmpty()) result.count = total;
            walkCommentPayloads(root, out, seen, 0);
            if (page == 0 && out.size() < MAX_COMMENTS) {
                token = extractNextContinuationToken(body, token);
            } else {
                token = null;
            }
        }
        Log.i(TAG, "Fetched " + out.size() + " YouTube comments for " + videoId);
        return result;
    }

    private static String extractNextContinuationToken(String body, String currentToken) {
        try {
            Matcher m = Pattern.compile("\"continuationItemRenderer\":\\{.{0,500}\"token\":\"([^\"]{40,})\"").matcher(body);
            while (m.find()) {
                String tok = m.group(1);
                if (!tok.equals(currentToken)) return tok;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void walkCommentPayloads(Object node, List<String> out, Set<String> seen, int depth) {
        if (node == null || depth > 24 || out.size() >= MAX_COMMENTS) return;
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length() && out.size() < MAX_COMMENTS; i++) {
                walkCommentPayloads(arr.opt(i), out, seen, depth + 1);
            }
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject obj = (JSONObject) node;
        JSONObject cep = obj.optJSONObject("commentEntityPayload");
        if (cep != null) {
            JSONObject props = cep.optJSONObject("properties");
            if (props != null) {
                JSONObject content = props.optJSONObject("content");
                String txt = content != null ? content.optString("content", "").trim() : "";
                if (txt.length() >= 12) {
                    if (txt.length() > 600) txt = txt.substring(0, 600) + "...";
                    txt = txt.replaceAll("\\s+", " ");
                    String likes = "";
                    JSONObject toolbar = cep.optJSONObject("toolbar");
                    if (toolbar != null) {
                        likes = toolbar.optString("likeCountNotliked", "").trim();
                    }
                    String entry = likes.isEmpty() ? txt : "[" + likes + " likes] " + txt;
                    if (seen.add(txt)) out.add(entry);
                }
            }
        }
        java.util.Iterator<String> keys = obj.keys();
        while (keys.hasNext() && out.size() < MAX_COMMENTS) {
            String k = keys.next();
            Object v = obj.opt(k);
            if (v instanceof JSONObject || v instanceof JSONArray) {
                walkCommentPayloads(v, out, seen, depth + 1);
            }
        }
    }

    private static String callGemini(String apiKey, String model, String prompt) throws Exception {
        String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";
        JSONObject payload = new JSONObject();
        if (model.startsWith("gemini-")) {
            payload.put("system_instruction", new JSONObject()
                    .put("parts", new JSONArray().put(new JSONObject().put("text", SYSTEM_PROMPT))));
            payload.put("contents", new JSONArray().put(new JSONObject()
                    .put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))));
        } else {
            payload.put("contents", new JSONArray().put(new JSONObject()
                    .put("parts", new JSONArray().put(new JSONObject().put("text", SYSTEM_PROMPT + "\n\n---\n\n" + prompt)))));
        }
        JSONObject genCfg = new JSONObject().put("temperature", 0.2);
        if (model.startsWith("gemini-")) {
            String thinking = "gemini-4-hydrogen".equals(model) ? "low" : "minimal";
            genCfg.put("thinkingConfig", new JSONObject().put("thinkingLevel", thinking));
        }
        payload.put("generationConfig", genCfg);

        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout("gemini-4-hydrogen".equals(model) ? 15000 : 12000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("x-goog-api-key", apiKey);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = is != null ? readAll(is) : "";
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + ": " + trimErr(resp));
        }
        return extractGeminiText(resp, model);
    }

    private static String extractGeminiText(String resp, String model) throws Exception {
        JSONObject json = new JSONObject(resp);
        JSONArray cands = json.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) {
            throw new Exception("no candidates from " + model);
        }
        JSONObject cand = cands.getJSONObject(0);
        String finishReason = cand.optString("finishReason", "");
        JSONObject content = cand.optJSONObject("content");
        JSONArray parts = content != null ? content.optJSONArray("parts") : null;
        if (parts == null || parts.length() == 0) {
            throw new Exception("empty parts (finish=" + finishReason + ")");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null || p.optBoolean("thought", false)) continue;
            String t = p.optString("text", "");
            if (!t.isEmpty()) sb.append(t);
        }
        String text = sb.toString().trim();
        if (!finishReason.isEmpty() && !"STOP".equals(finishReason) && !"FINISH_REASON_UNSPECIFIED".equals(finishReason)) {
            if (text.length() < 120) {
                throw new Exception("finish=" + finishReason + " (" + text.length() + " chars)");
            }
        }
        if (text.length() < 80) {
            throw new Exception("truncated (" + text.length() + " chars, parts=" + parts.length() + ", finish=" + finishReason + ")");
        }
        Log.i(TAG, model + " OK chars=" + text.length() + " parts=" + parts.length() + " finish=" + finishReason);
        return text;
    }

    private static String callQwenPhone(String key, String prompt) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("model", "qwen-phone");
        payload.put("temperature", 0);
        payload.put("max_tokens", 512);
        payload.put("stream", false);
        payload.put("messages", new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
                .put(new JSONObject().put("role", "user").put("content", prompt)));
        HttpURLConnection conn = (HttpURLConnection) new URL(PHONE_API_URL).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(60000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Authorization", "Bearer " + key);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = is != null ? readAll(is) : "";
        conn.disconnect();
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code + ": " + trimErr(resp));
        JSONObject json = new JSONObject(resp);
        return json.getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content");
    }

    private static void showSettingsDialog(Activity act, Runnable afterSave) {
        SharedPreferences sp = prefs(act);
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(act, 20);
        root.setPadding(pad, dp(act, 10), pad, dp(act, 4));

        TextView apiLabel = label(act, "Gemini API key (stored only on device):");
        EditText apiInput = new EditText(act);
        apiInput.setSingleLine(true);
        apiInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        apiInput.setHint("AIza...");
        apiInput.setText(sp.getString(KEY_GEMINI_API, ""));

        TextView modelLabel = label(act, "Primary model (3.5 Flash-Lite recommended; Hydrogen/Helium are watch-page only):");
        String currentModel = primaryModel(sp);
        int modelIdx = 0;
        for (int i = 0; i < MODELS.length; i++) if (MODELS[i].equals(currentModel)) modelIdx = i;
        final int[] selected = {modelIdx};
        TextView picker = new TextView(act);
        picker.setText(MODELS[selected[0]] + "  (tap to change)");
        picker.setPadding(dp(act, 4), dp(act, 10), dp(act, 4), dp(act, 10));
        picker.setTextColor(Color.parseColor("#FF3333"));
        picker.setOnClickListener(v -> new AlertDialog.Builder(act)
                .setTitle("Choose primary model")
                .setSingleChoiceItems(MODELS, selected[0], (d, w) -> {
                    selected[0] = w;
                    picker.setText(MODELS[w] + "  (tap to change)");
                    d.dismiss();
                }).show());

        TextView phoneLabel = label(act, "Local qwen-phone key (optional 48-hex / 8-digit):");
        EditText phoneInput = new EditText(act);
        phoneInput.setSingleLine(true);
        phoneInput.setHint("48-hex key or 8-digit code");
        phoneInput.setText(sp.getString(KEY_PHONE_KEY, ""));

        CheckBox autoBox = new CheckBox(act);
        autoBox.setText("Auto-open recap popup (interrupts video playback)");
        autoBox.setChecked(sp.getBoolean(KEY_AUTO_OPEN, false));

        root.addView(apiLabel);
        root.addView(apiInput);
        root.addView(modelLabel);
        root.addView(picker);
        root.addView(phoneLabel);
        root.addView(phoneInput);
        root.addView(autoBox);
        CheckBox homeBox = new CheckBox(act);
        homeBox.setText("Automatic Home card recaps and comment counts");
        homeBox.setChecked(sp.getBoolean(HOME_PREF, true));
        root.addView(homeBox);

        new AlertDialog.Builder(act)
                .setTitle("YouTube AI TL;DR Settings")
                .setView(root)
                .setPositiveButton("Save", (d, w) -> {
                    String api = apiInput.getText().toString().trim();
                    String phoneRaw = phoneInput.getText().toString().trim();
                    sp.edit()
                            .putString(KEY_GEMINI_API, api)
                            .putString(KEY_GEMINI_MODEL, MODELS[selected[0]])
                            .putBoolean(KEY_AUTO_OPEN, autoBox.isChecked()).putBoolean(HOME_PREF, homeBox.isChecked())
                            .apply();
                    if (phoneRaw.isEmpty()) {
                        sp.edit().remove(KEY_PHONE_KEY).apply();
                    } else if (HEX48.matcher(phoneRaw).matches()) {
                        sp.edit().putString(KEY_PHONE_KEY, phoneRaw).apply();
                    }
                    toast(act, "Saved");
                    if (afterSave != null) afterSave.run();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void showError(Activity act, AlertDialog loading, String videoId, String msg) {
        MAIN.post(() -> {
            safeDismiss(loading);
            new AlertDialog.Builder(act)
                    .setTitle("AI TL;DR failed")
                    .setMessage(msg)
                    .setPositiveButton("Retry", (d, w) -> startRecap(act, videoId, true))
                    .setNeutralButton("Settings", (d, w) -> showSettingsDialog(act, () -> startRecap(act, videoId, true)))
                    .setNegativeButton("Close", null)
                    .show();
        });
    }

    private static void showResultDialog(Activity act, String videoId, String title, String metaLine, String markdown) {
        int screenH = act.getResources().getDisplayMetrics().heightPixels;
        int screenW = act.getResources().getDisplayMetrics().widthPixels;

        LinearLayout container = new LinearLayout(act);
        container.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#18181A"));
        bg.setCornerRadius(dp(act, 18));
        bg.setStroke(dp(act, 1), Color.parseColor("#333338"));
        container.setBackground(bg);
        int pad = dp(act, 18);
        container.setPadding(pad, dp(act, 16), pad, dp(act, 10));

        TextView hdr = new TextView(act);
        hdr.setText(title);
        hdr.setTextColor(Color.WHITE);
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        hdr.setTypeface(null, Typeface.BOLD);
        hdr.setPadding(0, 0, 0, dp(act, 4));
        container.addView(hdr);

        if (metaLine != null && !metaLine.isEmpty()) {
            TextView meta = new TextView(act);
            meta.setText(metaLine);
            meta.setTextColor(Color.parseColor("#9A9AA2"));
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            meta.setLineSpacing(dp(act, 2), 1.0f);
            meta.setPadding(0, 0, 0, dp(act, 10));
            meta.setOnClickListener(v -> showDiagnosticsDialog(act, videoId));
            container.addView(meta);
        }

        ScrollView sv = new ScrollView(act);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f);
        sv.setLayoutParams(svLp);
        sv.setVerticalScrollBarEnabled(true);
        sv.setScrollbarFadingEnabled(false);

        TextView tv = new TextView(act);
        tv.setTextColor(Color.parseColor("#F1F1F4"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setLineSpacing(dp(act, 4), 1.1f);
        tv.setTextIsSelectable(true);
        tv.setPadding(0, dp(act, 2), dp(act, 14), dp(act, 12));
        tv.setText(renderSimpleMarkdown(markdown));
        sv.addView(tv);
        container.addView(sv);

        final AlertDialog dialog = new AlertDialog.Builder(act)
                .setView(container)
                .create();

        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        actions.setPadding(0, dp(act, 10), 0, dp(act, 2));

        actions.addView(actionBtn(act, "Info", "#8E8E98", v -> showDiagnosticsDialog(act, videoId)));
        actions.addView(actionBtn(act, "Refresh", "#AAAAAA", v -> {
            safeDismiss(dialog);
            startRecap(act, videoId, true);
        }));
        actions.addView(actionBtn(act, "Copy", "#AAAAAA", v -> {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("YouTube AI TL;DR", markdown));
                toast(act, "Copied TL;DR");
            }
        }));
        actions.addView(actionBtn(act, "Settings", "#AAAAAA", v -> {
            safeDismiss(dialog);
            showSettingsDialog(act, null);
        }));
        actions.addView(actionBtn(act, "Close", "#FF4D4D", v -> safeDismiss(dialog)));
        container.addView(actions);

        dialog.show();
        if (videoId.equals(sActivePillVideoId) && sActivePill instanceof TextView) {
            ((TextView) sActivePill).setText("⚡ TL;DR ✓");
        } else if (!isPillAttachedTo(videoId, act)) {
            showPill(act, videoId, "⚡ TL;DR ✓", false);
        }
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            int maxH = Math.round(screenH * 0.72f);
            int targetW = Math.round(screenW * 0.94f);
            dialog.getWindow().setLayout(targetW, maxH);
        }
    }

    private static void showDiagnosticsDialog(Activity act, String videoId) {
        SharedPreferences sp = prefs(act);
        String msg = "Patch: YouTube AI TL;DR " + PATCH_VERSION + "\n"
                + "Video ID: " + videoId + "\n"
                + "Comment fetch: youtubei/v1/next (2 pages, max 40 w/ likes)\n"
                + "Auto-open popup: " + (sp.getBoolean(KEY_AUTO_OPEN, false) ? "ON" : "OFF") + "\n"
                + "Primary tier: " + primaryModel(sp) + "\n"
                + "Watch fallback: " + String.join(" → ", YouTubeModelRouting.chain(primaryModel(sp), false)) + " → qwen-phone\n"
                + "Home fallback: " + String.join(" → ", YouTubeModelRouting.chain(primaryModel(sp), true)) + " → qwen-phone\n\n"
                + "Last run:\n" + sLastRunSummary;
        new AlertDialog.Builder(act)
                .setTitle("How this worked (Diagnostics)")
                .setMessage(msg)
                .setPositiveButton("Close", null)
                .show();
    }

    private static TextView actionBtn(Context ctx, String label, String colorHex, View.OnClickListener onClick) {
        TextView b = new TextView(ctx);
        b.setText(label.toUpperCase());
        b.setTextColor(Color.parseColor(colorHex));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 8));
        b.setOnClickListener(onClick);
        return b;
    }

    private static Spanned renderSimpleMarkdown(String md) {
        String escaped = md.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        escaped = escaped.replaceAll("(?m)^#{1,4}\\s+(.+)$", "<b>$1</b>");
        escaped = escaped.replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>");
        escaped = escaped.replaceAll("(?<!\\*)\\*([^\\s*][^*]*?)\\*(?!\\*)", "<i>$1</i>");
        escaped = escaped.replaceAll("`([^`]+)`", "<tt>$1</tt>");
        escaped = escaped.replaceAll("(?m)^-\\s+", "• ");
        escaped = escaped.replace("\n", "<br/>");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            return Html.fromHtml(escaped, Html.FROM_HTML_MODE_LEGACY);
        }
        return Html.fromHtml(escaped);
    }

    private static String shortErr(String msg) {
        if (msg == null) return "err";
        String m = msg.toLowerCase();
        if (m.contains("timeout") || m.contains("timed out")) return "timeout";
        if (m.contains("429")) return "rate limit";
        if (m.contains("403")) return "HTTP 403";
        if (m.contains("404")) return "HTTP 404";
        return trimErr(msg);
    }

    private static String postJson(String url, String json, int connectMs, int readMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(json.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = is != null ? readAll(is) : "";
        conn.disconnect();
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
        return resp;
    }

    private static String getCachedRecap(SharedPreferences sp, String videoId) {
        String cached = sp.getString(KEY_CACHE_PREFIX + videoId, null);
        long ts = sp.getLong(KEY_CACHE_TS_PREFIX + videoId, 0L);
        if (cached != null && (System.currentTimeMillis() - ts) < CACHE_TTL_MS) return cached;
        return null;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static Activity getTopActivity() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = atCls.getMethod("currentActivityThread").invoke(null);
            Field f = atCls.getDeclaredField("mActivities");
            f.setAccessible(true);
            Object mapObj = f.get(at);
            if (!(mapObj instanceof Map)) return null;
            for (Object rec : ((Map<?, ?>) mapObj).values()) {
                Field pausedF = rec.getClass().getDeclaredField("paused");
                pausedF.setAccessible(true);
                if (!pausedF.getBoolean(rec)) {
                    Field actF = rec.getClass().getDeclaredField("activity");
                    actF.setAccessible(true);
                    Object act = actF.get(rec);
                    if (act instanceof Activity) return (Activity) act;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String readAll(InputStream is) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static String trimErr(String s) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 140 ? t.substring(0, 140) + "..." : t;
    }

    private static TextView label(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(ctx, 10), 0, dp(ctx, 2));
        return tv;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }

    private static void toast(Context ctx, String msg) {
        MAIN.post(() -> Toast.makeText(ctx.getApplicationContext(), msg, Toast.LENGTH_SHORT).show());
    }

    private static void safeDismiss(AlertDialog d) {
        try {
            if (d != null && d.isShowing()) d.dismiss();
        } catch (Throwable ignored) {}
    }
}
