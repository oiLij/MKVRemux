package com.lijesh.mkvremux;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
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
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class RemuxActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_PATH = "extra_video_path";

    private enum StudioMode {
        TRACKS,
        EXTRACT,
        SYNC,
        CHAPTERS
    }

    private String videoPath = "";
    private File videoFile;
    private StudioMode activeMode = StudioMode.TRACKS;
    private final List<ToolModels.TrackInfo> tracks = new ArrayList<>();
    private final Set<Integer> extractSelectedIds = new HashSet<>();
    private final List<ToolModels.ExternalInput> externals = new ArrayList<>();
    private final List<ToolModels.ChapterEntry> chapters = new ArrayList<>();
    private boolean chaptersInPlace = true;

    private String chosenOutputDir = "";
    private String chosenOutputName = "";

    private TextView txtFileName;
    private TextView txtFileMeta;
    private TextView txtModeHint;
    private LinearLayout layoutLoading;
    private TextView txtProbeError;
    private TextView txtExternalSummary;
    private RecyclerView recyclerTracks;
    private MaterialButton btnAddExternal;
    private MaterialButton btnRunRemux;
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
        File parent = videoFile.getParentFile();
        chosenOutputDir = parent != null ? parent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT;

        txtFileName = findViewById(R.id.txtFileName);
        txtFileMeta = findViewById(R.id.txtFileMeta);
        txtModeHint = findViewById(R.id.txtModeHint);
        layoutLoading = findViewById(R.id.layoutLoading);
        txtProbeError = findViewById(R.id.txtProbeError);
        txtExternalSummary = findViewById(R.id.txtExternalSummary);
        recyclerTracks = findViewById(R.id.recyclerTracks);
        btnAddExternal = findViewById(R.id.btnAddExternal);
        btnRunRemux = findViewById(R.id.btnRunRemux);

        txtFileName.setText(videoFile.getName());
        long avail = StorageHelper.getAvailableBytes(chosenOutputDir);
        txtFileMeta.setText("Size: " + StorageHelper.formatSize(videoFile.length())
                + "  •  Free: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));

        recyclerTracks.setLayoutManager(new LinearLayoutManager(this));
        trackAdapter = new TrackAdapter(
                tracks,
                extractSelectedIds,
                this::handleDefaultSelected,
                this::showTrackOptionsDialog
        );
        recyclerTracks.setAdapter(trackAdapter);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnAddExternal.setOnClickListener(v -> showAddExternalDialog());
        btnRunRemux.setOnClickListener(v -> onPrimaryActionClicked());

        setupModeToggle();

        IntentFilter filter = new IntentFilter(RemuxService.ACTION_JOB_UPDATE);
        ContextCompat.registerReceiver(this, jobReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        receiverRegistered = true;

        updateModeUi(StudioMode.TRACKS);
        probeVideo();
    }

    private void setupModeToggle() {
        MaterialButtonToggleGroup group = findViewById(R.id.toggleGroupModes);
        group.addOnButtonCheckedListener((toggleGroup, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == R.id.btnModeTracks) {
                updateModeUi(StudioMode.TRACKS);
            } else if (checkedId == R.id.btnModeExtract) {
                updateModeUi(StudioMode.EXTRACT);
            } else if (checkedId == R.id.btnModeSync) {
                updateModeUi(StudioMode.SYNC);
            } else if (checkedId == R.id.btnModeChapters) {
                updateModeUi(StudioMode.CHAPTERS);
                showChaptersDialog();
            }
        });
    }

    private void updateModeUi(StudioMode mode) {
        activeMode = mode;
        trackAdapter.setMode(mode);
        trackAdapter.notifyDataSetChanged();

        if (mode == StudioMode.TRACKS) {
            txtModeHint.setText("Check tracks to keep, star Default, or tap edit for details.");
            btnAddExternal.setVisibility(View.VISIBLE);
            btnRunRemux.setText("Review & Run");
        } else if (mode == StudioMode.EXTRACT) {
            txtModeHint.setText("Check audio or subtitle tracks to extract in a single pass.");
            btnAddExternal.setVisibility(View.GONE);
            btnRunRemux.setText("Extract Selected");
        } else if (mode == StudioMode.SYNC) {
            txtModeHint.setText("Adjust audio/subtitle delay (ms) with quick buttons or exact value.");
            btnAddExternal.setVisibility(View.GONE);
            btnRunRemux.setText("Review & Run");
        } else {
            txtModeHint.setText("Edit chapters and toggle <1s in-place update for MKV files.");
            btnAddExternal.setVisibility(View.GONE);
            btnRunRemux.setText(chapters.isEmpty() ? "Edit Chapters" : "Apply Chapters");
        }
    }

    private void probeVideo() {
        layoutLoading.setVisibility(View.VISIBLE);
        txtProbeError.setVisibility(View.GONE);
        if (executor == null || executor.isShutdown()) return;
        executor.execute(() -> {
            TrackParser.ProbeResult res = TrackParser.probe(this, videoPath);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                layoutLoading.setVisibility(View.GONE);
                if (res == null) {
                    txtProbeError.setVisibility(View.VISIBLE);
                    txtProbeError.setText("Probe failed.");
                    return;
                }
                if (res.error != null && !res.error.isEmpty()) {
                    txtProbeError.setVisibility(View.VISIBLE);
                    txtProbeError.setText(res.error);
                    return;
                }
                tracks.clear();
                if (res.tracks != null) tracks.addAll(res.tracks);
                extractSelectedIds.clear();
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
        if (chosen == null || chosen.type == null) return;
        for (ToolModels.TrackInfo t : tracks) {
            if (t.type != null && t.type.equalsIgnoreCase(chosen.type)) {
                t.setDefault = (t.id == chosen.id);
            }
        }
        trackAdapter.notifyDataSetChanged();
    }

    private void showTrackOptionsDialog(ToolModels.TrackInfo track) {
        if (track == null) return;
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_track_options, null);
        TextView txtHeader = view.findViewById(R.id.txtTrackOptHeader);
        EditText editTitle = view.findViewById(R.id.editTrackOptTitle);
        Spinner spLang = view.findViewById(R.id.spinnerTrackOptLang);
        EditText editCustomLang = view.findViewById(R.id.editTrackOptCustomLang);
        MaterialSwitch switchDefault = view.findViewById(R.id.switchTrackOptDefault);
        EditText editDelay = view.findViewById(R.id.editTrackOptDelay);

        String typeLabel = formatTrackTypeLabel(track.type);
        txtHeader.setText("#" + track.id + "  " + typeLabel + "  •  " + track.codec);
        editTitle.setText(track.title != null ? track.title : "");

        List<String> langKeys = new ArrayList<>(StorageHelper.LANG_LABELS.keySet());
        if (!langKeys.contains("und")) langKeys.add(0, "und");
        spLang.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, langKeys));
        int langPos = track.lang != null ? langKeys.indexOf(track.lang.toLowerCase(Locale.US)) : -1;
        if (langPos >= 0) {
            spLang.setSelection(langPos);
        } else if (track.lang != null && !track.lang.trim().isEmpty()) {
            editCustomLang.setText(track.lang);
        }

        boolean isAudioOrSub = "audio".equalsIgnoreCase(track.type) || "subtitles".equalsIgnoreCase(track.type);
        switchDefault.setEnabled(isAudioOrSub);
        switchDefault.setChecked(track.setDefault || track.isDefault);
        editDelay.setEnabled(isAudioOrSub);
        editDelay.setText(String.valueOf(track.delayMs));

        int[] workingDelay = new int[]{track.delayMs};
        view.findViewById(R.id.btnOptDelayM500).setOnClickListener(v -> {
            workingDelay[0] = parseDelay(editDelay.getText().toString()) - 500;
            editDelay.setText(String.valueOf(workingDelay[0]));
        });
        view.findViewById(R.id.btnOptDelayM100).setOnClickListener(v -> {
            workingDelay[0] = parseDelay(editDelay.getText().toString()) - 100;
            editDelay.setText(String.valueOf(workingDelay[0]));
        });
        view.findViewById(R.id.btnOptDelay0).setOnClickListener(v -> {
            workingDelay[0] = 0;
            editDelay.setText("0");
        });
        view.findViewById(R.id.btnOptDelayP100).setOnClickListener(v -> {
            workingDelay[0] = parseDelay(editDelay.getText().toString()) + 100;
            editDelay.setText(String.valueOf(workingDelay[0]));
        });
        view.findViewById(R.id.btnOptDelayP500).setOnClickListener(v -> {
            workingDelay[0] = parseDelay(editDelay.getText().toString()) + 500;
            editDelay.setText(String.valueOf(workingDelay[0]));
        });

        new MaterialAlertDialogBuilder(this)
                .setTitle("Track Options")
                .setView(view)
                .setPositiveButton("Apply", (d, w) -> {
                    track.title = editTitle.getText().toString().trim();
                    String customLang = editCustomLang.getText().toString().trim().toLowerCase(Locale.US);
                    if (!customLang.isEmpty()) {
                        track.lang = customLang;
                    } else if (spLang.getSelectedItem() != null) {
                        track.lang = String.valueOf(spLang.getSelectedItem());
                    }
                    if (isAudioOrSub) {
                        track.delayMs = parseDelay(editDelay.getText().toString());
                        boolean wantDefault = switchDefault.isChecked();
                        if (wantDefault) {
                            for (ToolModels.TrackInfo other : tracks) {
                                if (other.type != null && other.type.equalsIgnoreCase(track.type)) {
                                    other.setDefault = (other.id == track.id);
                                }
                            }
                        } else {
                            track.setDefault = false;
                        }
                    }
                    trackAdapter.notifyDataSetChanged();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private static int parseDelay(String raw) {
        if (raw == null) return 0;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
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
        for (ToolModels.FileItem f : found) {
            fileLabels.add(f.name + " (" + StorageHelper.shortDisplayName(f.path) + ")");
        }
        spFile.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, fileLabels));

        List<String> langKeys = new ArrayList<>(StorageHelper.LANG_LABELS.keySet());
        spLang.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, langKeys));

        spFile.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View v, int position, long id) {
                if (position > 0 && position - 1 < found.size()) {
                    String p = found.get(position - 1).path;
                    editPath.setText(p);
                    if (StorageHelper.getExtension(p).equals(".mka") && executor != null && !executor.isShutdown()) {
                        executor.execute(() -> {
                            TrackParser.ProbeResult pr = TrackParser.probe(RemuxActivity.this, p);
                            if (pr != null && pr.tracks != null && !pr.tracks.isEmpty()) {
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
                .setTitle("Add External Track")
                .setMessage(StorageHelper.HIDDEN_AUDIO_TIP)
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
                    int delay = parseDelay(editDelay.getText().toString());
                    int tid = parseDelay(editTid.getText().toString());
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
        StringBuilder sb = new StringBuilder("Added: ");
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
                .setNeutralButton("Clear", (d, w) -> {
                    chapters.clear();
                    if (activeMode == StudioMode.CHAPTERS) {
                        btnRunRemux.setText("Edit Chapters");
                    }
                })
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
            if (activeMode == StudioMode.CHAPTERS) {
                btnRunRemux.setText(chapters.isEmpty() ? "Edit Chapters" : "Apply Chapters");
            }
            Toast.makeText(this, "Saved " + chapters.size() + " chapters", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void onPrimaryActionClicked() {
        if (activeMode == StudioMode.EXTRACT) {
            startBatchExtractConfirm();
            return;
        }
        if (activeMode == StudioMode.CHAPTERS) {
            if (chapters.isEmpty()) {
                showChaptersDialog();
                return;
            }
            if (chaptersInPlace && ".mkv".equals(StorageHelper.getExtension(videoFile.getName()))) {
                try {
                    File tmp = StorageHelper.writeTempChaptersFile(getCacheDir(), chapters);
                    ArrayList<String> cmd = new ArrayList<>(CommandBuilder.buildChaptersInPlaceCommand(this, videoPath, tmp));
                    showConfirmRunDialog(
                            "Apply Chapters (In-Place)",
                            cmd,
                            videoPath,
                            true,
                            tmp.getAbsolutePath(),
                            false
                    );
                } catch (Exception e) {
                    Toast.makeText(this, "Chapter error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
                return;
            }
        }
        openConfirmForRemux();
    }

    private void startBatchExtractConfirm() {
        String ext = StorageHelper.getExtension(videoFile.getName());
        if (!".mkv".equals(ext)) {
            Toast.makeText(this, "MKV-only edition: FFmpeg required for MP4/WebM extract", Toast.LENGTH_LONG).show();
            return;
        }
        if (extractSelectedIds.isEmpty()) {
            Toast.makeText(this, "Select at least 1 track to extract", Toast.LENGTH_SHORT).show();
            return;
        }
        String base = videoFile.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);

        Map<Integer, String> trackOutputs = new LinkedHashMap<>();
        String outDir = (chosenOutputDir != null && !chosenOutputDir.isEmpty())
                ? chosenOutputDir : StorageHelper.DOWNLOAD_ROOT;
        StorageHelper.ensureDir(outDir);

        for (ToolModels.TrackInfo t : tracks) {
            if (extractSelectedIds.contains(t.id)) {
                String outName = base + ".track" + t.id + TrackParser.getExtractExt(t);
                trackOutputs.put(t.id, outDir + "/" + outName);
            }
        }
        if (trackOutputs.isEmpty()) {
            Toast.makeText(this, "Select at least 1 track to extract", Toast.LENGTH_SHORT).show();
            return;
        }
        ArrayList<String> cmd = new ArrayList<>(
                CommandBuilder.buildBatchExtractCommand(this, videoPath, trackOutputs));
        String title = trackOutputs.size() == 1
                ? ("Extract Track #" + trackOutputs.keySet().iterator().next())
                : ("Extract " + trackOutputs.size() + " Tracks");
        String displayOut = outDir + "/" + (trackOutputs.size() == 1
                ? new File(trackOutputs.values().iterator().next()).getName()
                : (trackOutputs.size() + " extracted files"));
        showConfirmRunDialog(title, cmd, displayOut, false, null, true);
    }

    private void openConfirmForRemux() {
        if (chosenOutputDir == null || chosenOutputDir.trim().isEmpty()) {
            File parent = videoFile.getParentFile();
            chosenOutputDir = parent != null ? parent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT;
        }
        if (chosenOutputName == null || chosenOutputName.trim().isEmpty()) {
            chosenOutputName = buildSuggestedRemuxName();
        }
        String outPath = chosenOutputDir + "/" + chosenOutputName;
        File tmpChap = null;
        try {
            if (!chapters.isEmpty()) {
                tmpChap = StorageHelper.writeTempChaptersFile(getCacheDir(), chapters);
            }
            boolean flushOnClose = PrefsAndGuide.isFlushOnClose(this);
            ArrayList<String> cmd = new ArrayList<>(CommandBuilder.buildRemuxCommand(
                    this, videoPath, outPath, tracks, externals, tmpChap, flushOnClose
            ));
            showConfirmRunDialog(
                    "Remux " + videoFile.getName(),
                    cmd,
                    outPath,
                    false,
                    tmpChap != null ? tmpChap.getAbsolutePath() : null,
                    false
            );
        } catch (Exception e) {
            Toast.makeText(this, "Build failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private String buildSuggestedRemuxName() {
        List<String> tags = new ArrayList<>();
        boolean anyAudioRemoved = false;
        boolean anySubRemoved = false;
        boolean anySynced = false;
        for (ToolModels.TrackInfo t : tracks) {
            if ("audio".equalsIgnoreCase(t.type) && !t.keep) anyAudioRemoved = true;
            if ("subtitles".equalsIgnoreCase(t.type) && !t.keep) anySubRemoved = true;
            if (t.delayMs != 0) anySynced = true;
        }
        if (anyAudioRemoved) tags.add("EditedAudio");
        if (anySubRemoved) tags.add("EditedSubs");
        if (anySynced) tags.add("Synced");
        for (ToolModels.ExternalInput e : externals) {
            tags.add(StorageHelper.langLabel(e.lang) + ("audio".equals(e.type) ? "AudioAdded" : "SubAdded"));
        }
        if (!chapters.isEmpty()) tags.add("ChaptersAdded");
        return CommandBuilder.suggestOutputName(videoFile.getName(), tags);
    }

    private void showOutputDialog(Runnable onUpdated) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_output, null);
        MaterialButtonToggleGroup togglePreset = view.findViewById(R.id.toggleOutputPreset);
        TextView txtFolder = view.findViewById(R.id.txtSelectedOutputFolder);
        EditText editName = view.findViewById(R.id.editOutputName);
        TextView txtSpace = view.findViewById(R.id.txtSpaceHint);
        TextView txtOverwrite = view.findViewById(R.id.txtOverwriteWarning);

        File srcParent = videoFile.getParentFile();
        String sourceDir = srcParent != null ? srcParent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT;
        final String[] workingDir = new String[]{
                (chosenOutputDir != null && !chosenOutputDir.isEmpty()) ? chosenOutputDir : sourceDir
        };

        if (chosenOutputName == null || chosenOutputName.trim().isEmpty()) {
            chosenOutputName = buildSuggestedRemuxName();
        }
        editName.setText(chosenOutputName);

        Runnable updateFolderUi = () -> {
            txtFolder.setText(MainActivity.formatShortBreadcrumb(workingDir[0]));
            long avail = StorageHelper.getAvailableBytes(workingDir[0]);
            txtSpace.setText("Free space: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));
            String candidate = editName.getText().toString().trim();
            if (!candidate.isEmpty() && !candidate.toLowerCase(Locale.US).endsWith(".mkv")) {
                candidate += ".mkv";
            }
            boolean exists = !candidate.isEmpty() && new File(workingDir[0] + "/" + candidate).exists();
            txtOverwrite.setVisibility(exists ? View.VISIBLE : View.GONE);
        };

        if (StorageHelper.OUTPUT_DEFAULT_DIR.equals(workingDir[0])) {
            togglePreset.check(R.id.btnOutDefaultDir);
        } else if (sourceDir.equals(workingDir[0])) {
            togglePreset.check(R.id.btnOutSameAsSource);
        } else {
            togglePreset.check(R.id.btnOutBrowse);
        }
        updateFolderUi.run();

        togglePreset.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == R.id.btnOutSameAsSource) {
                workingDir[0] = StorageHelper.resolveOutputDir("", videoPath);
                updateFolderUi.run();
            } else if (checkedId == R.id.btnOutDefaultDir) {
                workingDir[0] = StorageHelper.resolveOutputDir(StorageHelper.OUTPUT_DEFAULT_DIR, videoPath);
                updateFolderUi.run();
            } else if (checkedId == R.id.btnOutBrowse) {
                showInlineFolderBrowser(workingDir[0], pickedDir -> {
                    workingDir[0] = pickedDir;
                    updateFolderUi.run();
                });
            }
        });

        editName.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updateFolderUi.run(); }
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Output Folder & Name")
                .setView(view)
                .setPositiveButton("Apply", null)
                .setNegativeButton(R.string.action_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String dir = StorageHelper.normalizePath(workingDir[0]);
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
            chosenOutputDir = dir;
            chosenOutputName = name;
            dialog.dismiss();
            if (onUpdated != null) onUpdated.run();
        }));
        dialog.show();
    }

    private interface OnFolderPicked { void onPicked(String dirPath); }

    private void showInlineFolderBrowser(String startDir, OnFolderPicked callback) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_folder_browser, null);
        MaterialButton btnUp = view.findViewById(R.id.btnFolderUp);
        TextView txtBreadcrumb = view.findViewById(R.id.txtFolderBreadcrumb);
        RecyclerView recyclerFolders = view.findViewById(R.id.recyclerFolders);
        TextView txtFolderEmpty = view.findViewById(R.id.txtFolderEmpty);
        MaterialButton btnSystemPicker = view.findViewById(R.id.btnSystemPicker);
        MaterialButton btnUseThisFolder = view.findViewById(R.id.btnUseThisFolder);

        btnSystemPicker.setVisibility(View.GONE);

        String initial = (startDir != null && !startDir.trim().isEmpty())
                ? startDir : StorageHelper.DOWNLOAD_ROOT;
        File initFile = new File(initial);
        if (!initFile.exists() || !initFile.isDirectory()) {
            initial = StorageHelper.STORAGE_ROOT;
        }
        final String[] currentDir = new String[]{initial};
        final List<StorageHelper.FolderInfo> folderItems = new ArrayList<>();

        recyclerFolders.setLayoutManager(new LinearLayoutManager(this));
        FolderCardAdapter[] adapterHolder = new FolderCardAdapter[1];
        Runnable[] loadDirHolder = new Runnable[1];

        loadDirHolder[0] = () -> {
            final String targetDir = currentDir[0];
            txtBreadcrumb.setText(MainActivity.formatShortBreadcrumb(targetDir));
            String parent = StorageHelper.getParentFolder(targetDir);
            boolean canGoUp = parent != null
                    && !parent.equals(targetDir)
                    && !StorageHelper.STORAGE_ROOT.equals(targetDir);
            btnUp.setEnabled(canGoUp);

            if (executor == null || executor.isShutdown()) return;
            executor.execute(() -> {
                List<StorageHelper.FolderInfo> children = StorageHelper.listChildDirsWithCounts(targetDir);
                if (children == null) children = Collections.emptyList();
                final List<StorageHelper.FolderInfo> finalChildren = children;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    folderItems.clear();
                    folderItems.addAll(finalChildren);
                    if (adapterHolder[0] != null) adapterHolder[0].notifyDataSetChanged();
                    txtFolderEmpty.setVisibility(folderItems.isEmpty() ? View.VISIBLE : View.GONE);
                    recyclerFolders.setVisibility(folderItems.isEmpty() ? View.GONE : View.VISIBLE);
                });
            });
        };

        adapterHolder[0] = new FolderCardAdapter(folderItems, folder -> {
            if (folder != null && folder.path != null && !folder.path.isEmpty()) {
                currentDir[0] = folder.path;
                loadDirHolder[0].run();
            }
        });
        recyclerFolders.setAdapter(adapterHolder[0]);

        btnUp.setOnClickListener(v -> {
            String parent = StorageHelper.getParentFolder(currentDir[0]);
            if (parent != null && !parent.equals(currentDir[0])) {
                currentDir[0] = parent;
                loadDirHolder[0].run();
            }
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Choose Folder")
                .setView(view)
                .setNegativeButton(R.string.action_cancel, null)
                .create();

        btnUseThisFolder.setOnClickListener(v -> {
            if (callback != null) callback.onPicked(currentDir[0]);
            dialog.dismiss();
        });

        loadDirHolder[0].run();
        dialog.show();
    }

    private void showConfirmRunDialog(
            String title,
            ArrayList<String> cmd,
            String outPath,
            boolean isInPlace,
            String tempChapPath,
            boolean isBatchExtract
    ) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_confirm_run, null);
        TextView txtInput = view.findViewById(R.id.txtConfirmInput);
        TextView txtActions = view.findViewById(R.id.txtConfirmActions);
        TextView txtOutName = view.findViewById(R.id.txtConfirmOutputName);
        TextView txtOutFolder = view.findViewById(R.id.txtConfirmOutputFolder);
        MaterialButton btnChange = view.findViewById(R.id.btnConfirmChangeOutput);
        TextView txtSpacePill = view.findViewById(R.id.txtConfirmSpacePill);
        MaterialButton btnToggleAdv = view.findViewById(R.id.btnToggleAdvancedCmd);
        LinearLayout layoutAdv = view.findViewById(R.id.layoutAdvancedCmd);
        EditText editAdv = view.findViewById(R.id.editAdvancedCommand);
        MaterialButton btnCopy = view.findViewById(R.id.btnCopyAdvancedCmd);
        MaterialButton btnReset = view.findViewById(R.id.btnResetAdvancedCmd);
        MaterialButton btnBack = view.findViewById(R.id.btnConfirmBack);
        MaterialButton btnStart = view.findViewById(R.id.btnConfirmStart);

        txtInput.setText(videoFile.getName());
        txtActions.setText(CommandBuilder.formatReadableSummary(cmd));

        File outFile = new File(outPath);
        File outParent = outFile.getParentFile();
        String outFolderPath = outParent != null ? outParent.getAbsolutePath() : chosenOutputDir;
        txtOutName.setText(outFile.getName());
        txtOutFolder.setText(MainActivity.formatShortBreadcrumb(outFolderPath));

        btnChange.setVisibility(isInPlace ? View.GONE : View.VISIBLE);

        long avail = StorageHelper.getAvailableBytes(outFolderPath);
        long estBytes = isBatchExtract ? Math.max(0L, videoFile.length() / 4L) : videoFile.length();
        txtSpacePill.setText("Est: ~" + StorageHelper.formatSize(estBytes)
                + "  •  Free: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));

        final String defaultPreview = CommandBuilder.formatPreview(cmd);
        editAdv.setText(defaultPreview);

        final boolean[] advExpanded = new boolean[]{false};
        btnToggleAdv.setOnClickListener(v -> {
            advExpanded[0] = !advExpanded[0];
            layoutAdv.setVisibility(advExpanded[0] ? View.VISIBLE : View.GONE);
            btnToggleAdv.setText(advExpanded[0]
                    ? "▾ Advanced: Hide Command"
                    : "▸ Advanced: View / Edit Command");
        });

        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("MKVRemux Command", editAdv.getText().toString()));
                Toast.makeText(this, "Command copied", Toast.LENGTH_SHORT).show();
            }
        });

        btnReset.setOnClickListener(v -> editAdv.setText(defaultPreview));

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Confirm Run")
                .setView(view)
                .create();

        btnChange.setOnClickListener(v -> {
            dialog.dismiss();
            if (isBatchExtract) {
                showInlineFolderBrowser(outFolderPath, picked -> {
                    chosenOutputDir = picked;
                    startBatchExtractConfirm();
                });
            } else {
                showOutputDialog(this::openConfirmForRemux);
            }
        });

        btnBack.setOnClickListener(v -> dialog.dismiss());

        btnStart.setOnClickListener(v -> {
            ArrayList<String> finalCmd = cmd;
            String currentText = editAdv.getText().toString().trim();
            if (!currentText.equals(defaultPreview.trim())) {
                List<String> parsed = CommandBuilder.tokenizeCommand(currentText);
                if (parsed == null || parsed.isEmpty() || !isAllowedToolBinary(parsed.get(0))) {
                    Toast.makeText(this,
                            "Invalid command: first argument must be a bundled MKVToolNix binary.",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                finalCmd = new ArrayList<>(parsed);
            }
            dialog.dismiss();
            showProgressDialog(title);
            RemuxService.startJob(this, title, finalCmd, outPath, isInPlace, tempChapPath);
        });

        dialog.show();
    }

    private static boolean isAllowedToolBinary(String arg0) {
        if (arg0 == null || arg0.trim().isEmpty()) return false;
        String base = new File(arg0.trim()).getName();
        return "libmkvmerge.so".equals(base)
                || "libmkvextract.so".equals(base)
                || "libmkvpropedit.so".equals(base);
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
                    : (state.outputPath != null ? ("Saved: " + StorageHelper.shortDisplayName(state.outputPath)) : "");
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

    private static String formatTrackTypeLabel(String type) {
        if (type == null) return "Track";
        if ("video".equalsIgnoreCase(type)) return "Video";
        if ("audio".equalsIgnoreCase(type)) return "Audio";
        if ("subtitles".equalsIgnoreCase(type)) return "Subtitle";
        return type;
    }

    private static int dp(Context ctx, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }

    private static class TrackAdapter extends RecyclerView.Adapter<TrackAdapter.VH> {
        interface DefaultListener { void onDefault(ToolModels.TrackInfo track); }
        interface EditListener { void onEdit(ToolModels.TrackInfo track); }

        private final List<ToolModels.TrackInfo> list;
        private final Set<Integer> extractSelectedIds;
        private final DefaultListener defaultListener;
        private final EditListener editListener;
        private StudioMode mode = StudioMode.TRACKS;

        TrackAdapter(
                List<ToolModels.TrackInfo> list,
                Set<Integer> extractSelectedIds,
                DefaultListener defaultListener,
                EditListener editListener
        ) {
            this.list = list;
            this.extractSelectedIds = extractSelectedIds;
            this.defaultListener = defaultListener;
            this.editListener = editListener;
        }

        void setMode(StudioMode mode) {
            this.mode = mode;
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
            Context ctx = h.itemView.getContext();
            boolean isAudioOrSub = "audio".equalsIgnoreCase(t.type) || "subtitles".equalsIgnoreCase(t.type);

            StringBuilder label = new StringBuilder(formatTrackTypeLabel(t.type));
            if (t.lang != null && !t.lang.isEmpty() && !"und".equalsIgnoreCase(t.lang)) {
                label.append(" • ").append(StorageHelper.langLabel(t.lang));
            }
            if (t.title != null && !t.title.trim().isEmpty()) {
                label.append(" — ").append(t.title.trim());
            }
            h.title.setText(label.toString());

            h.layoutPills.removeAllViews();
            if (t.codec != null && !t.codec.isEmpty()) addPill(ctx, h.layoutPills, t.codec.toUpperCase(Locale.US));
            if (t.width > 0 && t.height > 0) addPill(ctx, h.layoutPills, t.height + "p");
            if (t.channels > 0) {
                addPill(ctx, h.layoutPills, t.channels == 6 ? "5.1" : (t.channels == 8 ? "7.1" : (t.channels + "ch")));
            }
            if (t.isDefault || t.setDefault) addPill(ctx, h.layoutPills, "DEFAULT");
            if (t.isForced) addPill(ctx, h.layoutPills, "FORCED");
            if (t.delayMs != 0) {
                addPill(ctx, h.layoutPills, (t.delayMs > 0 ? "+" : "") + t.delayMs + "ms");
            }

            h.checkSelect.setOnCheckedChangeListener(null);
            if (mode == StudioMode.EXTRACT) {
                h.checkSelect.setEnabled(isAudioOrSub);
                h.checkSelect.setChecked(isAudioOrSub && extractSelectedIds.contains(t.id));
                h.checkSelect.setOnCheckedChangeListener((btn, checked) -> {
                    if (!isAudioOrSub) return;
                    if (checked) extractSelectedIds.add(t.id);
                    else extractSelectedIds.remove(t.id);
                });
            } else {
                h.checkSelect.setEnabled(true);
                h.checkSelect.setChecked(t.keep);
                h.checkSelect.setOnCheckedChangeListener((btn, checked) -> t.keep = checked);
            }

            boolean showDefault = isAudioOrSub && mode == StudioMode.TRACKS;
            h.btnDefault.setVisibility(showDefault ? View.VISIBLE : View.GONE);
            if (showDefault) {
                boolean activeDef = t.setDefault || t.isDefault;
                h.btnDefault.setText(activeDef ? "★" : "☆");
                h.btnDefault.setOnClickListener(v -> defaultListener.onDefault(t));
            }

            h.btnEdit.setVisibility(mode == StudioMode.EXTRACT ? View.GONE : View.VISIBLE);
            h.btnEdit.setOnClickListener(v -> editListener.onEdit(t));

            boolean showDelayRow = isAudioOrSub && mode == StudioMode.SYNC;
            h.delayRow.setVisibility(showDelayRow ? View.VISIBLE : View.GONE);

            if (h.watcher != null) h.editDelay.removeTextChangedListener(h.watcher);
            if (showDelayRow) {
                h.editDelay.setText(String.valueOf(t.delayMs));
                h.watcher = new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                    @Override public void afterTextChanged(Editable s) {
                        t.delayMs = parseDelay(s.toString());
                    }
                };
                h.editDelay.addTextChangedListener(h.watcher);

                h.btnM500.setOnClickListener(v -> { t.delayMs -= 500; h.editDelay.setText(String.valueOf(t.delayMs)); });
                h.btnM100.setOnClickListener(v -> { t.delayMs -= 100; h.editDelay.setText(String.valueOf(t.delayMs)); });
                h.btnZero.setOnClickListener(v -> { t.delayMs = 0; h.editDelay.setText("0"); });
                h.btnP100.setOnClickListener(v -> { t.delayMs += 100; h.editDelay.setText(String.valueOf(t.delayMs)); });
                h.btnP500.setOnClickListener(v -> { t.delayMs += 500; h.editDelay.setText(String.valueOf(t.delayMs)); });
            }
        }

        private void addPill(Context ctx, LinearLayout container, String text) {
            TextView pill = new TextView(ctx);
            pill.setText(text);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            pill.setPadding(dp(ctx, 6), dp(ctx, 2), dp(ctx, 6), dp(ctx, 2));
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dp(ctx, 6));
            bg.setColor(ContextCompat.getColor(ctx, R.color.badge_mkv));
            bg.setAlpha(40);
            pill.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(ctx, 4));
            pill.setLayoutParams(lp);
            container.addView(pill);
        }

        @Override
        public int getItemCount() {
            return list.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final CheckBox checkSelect;
            final TextView title;
            final LinearLayout layoutPills;
            final MaterialButton btnDefault;
            final MaterialButton btnEdit;
            final LinearLayout delayRow;
            final MaterialButton btnM500;
            final MaterialButton btnM100;
            final MaterialButton btnZero;
            final MaterialButton btnP100;
            final MaterialButton btnP500;
            final EditText editDelay;
            TextWatcher watcher;

            VH(@NonNull View v) {
                super(v);
                checkSelect = v.findViewById(R.id.checkTrackSelect);
                title = v.findViewById(R.id.txtTrackTitle);
                layoutPills = v.findViewById(R.id.layoutTrackPills);
                btnDefault = v.findViewById(R.id.btnTrackDefault);
                btnEdit = v.findViewById(R.id.btnTrackEdit);
                delayRow = v.findViewById(R.id.layoutDelayRow);
                btnM500 = v.findViewById(R.id.btnDelayM500);
                btnM100 = v.findViewById(R.id.btnDelayM100);
                btnZero = v.findViewById(R.id.btnDelayZero);
                btnP100 = v.findViewById(R.id.btnDelayP100);
                btnP500 = v.findViewById(R.id.btnDelayP500);
                editDelay = v.findViewById(R.id.editDelayMs);
            }
        }
    }

    private static class FolderCardAdapter extends RecyclerView.Adapter<FolderCardAdapter.VH> {
        interface OnFolderClick { void onClick(StorageHelper.FolderInfo folder); }
        private final List<StorageHelper.FolderInfo> items;
        private final OnFolderClick listener;

        FolderCardAdapter(List<StorageHelper.FolderInfo> items, OnFolderClick listener) {
            this.items = items;
            this.listener = listener;
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            MaterialCardView card = new MaterialCardView(ctx);
            RecyclerView.LayoutParams cardLp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.setMargins(dp(ctx, 2), dp(ctx, 4), dp(ctx, 2), dp(ctx, 4));
            card.setLayoutParams(cardLp);
            card.setRadius(dp(ctx, 12));
            card.setCardElevation(0f);
            card.setStrokeWidth(dp(ctx, 1));
            card.setClickable(true);
            card.setFocusable(true);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(ctx, 12), dp(ctx, 12), dp(ctx, 12), dp(ctx, 12));
            FrameLayout.LayoutParams rowLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            row.setLayoutParams(rowLp);

            ImageView icon = new ImageView(ctx);
            icon.setImageResource(android.R.drawable.ic_menu_agenda);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(ctx, 24), dp(ctx, 24));
            icon.setLayoutParams(iconLp);
            row.addView(icon);

            TextView title = new TextView(ctx);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleLp.setMarginStart(dp(ctx, 12));
            title.setLayoutParams(titleLp);
            row.addView(title);

            TextView badge = new TextView(ctx);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            badge.setTextColor(Color.WHITE);
            badge.setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3));
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setShape(GradientDrawable.RECTANGLE);
            pillBg.setCornerRadius(dp(ctx, 10));
            pillBg.setColor(ContextCompat.getColor(ctx, R.color.badge_mkv));
            badge.setBackground(pillBg);
            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeLp.setMarginStart(dp(ctx, 8));
            badge.setLayoutParams(badgeLp);
            row.addView(badge);

            card.addView(row);
            return new VH(card, title, badge);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            StorageHelper.FolderInfo info = items.get(position);
            String label = (info.name != null && !info.name.isEmpty())
                    ? info.name
                    : StorageHelper.shortDisplayName(info.path);
            h.title.setText(label);
            if (info.videoCount > 0) {
                h.badge.setVisibility(View.VISIBLE);
                h.badge.setText(info.videoCount == 1 ? "1 video" : info.videoCount + " videos");
            } else {
                h.badge.setVisibility(View.GONE);
            }
            h.itemView.setOnClickListener(v -> listener.onClick(info));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final TextView title;
            final TextView badge;
            VH(@NonNull View itemView, TextView title, TextView badge) {
                super(itemView);
                this.title = title;
                this.badge = badge;
            }
        }
    }
}
