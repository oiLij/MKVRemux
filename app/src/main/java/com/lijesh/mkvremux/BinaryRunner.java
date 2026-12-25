package com.lijesh.mkvremux;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BinaryRunner {

    private static final int MAX_TAIL_LINES = 80;
    private static final Pattern GUI_PROGRESS = Pattern.compile("#GUI#progress\\s+(\\d{1,3})%");
    private static final Pattern FALLBACK_PROGRESS = Pattern.compile("Progress:\\s*(\\d{1,3})%");

    private volatile Process activeProcess;
    private volatile boolean canceled;

    public interface ProgressListener {
        void onProgress(int percent, String line);
    }

    public static class RunResult {
        public final int exitCode;
        public final ToolModels.JobStatus status;
        public final List<String> tailLines;
        public final String fullOutput;
        public final boolean canceled;
        public final String errorMsg;

        public RunResult(int exitCode, ToolModels.JobStatus status, List<String> tailLines, String fullOutput, boolean canceled, String errorMsg) {
            this.exitCode = exitCode;
            this.status = status;
            this.tailLines = tailLines;
            this.fullOutput = fullOutput;
            this.canceled = canceled;
            this.errorMsg = errorMsg;
        }

        public String getTailText() {
            StringBuilder sb = new StringBuilder();
            for (String line : tailLines) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    public static File resolveBinary(Context context, String binaryName) {
        String nativeDir = context.getApplicationInfo().nativeLibraryDir;
        if (nativeDir == null) return null;
        return new File(nativeDir, binaryName);
    }

    public RunResult run(Context context, List<String> argv, boolean captureFullOutput, ProgressListener listener) {
        canceled = false;
        Deque<String> ring = new ArrayDeque<>(MAX_TAIL_LINES);
        StringBuilder full = captureFullOutput ? new StringBuilder() : null;

        if (argv == null || argv.isEmpty()) {
            return new RunResult(-1, ToolModels.JobStatus.ERROR, new ArrayList<>(), "", false, "Empty command");
        }
        String nativeDir = context.getApplicationInfo().nativeLibraryDir;
        if (nativeDir == null) {
            return new RunResult(-1, ToolModels.JobStatus.ERROR, new ArrayList<>(), "", false, "nativeLibraryDir is null");
        }
        File bin = new File(argv.get(0));
        if (!bin.exists()) {
            return new RunResult(-1, ToolModels.JobStatus.ERROR, new ArrayList<>(), "", false, "Binary not found: " + bin.getAbsolutePath());
        }

        try {
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.directory(context.getFilesDir());
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.put("LD_LIBRARY_PATH", nativeDir);
            env.put("TMPDIR", context.getCacheDir().getAbsolutePath());
            env.put("HOME", context.getFilesDir().getAbsolutePath());
            env.put("LC_ALL", "C");

            Process proc = pb.start();
            activeProcess = proc;

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (full != null) {
                        full.append(line).append('\n');
                    }
                    if (!line.startsWith("#GUI#progress")) {
                        if (ring.size() >= MAX_TAIL_LINES) {
                            ring.pollFirst();
                        }
                        ring.addLast(line);
                    }
                    if (listener != null) {
                        int pct = parseProgress(line);
                        if (pct >= 0) {
                            listener.onProgress(Math.min(100, pct), line);
                        }
                    }
                }
            }

            int exitCode = proc.waitFor();
            activeProcess = null;

            List<String> tailList = new ArrayList<>(ring);
            String fullStr = full != null ? full.toString() : "";

            if (canceled) {
                return new RunResult(exitCode, ToolModels.JobStatus.CANCELED, tailList, fullStr, true, "Canceled by user");
            }
            if (exitCode == 0) {
                return new RunResult(0, ToolModels.JobStatus.SUCCESS, tailList, fullStr, false, "");
            } else if (exitCode == 1) {
                return new RunResult(1, ToolModels.JobStatus.WARNING, tailList, fullStr, false, "Completed with warnings (exit code 1)");
            } else {
                String err = tailList.isEmpty() ? ("Exit code " + exitCode) : tailList.get(tailList.size() - 1);
                return new RunResult(exitCode, ToolModels.JobStatus.ERROR, tailList, fullStr, false, err);
            }
        } catch (Exception e) {
            activeProcess = null;
            List<String> tailList = new ArrayList<>(ring);
            if (canceled) {
                return new RunResult(-1, ToolModels.JobStatus.CANCELED, tailList, "", true, "Canceled by user");
            }
            String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
            return new RunResult(-1, ToolModels.JobStatus.ERROR, tailList, "", false, msg);
        }
    }

    public void cancel() {
        canceled = true;
        Process proc = activeProcess;
        if (proc != null) {
            try {
                proc.destroy();
                boolean exited = proc.waitFor(1500, TimeUnit.MILLISECONDS);
                if (!exited) {
                    proc.destroyForcibly();
                }
            } catch (Exception ignored) {
                try {
                    proc.destroyForcibly();
                } catch (Exception ignored2) {
                }
            }
        }
    }

    private static int parseProgress(String line) {
        if (line == null) return -1;
        Matcher m1 = GUI_PROGRESS.matcher(line);
        if (m1.find()) {
            try {
                return Integer.parseInt(m1.group(1));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        Matcher m2 = FALLBACK_PROGRESS.matcher(line);
        if (m2.find()) {
            try {
                return Integer.parseInt(m2.group(1));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return -1;
    }

    public static String runVersion(Context context, String binaryName) {
        File bin = resolveBinary(context, binaryName);
        if (bin == null || !bin.exists()) {
            return binaryName + ": NOT FOUND";
        }
        BinaryRunner runner = new BinaryRunner();
        RunResult res = runner.run(context, Arrays.asList(bin.getAbsolutePath(), "--version"), true, null);
        String firstLine = res.fullOutput.trim();
        int nl = firstLine.indexOf('\n');
        if (nl > 0) firstLine = firstLine.substring(0, nl);
        return binaryName + " (exit " + res.exitCode + "): " + firstLine;
    }
}
