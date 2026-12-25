package com.lijesh.mkvremux;

public final class ToolModels {

    private ToolModels() {}

    public enum JobStatus {
        IDLE,
        RUNNING,
        SUCCESS,
        WARNING,
        ERROR,
        CANCELED
    }

    public enum ActionPreset {
        ALL_IN_ONE,
        NO_AUDIO,
        NO_SUBS,
        SYNC_ONLY,
        EXTRACT,
        CHAPTERS_ONLY
    }

    public static class FileItem {
        public final String path;
        public final String name;
        public final String parentName;
        public final long sizeBytes;
        public final long lastModified;
        public final String ext;

        public FileItem(String path, String name, String parentName, long sizeBytes, long lastModified, String ext) {
            this.path = path;
            this.name = name;
            this.parentName = parentName;
            this.sizeBytes = sizeBytes;
            this.lastModified = lastModified;
            this.ext = ext;
        }
    }

    public static class TrackInfo {
        public int id;
        public String type = "";
        public String codec = "";
        public String lang = "und";
        public String title = "";
        public int channels;
        public int width;
        public int height;
        public long bitrate;
        public boolean isDefault;
        public boolean isForced;
        public boolean keep = true;
        public int delayMs = 0;
        public boolean setDefault = false;
    }

    public static class ExternalInput {
        public String path;
        public int trackId;
        public String type; // "audio" or "subtitles"
        public String lang;
        public String label;
        public int delayMs;
        public boolean setDefault;

        public ExternalInput(String path, int trackId, String type, String lang, String label, int delayMs, boolean setDefault) {
            this.path = path;
            this.trackId = trackId;
            this.type = type;
            this.lang = lang;
            this.label = label;
            this.delayMs = delayMs;
            this.setDefault = setDefault;
        }
    }

    public static class ChapterEntry {
        public String timestamp;
        public String title;

        public ChapterEntry(String timestamp, String title) {
            this.timestamp = timestamp;
            this.title = title;
        }
    }

    public static class JobState {
        public JobStatus status = JobStatus.IDLE;
        public int progress;
        public String title = "";
        public String outputPath = "";
        public String logTail = "";
        public String errorMsg = "";
        public long updatedAt;

        public JobState copy() {
            JobState s = new JobState();
            s.status = this.status;
            s.progress = this.progress;
            s.title = this.title;
            s.outputPath = this.outputPath;
            s.logTail = this.logTail;
            s.errorMsg = this.errorMsg;
            s.updatedAt = this.updatedAt;
            return s;
        }
    }

    public static class HistoryEntry {
        public long timestamp;
        public String action;
        public String outputPath;
        public String status;
        public String message;

        public HistoryEntry(long timestamp, String action, String outputPath, String status, String message) {
            this.timestamp = timestamp;
            this.action = action;
            this.outputPath = outputPath;
            this.status = status;
            this.message = message;
        }
    }
}
