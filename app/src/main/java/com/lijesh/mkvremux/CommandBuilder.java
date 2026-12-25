package com.lijesh.mkvremux;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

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
        File bin = BinaryRunner.resolveBinary(context, "libmkvmerge.so");
        List<String> cmd = new ArrayList<>();
        cmd.add(bin != null ? bin.getAbsolutePath() : "libmkvmerge.so");
        cmd.add("-o");
        cmd.add(outputPath);
        cmd.add("--gui-mode");
        cmd.add("--flush-on-close");

        if (chaptersFile != null && chaptersFile.exists()) {
            cmd.add("--no-chapters");
            cmd.add("--chapters");
            cmd.add(chaptersFile.getAbsolutePath());
        }

        cmd.add("-M");

        List<String> keepAudioIds = new ArrayList<>();
        List<String> keepSubIds = new ArrayList<>();
        int totalAudio = 0;
        int totalSub = 0;

        if (tracks != null) {
            for (ToolModels.TrackInfo t : tracks) {
                if ("audio".equalsIgnoreCase(t.type)) {
                    totalAudio++;
                    if (t.keep) keepAudioIds.add(String.valueOf(t.id));
                } else if ("subtitles".equalsIgnoreCase(t.type)) {
                    totalSub++;
                    if (t.keep) keepSubIds.add(String.valueOf(t.id));
                }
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

    public static List<String> buildMergeCommand(Context context, List<String> episodePaths, String outputPath) {
        File bin = BinaryRunner.resolveBinary(context, "libmkvmerge.so");
        List<String> cmd = new ArrayList<>();
        cmd.add(bin != null ? bin.getAbsolutePath() : "libmkvmerge.so");
        cmd.add("-o");
        cmd.add(outputPath);
        cmd.add("--gui-mode");
        cmd.add("--flush-on-close");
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
        sb.append(".mkv");
        return sb.toString();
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
