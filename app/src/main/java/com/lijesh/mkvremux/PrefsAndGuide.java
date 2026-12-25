package com.lijesh.mkvremux;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class PrefsAndGuide {

    private static final String PREFS_NAME = "mkvremux_prefs";
    private static final String KEY_ONBOARDING_DONE = "onboarding_done";
    private static final String KEY_HISTORY = "history_json";
    public static final String KEY_FLUSH_ON_CLOSE = "flush_on_close";
    public static final String LABEL_FLUSH_ON_CLOSE = "Extra-safe disk flush (slower on large files)";
    private static final int MAX_HISTORY = 30;

    private PrefsAndGuide() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isOnboardingDone(Context context) {
        return prefs(context).getBoolean(KEY_ONBOARDING_DONE, false);
    }

    public static void setOnboardingDone(Context context, boolean done) {
        prefs(context).edit().putBoolean(KEY_ONBOARDING_DONE, done).apply();
    }

    public static boolean isFlushOnClose(Context context) {
        return prefs(context).getBoolean(KEY_FLUSH_ON_CLOSE, false);
    }

    public static void setFlushOnClose(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_FLUSH_ON_CLOSE, enabled).apply();
    }

    public static void addHistory(Context context, ToolModels.HistoryEntry entry) {
        if (entry == null) return;
        List<ToolModels.HistoryEntry> list = getHistory(context);
        list.add(0, entry);
        if (list.size() > MAX_HISTORY) {
            list = new ArrayList<>(list.subList(0, MAX_HISTORY));
        }
        JSONArray arr = new JSONArray();
        for (ToolModels.HistoryEntry h : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("timestamp", h.timestamp);
                o.put("action", h.action);
                o.put("outputPath", h.outputPath);
                o.put("status", h.status);
                o.put("message", h.message);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        prefs(context).edit().putString(KEY_HISTORY, arr.toString()).apply();
    }

    public static List<ToolModels.HistoryEntry> getHistory(Context context) {
        List<ToolModels.HistoryEntry> out = new ArrayList<>();
        String raw = prefs(context).getString(KEY_HISTORY, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                out.add(new ToolModels.HistoryEntry(
                        o.optLong("timestamp", 0L),
                        o.optString("action", ""),
                        o.optString("outputPath", ""),
                        o.optString("status", ""),
                        o.optString("message", "")
                ));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static void clearHistory(Context context) {
        prefs(context).edit().remove(KEY_HISTORY).apply();
    }

    public static String buildGuideText() {
        return "MKVRemux (Standard Edition — Offline, No FFmpeg)\n"
                + "• Runs bundled mkvmerge, mkvextract, and mkvpropedit locally (no internet permission).\n"
                + "• Extract supports MKV sources only in this edition (MP4/WebM extract requires FFmpeg).\n\n"
                + "Why .mp3 and .flac are hidden:\n"
                + "• Movie audio tracks normally use EAC3/AC3/AAC/DTS/TrueHD/Opus. .mp3/.flac are hidden from the picker to avoid accidental mismatches (paste a full path if ever needed).\n\n"
                + "Speed tip — Extra-safe disk flush:\n"
                + "• " + LABEL_FLUSH_ON_CLOSE + " is OFF by default so large remuxes finish faster on Android storage.\n"
                + "• Enable it in settings only if you want forced disk flushing when closing the output file.\n\n"
                + "Multi-track extract:\n"
                + "• Selecting multiple tracks extracts them in a single mkvextract pass so large MKV files are read only once.\n\n"
                + "Audio/Subtitle sync (+/- ms):\n"
                + "• Positive (+500 ms) delays the track (plays later).\n"
                + "• Negative (-500 ms) advances the track (plays earlier).\n\n"
                + "Background reliability tips:\n"
                + "• App Info → Battery → Unrestricted.\n"
                + "• Background power consumption management → Allow.\n"
                + "• Autostart → On (if supported by your device).\n"
                + "• Lock MKVRemux in Recent Apps during long remuxes.";
    }
}
