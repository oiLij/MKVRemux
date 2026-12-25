package com.lijesh.mkvremux;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class TrackParser {

    private TrackParser() {}

    public static class ProbeResult {
        public final long durationNs;
        public final List<ToolModels.TrackInfo> tracks;
        public final String error;

        public ProbeResult(long durationNs, List<ToolModels.TrackInfo> tracks, String error) {
            this.durationNs = durationNs;
            this.tracks = tracks;
            this.error = error;
        }
    }

    public static ProbeResult probe(Context context, String path) {
        File bin = BinaryRunner.resolveBinary(context, "libmkvmerge.so");
        if (bin == null || !bin.exists()) {
            return new ProbeResult(0L, new ArrayList<>(), "libmkvmerge.so not found in nativeLibraryDir");
        }
        BinaryRunner runner = new BinaryRunner();
        BinaryRunner.RunResult res = runner.run(
                context,
                Arrays.asList(bin.getAbsolutePath(), "-J", path),
                true,
                null
        );
        if (res.exitCode != 0 && res.exitCode != 1) {
            return new ProbeResult(0L, new ArrayList<>(),
                    "mkvmerge -J failed (exit " + res.exitCode + "): " + res.errorMsg);
        }
        try {
            JSONObject root = new JSONObject(res.fullOutput);
            long durationNs = 0L;
            JSONObject container = root.optJSONObject("container");
            if (container != null) {
                JSONObject cProps = container.optJSONObject("properties");
                if (cProps != null) {
                    durationNs = cProps.optLong("duration", 0L);
                }
            }

            List<ToolModels.TrackInfo> list = new ArrayList<>();
            JSONArray tracks = root.optJSONArray("tracks");
            if (tracks != null) {
                for (int i = 0; i < tracks.length(); i++) {
                    JSONObject obj = tracks.optJSONObject(i);
                    if (obj == null) continue;
                    ToolModels.TrackInfo info = new ToolModels.TrackInfo();
                    info.id = obj.optInt("id", i);
                    info.type = obj.optString("type", "unknown");
                    info.codec = obj.optString("codec", "unknown");
                    JSONObject props = obj.optJSONObject("properties");
                    if (props != null) {
                        info.lang = props.optString("language", "und");
                        info.title = props.optString("track_name", "");
                        info.channels = props.optInt("audio_channels", 0);
                        String dims = props.optString("pixel_dimensions", "");
                        if (dims.contains("x")) {
                            String[] parts = dims.split("x", 2);
                            try {
                                info.width = Integer.parseInt(parts[0].trim());
                                info.height = Integer.parseInt(parts[1].trim());
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        info.isDefault = props.optBoolean("default_track", false);
                        info.isForced = props.optBoolean("forced_track", false);
                        info.setDefault = info.isDefault;
                        info.bitrate = props.optLong("tag_bps", 0L);
                    }
                    list.add(info);
                }
            }
            return new ProbeResult(durationNs, list, "");
        } catch (Exception e) {
            return new ProbeResult(0L, new ArrayList<>(),
                    "JSON parse error: " + e.getMessage());
        }
    }

    public static String formatDuration(long durationNs) {
        if (durationNs <= 0L) return "Unknown";
        long totalSec = durationNs / 1_000_000_000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    public static String getExtractExt(ToolModels.TrackInfo t) {
        String c = (t != null && t.codec != null) ? t.codec.toLowerCase(Locale.US) : "";
        String type = (t != null && t.type != null) ? t.type.toLowerCase(Locale.US) : "";
        if (c.contains("e-ac-3") || c.contains("eac3")) return ".eac3";
        if (c.contains("ac-3") || c.contains("ac3")) return ".ac3";
        if (c.contains("aac")) return ".aac";
        if (c.contains("truehd") || c.contains("mlp")) return ".thd";
        if (c.contains("dts")) return ".dts";
        if (c.contains("opus")) return ".opus";
        if (c.contains("mp3") || c.contains("mpeg layer 3")) return ".mp3";
        if (c.contains("flac")) return ".flac";
        if (c.contains("subrip") || c.contains("srt")) return ".srt";
        if (c.contains("ssa") || c.contains("ass")) {
            return c.contains("ass") ? ".ass" : ".ssa";
        }
        if (c.contains("webvtt") || c.contains("vtt")) return ".vtt";
        if (c.contains("hdmv pgs") || c.contains("pgs")) return ".sup";
        if ("audio".equals(type)) return ".mka";
        if ("subtitles".equals(type)) return ".mks";
        return ".bin";
    }

    public static List<String> findMergeWarnings(List<List<ToolModels.TrackInfo>> allTracks) {
        List<String> warnings = new ArrayList<>();
        if (allTracks == null || allTracks.size() < 2) return warnings;

        ToolModels.TrackInfo refVid = firstOfType(allTracks.get(0), "video");
        ToolModels.TrackInfo refAud = firstOfType(allTracks.get(0), "audio");

        for (int i = 1; i < allTracks.size(); i++) {
            ToolModels.TrackInfo v = firstOfType(allTracks.get(i), "video");
            ToolModels.TrackInfo a = firstOfType(allTracks.get(i), "audio");
            if (refVid != null && v != null) {
                if (!refVid.codec.equalsIgnoreCase(v.codec)) {
                    warnings.add("Part " + (i + 1) + " video codec mismatch: " + refVid.codec + " vs " + v.codec);
                }
                if (refVid.width != v.width || refVid.height != v.height) {
                    warnings.add("Part " + (i + 1) + " resolution mismatch: "
                            + refVid.width + "x" + refVid.height + " vs " + v.width + "x" + v.height);
                }
            }
            if (refAud != null && a != null) {
                if (!refAud.codec.equalsIgnoreCase(a.codec)) {
                    warnings.add("Part " + (i + 1) + " audio codec mismatch: " + refAud.codec + " vs " + a.codec);
                }
                if (refAud.channels != a.channels) {
                    warnings.add("Part " + (i + 1) + " audio channels mismatch: "
                            + refAud.channels + "ch vs " + a.channels + "ch");
                }
            }
        }
        return warnings;
    }

    private static ToolModels.TrackInfo firstOfType(List<ToolModels.TrackInfo> list, String type) {
        if (list == null) return null;
        for (ToolModels.TrackInfo t : list) {
            if (t != null && type.equalsIgnoreCase(t.type)) return t;
        }
        return null;
    }
}
