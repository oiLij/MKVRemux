package com.lijesh.mkvremux;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class RemuxService extends Service {

    public static final String ACTION_START = "com.lijesh.mkvremux.action.START";
    public static final String ACTION_CANCEL = "com.lijesh.mkvremux.action.CANCEL";
    public static final String ACTION_JOB_UPDATE = "com.lijesh.mkvremux.action.JOB_UPDATE";

    public static final String EXTRA_ARGV = "extra_argv";
    public static final String EXTRA_TITLE = "extra_title";
    public static final String EXTRA_OUTPUT_PATH = "extra_output_path";
    public static final String EXTRA_IS_IN_PLACE = "extra_is_in_place";
    public static final String EXTRA_TEMP_CHAPTER_PATH = "extra_temp_chapter_path";

    private static final String CHANNEL_ID = "mkvremux_jobs";
    private static final int NOTIF_ID = 1001;
    private static final long WAKELOCK_TIMEOUT_MS = 30L * 60L * 1000L;

    private static volatile ToolModels.JobState lastState = new ToolModels.JobState();
    private static volatile BinaryRunner activeRunner;

    private ExecutorService executor;
    private PowerManager.WakeLock wakeLock;
    private volatile boolean currentInPlace;
    private volatile String currentOutputPath = "";

    public static ToolModels.JobState getLastState() {
        return lastState.copy();
    }

    public static void clearLastState(Context context) {
        if (lastState.status == ToolModels.JobStatus.RUNNING) return;
        lastState = new ToolModels.JobState();
        broadcastUpdate(context);
    }

    public static void startJob(
            Context context,
            String title,
            ArrayList<String> argv,
            String outputPath,
            boolean isInPlace,
            String tempChapterPath
    ) {
        Intent intent = new Intent(context, RemuxService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_TITLE, title);
        intent.putStringArrayListExtra(EXTRA_ARGV, argv);
        intent.putExtra(EXTRA_OUTPUT_PATH, outputPath);
        intent.putExtra(EXTRA_IS_IN_PLACE, isInPlace);
        intent.putExtra(EXTRA_TEMP_CHAPTER_PATH, tempChapterPath);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void cancelActive(Context context) {
        BinaryRunner runner = activeRunner;
        if (runner != null) {
            runner.cancel();
        }
        Intent intent = new Intent(context, RemuxService.class);
        intent.setAction(ACTION_CANCEL);
        try {
            context.startService(intent);
        } catch (Exception ignored) {
        }
    }

    private static void broadcastUpdate(Context context) {
        Intent i = new Intent(ACTION_JOB_UPDATE);
        i.setPackage(context.getPackageName());
        context.sendBroadcast(i);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        executor = Executors.newSingleThreadExecutor();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            BinaryRunner runner = activeRunner;
            if (runner != null) runner.cancel();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            String title = intent.getStringExtra(EXTRA_TITLE);
            List<String> argv = intent.getStringArrayListExtra(EXTRA_ARGV);
            String outPath = intent.getStringExtra(EXTRA_OUTPUT_PATH);
            boolean isInPlace = intent.getBooleanExtra(EXTRA_IS_IN_PLACE, false);
            String tempChapter = intent.getStringExtra(EXTRA_TEMP_CHAPTER_PATH);

            currentInPlace = isInPlace;
            currentOutputPath = outPath != null ? outPath : "";

            startForegroundWithNotif(title != null ? title : "MKVRemux", 0, "Starting…");
            runJobAsync(title != null ? title : "MKVRemux", argv, currentOutputPath, isInPlace, tempChapter);
        }
        return START_NOT_STICKY;
    }

    private void runJobAsync(
            String title,
            List<String> argv,
            String outputPath,
            boolean isInPlace,
            String tempChapterPath
    ) {
        ToolModels.JobState running = new ToolModels.JobState();
        running.status = ToolModels.JobStatus.RUNNING;
        running.progress = 0;
        running.title = title;
        running.outputPath = outputPath;
        running.updatedAt = System.currentTimeMillis();
        lastState = running;
        broadcastUpdate(this);

        executor.execute(() -> {
            acquireWakeLock();
            BinaryRunner runner = new BinaryRunner();
            activeRunner = runner;
            final int[] lastPct = {-1};
            try {
                BinaryRunner.RunResult res = runner.run(this, argv, false, (pct, line) -> {
                    if (pct != lastPct[0]) {
                        lastPct[0] = pct;
                        ToolModels.JobState s = lastState.copy();
                        s.progress = pct;
                        s.updatedAt = System.currentTimeMillis();
                        lastState = s;
                        updateNotif(title, pct, pct + "%");
                        broadcastUpdate(this);
                    }
                });

                ToolModels.JobState done = new ToolModels.JobState();
                done.status = res.status;
                done.progress = (res.status == ToolModels.JobStatus.SUCCESS || res.status == ToolModels.JobStatus.WARNING) ? 100 : Math.max(0, lastPct[0]);
                done.title = title;
                done.outputPath = outputPath;
                done.logTail = res.getTailText();
                done.errorMsg = res.errorMsg != null ? res.errorMsg : "";
                done.updatedAt = System.currentTimeMillis();
                lastState = done;

                if (res.status == ToolModels.JobStatus.CANCELED || res.status == ToolModels.JobStatus.ERROR) {
                    if (!isInPlace && outputPath != null && !outputPath.isEmpty()) {
                        StorageHelper.safeDelete(new File(outputPath));
                    }
                } else {
                    if (outputPath != null && !outputPath.isEmpty()) {
                        StorageHelper.scanMedia(this, outputPath);
                    }
                }

                PrefsAndGuide.addHistory(this, new ToolModels.HistoryEntry(
                        System.currentTimeMillis(),
                        title,
                        outputPath,
                        res.status.name(),
                        done.errorMsg
                ));
                broadcastUpdate(this);
            } finally {
                activeRunner = null;
                if (tempChapterPath != null && !tempChapterPath.isEmpty()) {
                    StorageHelper.safeDelete(new File(tempChapterPath));
                }
                releaseWakeLock();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        });
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        BinaryRunner runner = activeRunner;
        if (runner != null) {
            runner.cancel();
        }
        if (!currentInPlace && currentOutputPath != null && !currentOutputPath.isEmpty()) {
            StorageHelper.safeDelete(new File(currentOutputPath));
        }
        ToolModels.JobState s = lastState.copy();
        s.status = ToolModels.JobStatus.CANCELED;
        s.errorMsg = "Foreground service timeout reached on Android 15";
        s.updatedAt = System.currentTimeMillis();
        lastState = s;
        broadcastUpdate(this);
        releaseWakeLock();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MKVRemux::RemuxLock");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(WAKELOCK_TIMEOUT_MS);
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        } finally {
            wakeLock = null;
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "MKVRemux Jobs",
                    NotificationManager.IMPORTANCE_LOW
            );
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private void startForegroundWithNotif(String title, int progress, String content) {
        Notification n = buildNotification(title, progress, content);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void updateNotif(String title, int progress, String content) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(title, progress, content));
        }
    }

    private Notification buildNotification(String title, int progress, String content) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent contentPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent cancelIntent = new Intent(this, RemuxService.class);
        cancelIntent.setAction(ACTION_CANCEL);
        PendingIntent cancelPi = PendingIntent.getService(
                this, 1, cancelIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(content)
                .setProgress(100, progress, progress <= 0)
                .setOngoing(true)
                .setContentIntent(contentPi)
                .addAction(0, "Cancel", cancelPi)
                .build();
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        if (executor != null) executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
