package com.lijesh.mkvremux;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class RemuxActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_PATH = "extra_video_path";

    private String videoPath = "";
    private File videoFile;
    private ToolModels.ActionPreset activePreset = ToolModels.ActionPreset.ALL_IN_ONE;
    private final List<ToolModels.TrackInfo> tracks = new ArrayList<>();
    private final List<ToolModels.ExternalInput> externals = new ArrayList<>();
    private final List<ToolModels.ChapterEntry> chapters = new ArrayList<>();
    private boolean chaptersInPlace = true;

    private TextView txtFileName;
    private TextView txtFileMeta;
    private LinearLayout layoutLoading;
    private TextView txtProbeError;
    private TextView txtExternalSummary;
    private RecyclerView recyclerTracks;
    private TrackAdapter trackAdapter;

    private ExecutorService executor;
    private AlertDialog progressDialog;
    private TextView txtProgressStatus;
    private LinearProgressIndicator progressDialogBar;
    private TextView txtProgressTail;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver jobReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (isFinishing() || isDestroyed()) return;
            updateProgressDialog(RemuxService.getLastState());
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_remux);

        executor = Executors.newSingleThreadExecutor();
        videoPath = getIntent() != null ? getIntent().getStringExtra(EXTRA_VIDEO_PATH) : null;
        if (videoPath == null || videoPath.trim().isEmpty()) {
            Toast.makeText(this, "Missing video path", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        videoFile = new File(videoPath);

        txtFileName = findViewById(R.id.txtFileName);
        txtFileMeta = findViewById(R.id.txtFileMeta);
        layoutLoading = findViewById(R.id.layoutLoading);
        txtProbeError = findViewById(R.id.txtProbeError);
        txtExternalSummary = findViewById(R.id.txtExternalSummary);
        recyclerTracks = findViewById(R.id.recyclerTracks);

        txtFileName.setText(videoFile.getName());
        File parent = videoFile.getParentFile();
        long avail = StorageHelper.getAvailableBytes(parent != null ? parent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT);
        txtFileMeta.setText("Size: " + StorageHelper.formatSize(videoFile.length())
                + "  •  Free: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));

        recyclerTracks.setLayoutManager(new LinearLayoutManager(this));
        trackAdapter = new TrackAdapter(tracks, this::handleExtractTrack, this::handleDefaultSelected);
        recyclerTracks.setAdapter(trackAdapter);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnChapters).setOnClickListener(v -> showChaptersDialog());
        findViewById(R.id.btnAddExternal).setOnClickListener(v -> showAddExternalDialog());
        findViewById(R.id.btnRunRemux).setOnClickListener(v -> onRunClicked());

        setupPresetChips();

        IntentFilter filter = new IntentFilter(RemuxService.ACTION_JOB_UPDATE);
        ContextCompat.registerReceiver(this, jobReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        receiverRegistered = true;

        probeVideo();
    }

    private void setupPresetChips() {
        Chip presetAll = findViewById(R.id.presetAll);
        Chip presetNoAudio = findViewById(R.id.presetNoAudio);
        Chip presetNoSubs = findViewById(R.id.presetNoSubs);
        Chip presetSync = findViewById(R.id.presetSync);
        Chip presetExtract = findViewById(R.id.presetExtract);
        Chip presetChapters = findViewById(R.id.presetChapters);

        presetAll.setOnClickListener(v -> applyPreset(ToolModels.ActionPreset.ALL_IN_ONE));
        presetNoAudio.setOnClickListener(v -> applyPreset(ToolModels.ActionPreset.NO_AUDIO));
        presetNoSubs.setOnClickListener(v -> applyPreset(ToolModels.ActionPreset.NO_SUBS));
        presetSync.setOnClickListener(v -> applyPreset(ToolModels.ActionPreset.SYNC_ONLY));
        presetExtract.setOnClickListener(v -> applyPreset(ToolModels.ActionPreset.EXTRACT));
        presetChapters.setOnClickListener(v -> applyPreset(ToolModels.ActionPreset.CHAPTERS_ONLY));
    }

    private void applyPreset(ToolModels.ActionPreset preset) {
        activePreset = preset;
        for (ToolModels.TrackInfo t : tracks) {
            if (preset == ToolModels.ActionPreset.NO_AUDIO && "audio".equalsIgnoreCase(t.type)) {
                t.keep = false;
            } else if (preset == ToolModels.ActionPreset.NO_SUBS && "subtitles".equalsIgnoreCase(t.type)) {
                t.keep = false;
            } else {
                t.keep = true;
            }
        }
        trackAdapter.setExtractMode(preset == ToolModels.ActionPreset.EXTRACT);
        trackAdapter.notifyDataSetChanged();
        if (preset == ToolModels.ActionPreset.CHAPTERS_ONLY) {
            showChaptersDialog();
        }
    }

    private void probeVideo() {
        layoutLoading.setVisibility(View.VISIBLE);
        txtProbeError.setVisibility(View.GONE);
        executor.execute(() -> {
            TrackParser.ProbeResult res = TrackParser.probe(this, videoPath);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                layoutLoading.setVisibility(View.GONE);
                if (res.error != null && !res.error.isEmpty()) {
                    txtProbeError.setVisibility(View.VISIBLE);
                    txtProbeError.setText(res.error);
                    return;
                }
                tracks.clear();
                tracks.addAll(res.tracks);
                trackAdapter.notifyDataSetChanged();
                File parent = videoFile.getParentFile();
                long avail = StorageHelper.getAvailableBytes(parent != null ? parent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT);
                txtFileMeta.setText("Duration: " + TrackParser.formatDuration(res.durationNs)
                        + "  •  Size: " + StorageHelper.formatSize(videoFile.length())
                        + "  •  Free: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));
            });
        });
    }

    private void handleDefaultSelected(ToolModels.TrackInfo chosen) {
        for (ToolModels.TrackInfo t : tracks) {
            if (t.type != null && t.type.equalsIgnoreCase(chosen.type)) {
                t.setDefault = (t.id == chosen.id);
            }
        }
        trackAdapter.notifyDataSetChanged();
    }

    private void handleExtractTrack(ToolModels.TrackInfo track) {
        String ext = StorageHelper.getExtension(videoFile.getName());
        if (!".mkv".equals(ext)) {
            Toast.makeText(this, "MKV-only edition: FFmpeg required for MP4/WebM extract", Toast.LENGTH_LONG).show();
            return;
        }
        String base = videoFile.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        String outName = base + ".track" + track.id + TrackParser.getExtractExt(track);
        File parent = videoFile.getParentFile();
        String outDir = parent != null ? parent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT;
        String outPath = outDir + "/" + outName;
        ArrayList<String> cmd = new ArrayList<>(CommandBuilder.buildExtractCommand(this, videoPath, track.id, outPath));
        showCommandPreview("Extract Track #" + track.id, cmd, outPath, false, null);
    }

    private void showAddExternalDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_external_media, null);
        Spinner spFile = view.findViewById(R.id.spinnerExternalFile);
        EditText editPath = view.findViewById(R.id.editExternalPath);
        Spinner spLang = view.findViewById(R.id.spinnerExternalLang);
        EditText editCustomLang = view.findViewById(R.id.editCustomLang);
        EditText editDelay = view.findViewById(R.id.editExternalDelay);
        EditText editTid = view.findViewById(R.id.editExternalTrackId);
        CheckBox chkDef = view.findViewById(R.id.checkExternalDefault);

        Set<String> exts = new HashSet<>(StorageHelper.MOVIE_AUDIO_EXTS);
        exts.addAll(StorageHelper.SUB_EXTS);
        List<ToolModels.FileItem> found = StorageHelper.listFiles(exts, null);
        List<String> fileLabels = new ArrayList<>();
        fileLabels.add("-- Select scanned audio/sub --");
        for (ToolModels.FileItem f : found) fileLabels.add(f.name + " (" + f.parentName + ")");
        spFile.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, fileLabels));

        List<String> langKeys = new ArrayList<>(StorageHelper.LANG_LABELS.keySet());
        spLang.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, langKeys));

        spFile.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View v, int position, long id) {
                if (position > 0 && position - 1 < found.size()) {
                    String p = found.get(position - 1).path;
                    editPath.setText(p);
                    if (StorageHelper.getExtension(p).equals(".mka")) {
                        executor.execute(() -> {
                            TrackParser.ProbeResult pr = TrackParser.probe(RemuxActivity.this, p);
                            if (!pr.tracks.isEmpty()) {
                                int firstId = pr.tracks.get(0).id;
                                runOnUiThread(() -> {
                                    if (!isFinishing() && !isDestroyed()) {
                                        editTid.setText(String.valueOf(firstId));
                                    }
                                });
                            }
                        });
                    }
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        new MaterialAlertDialogBuilder(this)
                .setTitle("Add External Audio / Subtitle")
                .setView(view)
                .setPositiveButton("Add", (d, w) -> {
                    String p = editPath.getText().toString().trim();
                    if (p.isEmpty() || !new File(p).exists()) {
                        Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String ext = StorageHelper.getExtension(p);
                    String type = StorageHelper.SUB_EXTS.contains(ext) ? "subtitles" : "audio";
                    String lang = editCustomLang.getText().toString().trim();
                    if (lang.isEmpty()) lang = String.valueOf(spLang.getSelectedItem());
                    int delay = 0;
                    int tid = 0;
                    try { delay = Integer.parseInt(editDelay.getText().toString().trim()); } catch (Exception ignored) {}
                    try { tid = Integer.parseInt(editTid.getText().toString().trim()); } catch (Exception ignored) {}
                    String label = StorageHelper.langLabel(lang);
                    externals.add(new ToolModels.ExternalInput(p, tid, type, lang, label, delay, chkDef.isChecked()));
                    updateExternalSummary();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void updateExternalSummary() {
        if (externals.isEmpty()) {
            txtExternalSummary.setVisibility(View.GONE);
            return;
        }
        StringBuilder sb = new StringBuilder("External tracks added: ");
        for (int i = 0; i < externals.size(); i++) {
            if (i > 0) sb.append(", ");
            ToolModels.ExternalInput e = externals.get(i);
            sb.append(new File(e.path).getName()).append(" [").append(e.lang).append("]");
        }
        txtExternalSummary.setText(sb.toString());
        txtExternalSummary.setVisibility(View.VISIBLE);
    }

    private void showChaptersDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_chapters, null);
        EditText editInput = view.findViewById(R.id.editChaptersInput);
        EditText editImport = view.findViewById(R.id.editChapterImportPath);
        MaterialButton btnLoad = view.findViewById(R.id.btnLoadChapterFile);
        TextView txtVal = view.findViewById(R.id.txtChapterValidation);
        CheckBox chkInPlace = view.findViewById(R.id.checkInPlaceChapters);

        chkInPlace.setChecked(chaptersInPlace && ".mkv".equals(StorageHelper.getExtension(videoFile.getName())));

        if (!chapters.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (ToolModels.ChapterEntry c : chapters) {
                sb.append(c.timestamp).append('|').append(c.title).append('\n');
            }
            editInput.setText(sb.toString().trim());
        }

        btnLoad.setOnClickListener(v -> {
            String p = editImport.getText().toString().trim();
            File f = new File(p);
            if (!f.exists() || !f.isFile()) {
                txtVal.setText("Import file not found.");
                return;
            }
            try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
                editInput.setText(sb.toString().trim());
                txtVal.setText("");
            } catch (Exception e) {
                txtVal.setText("Read failed: " + e.getMessage());
            }
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Chapters Editor")
                .setView(view)
                .setPositiveButton("Save Chapters", null)
                .setNeutralButton("Clear", (d, w) -> chapters.clear())
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String raw = editInput.getText().toString().trim();
            List<ToolModels.ChapterEntry> parsed = new ArrayList<>();
            if (!raw.isEmpty()) {
                String[] lines = raw.split("\n");
                for (int i = 0; i < lines.length; i++) {
                    String ln = lines[i].trim();
                    if (ln.isEmpty()) continue;
                    String[] parts = ln.split("\\|", 2);
                    String norm = StorageHelper.normalizeTimestamp(parts[0]);
                    if (norm == null) {
                        txtVal.setText("Invalid timestamp on line " + (i + 1) + ": " + parts[0]);
                        return;
                    }
                    String title = parts.length > 1 ? parts[1].trim() : ("Chapter " + (i + 1));
                    parsed.add(new ToolModels.ChapterEntry(norm, title));
                }
            }
            chapters.clear();
            chapters.addAll(parsed);
            chaptersInPlace = chkInPlace.isChecked();
            Toast.makeText(this, "Saved " + chapters.size() + " chapters", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void onRunClicked() {
        if (activePreset == ToolModels.ActionPreset.CHAPTERS_ONLY
                && !chapters.isEmpty()
                && chaptersInPlace
                && ".mkv".equals(StorageHelper.getExtension(videoFile.getName()))) {
            try {
                File tmp = StorageHelper.writeTempChaptersFile(getCacheDir(), chapters);
                ArrayList<String> cmd = new ArrayList<>(CommandBuilder.buildChaptersInPlaceCommand(this, videoPath, tmp));
                showCommandPreview("Chapters (In-Place)", cmd, videoPath, true, tmp.getAbsolutePath());
            } catch (Exception e) {
                Toast.makeText(this, "Chapter error: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            return;
        }
        showOutputDialog();
    }

    private void showOutputDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_output, null);
        Spinner spPreset = view.findViewById(R.id.spinnerOutputPreset);
        EditText editCustomDir = view.findViewById(R.id.editCustomOutputDir);
        EditText editName = view.findViewById(R.id.editOutputName);
        TextView txtSpace = view.findViewById(R.id.txtSpaceHint);

        List<String> presetKeys = new ArrayList<>(StorageHelper.OUTPUT_PRESETS.keySet());
        spPreset.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, presetKeys));

        File parent = videoFile.getParentFile();
        String defaultDir = parent != null ? parent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT;
        editCustomDir.setText(defaultDir);

        List<String> tags = new ArrayList<>();
        if (activePreset == ToolModels.ActionPreset.NO_AUDIO) tags.add("NoAudio");
        if (activePreset == ToolModels.ActionPreset.NO_SUBS) tags.add("NoSubs");
        if (activePreset == ToolModels.ActionPreset.SYNC_ONLY) tags.add("Synced");
        for (ToolModels.ExternalInput e : externals) {
            tags.add(StorageHelper.langLabel(e.lang) + ("audio".equals(e.type) ? "AudioAdded" : "SubAdded"));
        }
        if (!chapters.isEmpty()) tags.add("ChaptersAdded");
        editName.setText(CommandBuilder.suggestOutputName(videoFile.getName(), tags));

        spPreset.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parentView, View v, int position, long id) {
                String key = presetKeys.get(position);
                String mapped = StorageHelper.OUTPUT_PRESETS.get(key);
                if (mapped != null && !mapped.isEmpty()) {
                    editCustomDir.setText(mapped);
                }
                long avail = StorageHelper.getAvailableBytes(editCustomDir.getText().toString());
                txtSpace.setText("Available: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));
            }
            @Override public void onNothingSelected(AdapterView<?> parentView) {}
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Output Folder & Name")
                .setView(view)
                .setPositiveButton(R.string.action_preview, null)
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String dir = StorageHelper.normalizePath(editCustomDir.getText().toString());
            String name = editName.getText().toString().trim();
            if (dir.isEmpty() || name.isEmpty()) {
                Toast.makeText(this, "Enter output folder and name", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!name.toLowerCase(Locale.US).endsWith(".mkv")) name += ".mkv";
            StorageHelper.ensureDir(dir);
            if (!StorageHelper.hasEnoughSpace(dir, videoFile.length())) {
                Toast.makeText(this, "Insufficient free storage (+2% safety margin)", Toast.LENGTH_LONG).show();
                return;
            }
            String outPath = dir + "/" + name;
            Runnable proceed = () -> {
                File tmpChap = null;
                try {
                    if (!chapters.isEmpty()) {
                        tmpChap = StorageHelper.writeTempChaptersFile(getCacheDir(), chapters);
                    }
                    ArrayList<String> cmd = new ArrayList<>(CommandBuilder.buildRemuxCommand(
                            this, videoPath, outPath, tracks, externals, tmpChap
                    ));
                    dialog.dismiss();
                    showCommandPreview("Remux " + videoFile.getName(), cmd, outPath, false,
                            tmpChap != null ? tmpChap.getAbsolutePath() : null);
                } catch (Exception e) {
                    Toast.makeText(this, "Build failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            };
            if (new File(outPath).exists()) {
                new MaterialAlertDialogBuilder(this)
                        .setTitle("Overwrite existing file?")
                        .setMessage(outPath + " already exists.")
                        .setPositiveButton("Overwrite", (dd, ww) -> proceed.run())
                        .setNegativeButton(R.string.action_cancel, null)
                        .show();
            } else {
                proceed.run();
            }
        }));
        dialog.show();
    }

    private void showCommandPreview(
            String title,
            ArrayList<String> cmd,
            String outPath,
            boolean isInPlace,
            String tempChapPath
    ) {
        new MaterialAlertDialogBuilder(this)
                .setTitle("Command Preview")
                .setMessage(CommandBuilder.formatPreview(cmd))
                .setPositiveButton(R.string.action_run, (d, w) -> {
                    showProgressDialog(title);
                    RemuxService.startJob(this, title, cmd, outPath, isInPlace, tempChapPath);
                })
                .setNegativeButton("Edit", null)
                .show();
    }

    private void showProgressDialog(String title) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_progress, null);
        txtProgressStatus = view.findViewById(R.id.txtProgressStatus);
        progressDialogBar = view.findViewById(R.id.progressDialogBar);
        txtProgressTail = view.findViewById(R.id.txtProgressTail);
        txtProgressStatus.setText("Starting…");
        progressDialogBar.setIndeterminate(true);

        progressDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setView(view)
                .setCancelable(false)
                .setNegativeButton(R.string.action_cancel, (d, w) -> RemuxService.cancelActive(this))
                .setPositiveButton(R.string.action_ok, null)
                .create();
        progressDialog.show();
    }

    private void updateProgressDialog(ToolModels.JobState state) {
        if (progressDialog == null || !progressDialog.isShowing() || state == null) return;
        txtProgressStatus.setText(state.status.name() + " (" + state.progress + "%)");
        if (state.status == ToolModels.JobStatus.RUNNING) {
            progressDialogBar.setIndeterminate(state.progress <= 0);
            progressDialogBar.setProgress(state.progress);
        } else {
            progressDialogBar.setIndeterminate(false);
            progressDialogBar.setProgress(state.progress);
            String msg = state.errorMsg != null && !state.errorMsg.isEmpty()
                    ? state.errorMsg
                    : (state.outputPath != null ? ("Saved: " + state.outputPath) : "");
            if (state.logTail != null && !state.logTail.isEmpty()) {
                msg += "\n" + state.logTail;
            }
            txtProgressTail.setText(msg);
            progressDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(R.string.action_copy_log);
            String copyText = msg;
            progressDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("MKVRemux Log", copyText));
                    Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
                }
            });
        }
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

    private static class TrackAdapter extends RecyclerView.Adapter<TrackAdapter.VH> {
        interface ExtractListener { void onExtract(ToolModels.TrackInfo track); }
        interface DefaultListener { void onDefault(ToolModels.TrackInfo track); }

        private final List<ToolModels.TrackInfo> list;
        private final ExtractListener extractListener;
        private final DefaultListener defaultListener;
        private boolean extractMode = false;

        TrackAdapter(List<ToolModels.TrackInfo> list, ExtractListener extractListener, DefaultListener defaultListener) {
            this.list = list;
            this.extractListener = extractListener;
            this.defaultListener = defaultListener;
        }

        void setExtractMode(boolean mode) {
            this.extractMode = mode;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_track, parent, false);
            return new VH(v);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            ToolModels.TrackInfo t = list.get(position);
            String title = "#" + t.id + "  " + t.type.toUpperCase(Locale.US)
                    + (t.title != null && !t.title.isEmpty() ? (" — " + t.title) : "");
            h.title.setText(title);

            StringBuilder pills = new StringBuilder();
            pills.append(t.codec);
            if (t.width > 0 && t.height > 0) pills.append("  •  ").append(t.width).append('x').append(t.height);
            if (t.channels > 0) pills.append("  •  ").append(t.channels).append("ch");
            if (t.lang != null && !t.lang.isEmpty()) pills.append("  •  ").append(t.lang);
            if (t.isDefault) pills.append("  •  DEFAULT");
            if (t.isForced) pills.append("  •  FORCED");
            h.pills.setText(pills.toString());

            h.switchKeep.setOnCheckedChangeListener(null);
            h.switchKeep.setChecked(t.keep);
            h.switchKeep.setOnCheckedChangeListener((btn, isChecked) -> t.keep = isChecked);

            boolean isAudioOrSub = "audio".equalsIgnoreCase(t.type) || "subtitles".equalsIgnoreCase(t.type);
            h.radioDefault.setVisibility(isAudioOrSub ? View.VISIBLE : View.INVISIBLE);
            h.radioDefault.setOnCheckedChangeListener(null);
            h.radioDefault.setChecked(t.setDefault);
            h.radioDefault.setOnClickListener(v -> defaultListener.onDefault(t));

            h.delayRow.setVisibility(isAudioOrSub ? View.VISIBLE : View.GONE);
            h.btnExtract.setVisibility(isAudioOrSub && extractMode ? View.VISIBLE : (isAudioOrSub ? View.VISIBLE : View.GONE));
            h.btnExtract.setOnClickListener(v -> extractListener.onExtract(t));

            if (h.watcher != null) h.editDelay.removeTextChangedListener(h.watcher);
            h.editDelay.setText(String.valueOf(t.delayMs));
            h.watcher = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    try {
                        t.delayMs = Integer.parseInt(s.toString().trim());
                    } catch (NumberFormatException ignored) {
                        t.delayMs = 0;
                    }
                }
            };
            h.editDelay.addTextChangedListener(h.watcher);

            h.btnM500.setOnClickListener(v -> { t.delayMs -= 500; h.editDelay.setText(String.valueOf(t.delayMs)); });
            h.btnM100.setOnClickListener(v -> { t.delayMs -= 100; h.editDelay.setText(String.valueOf(t.delayMs)); });
            h.btnP100.setOnClickListener(v -> { t.delayMs += 100; h.editDelay.setText(String.valueOf(t.delayMs)); });
            h.btnP500.setOnClickListener(v -> { t.delayMs += 500; h.editDelay.setText(String.valueOf(t.delayMs)); });
        }

        @Override
        public int getItemCount() {
            return list.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final MaterialSwitch switchKeep;
            final TextView title;
            final TextView pills;
            final RadioButton radioDefault;
            final LinearLayout delayRow;
            final EditText editDelay;
            final MaterialButton btnM500;
            final MaterialButton btnM100;
            final MaterialButton btnP100;
            final MaterialButton btnP500;
            final MaterialButton btnExtract;
            TextWatcher watcher;

            VH(@NonNull View v) {
                super(v);
                switchKeep = v.findViewById(R.id.switchKeep);
                title = v.findViewById(R.id.txtTrackTitle);
                pills = v.findViewById(R.id.txtTrackPills);
                radioDefault = v.findViewById(R.id.radioDefault);
                delayRow = v.findViewById(R.id.layoutDelayRow);
                editDelay = v.findViewById(R.id.editDelayMs);
                btnM500 = v.findViewById(R.id.btnDelayM500);
                btnM100 = v.findViewById(R.id.btnDelayM100);
                btnP100 = v.findViewById(R.id.btnDelayP100);
                btnP500 = v.findViewById(R.id.btnDelayP500);
                btnExtract = v.findViewById(R.id.btnExtractTrack);
            }
        }
    }
}
