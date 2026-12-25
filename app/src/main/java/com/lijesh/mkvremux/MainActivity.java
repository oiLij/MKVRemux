package com.lijesh.mkvremux;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final int REQ_POST_NOTIF = 101;

    private MaterialCardView cardJobStatus;
    private TextView txtJobTitle;
    private TextView txtJobMessage;
    private LinearProgressIndicator progressJob;
    private MaterialButton btnJobLog;
    private MaterialButton btnJobCancel;
    private MaterialButton btnJobDismiss;
    private TextView txtEmptyState;
    private RecyclerView recyclerFiles;
    private TextInputEditText editSearch;
    private MaterialButton btnSort;

    private FileAdapter adapter;
    private ExecutorService executor;
    private final List<ToolModels.FileItem> allFiles = new ArrayList<>();
    private final List<ToolModels.FileItem> shownFiles = new ArrayList<>();
    private final List<String> customDirs = new ArrayList<>();

    private String activeFilter = "All";
    private int sortMode = 0; // 0=Newest, 1=Name, 2=Size
    private boolean receiverRegistered = false;

    private final BroadcastReceiver jobReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!isFinishing() && !isDestroyed()) {
                renderJobState(RemuxService.getLastState());
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        executor = Executors.newSingleThreadExecutor();

        cardJobStatus = findViewById(R.id.cardJobStatus);
        txtJobTitle = findViewById(R.id.txtJobTitle);
        txtJobMessage = findViewById(R.id.txtJobMessage);
        progressJob = findViewById(R.id.progressJob);
        btnJobLog = findViewById(R.id.btnJobLog);
        btnJobCancel = findViewById(R.id.btnJobCancel);
        btnJobDismiss = findViewById(R.id.btnJobDismiss);
        txtEmptyState = findViewById(R.id.txtEmptyState);
        recyclerFiles = findViewById(R.id.recyclerFiles);
        editSearch = findViewById(R.id.editSearch);
        btnSort = findViewById(R.id.btnSort);

        recyclerFiles.setLayoutManager(new LinearLayoutManager(this));
        adapter = new FileAdapter(shownFiles, item -> {
            Intent i = new Intent(MainActivity.this, RemuxActivity.class);
            i.putExtra(RemuxActivity.EXTRA_VIDEO_PATH, item.path);
            startActivity(i);
        });
        recyclerFiles.setAdapter(adapter);

        findViewById(R.id.btnGuide).setOnClickListener(v -> showGuideDialog());
        findViewById(R.id.btnHistory).setOnClickListener(v -> showHistoryDialog());
        findViewById(R.id.btnMergeQueue).setOnClickListener(v -> showMergeDialog());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> refreshFiles());

        btnJobCancel.setOnClickListener(v -> RemuxService.cancelActive(this));
        btnJobDismiss.setOnClickListener(v -> RemuxService.clearLastState(this));
        btnJobLog.setOnClickListener(v -> showLogDialog(RemuxService.getLastState()));

        btnSort.setOnClickListener(v -> {
            sortMode = (sortMode + 1) % 3;
            btnSort.setText(sortMode == 0 ? "Newest" : (sortMode == 1 ? "Name" : "Size"));
            applyFilters();
        });

        setupFolderChips();

        if (editSearch != null) {
            editSearch.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) { applyFilters(); }
                @Override public void afterTextChanged(Editable s) {}
            });
        }

        IntentFilter filter = new IntentFilter(RemuxService.ACTION_JOB_UPDATE);
        ContextCompat.registerReceiver(this, jobReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        receiverRegistered = true;

        if (!PrefsAndGuide.isOnboardingDone(this)) {
            showWelcomeDialog();
        }
        renderJobState(RemuxService.getLastState());
        refreshFiles();
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderJobState(RemuxService.getLastState());
    }

    private void setupFolderChips() {
        Chip chipAll = findViewById(R.id.chipAll);
        Chip chipKetch = findViewById(R.id.chipKetch);
        Chip chipAdm = findViewById(R.id.chipAdm);
        Chip chip1dm = findViewById(R.id.chip1dm);
        Chip chipBrowse = findViewById(R.id.chipBrowse);
        Chip chipPath = findViewById(R.id.chipPath);

        chipAll.setOnClickListener(v -> { activeFilter = "All"; applyFilters(); });
        chipKetch.setOnClickListener(v -> { activeFilter = "Ketch"; applyFilters(); });
        chipAdm.setOnClickListener(v -> { activeFilter = "ADM"; applyFilters(); });
        chip1dm.setOnClickListener(v -> { activeFilter = "1DM"; applyFilters(); });

        chipBrowse.setOnClickListener(v -> showBrowseSubdirDialog());
        chipPath.setOnClickListener(v -> showCustomPathDialog());
    }

    private void showBrowseSubdirDialog() {
        List<String> dirs = StorageHelper.listDownloadSubdirs();
        if (dirs.isEmpty()) {
            Toast.makeText(this, "No Download folders accessible yet", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = dirs.toArray(new String[0]);
        new MaterialAlertDialogBuilder(this)
                .setTitle("Browse Download Subfolder")
                .setItems(items, (d, which) -> {
                    customDirs.clear();
                    customDirs.add(items[which]);
                    activeFilter = "All";
                    refreshFiles();
                })
                .setNeutralButton("Reset All", (d, w) -> {
                    customDirs.clear();
                    refreshFiles();
                })
                .setNegativeButton(R.string.action_close, null)
                .show();
    }

    private void showCustomPathDialog() {
        EditText input = new EditText(this);
        input.setHint("/storage/emulated/0/Movies/...");
        new MaterialAlertDialogBuilder(this)
                .setTitle("Add Folder Path")
                .setView(input)
                .setPositiveButton("Scan", (d, w) -> {
                    String p = StorageHelper.normalizePath(input.getText().toString());
                    if (!p.isEmpty()) {
                        File f = new File(p);
                        if (f.isFile()) {
                            Intent i = new Intent(MainActivity.this, RemuxActivity.class);
                            i.putExtra(RemuxActivity.EXTRA_VIDEO_PATH, f.getAbsolutePath());
                            startActivity(i);
                        } else {
                            customDirs.clear();
                            customDirs.add(p);
                            refreshFiles();
                        }
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void refreshFiles() {
        executor.execute(() -> {
            List<ToolModels.FileItem> scanned = StorageHelper.listFiles(StorageHelper.VIDEO_EXTS, customDirs);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                allFiles.clear();
                allFiles.addAll(scanned);
                applyFilters();
            });
        });
    }

    private void applyFilters() {
        String query = (editSearch != null && editSearch.getText() != null)
                ? editSearch.getText().toString().trim().toLowerCase(Locale.US)
                : "";
        shownFiles.clear();
        for (ToolModels.FileItem item : allFiles) {
            if (!"All".equals(activeFilter)) {
                String p = item.path.toLowerCase(Locale.US);
                if (!p.contains("/" + activeFilter.toLowerCase(Locale.US))) {
                    continue;
                }
            }
            if (!query.isEmpty() && !item.name.toLowerCase(Locale.US).contains(query)) {
                continue;
            }
            shownFiles.add(item);
        }
        Collections.sort(shownFiles, new Comparator<ToolModels.FileItem>() {
            @Override
            public int compare(ToolModels.FileItem a, ToolModels.FileItem b) {
                if (sortMode == 1) return a.name.compareToIgnoreCase(b.name);
                if (sortMode == 2) return Long.compare(b.sizeBytes, a.sizeBytes);
                return Long.compare(b.lastModified, a.lastModified);
            }
        });
        if (adapter != null) adapter.notifyDataSetChanged();
        if (txtEmptyState != null) {
            txtEmptyState.setVisibility(shownFiles.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    private void renderJobState(ToolModels.JobState state) {
        if (cardJobStatus == null || state == null) return;
        if (state.status == ToolModels.JobStatus.IDLE) {
            cardJobStatus.setVisibility(View.GONE);
            return;
        }
        cardJobStatus.setVisibility(View.VISIBLE);
        txtJobTitle.setText(state.title + " — " + state.status.name());
        if (state.status == ToolModels.JobStatus.RUNNING) {
            progressJob.setVisibility(View.VISIBLE);
            progressJob.setIndeterminate(state.progress <= 0);
            progressJob.setProgress(state.progress);
            txtJobMessage.setText(state.progress + "%");
            btnJobCancel.setVisibility(View.VISIBLE);
            btnJobDismiss.setVisibility(View.GONE);
        } else {
            progressJob.setVisibility(View.GONE);
            btnJobCancel.setVisibility(View.GONE);
            btnJobDismiss.setVisibility(View.VISIBLE);
            String msg = state.errorMsg != null && !state.errorMsg.isEmpty()
                    ? state.errorMsg
                    : (state.outputPath != null ? state.outputPath : "");
            txtJobMessage.setText(msg);
        }
    }

    private void showLogDialog(ToolModels.JobState state) {
        String text = (state.logTail != null && !state.logTail.isEmpty())
                ? state.logTail
                : (state.errorMsg != null ? state.errorMsg : "No log output captured.");
        new MaterialAlertDialogBuilder(this)
                .setTitle("Job Log")
                .setMessage(text)
                .setNeutralButton(R.string.action_copy_log, (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("MKVRemux Log", text));
                        Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
                    }
                })
                .setPositiveButton(R.string.action_ok, null)
                .show();
    }

    private void showWelcomeDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_welcome, null);
        MaterialButton btnStorage = view.findViewById(R.id.btnGrantStorage);
        MaterialButton btnNotif = view.findViewById(R.id.btnGrantNotif);

        btnStorage.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            } else {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 100);
            }
        });

        btnNotif.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIF);
                }
            }
        });

        new MaterialAlertDialogBuilder(this)
                .setTitle("Welcome to MKVRemux")
                .setView(view)
                .setCancelable(true)
                .setPositiveButton("Continue", (d, w) -> {
                    PrefsAndGuide.setOnboardingDone(this, true);
                    refreshFiles();
                })
                .setNegativeButton(R.string.action_skip, (d, w) -> PrefsAndGuide.setOnboardingDone(this, true))
                .show();
    }

    private void showGuideDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_guide, null);
        TextView txtGuide = view.findViewById(R.id.txtGuideContent);
        MaterialButton btnTest = view.findViewById(R.id.btnTestBinaries);
        TextView txtOut = view.findViewById(R.id.txtBinaryTestOutput);
        txtGuide.setText(PrefsAndGuide.buildGuideText());

        btnTest.setOnClickListener(v -> {
            txtOut.setText("Running --version checks…");
            executor.execute(() -> {
                String res = BinaryRunner.runVersion(this, "libmkvmerge.so") + "\n"
                        + BinaryRunner.runVersion(this, "libmkvextract.so") + "\n"
                        + BinaryRunner.runVersion(this, "libmkvpropedit.so");
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) txtOut.setText(res);
                });
            });
        });

        new MaterialAlertDialogBuilder(this)
                .setTitle("Guide & About")
                .setView(view)
                .setNeutralButton("Permissions", (d, w) -> showWelcomeDialog())
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    private void showHistoryDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_history, null);
        TextView txtBody = view.findViewById(R.id.txtHistoryBody);
        List<ToolModels.HistoryEntry> list = PrefsAndGuide.getHistory(this);
        if (list.isEmpty()) {
            txtBody.setText("No jobs yet.");
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            StringBuilder sb = new StringBuilder();
            for (ToolModels.HistoryEntry h : list) {
                sb.append('[').append(h.status).append("] ")
                        .append(fmt.format(new Date(h.timestamp))).append('\n')
                        .append(h.action).append('\n');
                if (h.outputPath != null && !h.outputPath.isEmpty()) {
                    sb.append(h.outputPath).append('\n');
                }
                if (h.message != null && !h.message.isEmpty()) {
                    sb.append(h.message).append('\n');
                }
                sb.append('\n');
            }
            txtBody.setText(sb.toString());
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Recent Jobs")
                .setView(view)
                .setNeutralButton("Clear", (d, w) -> PrefsAndGuide.clearHistory(this))
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    private void showMergeDialog() {
        if (allFiles.size() < 2) {
            Toast.makeText(this, "Need at least 2 videos to merge", Toast.LENGTH_SHORT).show();
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_merge, null);
        TextView txtList = view.findViewById(R.id.txtMergeList);
        Spinner spinner = view.findViewById(R.id.spinnerAddEpisode);
        MaterialButton btnAdd = view.findViewById(R.id.btnAddEpisode);
        MaterialButton btnUp = view.findViewById(R.id.btnMoveUp);
        MaterialButton btnRem = view.findViewById(R.id.btnRemoveLast);
        TextView txtWarn = view.findViewById(R.id.txtMergeWarnings);
        EditText editOut = view.findViewById(R.id.editMergeOutputName);

        List<String> names = new ArrayList<>();
        for (ToolModels.FileItem item : allFiles) names.add(item.name);
        ArrayAdapter<String> spAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names);
        spinner.setAdapter(spAdapter);

        List<ToolModels.FileItem> selected = new ArrayList<>();
        Runnable refreshMergeUi = () -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < selected.size(); i++) {
                sb.append(i + 1).append(". ").append(selected.get(i).name).append('\n');
            }
            txtList.setText(selected.isEmpty() ? "(none selected)" : sb.toString());
            if (!selected.isEmpty() && editOut.getText().toString().trim().isEmpty()) {
                editOut.setText(CommandBuilder.suggestOutputName(
                        selected.get(0).name,
                        Collections.singletonList("Merged_" + selected.size() + "Parts")
                ));
            }
            if (selected.size() >= 2) {
                txtWarn.setText("Checking codec compatibility…");
                List<ToolModels.FileItem> snap = new ArrayList<>(selected);
                executor.execute(() -> {
                    List<List<ToolModels.TrackInfo>> probed = new ArrayList<>();
                    for (ToolModels.FileItem fi : snap) {
                        probed.add(TrackParser.probe(this, fi.path).tracks);
                    }
                    List<String> warnings = TrackParser.findMergeWarnings(probed);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        txtWarn.setText(warnings.isEmpty()
                                ? "Codecs look compatible."
                                : String.join("\n", warnings));
                    });
                });
            } else {
                txtWarn.setText("");
            }
        };

        btnAdd.setOnClickListener(v -> {
            int pos = spinner.getSelectedItemPosition();
            if (pos >= 0 && pos < allFiles.size()) {
                selected.add(allFiles.get(pos));
                refreshMergeUi.run();
            }
        });
        btnUp.setOnClickListener(v -> {
            if (selected.size() >= 2) {
                Collections.swap(selected, selected.size() - 1, selected.size() - 2);
                refreshMergeUi.run();
            }
        });
        btnRem.setOnClickListener(v -> {
            if (!selected.isEmpty()) {
                selected.remove(selected.size() - 1);
                refreshMergeUi.run();
            }
        });
        refreshMergeUi.run();

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Merge Episodes")
                .setView(view)
                .setPositiveButton(R.string.action_preview, null)
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (selected.size() < 2) {
                Toast.makeText(this, "Add at least 2 videos", Toast.LENGTH_SHORT).show();
                return;
            }
            String outName = editOut.getText().toString().trim();
            if (outName.isEmpty()) outName = "Merged.mkv";
            if (!outName.toLowerCase(Locale.US).endsWith(".mkv")) outName += ".mkv";
            File firstParent = new File(selected.get(0).path).getParentFile();
            String outDir = firstParent != null ? firstParent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT;
            String outPath = outDir + "/" + outName;
            long totalSize = 0L;
            List<String> paths = new ArrayList<>();
            for (ToolModels.FileItem fi : selected) {
                paths.add(fi.path);
                totalSize += fi.sizeBytes;
            }
            if (!StorageHelper.hasEnoughSpace(outDir, totalSize)) {
                Toast.makeText(this, "Insufficient storage space", Toast.LENGTH_LONG).show();
                return;
            }
            ArrayList<String> cmd = new ArrayList<>(CommandBuilder.buildMergeCommand(this, paths, outPath));
            dialog.dismiss();
            showCommandPreview("Merge " + selected.size() + " Parts", cmd, outPath);
        }));
        dialog.show();
    }

    private void showCommandPreview(String title, ArrayList<String> cmd, String outPath) {
        new MaterialAlertDialogBuilder(this)
                .setTitle("Command Preview")
                .setMessage(CommandBuilder.formatPreview(cmd))
                .setPositiveButton(R.string.action_run, (d, w) ->
                        RemuxService.startJob(this, title, cmd, outPath, false, null))
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    @Override
    protected void onDestroy() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(jobReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
        if (executor != null) executor.shutdownNow();
        super.onDestroy();
    }

    private static class FileAdapter extends RecyclerView.Adapter<FileAdapter.VH> {
        interface OnFileClick { void onClick(ToolModels.FileItem item); }
        private final List<ToolModels.FileItem> items;
        private final OnFileClick listener;
        private final SimpleDateFormat fmt = new SimpleDateFormat("MMM d, yyyy", Locale.US);

        FileAdapter(List<ToolModels.FileItem> items, OnFileClick listener) {
            this.items = items;
            this.listener = listener;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_file, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            ToolModels.FileItem item = items.get(position);
            String extLabel = item.ext.replace(".", "").toUpperCase(Locale.US);
            h.badge.setText(extLabel.isEmpty() ? "VID" : extLabel);
            int colorRes = ".mp4".equals(item.ext) ? R.color.badge_mp4
                    : (".webm".equals(item.ext) ? R.color.badge_webm : R.color.badge_mkv);
            h.badge.setBackgroundColor(ContextCompat.getColor(h.itemView.getContext(), colorRes));
            h.name.setText(item.name);
            h.meta.setText(item.parentName + "  •  " + StorageHelper.formatSize(item.sizeBytes)
                    + "  •  " + fmt.format(new Date(item.lastModified)));
            h.itemView.setOnClickListener(v -> listener.onClick(item));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final TextView badge;
            final TextView name;
            final TextView meta;
            VH(@NonNull View v) {
                super(v);
                badge = v.findViewById(R.id.txtContainerBadge);
                name = v.findViewById(R.id.txtItemName);
                meta = v.findViewById(R.id.txtItemMeta);
            }
        }
    }
}
