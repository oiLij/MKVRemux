package com.lijesh.mkvremux;

import android.os.Bundle;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private TextView txtOutput;
    private ExecutorService executor;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        txtOutput = findViewById(R.id.txtOutput);
        executor = Executors.newSingleThreadExecutor();

        MaterialButton btnMkvmerge = findViewById(R.id.btnMkvmerge);
        MaterialButton btnMkvextract = findViewById(R.id.btnMkvextract);
        MaterialButton btnMkvpropedit = findViewById(R.id.btnMkvpropedit);

        btnMkvmerge.setOnClickListener(v -> runTool("libmkvmerge.so"));
        btnMkvextract.setOnClickListener(v -> runTool("libmkvextract.so"));
        btnMkvpropedit.setOnClickListener(v -> runTool("libmkvpropedit.so"));

        showNativeDirSummary();
    }

    private void showNativeDirSummary() {
        String nativeDirPath = getApplicationInfo().nativeLibraryDir;
        File dir = nativeDirPath != null ? new File(nativeDirPath) : null;
        File[] files = (dir != null && dir.exists()) ? dir.listFiles() : null;
        int count = 0;
        long totalBytes = 0L;
        if (files != null) {
            for (File f : files) {
                if (f != null && f.isFile()) {
                    count++;
                    totalBytes += f.length();
                }
            }
        }
        double totalMb = totalBytes / (1024.0 * 1024.0);
        File mkvmerge = dir != null ? new File(dir, "libmkvmerge.so") : null;
        boolean exists = mkvmerge != null && mkvmerge.exists();
        boolean canExec = mkvmerge != null && mkvmerge.canExecute();

        String summary = String.format(
                Locale.US,
                "nativeLibraryDir: %s\nfiles: %d\ntotal: %.2f MB\nlibmkvmerge.so exists: %s\nlibmkvmerge.so canExecute: %s\n",
                nativeDirPath != null ? nativeDirPath : "(null)",
                count,
                totalMb,
                exists,
                canExec
        );
        txtOutput.setText(summary);
    }

    private void runTool(String binaryName) {
        txtOutput.setText("Running " + binaryName + " --version ...");
        executor.execute(() -> {
            String result = executeBinary(binaryName);
            postOutput(result);
        });
    }

    private String executeBinary(String binaryName) {
        String nativeDirPath = getApplicationInfo().nativeLibraryDir;
        if (nativeDirPath == null) {
            return "ERROR: nativeLibraryDir is null";
        }
        File bin = new File(nativeDirPath, binaryName);
        if (!bin.exists()) {
            return "ERROR: binary not found: " + bin.getAbsolutePath();
        }

        long startMs = System.currentTimeMillis();
        StringBuilder out = new StringBuilder();
        try {
            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(), "--version");
            pb.directory(getFilesDir());
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.put("LD_LIBRARY_PATH", nativeDirPath);
            env.put("TMPDIR", getCacheDir().getAbsolutePath());
            env.put("HOME", getFilesDir().getAbsolutePath());
            env.put("LC_ALL", "C");

            Process process = pb.start();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            int exitCode = process.waitFor();
            long elapsedMs = System.currentTimeMillis() - startMs;
            return String.format(
                    Locale.US,
                    "%s --version\nexitCode: %d\nelapsed: %d ms\n---\n%s",
                    binaryName,
                    exitCode,
                    elapsedMs,
                    out.toString()
            );
        } catch (Exception e) {
            long elapsedMs = System.currentTimeMillis() - startMs;
            return String.format(
                    Locale.US,
                    "%s --version\nEXCEPTION (%s): %s\nelapsed: %d ms\n%s",
                    binaryName,
                    e.getClass().getName(),
                    e.getMessage(),
                    elapsedMs,
                    out.toString()
            );
        }
    }

    private void postOutput(String text) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed() && txtOutput != null) {
                txtOutput.setText(text);
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (executor != null) {
            executor.shutdownNow();
        }
        super.onDestroy();
    }
}
