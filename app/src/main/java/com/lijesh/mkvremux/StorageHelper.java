package com.lijesh.mkvremux;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.StatFs;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class StorageHelper {

    public static final String DOWNLOAD_ROOT = "/storage/emulated/0/Download";

    public static final List<String> SCAN_DIRS = Collections.unmodifiableList(Arrays.asList(
            "/storage/emulated/0/Download/Ketch",
            "/storage/emulated/0/Download/ADM",
            "/storage/emulated/0/Download/1DM",
            "/storage/emulated/0/Download/1DM/Videos",
            "/storage/emulated/0/Download/1DM/Music",
            "/storage/emulated/0/Download"
    ));

    public static final Set<String> VIDEO_EXTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            ".mkv", ".mp4", ".webm"
    )));

    public static final Set<String> SUB_EXTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            ".srt", ".ass", ".ssa", ".vtt", ".sup"
    )));

    public static final Set<String> MOVIE_AUDIO_EXTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            ".eac3", ".ec3", ".ac3", ".aac", ".m4a", ".mka", ".dts", ".dtshd", ".thd", ".opus"
    )));

    public static final Map<String, String> LANG_LABELS;
    public static final Map<String, String> OUTPUT_PRESETS;

    static {
        Map<String, String> langs = new LinkedHashMap<>();
        langs.put("tam", "Tam");
        langs.put("eng", "Eng");
        langs.put("mal", "Mal");
        langs.put("hin", "Hin");
        langs.put("tel", "Tel");
        langs.put("kan", "Kan");
        langs.put("jpn", "Jpn");
        langs.put("kor", "Kor");
        LANG_LABELS = Collections.unmodifiableMap(langs);

        Map<String, String> presets = new LinkedHashMap<>();
        presets.put("ADM", "/storage/emulated/0/Download/ADM");
        presets.put("Ketch", "/storage/emulated/0/Download/Ketch");
        presets.put("1DM", "/storage/emulated/0/Download/1DM");
        presets.put("Download", "/storage/emulated/0/Download");
        presets.put("Browse", "");
        presets.put("Custom", "");
        OUTPUT_PRESETS = Collections.unmodifiableMap(presets);
    }

    private static final Pattern TS_HMS = Pattern.compile("^(\\d{1,3}):(\\d{1,2}):(\\d{1,2})(?:\\.(\\d{1,3}))?$");
    private static final Pattern TS_MS = Pattern.compile("^(\\d{1,3}):(\\d{1,2})(?:\\.(\\d{1,3}))?$");

    private StorageHelper() {}

    public static List<ToolModels.FileItem> listFiles(Set<String> exts, List<String> customDirs) {
        List<ToolModels.FileItem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<String> dirs = (customDirs != null && !customDirs.isEmpty()) ? customDirs : SCAN_DIRS;
        for (String d : dirs) {
            if (d == null || d.trim().isEmpty()) continue;
            File dir = new File(normalizePath(d));
            if (!dir.exists() || !dir.isDirectory()) continue;
            File[] children = dir.listFiles();
            if (children == null) continue;
            for (File f : children) {
                if (f == null || !f.isFile()) continue;
                String name = f.getName();
                String ext = getExtension(name);
                if (exts != null && !exts.contains(ext)) continue;
                String path = f.getAbsolutePath();
                if (!seen.add(path)) continue;
                String parentName = f.getParentFile() != null ? f.getParentFile().getName() : "";
                out.add(new ToolModels.FileItem(path, name, parentName, f.length(), f.lastModified(), ext));
            }
        }
        return out;
    }

    public static List<String> listDownloadSubdirs() {
        List<String> dirs = new ArrayList<>();
        File root = new File(DOWNLOAD_ROOT);
        if (!root.exists() || !root.isDirectory()) return dirs;
        dirs.add(root.getAbsolutePath());
        collectSubdirs(root, 0, 3, dirs);
        Collections.sort(dirs);
        return dirs;
    }

    private static void collectSubdirs(File dir, int depth, int maxDepth, List<String> out) {
        if (depth >= maxDepth) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            if (c != null && c.isDirectory() && !c.getName().startsWith(".")) {
                out.add(c.getAbsolutePath());
                collectSubdirs(c, depth + 1, maxDepth, out);
            }
        }
    }

    public static String getExtension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot).toLowerCase(Locale.US);
    }

    public static String normalizePath(String raw) {
        if (raw == null) return "";
        String p = raw.trim();
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    public static boolean ensureDir(String path) {
        if (path == null || path.trim().isEmpty()) return false;
        File d = new File(normalizePath(path));
        return d.exists() ? d.isDirectory() : d.mkdirs();
    }

    public static long getAvailableBytes(String dirPath) {
        try {
            File target = new File(normalizePath(dirPath));
            while (target != null && !target.exists()) {
                target = target.getParentFile();
            }
            if (target == null) return -1L;
            StatFs stat = new StatFs(target.getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Exception e) {
            return -1L;
        }
    }

    public static boolean hasEnoughSpace(String outputDir, long requiredBytes) {
        if (requiredBytes <= 0L) return true;
        long avail = getAvailableBytes(outputDir);
        if (avail < 0L) return true; // unable to stat
        long needed = (long) Math.ceil(requiredBytes * 1.02);
        return avail >= needed;
    }

    public static String normalizeTimestamp(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        int h, m, sec;
        String frac = "0";
        Matcher mHms = TS_HMS.matcher(s);
        if (mHms.matches()) {
            h = Integer.parseInt(mHms.group(1));
            m = Integer.parseInt(mHms.group(2));
            sec = Integer.parseInt(mHms.group(3));
            if (mHms.group(4) != null) frac = mHms.group(4);
        } else {
            Matcher mMs = TS_MS.matcher(s);
            if (!mMs.matches()) return null;
            h = 0;
            m = Integer.parseInt(mMs.group(1));
            sec = Integer.parseInt(mMs.group(2));
            if (mMs.group(3) != null) frac = mMs.group(3);
        }
        if (m >= 60 || sec >= 60) return null;
        String ms = (frac + "000").substring(0, 3);
        return String.format(Locale.US, "%02d:%02d:%02d.%s", h, m, sec, ms);
    }

    public static File writeTempChaptersFile(File cacheDir, List<ToolModels.ChapterEntry> entries) throws Exception {
        File out = File.createTempFile("mkv_chapters_", ".txt", cacheDir);
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8))) {
            for (int i = 0; i < entries.size(); i++) {
                ToolModels.ChapterEntry e = entries.get(i);
                String num = String.format(Locale.US, "%02d", i + 1);
                bw.write("CHAPTER" + num + "=" + e.timestamp);
                bw.newLine();
                bw.write("CHAPTER" + num + "NAME=" + (e.title != null ? e.title : ("Chapter " + (i + 1))));
                bw.newLine();
            }
        }
        return out;
    }

    public static void safeDelete(File f) {
        if (f != null && f.exists()) {
            try {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            } catch (Exception ignored) {
            }
        }
    }

    public static void scanMedia(Context context, String path) {
        if (context == null || path == null || path.isEmpty()) return;
        try {
            MediaScannerConnection.scanFile(context.getApplicationContext(), new String[]{path}, null, null);
        } catch (Exception ignored) {
        }
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    public static String langLabel(String code) {
        if (code == null || code.isEmpty()) return "Und";
        String lower = code.toLowerCase(Locale.US);
        String mapped = LANG_LABELS.get(lower);
        if (mapped != null) return mapped;
        return lower.length() > 1 ? Character.toUpperCase(lower.charAt(0)) + lower.substring(1) : lower.toUpperCase(Locale.US);
    }

    public static Map<String, String> buildLangSpinnerMap() {
        return new HashMap<>(LANG_LABELS);
    }
}
