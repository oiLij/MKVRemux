package com.lijesh.mkvremux;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class CommandBuilder {

    private CommandBuilder() {}

    public static List<String> buildRemuxCommand(
            Context context,
            String inputVideoPath,
            String outputPath,
            List<ToolModels.TrackInfo> tracks,
            List<ToolModels.ExternalInput> externals,
            File chaptersFile
    ) {
        return buildRemuxCommand(context, inputVideoPath, outputPath, tracks, externals, chaptersFile, false, null);
    }

    public static List<String> buildRemuxCommand(
            Context context,
            String inputVideoPath,
            String outputPath,
            List<ToolModels.TrackInfo> tracks,
            List<ToolModels.ExternalInput> externals,
            File chaptersFile,
            boolean flushOnClose
    ) {
        return buildRemuxCommand(context, inputVideoPath, outputPath, tracks, externals, chaptersFile, flushOnClose, null);
    }

    public static List<String> buildRemuxCommand(
            Context context,
            String inputVideoPath,
            String outputPath,
            List<ToolModels.TrackInfo> tracks,
            List<ToolModels.ExternalInput> externals,
            File chaptersFile,
            boolean flushOnClose,
            String splitPartsSpec
    ) {
        File bin = BinaryRunner.resolveBinary(context, "libmkvmerge.so");
        List<String> cmd = new ArrayList<>();
        cmd.add(bin != null ? bin.getAbsolutePath() : "libmkvmerge.so");
        cmd.add("-o");
        cmd.add(outputPath);
        cmd.add("--gui-mode");
        if (flushOnClose) {
            cmd.add("--flush-on-close");
        }

        if (splitPartsSpec != null && !splitPartsSpec.trim().isEmpty()) {
            cmd.add("--split");
            cmd.add("parts:" + splitPartsSpec.trim());
        }

        if (chaptersFile != null && chaptersFile.exists()) {
            cmd.add("--no-chapters");
            cmd.add("--chapters");
            cmd.add(chaptersFile.getAbsolutePath());
        }

        cmd.add("-M");

        List<String> keepVideoIds = new ArrayList<>();
        List<String> keepAudioIds = new ArrayList<>();
        List<String> keepSubIds = new ArrayList<>();
        int totalVideo = 0;
        int totalAudio = 0;
        int totalSub = 0;

        if (tracks != null) {
            for (ToolModels.TrackInfo t : tracks) {
                if ("video".equalsIgnoreCase(t.type)) {
                    totalVideo++;
                    if (t.keep) keepVideoIds.add(String.valueOf(t.id));
                } else if ("audio".equalsIgnoreCase(t.type)) {
                    totalAudio++;
                    if (t.keep) keepAudioIds.add(String.valueOf(t.id));
                } else if ("subtitles".equalsIgnoreCase(t.type)) {
                    totalSub++;
                    if (t.keep) keepSubIds.add(String.valueOf(t.id));
                }
            }
        }

        if (totalVideo > 0) {
            if (keepVideoIds.isEmpty()) {
                cmd.add("-D");
            } else if (keepVideoIds.size() < totalVideo) {
                cmd.add("-d");
                cmd.add(String.join(",", keepVideoIds));
            }
        }

        if (totalAudio > 0) {
            if (keepAudioIds.isEmpty()) {
                cmd.add("-A");
            } else {
                cmd.add("-a");
                cmd.add(String.join(",", keepAudioIds));
            }
        }

        if (totalSub > 0) {
            if (keepSubIds.isEmpty()) {
                cmd.add("-S");
            } else {
                cmd.add("-s");
                cmd.add(String.join(",", keepSubIds));
            }
        }

        if (tracks != null) {
            for (ToolModels.TrackInfo t : tracks) {
                if (!t.keep) continue;
                if (t.lang != null && !t.lang.trim().isEmpty()) {
                    cmd.add("--language");
                    cmd.add(t.id + ":" + t.lang.trim().toLowerCase(Locale.US));
                }
                if (t.title != null && !t.title.trim().isEmpty()) {
                    cmd.add("--track-name");
                    cmd.add(t.id + ":" + t.title.trim());
                }
                if (t.delayMs != 0) {
                    cmd.add("-y");
                    cmd.add(t.id + ":" + t.delayMs);
                }
                if ("audio".equalsIgnoreCase(t.type) || "subtitles".equalsIgnoreCase(t.type)) {
                    cmd.add("--default-track-flag");
                    cmd.add(t.id + ":" + (t.setDefault ? "1" : "0"));
                }
            }
        }

        cmd.add(inputVideoPath);

        if (externals != null) {
            for (ToolModels.ExternalInput ext : externals) {
                if (ext == null || ext.path == null || ext.path.isEmpty()) continue;
                int tid = Math.max(0, ext.trackId);
                if (ext.lang != null && !ext.lang.trim().isEmpty()) {
                    cmd.add("--language");
                    cmd.add(tid + ":" + ext.lang.trim().toLowerCase(Locale.US));
                }
                if (ext.label != null && !ext.label.trim().isEmpty()) {
                    cmd.add("--track-name");
                    cmd.add(tid + ":" + ext.label.trim());
                }
                if (ext.delayMs != 0) {
                    cmd.add("-y");
                    cmd.add(tid + ":" + ext.delayMs);
                }
                cmd.add("--default-track-flag");
                cmd.add(tid + ":" + (ext.setDefault ? "1" : "0"));
                cmd.add(ext.path);
            }
        }

        return cmd;
    }

    public static String suggestExtractExtension(ToolModels.TrackInfo track) {
        if (track == null) return ".bin";
        String type = track.type != null ? track.type.trim().toLowerCase(Locale.US) : "";
        String codec = track.codec != null ? track.codec.trim().toUpperCase(Locale.US) : "";

        if ("video".equals(type)) {
            if (codec.contains("HEVC") || codec.contains("H265") || codec.contains("H.265") || codec.contains("MPEGH")) {
                return ".hevc";
            }
            if (codec.contains("AVC") || codec.contains("H264") || codec.contains("H.264")) {
                return ".h264";
            }
            if (codec.contains("VP9") || codec.contains("AV1") || codec.contains("VP8")) {
                return ".ivf";
            }
            if (codec.contains("MPEG")) {
                return ".mpg";
            }
            return ".bin";
        }

        if ("audio".equals(type)) {
            if (codec.contains("EAC3") || codec.contains("E-AC-3") || codec.contains("E_AC3") || codec.contains("DDP")) {
                return ".eac3";
            }
            if (codec.contains("AC3") || codec.contains("AC-3")) {
                return ".ac3";
            }
            if (codec.contains("AAC")) {
                return ".aac";
            }
            if (codec.contains("DTS")) {
                return ".dts";
            }
            if (codec.contains("OPUS")) {
                return ".opus";
            }
            if (codec.contains("FLAC")) {
                return ".flac";
            }
            if (codec.contains("VORBIS")) {
                return ".ogg";
            }
            if (codec.contains("MP3") || codec.contains("MPEG/L3")) {
                return ".mp3";
            }
            if (codec.contains("TRUEHD") || codec.contains("MLP")) {
                return ".thd";
            }
            return ".bin";
        }

        if ("subtitles".equals(type)) {
            if (codec.contains("ASS") || codec.contains("SSA")) {
                return ".ass";
            }
            if (codec.contains("PGS") || codec.contains("HDMV") || codec.contains("SUP")) {
                return ".sup";
            }
            if (codec.contains("SUBRIP") || codec.contains("SRT") || codec.contains("UTF8") || codec.contains("TEXT")) {
                return ".srt";
            }
            return ".srt";
        }

        return ".bin";
    }

    public static List<String> buildExtractCommand(Context context, String inputVideoPath, int trackId, String outputPath) {
        File bin = BinaryRunner.resolveBinary(context, "libmkvextract.so");
        return new ArrayList<>(Arrays.asList(
                bin != null ? bin.getAbsolutePath() : "libmkvextract.so",
                "--gui-mode",
                inputVideoPath,
                "tracks",
                trackId + ":" + outputPath
        ));
    }

    public static List<String> buildBatchExtractCommand(
            Context context,
            String inputVideoPath,
            Map<Integer, String> trackOutputs
    ) {
        if (trackOutputs == null || trackOutputs.isEmpty()) {
            return new ArrayList<>();
        }
        File bin = BinaryRunner.resolveBinary(context, "libmkvextract.so");
        List<String> cmd = new ArrayList<>();
        cmd.add(bin != null ? bin.getAbsolutePath() : "libmkvextract.so");
        cmd.add("--gui-mode");
        cmd.add(inputVideoPath);
        cmd.add("tracks");
        for (Map.Entry<Integer, String> entry : trackOutputs.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().trim().isEmpty()) {
                continue;
            }
            cmd.add(entry.getKey() + ":" + entry.getValue().trim());
        }
        return cmd;
    }

    public static List<String> buildMergeCommand(Context context, List<String> episodePaths, String outputPath) {
        return buildMergeCommand(context, episodePaths, outputPath, false);
    }

    public static List<String> buildMergeCommand(
            Context context,
            List<String> episodePaths,
            String outputPath,
            boolean flushOnClose
    ) {
        File bin = BinaryRunner.resolveBinary(context, "libmkvmerge.so");
        List<String> cmd = new ArrayList<>();
        cmd.add(bin != null ? bin.getAbsolutePath() : "libmkvmerge.so");
        cmd.add("-o");
        cmd.add(outputPath);
        cmd.add("--gui-mode");
        if (flushOnClose) {
            cmd.add("--flush-on-close");
        }
        for (int i = 0; i < episodePaths.size(); i++) {
            if (i > 0) cmd.add("+");
            cmd.add("-M");
            cmd.add(episodePaths.get(i));
        }
        return cmd;
    }

    public static List<String> buildChaptersInPlaceCommand(Context context, String inputMkvPath, File chaptersFile) {
        File bin = BinaryRunner.resolveBinary(context, "libmkvpropedit.so");
        return new ArrayList<>(Arrays.asList(
                bin != null ? bin.getAbsolutePath() : "libmkvpropedit.so",
                inputMkvPath,
                "--chapters",
                chaptersFile.getAbsolutePath()
        ));
    }

    public static String suggestOutputName(String inputFileName, List<String> tags) {
        return suggestOutputName(inputFileName, tags, ".mkv");
    }

    public static String suggestOutputName(String inputFileName, List<String> tags, String extension) {
        String base = inputFileName != null ? inputFileName : "output";
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        StringBuilder sb = new StringBuilder(base);
        if (tags != null) {
            for (String tag : tags) {
                if (tag != null && !tag.isEmpty()) {
                    sb.append('.').append(tag);
                }
            }
        }
        if (sb.length() == base.length()) {
            sb.append(".Remuxed");
        }
        String ext = (extension != null && extension.startsWith(".")) ? extension : ".mkv";
        sb.append(ext);
        return sb.toString();
    }

    public static String formatReadableSummary(List<String> cmd) {
        if (cmd == null || cmd.isEmpty()) return "";
        String tool = displayToolName(cmd.get(0));
        List<String> lines = new ArrayList<>();
        lines.add("Tool: " + tool);

        boolean hasFlushOnClose = false;
        boolean hasNoVideo = false;
        boolean hasNoAudio = false;
        boolean hasNoSub = false;
        boolean hasChapters = false;
        String outputPath = null;
        String videoIds = null;
        String audioIds = null;
        String subIds = null;
        String splitSpec = null;
        int mergeCount = 0;
        List<String> extractSpecs = new ArrayList<>();
        boolean inTracksMode = false;

        for (int i = 1; i < cmd.size(); i++) {
            String arg = cmd.get(i);
            if (inTracksMode) {
                extractSpecs.add(arg);
                continue;
            }
            if ("-o".equals(arg) && i + 1 < cmd.size()) {
                outputPath = cmd.get(++i);
            } else if ("--flush-on-close".equals(arg)) {
                hasFlushOnClose = true;
            } else if ("--split".equals(arg) && i + 1 < cmd.size()) {
                splitSpec = cmd.get(++i);
            } else if ("-D".equals(arg)) {
                hasNoVideo = true;
            } else if ("-d".equals(arg) && i + 1 < cmd.size()) {
                videoIds = cmd.get(++i);
            } else if ("-A".equals(arg)) {
                hasNoAudio = true;
            } else if ("-a".equals(arg) && i + 1 < cmd.size()) {
                audioIds = cmd.get(++i);
            } else if ("-S".equals(arg)) {
                hasNoSub = true;
            } else if ("-s".equals(arg) && i + 1 < cmd.size()) {
                subIds = cmd.get(++i);
            } else if ("--chapters".equals(arg) && i + 1 < cmd.size()) {
                hasChapters = true;
                i++;
            } else if ("+".equals(arg)) {
                mergeCount++;
            } else if ("tracks".equals(arg) && tool.contains("mkvextract")) {
                inTracksMode = true;
            }
        }

        if (outputPath != null) {
            lines.add("Output: " + StorageHelper.shortDisplayName(outputPath));
        }
        if (tool.contains("mkvextract") && !extractSpecs.isEmpty()) {
            lines.add("Extract tracks: " + extractSpecs.size() + " (single pass)");
            for (String spec : extractSpecs) {
                int colon = spec.indexOf(':');
                if (colon > 0 && colon < spec.length() - 1) {
                    String tid = spec.substring(0, colon);
                    String dest = spec.substring(colon + 1);
                    lines.add("• Track " + tid + " → " + shortFileName(dest));
                }
            }
        } else if (tool.contains("mkvpropedit") && hasChapters) {
            lines.add("Action: Update chapters in place");
        } else {
            if (mergeCount > 0) {
                lines.add("Mode: Append " + (mergeCount + 1) + " files");
            }
            if (splitSpec != null && !splitSpec.isEmpty()) {
                lines.add("• Trim: " + formatSplitPartsForSummary(splitSpec));
            }
            if (hasNoVideo) {
                lines.add("Video: Remove all");
            } else if (videoIds != null) {
                lines.add("Video tracks kept: " + videoIds);
            }
            if (hasNoAudio) {
                lines.add("Audio: Remove all");
            } else if (audioIds != null) {
                lines.add("Audio tracks kept: " + audioIds);
            }
            if (hasNoSub) {
                lines.add("Subtitles: Remove all");
            } else if (subIds != null) {
                lines.add("Subtitle tracks kept: " + subIds);
            }
            if (hasChapters) {
                lines.add("Chapters: Replace from edited list");
            }
            lines.add("Disk flush on close: " + (hasFlushOnClose ? "On (extra-safe, slower)" : "Off (faster)"));
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    private static String formatSplitPartsForSummary(String splitSpec) {
        String raw = splitSpec.startsWith("parts:") ? splitSpec.substring(6) : splitSpec;
        String[] parts = raw.split(",");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(", ");
            String p = parts[i].trim();
            boolean append = p.startsWith("+");
            if (append) p = p.substring(1).trim();
            int dash = p.indexOf('-');
            if (dash >= 0) {
                String start = p.substring(0, dash).trim();
                String end = p.substring(dash + 1).trim();
                String sLabel = start.isEmpty() ? "start" : start;
                String eLabel = end.isEmpty() ? "end" : end;
                if (append) sb.append("+");
                sb.append(sLabel).append(" to ").append(eLabel);
            } else {
                sb.append(parts[i].trim());
            }
        }
        return sb.toString();
    }

    private static String displayToolName(String binaryArg) {
        if (binaryArg == null || binaryArg.isEmpty()) return "mkvtoolnix";
        String name = shortFileName(binaryArg);
        if (name.startsWith("lib") && name.endsWith(".so") && name.length() > 6) {
            return name.substring(3, name.length() - 3);
        }
        return name;
    }

    private static String shortFileName(String path) {
        if (path == null || path.isEmpty()) return "";
        int slash = path.lastIndexOf('/');
        return slash >= 0 && slash < path.length() - 1 ? path.substring(slash + 1) : path;
    }

    public static List<String> tokenizeCommand(String rawCommand) {
        List<String> tokens = new ArrayList<>();
        if (rawCommand == null) return tokens;
        StringBuilder current = new StringBuilder();
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean escaping = false;
        boolean tokenStarted = false;

        for (int i = 0; i < rawCommand.length(); i++) {
            char ch = rawCommand.charAt(i);
            if (escaping) {
                current.append(ch);
                escaping = false;
                tokenStarted = true;
                continue;
            }
            if (inSingleQuote) {
                if (ch == '\'') {
                    inSingleQuote = false;
                } else {
                    current.append(ch);
                }
                tokenStarted = true;
                continue;
            }
            if (inDoubleQuote) {
                if (ch == '\\' && i + 1 < rawCommand.length()) {
                    char next = rawCommand.charAt(i + 1);
                    if (next == '"' || next == '\\' || next == '$' || next == '`') {
                        current.append(next);
                        i++;
                        tokenStarted = true;
                        continue;
                    }
                }
                if (ch == '"') {
                    inDoubleQuote = false;
                } else {
                    current.append(ch);
                }
                tokenStarted = true;
                continue;
            }
            if (ch == '\\') {
                escaping = true;
                tokenStarted = true;
            } else if (ch == '\'') {
                inSingleQuote = true;
                tokenStarted = true;
            } else if (ch == '"') {
                inDoubleQuote = true;
                tokenStarted = true;
            } else if (Character.isWhitespace(ch)) {
                if (tokenStarted) {
                    tokens.add(current.toString());
                    current.setLength(0);
                    tokenStarted = false;
                }
            } else {
                current.append(ch);
                tokenStarted = true;
            }
        }
        if (escaping) {
            current.append('\\');
        }
        if (inSingleQuote || inDoubleQuote) {
            throw new IllegalArgumentException("Unclosed quote in command.");
        }
        if (tokenStarted) {
            tokens.add(current.toString());
        }
        return tokens;
    }

    public static String formatPreview(List<String> cmd) {
        if (cmd == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cmd.size(); i++) {
            if (i > 0) sb.append(' ');
            String arg = cmd.get(i);
            if (arg.contains(" ") || arg.contains("\t") || arg.contains("\"")) {
                sb.append('"').append(arg.replace("\"", "\\\"")).append('"');
            } else {
                sb.append(arg);
            }
        }
        return sb.toString();
    }
}
