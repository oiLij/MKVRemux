package com.lijesh.mkvremux;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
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

    public static final String STORAGE_ROOT = "/storage/emulated/0";
    public static final String DOWNLOAD_ROOT = STORAGE_ROOT + "/Download";
    public static final String MOVIES_ROOT = STORAGE_ROOT + "/Movies";
    public static final String OUTPUT_DEFAULT_DIR = DOWNLOAD_ROOT + "/MKVRemux";
    private static final String ANDROID_DATA_ROOT = STORAGE_ROOT + "/Android";
    public static final String SAME_AS_SOURCE_LABEL = "Same as source";
    public static final String DEFAULT_OUTPUT_LABEL = "Download/MKVRemux";

    public static final String HIDDEN_AUDIO_TIP =
            "Movie audio formats (.eac3, .ac3, .aac, .m4a, .mka, .dts, .thd, .opus) are shown; .mp3/.flac are hidden to avoid mismatches.";

    public static final List<String> SCAN_DIRS = Collections.unmodifiableList(Arrays.asList(
            DOWNLOAD_ROOT,
            MOVIES_ROOT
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
        presets.put(SAME_AS_SOURCE_LABEL, "");
        presets.put(DEFAULT_OUTPUT_LABEL, OUTPUT_DEFAULT_DIR);
        presets.put("Browse", "");
        OUTPUT_PRESETS = Collections.unmodifiableMap(presets);
    }

    public static final class FolderInfo {
        public final String name;
        public final String path;
        public final int videoCount;

        public FolderInfo(String name, String path, int videoCount) {
            this.name = name;
            this.path = path;
            this.videoCount = videoCount;
        }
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

    public static List<ToolModels.FileItem> listFilesRecursive(Set<String> exts, List<String> customDirs) {
        return listFilesRecursive(exts, customDirs, 4);
    }

    public static List<ToolModels.FileItem> listFilesRecursive(Set<String> exts, List<String> customDirs, int maxDepth) {
        List<ToolModels.FileItem> out = new ArrayList<>();
        Set<String> seenDirs = new HashSet<>();
        Set<String> seenFiles = new HashSet<>();
        List<String> dirs = (customDirs != null && !customDirs.isEmpty()) ? customDirs : SCAN_DIRS;
        int clampedDepth = Math.max(0, maxDepth);
        for (String d : dirs) {
            if (d == null || d.trim().isEmpty()) continue;
            String norm = normalizePath(d);
            if (isSkippedSystemDir(norm)) continue;
            File dir = new File(norm);
            if (!dir.exists() || !dir.isDirectory()) continue;
            scanFilesRecursive(dir, 0, clampedDepth, exts, seenDirs, seenFiles, out);
        }
        return out;
    }

    private static boolean isSkippedSystemDir(String normPath) {
        if (normPath == null || normPath.isEmpty()) return true;
        return ANDROID_DATA_ROOT.equals(normPath) || normPath.startsWith(ANDROID_DATA_ROOT + "/");
    }

    private static void scanFilesRecursive(
            File dir,
            int depth,
            int maxDepth,
            Set<String> exts,
            Set<String> seenDirs,
            Set<String> seenFiles,
            List<ToolModels.FileItem> out
    ) {
        String absDir = normalizePath(dir.getAbsolutePath());
        if (isSkippedSystemDir(absDir)) return;
        if (!seenDirs.add(absDir)) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            if (c == null || !c.isFile()) continue;
            String name = c.getName();
            if (name == null || name.isEmpty() || name.startsWith(".")) continue;
            String ext = getExtension(name);
            if (exts != null && !exts.contains(ext)) continue;
            String absPath = normalizePath(c.getAbsolutePath());
            if (!seenFiles.add(absPath)) continue;
            String parentName = c.getParentFile() != null ? c.getParentFile().getName() : "";
            out.add(new ToolModels.FileItem(absPath, name, parentName, c.length(), c.lastModified(), ext));
        }
        if (depth >= maxDepth) return;
        for (File c : children) {
            if (c == null || !c.isDirectory()) continue;
            String n = c.getName();
            if (n == null || n.isEmpty() || n.startsWith(".")) continue;
            String childAbs = normalizePath(c.getAbsolutePath());
            if (isSkippedSystemDir(childAbs)) continue;
            scanFilesRecursive(c, depth + 1, maxDepth, exts, seenDirs, seenFiles, out);
        }
    }

    public static List<FolderInfo> discoverVideoFolders() {
        return discoverVideoFolders(4);
    }

    public static List<FolderInfo> discoverVideoFolders(int maxDepth) {
        List<FolderInfo> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String rootPath : SCAN_DIRS) {
            File root = new File(rootPath);
            if (!root.exists() || !root.isDirectory()) continue;
            scanVideoFoldersRecursive(root, 0, Math.max(0, maxDepth), seen, out);
        }
        Collections.sort(out, new Comparator<FolderInfo>() {
            @Override
            public int compare(FolderInfo a, FolderInfo b) {
                int byName = a.name.compareToIgnoreCase(b.name);
                if (byName != 0) return byName;
                return a.path.compareToIgnoreCase(b.path);
            }
        });
        return out;
    }

    private static void scanVideoFoldersRecursive(
            File dir,
            int depth,
            int maxDepth,
            Set<String> seen,
            List<FolderInfo> out
    ) {
        String abs = normalizePath(dir.getAbsolutePath());
        if (isSkippedSystemDir(abs)) return;
        if (!seen.add(abs)) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        int videoCount = 0;
        for (File c : children) {
            if (c == null) continue;
            if (c.isFile()) {
                if (VIDEO_EXTS.contains(getExtension(c.getName()))) {
                    videoCount++;
                }
            }
        }
        if (videoCount > 0) {
            out.add(new FolderInfo(dir.getName(), abs, videoCount));
        }
        if (depth >= maxDepth) return;
        for (File c : children) {
            if (c == null || !c.isDirectory()) continue;
            String n = c.getName();
            if (n == null || n.isEmpty() || n.startsWith(".")) continue;
            String childAbs = normalizePath(c.getAbsolutePath());
            if (isSkippedSystemDir(childAbs)) continue;
            scanVideoFoldersRecursive(c, depth + 1, maxDepth, seen, out);
        }
    }

    public static List<FolderInfo> listChildDirsFast(String dirPath) {
        List<FolderInfo> out = new ArrayList<>();
        if (dirPath == null || dirPath.trim().isEmpty()) return out;
        File dir = new File(normalizePath(dirPath));
        if (!dir.exists() || !dir.isDirectory()) return out;
        File[] children = dir.listFiles();
        if (children == null) return out;
        for (File c : children) {
            if (c == null || !c.isDirectory()) continue;
            String n = c.getName();
            if (n == null || n.isEmpty() || n.startsWith(".")) continue;
            String childPath = normalizePath(c.getAbsolutePath());
            if (isSkippedSystemDir(childPath)) continue;
            out.add(new FolderInfo(n, childPath, -1));
        }
        Collections.sort(out, new Comparator<FolderInfo>() {
            @Override
            public int compare(FolderInfo a, FolderInfo b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    public static List<FolderInfo> listChildDirsWithCounts(String dirPath) {
        List<FolderInfo> out = new ArrayList<>();
        if (dirPath == null || dirPath.trim().isEmpty()) return out;
        File dir = new File(normalizePath(dirPath));
        if (!dir.exists() || !dir.isDirectory()) return out;
        File[] children = dir.listFiles();
        if (children == null) return out;
        for (File c : children) {
            if (c == null || !c.isDirectory()) continue;
            String n = c.getName();
            if (n == null || n.isEmpty() || n.startsWith(".")) continue;
            String childPath = normalizePath(c.getAbsolutePath());
            if (isSkippedSystemDir(childPath)) continue;
            out.add(new FolderInfo(n, childPath, countDirectVideos(c)));
        }
        Collections.sort(out, new Comparator<FolderInfo>() {
            @Override
            public int compare(FolderInfo a, FolderInfo b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    public static List<File> listDirectVideos(String dirPath) {
        List<File> out = new ArrayList<>();
        if (dirPath == null || dirPath.trim().isEmpty()) return out;
        File dir = new File(normalizePath(dirPath));
        if (!dir.exists() || !dir.isDirectory()) return out;
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            if (name == null || name.isEmpty() || name.startsWith(".")) continue;
            if (VIDEO_EXTS.contains(getExtension(name))) {
                out.add(f);
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                String na = a.getName() != null ? a.getName() : "";
                String nb = b.getName() != null ? b.getName() : "";
                int byName = na.compareToIgnoreCase(nb);
                if (byName != 0) return byName;
                return a.getAbsolutePath().compareToIgnoreCase(b.getAbsolutePath());
            }
        });
        return out;
    }

    public static int countDirectVideos(String dirPath) {
        if (dirPath == null || dirPath.trim().isEmpty()) return 0;
        File dir = new File(normalizePath(dirPath));
        if (!dir.exists() || !dir.isDirectory()) return 0;
        return countDirectVideos(dir);
    }

    private static int countDirectVideos(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int count = 0;
        for (File f : files) {
            if (f != null && f.isFile() && VIDEO_EXTS.contains(getExtension(f.getName()))) {
                count++;
            }
        }
        return count;
    }

    public static String getParentFolder(String dirPath) {
        if (dirPath == null || dirPath.trim().isEmpty()) return null;
        String norm = normalizePath(dirPath);
        if (STORAGE_ROOT.equals(norm) || "/".equals(norm)) return null;
        File parent = new File(norm).getParentFile();
        if (parent == null) return null;
        String parentPath = normalizePath(parent.getAbsolutePath());
        if (parentPath.length() < STORAGE_ROOT.length() && STORAGE_ROOT.startsWith(parentPath)) {
            return null;
        }
        return parentPath;
    }

    public static String resolveOutputDir(String selectedOutputDir, String sourceFilePath) {
        if (selectedOutputDir != null) {
            String trimmed = selectedOutputDir.trim();
            if (!trimmed.isEmpty() && !SAME_AS_SOURCE_LABEL.equals(trimmed)) {
                return normalizePath(trimmed);
            }
        }
        if (sourceFilePath != null && !sourceFilePath.trim().isEmpty()) {
            File parent = new File(normalizePath(sourceFilePath)).getParentFile();
            if (parent != null) {
                return normalizePath(parent.getAbsolutePath());
            }
        }
        return OUTPUT_DEFAULT_DIR;
    }

    public static String shortDisplayName(String path) {
        if (path == null || path.trim().isEmpty()) return "";
        String norm = normalizePath(path);
        String prefix = STORAGE_ROOT + "/";
        if (norm.startsWith(prefix)) {
            return norm.substring(prefix.length());
        }
        if (STORAGE_ROOT.equals(norm)) {
            return "Internal storage";
        }
        int slash = norm.lastIndexOf('/');
        return slash >= 0 && slash < norm.length() - 1 ? norm.substring(slash + 1) : norm;
    }

    public static String resolveSafUriToPath(Context context, Uri uri) {
        if (uri == null) return null;
        String scheme = uri.getScheme();
        if ("file".equalsIgnoreCase(scheme)) {
            return uri.getPath();
        }
        if (!"content".equalsIgnoreCase(scheme)) {
            return null;
        }
        try {
            String authority = uri.getAuthority();
            if ("com.android.externalstorage.documents".equals(authority)) {
                String docId = null;
                if (context != null && DocumentsContract.isDocumentUri(context, uri)) {
                    docId = DocumentsContract.getDocumentId(uri);
                } else if (DocumentsContract.isTreeUri(uri)) {
                    docId = DocumentsContract.getTreeDocumentId(uri);
                }
                if (docId != null) {
                    int colon = docId.indexOf(':');
                    if (colon > 0) {
                        String type = docId.substring(0, colon);
                        String rel = docId.substring(colon + 1);
                        if ("primary".equalsIgnoreCase(type)) {
                            return rel.isEmpty() ? STORAGE_ROOT : normalizePath(STORAGE_ROOT + "/" + rel);
                        }
                    }
                }
            } else if ("com.android.providers.downloads.documents".equals(authority)
                    && context != null && DocumentsContract.isDocumentUri(context, uri)) {
                String docId = DocumentsContract.getDocumentId(uri);
                if (docId != null && docId.startsWith("raw:")) {
                    return normalizePath(docId.substring(4));
                }
            }
        } catch (Exception ignored) {
        }
        if (context == null) return null;
        Cursor cursor = null;
        try {
            ContentResolver cr = context.getContentResolver();
            cursor = cr.query(uri, new String[]{MediaStore.MediaColumns.DATA}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA);
                if (idx >= 0) {
                    String data = cursor.getString(idx);
                    if (data != null && !data.trim().isEmpty()) {
                        return normalizePath(data);
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Exception ignored) {
                }
            }
        }
        return null;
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
