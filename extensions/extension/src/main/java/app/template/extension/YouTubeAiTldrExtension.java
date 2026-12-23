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
 * and summarizes with a fast 5-tier free fallback chain:
 *   gemini-4-hydrogen -> gemini-3.5-flash-lite -> gemini-helium -> gemma-3-27b-it -> qwen-phone
 */
@SuppressWarnings("unused")
public final class YouTubeAiTldrExtension {
    private static final String TAG = "YouTubeAiTldr";
    private static final String PREFS = "morphe_youtube_ai_tldr";
    private static final String KEY_GEMINI_API = "gemini_api_key";
    private static final String KEY_GEMINI_MODEL = "gemini_model";
    private static final String KEY_PHONE_KEY = "qwen_phone_key";
    private static final String KEY_AUTO_OPEN = "auto_open_recap";
    private static final String KEY_CACHE_PREFIX = "cache_";
    private static final String KEY_CACHE_TS_PREFIX = "cache_ts_";

    private static final long CACHE_TTL_MS = 24L * 60L * 60L * 1000L; // 24 hours
    private static final int MAX_PROMPT_CHARS = 10000;
    private static final String DEFAULT_MODEL = "gemini-4-hydrogen";
    private static final String[] MODELS = {
            "gemini-4-hydrogen",
            "gemini-3.5-flash-lite",
            "gemini-helium",
            "gemma-3-27b-it"
    };
    private static final String[] FALLBACK_CHAIN = {
            "gemini-4-hydrogen",
            "gemini-3.5-flash-lite",
            "gemini-helium",
            "gemma-3-27b-it"
    };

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

    private static final String SYSTEM_PROMPT =
            "You write ultra-concise, skimmable YouTube comment recaps for people reading on a phone.\n\n" +
            "Rules:\n" +
            "- Use only the supplied Top comments. Never invent facts, timestamps, or steps.\n" +
            "- Start directly with the most useful specific takeaway from the comments (bold it).\n" +
            "- Follow with 2-4 crisp bullet points (`- **Topic:** takeaway`) grouping concrete tips, caveats, disagreements, timestamps, or fun trivia.\n" +
            "- Skip generic reactions ('great video!', 'first!', etc.). No author names needed.";

    private YouTubeAiTldrExtension() {}

    /**
     * Called from Lapp/morphe/extension/youtube/patches/VideoInformation;->setVideoId(Ljava/lang/String;)V
     */
    public static void onVideoId(String videoId) {
        try {
            if (videoId == null || !VIDEO_ID_PATTERN.matcher(videoId).matches()) return;
            if (videoId.equals(sLastVideoId)) return;
            sLastVideoId = videoId;
            Log.i(TAG, "onVideoId: " + videoId);

            final String vid = videoId;
            MAIN.postDelayed(() -> {
                if (!vid.equals(sLastVideoId)) return;
                Activity act = getTopActivity();
                if (act == null || act.isFinishing() || act.getWindow() == null) return;
                SharedPreferences sp = prefs(act);
                String cached = getCachedRecap(sp, vid);
                boolean hasKey = !sp.getString(KEY_GEMINI_API, "").trim().isEmpty()
                        || !sp.getString(KEY_PHONE_KEY, "").trim().isEmpty();
                boolean autoOpen = sp.getBoolean(KEY_AUTO_OPEN, false);

                if (autoOpen && hasKey) {
                    startRecap(act, vid, false);
                } else {
                    showPill(act, vid, cached != null ? "⚡ TL;DR ✓" : "⚡ TL;DR", !hasKey);
                }
            }, 900L);
        } catch (Throwable t) {
            Log.e(TAG, "onVideoId err", t);
        }
    }

    private static void showPill(Activity act, String videoId, String text, boolean needsSetup) {
        try {
            removePill();
            ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#E6141414"));
            bg.setCornerRadius(dp(act, 22));
            bg.setStroke(dp(act, 1), Color.parseColor(needsSetup ? "#888888" : "#FF3333"));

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
                showResultDialog(act, videoId, "Comment TL;DR (cached)", cached);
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
                List<String> comments = fetchTopComments(videoId);
                if (comments.isEmpty()) {
                    showError(act, loading, videoId, "Comments are disabled or unavailable for this video.");
                    return;
                }
                StringBuilder pb = new StringBuilder();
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

                if (!geminiKey.isEmpty()) {
                    String primary = sp.getString(KEY_GEMINI_MODEL, DEFAULT_MODEL);
                    List<String> chain = new ArrayList<>();
                    chain.add(primary);
                    for (String m : FALLBACK_CHAIN) {
                        if (!chain.contains(m)) chain.add(m);
                    }
                    for (String candidate : chain) {
                        try {
                            final String labelModel = candidate;
                            MAIN.post(() -> loadingView.setText("Drafting recap with " + labelModel + "..."));
                            summary = callGemini(geminiKey, candidate, prompt);
                            if (summary != null && !summary.trim().isEmpty()) {
                                modelUsed = candidate;
                                break;
                            }
                        } catch (Exception e) {
                            lastErr = candidate + ": " + e.getMessage();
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
                    }
                }

                if (summary == null || summary.trim().isEmpty()) {
                    showError(act, loading, videoId, "All models failed.\n" + (lastErr != null ? lastErr : "Check API key or qwen-phone."));
                    return;
                }

                final String finalSummary = summary.trim();
                final String header = "TL;DR (" + comments.size() + " comments) · " + modelUsed;
                sp.edit()
                        .putString(KEY_CACHE_PREFIX + videoId, finalSummary)
                        .putLong(KEY_CACHE_TS_PREFIX + videoId, System.currentTimeMillis())
                        .apply();

                MAIN.post(() -> {
                    safeDismiss(loading);
                    if (videoId.equals(sActivePillVideoId) && sActivePill instanceof TextView) {
                        ((TextView) sActivePill).setText("⚡ TL;DR ✓");
                    }
                    showResultDialog(act, videoId, header, finalSummary);
                });
            } catch (Throwable t) {
                Log.e(TAG, "Recap error", t);
                showError(act, loading, videoId, "Error: " + t.getMessage());
            }
        });
    }

    private static List<String> fetchTopComments(String videoId) throws Exception {
        List<String> out = new ArrayList<>();
        // Step 1: get comments continuation token from youtubei/v1/next
        String req1 = "{\"context\":{\"client\":{\"clientName\":\"WEB\",\"clientVersion\":\""
                + YT_CLIENT_VERSION + "\",\"hl\":\"en\",\"gl\":\"US\"}},\"videoId\":\"" + videoId + "\"}";
        String body1 = postJson(YT_NEXT_URL, req1, 8000, 10000);
        Matcher tm = COMMENT_TOKEN_PATTERN.matcher(body1);
        if (!tm.find()) {
            Log.w(TAG, "No comments continuation token for " + videoId);
            return out;
        }
        String token = tm.group(1);

        // Step 2: fetch first batch of top comments
        String req2 = "{\"context\":{\"client\":{\"clientName\":\"WEB\",\"clientVersion\":\""
                + YT_CLIENT_VERSION + "\",\"hl\":\"en\",\"gl\":\"US\"}},\"continuation\":\"" + token + "\"}";
        String body2 = postJson(YT_NEXT_URL, req2, 8000, 10000);

        Set<String> seen = new LinkedHashSet<>();
        JSONObject root = new JSONObject(body2);
        walkCommentPayloads(root, out, seen, 0);
        Log.i(TAG, "Fetched " + out.size() + " YouTube comments for " + videoId);
        return out;
    }

    private static void walkCommentPayloads(Object node, List<String> out, Set<String> seen, int depth) {
        if (node == null || depth > 24 || out.size() >= 25) return;
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length() && out.size() < 25; i++) {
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
                if (txt.length() >= 8) {
                    if (txt.length() > 420) txt = txt.substring(0, 420) + "...";
                    txt = txt.replaceAll("\\s+", " ");
                    if (seen.add(txt)) out.add(txt);
                }
            }
        }
        java.util.Iterator<String> keys = obj.keys();
        while (keys.hasNext() && out.size() < 25) {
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
        conn.setReadTimeout(10000);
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
        JSONObject json = new JSONObject(resp);
        return json.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
                .getJSONObject(0).getString("text");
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

        TextView modelLabel = label(act, "Primary model (fast 5-tier free fallback):");
        String currentModel = sp.getString(KEY_GEMINI_MODEL, DEFAULT_MODEL);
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
        autoBox.setText("Auto-open TL;DR when opening a video");
        autoBox.setChecked(sp.getBoolean(KEY_AUTO_OPEN, false));

        root.addView(apiLabel);
        root.addView(apiInput);
        root.addView(modelLabel);
        root.addView(picker);
        root.addView(phoneLabel);
        root.addView(phoneInput);
        root.addView(autoBox);

        new AlertDialog.Builder(act)
                .setTitle("YouTube AI TL;DR Settings")
                .setView(root)
                .setPositiveButton("Save", (d, w) -> {
                    String api = apiInput.getText().toString().trim();
                    String phoneRaw = phoneInput.getText().toString().trim();
                    sp.edit()
                            .putString(KEY_GEMINI_API, api)
                            .putString(KEY_GEMINI_MODEL, MODELS[selected[0]])
                            .putBoolean(KEY_AUTO_OPEN, autoBox.isChecked())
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

    private static void showResultDialog(Activity act, String videoId, String title, String markdown) {
        ScrollView sv = new ScrollView(act);
        TextView tv = new TextView(act);
        int pad = dp(act, 20);
        tv.setPadding(pad, dp(act, 12), pad, dp(act, 12));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setLineSpacing(dp(act, 3), 1.0f);
        tv.setTextIsSelectable(true);
        tv.setText(renderSimpleMarkdown(markdown));
        sv.addView(tv);

        new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("Close", null)
                .setNeutralButton("Copy", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("YouTube AI TL;DR", markdown));
                        toast(act, "Copied TL;DR");
                    }
                })
                .setNegativeButton("Settings", (d, w) -> showSettingsDialog(act, null))
                .show();
    }

    private static Spanned renderSimpleMarkdown(String md) {
        String escaped = md.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        escaped = escaped.replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>");
        escaped = escaped.replaceAll("`([^`]+)`", "<tt>$1</tt>");
        escaped = escaped.replaceAll("(?m)^-\\s+", "• ");
        escaped = escaped.replace("\n", "<br/>");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            return Html.fromHtml(escaped, Html.FROM_HTML_MODE_LEGACY);
        }
        return Html.fromHtml(escaped);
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

    private static Activity getTopActivity() {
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
