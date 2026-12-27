package com.lijesh.mkvremux;

import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.slider.RangeSlider;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputEditText;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class RemuxActivity extends AppCompatActivity {

    public static final String EXTRA_VIDEO_PATH = "extra_video_path";

    private static final List<String> COMMON_LANGS = Arrays.asList(
            "tam", "eng", "und", "mal", "hin", "tel", "kan", "jpn", "kor"
    );
    private static final int FILMSTRIP_COUNT = 6;
    private static final long PREVIEW_DEBOUNCE_MS = 80L;

    private enum StudioMode {
        TRACKS,
        TRIM,
        CHAPTERS,
        INFO
    }

    private interface OnPathPicked {
        void onPath(String path);
    }

    private String videoPath = "";
    private File videoFile;
    private long probedDurationNs = 0L;
    private StudioMode activeMode = StudioMode.TRACKS;
    private final List<ToolModels.TrackInfo> tracks = new ArrayList<>();
    private final Set<Integer> expandedTrackIds = new HashSet<>();
    private final List<ToolModels.ExternalInput> externals = new ArrayList<>();
    private final List<ToolModels.ChapterEntry> chapters = new ArrayList<>();
    private boolean chaptersInPlace = true;

    private String chosenOutputDir = "";
    private String chosenOutputName = "";
    private boolean customOutputName = false;

    private TextView txtFileName;
    private TextView txtFileMeta;
    private TextView txtModeHint;
    private LinearLayout layoutLoading;
    private TextView txtProbeError;
    private TextView txtExternalSummary;
    private RecyclerView recyclerTracks;

    // Trim tab views
    private ScrollView trimContainer;
    private MaterialSwitch switchEnableTrim;
    private FrameLayout trimPreviewFrame;
    private ImageView imgTrimPreview;
    private TextView txtTrimPreviewHint;
    private TextView txtTrimPreviewTime;
    private LinearLayout trimFilmstripContainer;
    private RangeSlider sliderTrimRange;
    private TextView txtTrimSelectedDuration;
    private TextInputEditText editTrimStart;
    private TextInputEditText editTrimEnd;
    private MaterialButtonToggleGroup toggleTrimHandle;
    private MaterialButton btnAddTrimRange;
    private ChipGroup chipGroupTrimRanges;

    // Trim state
    private final List<String> trimRanges = new ArrayList<>();
    private final ImageView[] filmstripSlots = new ImageView[FILMSTRIP_COUNT];
    private float trimDurationSec = 0f;
    private float lastSliderStartSec = 0f;
    private float lastSliderEndSec = 0f;
    private boolean activeHandleIsEnd = false;
    private boolean suppressTrimSync = false;
    private boolean trimUserEdited = false;
    private boolean trimPreviewInitialized = false;
    private boolean trimPreviewFailed = false;
    private MediaMetadataRetriever trimRetriever;
    private ExecutorService previewExecutor;
    private final AtomicInteger previewGeneration = new AtomicInteger(0);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingPreviewRunnable;

    private ScrollView infoContainer;
    private TextView txtMediaInfo;
    private MaterialButton btnAddExternal;
    private MaterialButton btnExtractChecked;
    private MaterialButton btnRunRemux;
    private TrackAdapter trackAdapter;

    private ExecutorService executor;
    private AlertDialog progressDialog;
    private TextView txtProgressStatus;
    private LinearProgressIndicator progressDialogBar;
    private TextView txtProgressTail;
    private boolean receiverRegistered = false;

    // Active external-track dialog picker hooks
    private TextInputEditText activeExternalPathEdit;
    private OnPathPicked activeExternalPathCallback;

    private final ActivityResultLauncher<String[]> externalFilePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null || isFinishing() || isDestroyed()) return;
                String resolved = StorageHelper.resolveSafUriToPath(this, uri);
                if (resolved != null && !resolved.trim().isEmpty()) {
                    if (activeExternalPathEdit != null) {
                        activeExternalPathEdit.setText(resolved);
                    }
                    if (activeExternalPathCallback != null) {
                        activeExternalPathCallback.onPath(resolved);
                    }
                } else {
                    Toast.makeText(this, "Could not resolve file path; please paste it manually", Toast.LENGTH_LONG).show();
                }
            });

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

        trimContainer = findViewById(R.id.trimContainer);
        switchEnableTrim = findViewById(R.id.switchEnableTrim);
        trimPreviewFrame = findViewById(R.id.trimPreviewFrame);
        imgTrimPreview = findViewById(R.id.imgTrimPreview);
        txtTrimPreviewHint = findViewById(R.id.txtTrimPreviewHint);
        txtTrimPreviewTime = findViewById(R.id.txtTrimPreviewTime);
        trimFilmstripContainer = findViewById(R.id.trimFilmstripContainer);
        sliderTrimRange = findViewById(R.id.sliderTrimRange);
        txtTrimSelectedDuration = findViewById(R.id.txtTrimSelectedDuration);
        editTrimStart = findViewById(R.id.editTrimStart);
        editTrimEnd = findViewById(R.id.editTrimEnd);
        toggleTrimHandle = findViewById(R.id.toggleTrimHandle);
        btnAddTrimRange = findViewById(R.id.btnAddTrimRange);
        chipGroupTrimRanges = findViewById(R.id.chipGroupTrimRanges);

        infoContainer = findViewById(R.id.infoContainer);
        txtMediaInfo = findViewById(R.id.txtMediaInfo);
        btnAddExternal = findViewById(R.id.btnAddExternal);
        btnExtractChecked = findViewById(R.id.btnExtractChecked);
        btnRunRemux = findViewById(R.id.btnRunRemux);

        txtFileName.setText(videoFile.getName());
        long avail = StorageHelper.getAvailableBytes(chosenOutputDir);
        txtFileMeta.setText("Size: " + StorageHelper.formatSize(videoFile.length())
                + "  •  Free: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));

        List<String> langOptions = buildLanguageOptions();
        recyclerTracks.setLayoutManager(new LinearLayoutManager(this));
        trackAdapter = new TrackAdapter(
                tracks,
                expandedTrackIds,
                langOptions,
                this::handleDefaultChanged,
                this::startSingleTrackExtractConfirm
        );
        recyclerTracks.setAdapter(trackAdapter);

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        btnAddExternal.setOnClickListener(v -> showAddExternalDialog());
        btnExtractChecked.setOnClickListener(v -> startBatchExtractConfirm());
        btnRunRemux.setOnClickListener(v -> onPrimaryActionClicked());

        setupTrimControls();
        setupModeToggle();

        IntentFilter filter = new IntentFilter(RemuxService.ACTION_JOB_UPDATE);
        ContextCompat.registerReceiver(this, jobReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        receiverRegistered = true;

        updateModeUi(StudioMode.TRACKS);
        refreshMediaInfo();
        probeVideo();
    }

    private List<String> buildLanguageOptions() {
        Set<String> set = new LinkedHashSet<>(COMMON_LANGS);
        if (StorageHelper.LANG_LABELS != null) {
            set.addAll(StorageHelper.LANG_LABELS.keySet());
        }
        return new ArrayList<>(set);
    }

    private void setupTrimControls() {
        if (trimFilmstripContainer != null) {
            trimFilmstripContainer.removeAllViews();
            for (int i = 0; i < FILMSTRIP_COUNT; i++) {
                ImageView iv = new ImageView(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                iv.setLayoutParams(lp);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setBackgroundColor(Color.parseColor("#1A1A1A"));
                trimFilmstripContainer.addView(iv);
                filmstripSlots[i] = iv;
            }
        }

        if (sliderTrimRange != null) {
            sliderTrimRange.setValueFrom(0f);
            sliderTrimRange.setValueTo(100f);
            sliderTrimRange.setValues(0f, 100f);
            lastSliderStartSec = 0f;
            lastSliderEndSec = 100f;

            sliderTrimRange.addOnChangeListener((slider, value, fromUser) -> {
                if (!fromUser || suppressTrimSync) return;
                List<Float> vals = slider.getValues();
                if (vals == null || vals.size() < 2) return;
                float startSec = vals.get(0);
                float endSec = vals.get(1);

                float deltaStart = Math.abs(startSec - lastSliderStartSec);
                float deltaEnd = Math.abs(endSec - lastSliderEndSec);
                if (deltaEnd > deltaStart) {
                    activeHandleIsEnd = true;
                    if (toggleTrimHandle != null) toggleTrimHandle.check(R.id.btnTrimHandleEnd);
                } else if (deltaStart > 0f) {
                    activeHandleIsEnd = false;
                    if (toggleTrimHandle != null) toggleTrimHandle.check(R.id.btnTrimHandleStart);
                }

                lastSliderStartSec = startSec;
                lastSliderEndSec = endSec;
                trimUserEdited = true;

                suppressTrimSync = true;
                if (editTrimStart != null) {
                    editTrimStart.setText(formatSecToTimestamp(startSec, false));
                }
                if (editTrimEnd != null) {
                    editTrimEnd.setText(formatSecToTimestamp(endSec, false));
                }
                suppressTrimSync = false;

                if (switchEnableTrim != null && !switchEnableTrim.isChecked()) {
                    switchEnableTrim.setChecked(true);
                }
                updateTrimSelectedDurationLabel(startSec, endSec);
                float targetSec = activeHandleIsEnd ? endSec : startSec;
                schedulePreviewFrame(targetSec, activeHandleIsEnd,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC, PREVIEW_DEBOUNCE_MS);
            });

            sliderTrimRange.addOnSliderTouchListener(new RangeSlider.OnSliderTouchListener() {
                @Override
                public void onStartTrackingTouch(@NonNull RangeSlider slider) {
                }

                @Override
                public void onStopTrackingTouch(@NonNull RangeSlider slider) {
                    List<Float> vals = slider.getValues();
                    if (vals == null || vals.size() < 2) return;
                    float targetSec = activeHandleIsEnd ? vals.get(1) : vals.get(0);
                    schedulePreviewFrame(targetSec, activeHandleIsEnd,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 0L);
                }
            });
        }

        if (toggleTrimHandle != null) {
            toggleTrimHandle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
                if (!isChecked) return;
                activeHandleIsEnd = (checkedId == R.id.btnTrimHandleEnd);
                float targetSec = activeHandleIsEnd ? lastSliderEndSec : lastSliderStartSec;
                schedulePreviewFrame(targetSec, activeHandleIsEnd,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 0L);
            });
        }

        bindNudgeButton(R.id.btnTrimM5s, -5.0f);
        bindNudgeButton(R.id.btnTrimM1s, -1.0f);
        bindNudgeButton(R.id.btnTrimM01s, -0.1f);
        bindNudgeButton(R.id.btnTrimP01s, 0.1f);
        bindNudgeButton(R.id.btnTrimP1s, 1.0f);
        bindNudgeButton(R.id.btnTrimP5s, 5.0f);

        if (editTrimStart != null) {
            editTrimStart.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override
                public void afterTextChanged(Editable s) {
                    if (suppressTrimSync) return;
                    trimUserEdited = true;
                    onManualTrimTextChanged(false);
                }
            });
        }

        if (editTrimEnd != null) {
            editTrimEnd.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override
                public void afterTextChanged(Editable s) {
                    if (suppressTrimSync) return;
                    trimUserEdited = true;
                    onManualTrimTextChanged(true);
                }
            });
        }

        if (btnAddTrimRange != null) {
            btnAddTrimRange.setOnClickListener(v -> addCurrentTrimRangeChip());
        }
    }

    private void bindNudgeButton(int viewId, float deltaSec) {
        View btn = findViewById(viewId);
        if (btn != null) {
            btn.setOnClickListener(v -> nudgeActiveTrimHandle(deltaSec));
        }
    }

    private void nudgeActiveTrimHandle(float deltaSec) {
        float maxSec = trimDurationSec > 0f ? trimDurationSec : Math.max(1f, lastSliderEndSec);
        float startSec = lastSliderStartSec;
        float endSec = lastSliderEndSec;

        if (activeHandleIsEnd) {
            endSec = Math.max(Math.min(maxSec, startSec + 0.1f), Math.min(maxSec, endSec + deltaSec));
        } else {
            startSec = Math.max(0f, Math.min(Math.max(0f, endSec - 0.1f), startSec + deltaSec));
        }
        startSec = Math.round(startSec * 10f) / 10f;
        endSec = Math.round(endSec * 10f) / 10f;

        lastSliderStartSec = startSec;
        lastSliderEndSec = endSec;
        trimUserEdited = true;

        suppressTrimSync = true;
        if (sliderTrimRange != null && trimDurationSec > 0f) {
            float sliderMax = sliderTrimRange.getValueTo();
            float sClamped = Math.max(0f, Math.min(startSec, sliderMax));
            float eClamped = Math.max(sClamped, Math.min(endSec, sliderMax));
            sliderTrimRange.setValues(sClamped, eClamped);
        }
        boolean showTenths = Math.abs(deltaSec) < 0.5f;
        if (editTrimStart != null) {
            editTrimStart.setText(formatSecToTimestamp(startSec, showTenths || hasFraction(startSec)));
        }
        if (editTrimEnd != null) {
            editTrimEnd.setText(formatSecToTimestamp(endSec, showTenths || hasFraction(endSec)));
        }
        suppressTrimSync = false;

        if (switchEnableTrim != null && !switchEnableTrim.isChecked()) {
            switchEnableTrim.setChecked(true);
        }
        updateTrimSelectedDurationLabel(startSec, endSec);

        float targetSec = activeHandleIsEnd ? endSec : startSec;
        int option = Math.abs(deltaSec) < 0.5f
                ? MediaMetadataRetriever.OPTION_CLOSEST
                : MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
        schedulePreviewFrame(targetSec, activeHandleIsEnd, option, 0L);
    }

    private void onManualTrimTextChanged(boolean editedEnd) {
        String rawStart = editTrimStart != null && editTrimStart.getText() != null
                ? editTrimStart.getText().toString().trim() : "";
        String rawEnd = editTrimEnd != null && editTrimEnd.getText() != null
                ? editTrimEnd.getText().toString().trim() : "";

        Float parsedStart = rawStart.isEmpty() ? 0f : parseTimestampToSec(rawStart);
        Float parsedEnd = rawEnd.isEmpty() ? (trimDurationSec > 0f ? trimDurationSec : null) : parseTimestampToSec(rawEnd);

        if (parsedStart == null || parsedEnd == null) return;
        float maxSec = trimDurationSec > 0f ? trimDurationSec : Math.max(1f, parsedEnd);
        float s = Math.max(0f, Math.min(parsedStart, maxSec));
        float e = Math.max(s, Math.min(parsedEnd, maxSec));

        lastSliderStartSec = s;
        lastSliderEndSec = e;
        activeHandleIsEnd = editedEnd;
        if (toggleTrimHandle != null) {
            toggleTrimHandle.check(editedEnd ? R.id.btnTrimHandleEnd : R.id.btnTrimHandleStart);
        }

        if (sliderTrimRange != null && trimDurationSec > 0f) {
            suppressTrimSync = true;
            float sliderMax = sliderTrimRange.getValueTo();
            float sClamped = Math.max(0f, Math.min(s, sliderMax));
            float eClamped = Math.max(sClamped, Math.min(e, sliderMax));
            sliderTrimRange.setValues(sClamped, eClamped);
            suppressTrimSync = false;
        }
        updateTrimSelectedDurationLabel(s, e);
        schedulePreviewFrame(editedEnd ? e : s, editedEnd,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC, PREVIEW_DEBOUNCE_MS);
    }

    private void addCurrentTrimRangeChip() {
        if (chipGroupTrimRanges == null) return;
        String rawStart = editTrimStart != null && editTrimStart.getText() != null
                ? editTrimStart.getText().toString().trim() : "";
        String rawEnd = editTrimEnd != null && editTrimEnd.getText() != null
                ? editTrimEnd.getText().toString().trim() : "";

        String normStart = rawStart.isEmpty() ? "00:00:00" : normalizeTrimTimestamp(rawStart);
        if (normStart == null) {
            Toast.makeText(this, "Invalid start time (use HH:MM:SS or MM:SS)", Toast.LENGTH_SHORT).show();
            return;
        }
        String normEnd = "";
        if (!rawEnd.isEmpty()) {
            normEnd = normalizeTrimTimestamp(rawEnd);
            if (normEnd == null) {
                Toast.makeText(this, "Invalid end time (use HH:MM:SS or MM:SS)", Toast.LENGTH_SHORT).show();
                return;
            }
        } else if (trimDurationSec > 0f) {
            normEnd = formatSecToTimestamp(trimDurationSec, false);
        }
        if (normEnd.isEmpty()) {
            Toast.makeText(this, "Enter an end time before adding a range", Toast.LENGTH_SHORT).show();
            return;
        }

        String spec = normStart + "-" + normEnd;
        if (trimRanges.contains(spec)) {
            Toast.makeText(this, "Range already added", Toast.LENGTH_SHORT).show();
            return;
        }
        trimRanges.add(spec);

        Chip chip = new Chip(this);
        chip.setText(normStart + " – " + normEnd);
        chip.setCloseIconVisible(true);
        chip.setClickable(false);
        chip.setCheckable(false);
        chip.setOnCloseIconClickListener(v -> {
            trimRanges.remove(spec);
            chipGroupTrimRanges.removeView(chip);
        });
        chipGroupTrimRanges.addView(chip);

        if (switchEnableTrim != null && !switchEnableTrim.isChecked()) {
            switchEnableTrim.setChecked(true);
        }
    }

    private void syncTrimSliderBoundsFromDuration(long durationMs) {
        if (durationMs <= 0L) return;
        float newDurSec = Math.max(1f, durationMs / 1000f);
        trimDurationSec = newDurSec;

        if (sliderTrimRange == null) return;
        suppressTrimSync = true;
        sliderTrimRange.setValueFrom(0f);
        sliderTrimRange.setValueTo(newDurSec);

        float startSec;
        float endSec;
        if (!trimUserEdited) {
            startSec = 0f;
            endSec = newDurSec;
            if (editTrimStart != null) editTrimStart.setText(formatSecToTimestamp(startSec, false));
            if (editTrimEnd != null) editTrimEnd.setText(formatSecToTimestamp(endSec, false));
        } else {
            startSec = Math.max(0f, Math.min(lastSliderStartSec, newDurSec));
            endSec = Math.max(startSec, Math.min(lastSliderEndSec, newDurSec));
        }
        lastSliderStartSec = startSec;
        lastSliderEndSec = endSec;
        sliderTrimRange.setValues(startSec, endSec);
        suppressTrimSync = false;

        updateTrimSelectedDurationLabel(startSec, endSec);
    }

    private void updateTrimSelectedDurationLabel(float startSec, float endSec) {
        if (txtTrimSelectedDuration == null) return;
        float dur = Math.max(0f, endSec - startSec);
        txtTrimSelectedDuration.setText("Selected: " + formatDurationShort(dur));
    }

    private void ensureTrimPreviewInitialized() {
        if (trimPreviewFrame != null) {
            trimPreviewFrame.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                int w = trimPreviewFrame.getWidth();
                if (w > 0) {
                    ViewGroup.LayoutParams lp = trimPreviewFrame.getLayoutParams();
                    if (lp != null) {
                        int targetH = Math.round(w * 9f / 16f);
                        if (lp.height != targetH) {
                            lp.height = targetH;
                            trimPreviewFrame.setLayoutParams(lp);
                        }
                    }
                }
            });
        }

        if (probedDurationNs > 0L && trimDurationSec <= 0f) {
            syncTrimSliderBoundsFromDuration(probedDurationNs / 1_000_000L);
        }

        if (trimPreviewInitialized) return;
        trimPreviewInitialized = true;

        if (txtTrimPreviewHint != null) {
            txtTrimPreviewHint.setText("Loading frame preview…");
            txtTrimPreviewHint.setVisibility(View.VISIBLE);
        }

        if (previewExecutor == null || previewExecutor.isShutdown()) {
            previewExecutor = Executors.newSingleThreadExecutor();
        }
        previewExecutor.execute(() -> {
            MediaMetadataRetriever retriever = null;
            try {
                retriever = new MediaMetadataRetriever();
                retriever.setDataSource(videoPath);
                trimRetriever = retriever;

                long durationMs = probedDurationNs > 0L ? (probedDurationNs / 1_000_000L) : 0L;
                if (durationMs <= 0L) {
                    String durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    if (durStr != null) {
                        try {
                            durationMs = Long.parseLong(durStr.trim());
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                final long finalDurationMs = durationMs;
                if (finalDurationMs > 0L) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            syncTrimSliderBoundsFromDuration(finalDurationMs);
                        }
                    });
                }

                // Load 6 evenly spaced keyframes for filmstrip
                int loadedCount = 0;
                for (int i = 0; i < FILMSTRIP_COUNT; i++) {
                    if (isFinishing() || isDestroyed()) return;
                    long timeUs = finalDurationMs > 0L
                            ? (long) (((i + 0.5) / FILMSTRIP_COUNT) * finalDurationMs * 1000L)
                            : (i * 1_000_000L);
                    Bitmap thumb = decodeScaledFrame(
                            retriever, timeUs, 160, 90, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (thumb != null) {
                        loadedCount++;
                        final int slotIdx = i;
                        final Bitmap finalThumb = thumb;
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) {
                                finalThumb.recycle();
                                return;
                            }
                            if (slotIdx < filmstripSlots.length && filmstripSlots[slotIdx] != null) {
                                filmstripSlots[slotIdx].setImageBitmap(finalThumb);
                            }
                        });
                    }
                }

                // Load initial preview frame at current start position
                long initialUs = (long) (Math.max(0f, lastSliderStartSec) * 1_000_000L);
                Bitmap initialFrame = decodeScaledFrame(
                        retriever, initialUs, 640, 360, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                final boolean anySuccess = (loadedCount > 0 || initialFrame != null);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) {
                        if (initialFrame != null) initialFrame.recycle();
                        return;
                    }
                    if (initialFrame != null && imgTrimPreview != null) {
                        imgTrimPreview.setImageBitmap(initialFrame);
                        if (txtTrimPreviewHint != null) txtTrimPreviewHint.setVisibility(View.GONE);
                        if (txtTrimPreviewTime != null) {
                            txtTrimPreviewTime.setText("Start • " + formatSecToTimestamp(lastSliderStartSec, false));
                        }
                    } else if (!anySuccess) {
                        trimPreviewFailed = true;
                        if (txtTrimPreviewHint != null) {
                            txtTrimPreviewHint.setText("Preview unavailable for this codec — slider & trim still work");
                            txtTrimPreviewHint.setVisibility(View.VISIBLE);
                        }
                    }
                });
            } catch (Throwable t) {
                trimPreviewFailed = true;
                if (retriever != null && trimRetriever == null) {
                    try {
                        retriever.release();
                    } catch (Exception ignored) {
                    }
                }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (txtTrimPreviewHint != null) {
                        txtTrimPreviewHint.setText("Preview unavailable for this codec — slider & trim still work");
                        txtTrimPreviewHint.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
    }

    private void schedulePreviewFrame(float sec, boolean isEndHandle, int option, long delayMs) {
        if (txtTrimPreviewTime != null) {
            String prefix = isEndHandle ? "End • " : "Start • ";
            txtTrimPreviewTime.setText(prefix + formatSecToTimestamp(sec, hasFraction(sec)));
        }
        if (trimPreviewFailed || !trimPreviewInitialized) return;

        if (pendingPreviewRunnable != null) {
            mainHandler.removeCallbacks(pendingPreviewRunnable);
        }
        final int gen = previewGeneration.incrementAndGet();
        final long timeUs = (long) (Math.max(0f, sec) * 1_000_000L);

        pendingPreviewRunnable = () -> {
            if (gen != previewGeneration.get() || isFinishing() || isDestroyed()) return;
            if (previewExecutor == null || previewExecutor.isShutdown()) return;
            previewExecutor.execute(() -> {
                if (gen != previewGeneration.get() || isFinishing() || isDestroyed()) return;
                if (trimRetriever == null) return;
                try {
                    Bitmap frame = decodeScaledFrame(trimRetriever, timeUs, 640, 360, option);
                    if (frame == null) return;
                    if (gen != previewGeneration.get()) {
                        frame.recycle();
                        return;
                    }
                    runOnUiThread(() -> {
                        if (gen != previewGeneration.get() || isFinishing() || isDestroyed()) {
                            frame.recycle();
                            return;
                        }
                        if (imgTrimPreview != null) {
                            imgTrimPreview.setImageBitmap(frame);
                        }
                        if (txtTrimPreviewHint != null) {
                            txtTrimPreviewHint.setVisibility(View.GONE);
                        }
                    });
                } catch (Throwable ignored) {
                }
            });
        };

        if (delayMs <= 0L) {
            mainHandler.post(pendingPreviewRunnable);
        } else {
            mainHandler.postDelayed(pendingPreviewRunnable, delayMs);
        }
    }

    private static Bitmap decodeScaledFrame(
            MediaMetadataRetriever retriever,
            long timeUs,
            int reqW,
            int reqH,
            int option
    ) {
        if (retriever == null) return null;
        long safeTimeUs = Math.max(0L, timeUs);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            return retriever.getScaledFrameAtTime(safeTimeUs, option, reqW, reqH);
        }
        Bitmap raw = retriever.getFrameAtTime(safeTimeUs, option);
        if (raw == null) return null;
        int w = raw.getWidth();
        int h = raw.getHeight();
        if (w <= reqW && h <= reqH) return raw;
        float scale = Math.min((float) reqW / Math.max(1, w), (float) reqH / Math.max(1, h));
        int nw = Math.max(1, Math.round(w * scale));
        int nh = Math.max(1, Math.round(h * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(raw, nw, nh, true);
        if (scaled != raw) raw.recycle();
        return scaled;
    }

    private static boolean hasFraction(float sec) {
        return Math.abs(sec - Math.round(sec)) >= 0.05f;
    }

    private static String formatSecToTimestamp(float sec, boolean includeTenths) {
        float safe = Math.max(0f, sec);
        int totalTenths = Math.round(safe * 10f);
        int tenths = totalTenths % 10;
        int totalSec = totalTenths / 10;
        int h = totalSec / 3600;
        int m = (totalSec % 3600) / 60;
        int s = totalSec % 60;
        if (includeTenths && tenths != 0) {
            return String.format(Locale.US, "%02d:%02d:%02d.%d", h, m, s, tenths);
        }
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s);
    }

    private static String formatDurationShort(float sec) {
        int totalSec = Math.max(0, Math.round(sec));
        int h = totalSec / 3600;
        int m = (totalSec % 3600) / 60;
        int s = totalSec % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private static Float parseTimestampToSec(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        float frac = 0f;
        int dot = s.indexOf('.');
        if (dot >= 0) {
            String fracStr = s.substring(dot);
            if (!fracStr.matches("\\.\\d{1,3}")) return null;
            try {
                frac = Float.parseFloat("0" + fracStr);
            } catch (NumberFormatException ignored) {
                return null;
            }
            s = s.substring(0, dot);
        }
        String[] segs = s.split(":");
        try {
            if (segs.length == 2) {
                int m = Integer.parseInt(segs[0]);
                int sec = Integer.parseInt(segs[1]);
                if (m < 0 || sec < 0 || sec >= 60) return null;
                return m * 60f + sec + frac;
            } else if (segs.length == 3) {
                int h = Integer.parseInt(segs[0]);
                int m = Integer.parseInt(segs[1]);
                int sec = Integer.parseInt(segs[2]);
                if (h < 0 || m < 0 || m >= 60 || sec < 0 || sec >= 60) return null;
                return h * 3600f + m * 60f + sec + frac;
            }
        } catch (NumberFormatException ignored) {
            return null;
        }
        return null;
    }

    private void setupModeToggle() {
        MaterialButtonToggleGroup group = findViewById(R.id.toggleGroupModes);
        group.addOnButtonCheckedListener((toggleGroup, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == R.id.btnModeTracks) {
                updateModeUi(StudioMode.TRACKS);
            } else if (checkedId == R.id.btnModeTrim) {
                updateModeUi(StudioMode.TRIM);
            } else if (checkedId == R.id.btnModeChapters) {
                updateModeUi(StudioMode.CHAPTERS);
                showChaptersDialog();
            } else if (checkedId == R.id.btnModeInfo) {
                updateModeUi(StudioMode.INFO);
            }
        });
    }

    private void updateModeUi(StudioMode mode) {
        activeMode = mode;

        if (mode == StudioMode.TRACKS) {
            txtModeHint.setText("Check tracks to keep, tap Settings to edit inline, or Extract any track.");
            recyclerTracks.setVisibility(View.VISIBLE);
            trimContainer.setVisibility(View.GONE);
            infoContainer.setVisibility(View.GONE);
            btnAddExternal.setVisibility(View.VISIBLE);
            btnExtractChecked.setVisibility(View.VISIBLE);
            btnRunRemux.setText("Review & Run");
        } else if (mode == StudioMode.TRIM) {
            txtModeHint.setText("Lossless keyframe trim via mkvmerge --split parts:. Combine with Tracks selection.");
            recyclerTracks.setVisibility(View.GONE);
            trimContainer.setVisibility(View.VISIBLE);
            infoContainer.setVisibility(View.GONE);
            btnAddExternal.setVisibility(View.GONE);
            btnExtractChecked.setVisibility(View.GONE);
            btnRunRemux.setText("Review & Run");
            ensureTrimPreviewInitialized();
        } else if (mode == StudioMode.CHAPTERS) {
            txtModeHint.setText("Edit chapters and toggle <1s in-place update for MKV files.");
            recyclerTracks.setVisibility(View.VISIBLE);
            trimContainer.setVisibility(View.GONE);
            infoContainer.setVisibility(View.GONE);
            btnAddExternal.setVisibility(View.GONE);
            btnExtractChecked.setVisibility(View.GONE);
            btnRunRemux.setText(chapters.isEmpty() ? "Edit Chapters" : "Apply Chapters");
        } else {
            txtModeHint.setText("Container & track inspection details (long-press to copy).");
            recyclerTracks.setVisibility(View.GONE);
            trimContainer.setVisibility(View.GONE);
            infoContainer.setVisibility(View.VISIBLE);
            btnAddExternal.setVisibility(View.GONE);
            btnExtractChecked.setVisibility(View.GONE);
            btnRunRemux.setText("Review & Run");
            refreshMediaInfo();
        }
    }

    private void refreshMediaInfo() {
        if (txtMediaInfo == null || videoFile == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("CONTAINER\n");
        sb.append("Path     : ").append(videoFile.getAbsolutePath()).append('\n');
        sb.append("Size     : ").append(StorageHelper.formatSize(videoFile.length())).append('\n');
        sb.append("Duration : ").append(probedDurationNs > 0 ? TrackParser.formatDuration(probedDurationNs) : "Unknown").append('\n');
        sb.append("Tracks   : ").append(tracks.size()).append('\n');

        if (!tracks.isEmpty()) {
            sb.append("\nTRACKS\n");
            for (ToolModels.TrackInfo t : tracks) {
                sb.append("#").append(t.id)
                        .append("  [").append(formatTrackTypeLabel(t.type).toUpperCase(Locale.US)).append("]  ")
                        .append(t.codec != null && !t.codec.isEmpty() ? t.codec : "unknown");
                if (t.width > 0 && t.height > 0) {
                    sb.append("  ").append(t.width).append("x").append(t.height);
                }
                if (t.channels > 0) {
                    sb.append("  ").append(t.channels).append("ch");
                }
                if (t.bitrate > 0) {
                    sb.append("  ").append(t.bitrate / 1000L).append(" kbps");
                }
                sb.append('\n');

                sb.append("    Lang: ").append(t.lang != null && !t.lang.isEmpty() ? t.lang : "und");
                if (t.title != null && !t.title.trim().isEmpty()) {
                    sb.append("  |  Title: ").append(t.title.trim());
                }
                List<String> flags = new ArrayList<>();
                if (t.setDefault || t.isDefault) flags.add("DEFAULT");
                if (t.isForced) flags.add("FORCED");
                if (t.delayMs != 0) flags.add("SYNC " + (t.delayMs > 0 ? "+" : "") + t.delayMs + "ms");
                if (!t.keep) flags.add("UNCHECKED");
                if (!flags.isEmpty()) {
                    sb.append("  |  Flags: ").append(TextUtils.join(", ", flags));
                }
                sb.append('\n');
            }
        }
        txtMediaInfo.setText(sb.toString().trim());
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
                probedDurationNs = res.durationNs;
                if (probedDurationNs > 0L) {
                    syncTrimSliderBoundsFromDuration(probedDurationNs / 1_000_000L);
                }
                tracks.clear();
                if (res.tracks != null) {
                    for (ToolModels.TrackInfo t : res.tracks) {
                        if (t != null) {
                            t.setDefault = t.isDefault;
                            tracks.add(t);
                        }
                    }
                }
                expandedTrackIds.clear();
                trackAdapter.notifyDataSetChanged();
                File parent = videoFile.getParentFile();
                long avail = StorageHelper.getAvailableBytes(parent != null ? parent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT);
                txtFileMeta.setText("Duration: " + TrackParser.formatDuration(res.durationNs)
                        + "  •  Size: " + StorageHelper.formatSize(videoFile.length())
                        + "  •  Free: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));
                refreshMediaInfo();
            });
        });
    }

    private void handleDefaultChanged(ToolModels.TrackInfo chosen, boolean makeDefault) {
        if (chosen == null || chosen.type == null) return;
        String targetType = normalizeTrackType(chosen.type);
        if (makeDefault) {
            for (ToolModels.TrackInfo t : tracks) {
                if (t != null && t.type != null && normalizeTrackType(t.type).equals(targetType)) {
                    boolean isChosen = (t == chosen || t.id == chosen.id);
                    t.setDefault = isChosen;
                    t.isDefault = isChosen;
                }
            }
        } else {
            chosen.setDefault = false;
            chosen.isDefault = false;
        }
        if (trackAdapter != null) {
            if (recyclerTracks != null && recyclerTracks.isComputingLayout()) {
                recyclerTracks.post(() -> {
                    if (!isFinishing() && !isDestroyed() && trackAdapter != null) {
                        trackAdapter.notifyDataSetChanged();
                    }
                });
            } else {
                trackAdapter.notifyDataSetChanged();
            }
        }
        refreshMediaInfo();
    }

    private static String normalizeTrackType(String type) {
        if (type == null) return "";
        String lower = type.trim().toLowerCase(Locale.US);
        if ("subtitle".equals(lower) || "subtitles".equals(lower)) return "subtitles";
        return lower;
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
        MaterialAutoCompleteTextView autoFile = view.findViewById(R.id.autoExternalFile);
        MaterialButton btnPick = view.findViewById(R.id.btnPickExternalFile);
        TextInputEditText editPath = view.findViewById(R.id.editExternalPath);
        MaterialAutoCompleteTextView autoLang = view.findViewById(R.id.autoExternalLang);
        TextInputEditText editTitle = view.findViewById(R.id.editExternalTitle);
        TextInputEditText editDelay = view.findViewById(R.id.editExternalDelay);
        MaterialSwitch chkDef = view.findViewById(R.id.checkExternalDefault);

        final int[] probedTrackId = new int[]{0};

        OnPathPicked probeIfMka = path -> {
            probedTrackId[0] = 0;
            if (path != null && ".mka".equals(StorageHelper.getExtension(path))
                    && executor != null && !executor.isShutdown()) {
                executor.execute(() -> {
                    TrackParser.ProbeResult pr = TrackParser.probe(RemuxActivity.this, path);
                    if (pr != null && pr.tracks != null && !pr.tracks.isEmpty()) {
                        probedTrackId[0] = pr.tracks.get(0).id;
                    }
                });
            }
        };

        Set<String> exts = new HashSet<>(StorageHelper.MOVIE_AUDIO_EXTS);
        exts.addAll(StorageHelper.SUB_EXTS);
        List<ToolModels.FileItem> found = StorageHelper.listFiles(exts, null);
        List<String> fileLabels = new ArrayList<>();
        for (ToolModels.FileItem f : found) {
            fileLabels.add(f.name + " (" + StorageHelper.shortDisplayName(f.path) + ")");
        }
        ArrayAdapter<String> fileAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, fileLabels);
        autoFile.setAdapter(fileAdapter);
        autoFile.setOnItemClickListener((parent, v, position, id) -> {
            if (position >= 0 && position < found.size()) {
                String p = found.get(position).path;
                editPath.setText(p);
                probeIfMka.onPath(p);
            }
        });

        List<String> langOptions = buildLanguageOptions();
        ArrayAdapter<String> langAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_dropdown_item_1line, langOptions);
        autoLang.setAdapter(langAdapter);
        autoLang.setText("und", false);

        activeExternalPathEdit = editPath;
        activeExternalPathCallback = probeIfMka;

        btnPick.setOnClickListener(v -> externalFilePickerLauncher.launch(
                new String[]{"audio/*", "application/octet-stream", "*/*"}));

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Add External Track")
                .setView(view)
                .setPositiveButton("Add", (d, w) -> {
                    String p = editPath.getText() != null ? editPath.getText().toString().trim() : "";
                    if (p.isEmpty() || !new File(p).exists()) {
                        Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String ext = StorageHelper.getExtension(p);
                    String type = StorageHelper.SUB_EXTS.contains(ext) ? "subtitles" : "audio";
                    String langRaw = autoLang.getText() != null ? autoLang.getText().toString().trim().toLowerCase(Locale.US) : "";
                    String lang = langRaw.isEmpty() ? "und" : langRaw;
                    String titleRaw = editTitle.getText() != null ? editTitle.getText().toString().trim() : "";
                    String label = titleRaw.isEmpty() ? StorageHelper.langLabel(lang) : titleRaw;
                    int delay = parseDelay(editDelay.getText() != null ? editDelay.getText().toString() : "0");
                    int tid = probedTrackId[0];
                    externals.add(new ToolModels.ExternalInput(p, tid, type, lang, label, delay, chkDef.isChecked()));
                    updateExternalSummary();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .create();

        dialog.setOnDismissListener(d -> {
            activeExternalPathEdit = null;
            activeExternalPathCallback = null;
        });
        dialog.show();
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
                            false,
                            null
                    );
                } catch (Exception e) {
                    Toast.makeText(this, "Chapter error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
                return;
            }
        }
        openConfirmForRemux();
    }

    private void startSingleTrackExtractConfirm(ToolModels.TrackInfo track) {
        if (track == null) return;
        startExtractConfirmForTracks(Collections.singletonList(track));
    }

    private void startBatchExtractConfirm() {
        List<ToolModels.TrackInfo> checked = new ArrayList<>();
        for (ToolModels.TrackInfo t : tracks) {
            if (t != null && t.keep) {
                checked.add(t);
            }
        }
        if (checked.isEmpty()) {
            Toast.makeText(this, "Check at least 1 track to extract", Toast.LENGTH_SHORT).show();
            return;
        }
        startExtractConfirmForTracks(checked);
    }

    private void startExtractConfirmForTracks(List<ToolModels.TrackInfo> selectedTracks) {
        if (videoFile == null || selectedTracks == null || selectedTracks.isEmpty()) return;
        String ext = StorageHelper.getExtension(videoFile.getName());
        if (!".mkv".equals(ext)) {
            Toast.makeText(this, "MKV-only edition: FFmpeg required for MP4/WebM extract", Toast.LENGTH_LONG).show();
            return;
        }
        String base = videoFile.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);

        Map<Integer, String> trackOutputs = new LinkedHashMap<>();
        String outDir = (chosenOutputDir != null && !chosenOutputDir.isEmpty())
                ? chosenOutputDir : StorageHelper.DOWNLOAD_ROOT;
        StorageHelper.ensureDir(outDir);

        for (ToolModels.TrackInfo t : selectedTracks) {
            String outName = base + ".track" + t.id + CommandBuilder.suggestExtractExtension(t);
            trackOutputs.put(t.id, outDir + "/" + outName);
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
        showConfirmRunDialog(title, cmd, displayOut, false, null, true, selectedTracks);
    }

    private String buildValidatedSplitPartsSpec() {
        if (switchEnableTrim == null || !switchEnableTrim.isChecked()) {
            return "";
        }

        if (!trimRanges.isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < trimRanges.size(); i++) {
                String seg = trimRanges.get(i);
                parts.add(i == 0 ? seg : ("+" + seg));
            }
            return TextUtils.join(",", parts);
        }

        String rawStart = editTrimStart != null && editTrimStart.getText() != null
                ? editTrimStart.getText().toString().trim() : "";
        String rawEnd = editTrimEnd != null && editTrimEnd.getText() != null
                ? editTrimEnd.getText().toString().trim() : "";

        if (rawStart.isEmpty() && rawEnd.isEmpty()) {
            Toast.makeText(this, "Enter a trim start or end time (HH:MM:SS or MM:SS)", Toast.LENGTH_LONG).show();
            return null;
        }

        String normStart = rawStart.isEmpty() ? "00:00:00" : normalizeTrimTimestamp(rawStart);
        if (normStart == null) {
            Toast.makeText(this, "Invalid start time: " + rawStart + " (use HH:MM:SS or MM:SS)", Toast.LENGTH_LONG).show();
            return null;
        }
        String normEnd = "";
        if (!rawEnd.isEmpty()) {
            normEnd = normalizeTrimTimestamp(rawEnd);
            if (normEnd == null) {
                Toast.makeText(this, "Invalid end time: " + rawEnd + " (use HH:MM:SS or MM:SS)", Toast.LENGTH_LONG).show();
                return null;
            }
        }
        return normStart + "-" + normEnd;
    }

    private static String normalizeTrimTimestamp(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        String msPart = "";
        int dot = s.indexOf('.');
        if (dot >= 0) {
            msPart = s.substring(dot);
            if (!msPart.matches("\\.\\d{1,3}")) return null;
            s = s.substring(0, dot);
        }
        String[] segs = s.split(":");
        try {
            if (segs.length == 2) {
                int m = Integer.parseInt(segs[0]);
                int sec = Integer.parseInt(segs[1]);
                if (m < 0 || sec < 0 || sec >= 60) return null;
                return String.format(Locale.US, "00:%02d:%02d%s", m, sec, msPart);
            } else if (segs.length == 3) {
                int h = Integer.parseInt(segs[0]);
                int m = Integer.parseInt(segs[1]);
                int sec = Integer.parseInt(segs[2]);
                if (h < 0 || m < 0 || m >= 60 || sec < 0 || sec >= 60) return null;
                return String.format(Locale.US, "%02d:%02d:%02d%s", h, m, sec, msPart);
            }
        } catch (NumberFormatException ignored) {
            return null;
        }
        return null;
    }

    private String resolveDefaultOutputExtension() {
        boolean hasVideo = false;
        boolean hasAudio = false;
        boolean hasSub = false;
        for (ToolModels.TrackInfo t : tracks) {
            if (t == null || !t.keep) continue;
            if ("video".equalsIgnoreCase(t.type)) hasVideo = true;
            else if ("audio".equalsIgnoreCase(t.type)) hasAudio = true;
            else if ("subtitles".equalsIgnoreCase(t.type)) hasSub = true;
        }
        for (ToolModels.ExternalInput e : externals) {
            if (e == null) continue;
            if ("audio".equalsIgnoreCase(e.type)) hasAudio = true;
            else if ("subtitles".equalsIgnoreCase(e.type)) hasSub = true;
        }
        if (!hasVideo && hasAudio && !hasSub) return ".mka";
        if (!hasVideo && !hasAudio && hasSub) return ".mks";
        return ".mkv";
    }

    private void openConfirmForRemux() {
        String splitPartsSpec = buildValidatedSplitPartsSpec();
        if (splitPartsSpec == null) {
            return;
        }
        if (chosenOutputDir == null || chosenOutputDir.trim().isEmpty()) {
            File parent = videoFile.getParentFile();
            chosenOutputDir = parent != null ? parent.getAbsolutePath() : StorageHelper.DOWNLOAD_ROOT;
        }
        if (!customOutputName || chosenOutputName == null || chosenOutputName.trim().isEmpty()) {
            chosenOutputName = buildSuggestedRemuxName(!splitPartsSpec.isEmpty());
        }
        String outPath = chosenOutputDir + "/" + chosenOutputName;
        File tmpChap = null;
        try {
            if (!chapters.isEmpty()) {
                tmpChap = StorageHelper.writeTempChaptersFile(getCacheDir(), chapters);
            }
            boolean flushOnClose = PrefsAndGuide.isFlushOnClose(this);
            ArrayList<String> cmd = new ArrayList<>(CommandBuilder.buildRemuxCommand(
                    this,
                    videoPath,
                    outPath,
                    tracks,
                    externals,
                    tmpChap,
                    flushOnClose,
                    splitPartsSpec.isEmpty() ? null : splitPartsSpec
            ));
            String jobTitle = splitPartsSpec.isEmpty()
                    ? ("Remux " + videoFile.getName())
                    : ("Trim " + videoFile.getName());
            showConfirmRunDialog(
                    jobTitle,
                    cmd,
                    outPath,
                    false,
                    tmpChap != null ? tmpChap.getAbsolutePath() : null,
                    false,
                    null
            );
        } catch (Exception e) {
            Toast.makeText(this, "Build failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private String buildSuggestedRemuxName(boolean hasTrim) {
        List<String> tags = new ArrayList<>();
        boolean anyAudioRemoved = false;
        boolean anySubRemoved = false;
        boolean anySynced = false;
        for (ToolModels.TrackInfo t : tracks) {
            if ("audio".equalsIgnoreCase(t.type) && !t.keep) anyAudioRemoved = true;
            if ("subtitles".equalsIgnoreCase(t.type) && !t.keep) anySubRemoved = true;
            if (t.delayMs != 0) anySynced = true;
        }
        if (hasTrim) tags.add("Trimmed");
        if (anyAudioRemoved) tags.add("EditedAudio");
        if (anySubRemoved) tags.add("EditedSubs");
        if (anySynced) tags.add("Synced");
        for (ToolModels.ExternalInput e : externals) {
            tags.add(StorageHelper.langLabel(e.lang) + ("audio".equals(e.type) ? "AudioAdded" : "SubAdded"));
        }
        if (!chapters.isEmpty()) tags.add("ChaptersAdded");
        return CommandBuilder.suggestOutputName(videoFile.getName(), tags, resolveDefaultOutputExtension());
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

        final String defaultExt = resolveDefaultOutputExtension();
        if (chosenOutputName == null || chosenOutputName.trim().isEmpty()) {
            boolean hasTrim = switchEnableTrim != null && switchEnableTrim.isChecked();
            chosenOutputName = buildSuggestedRemuxName(hasTrim);
        }
        editName.setText(chosenOutputName);

        Runnable updateFolderUi = () -> {
            txtFolder.setText(MainActivity.formatShortBreadcrumb(workingDir[0]));
            long avail = StorageHelper.getAvailableBytes(workingDir[0]);
            txtSpace.setText("Free space: " + (avail >= 0 ? StorageHelper.formatSize(avail) : "Unknown"));
            String candidate = editName.getText().toString().trim();
            if (!candidate.isEmpty() && !hasMatroskaExtension(candidate)) {
                candidate += defaultExt;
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
            if (!hasMatroskaExtension(name)) name += defaultExt;
            StorageHelper.ensureDir(dir);
            if (!StorageHelper.hasEnoughSpace(dir, videoFile.length())) {
                Toast.makeText(this, "Insufficient free storage (+2% safety margin)", Toast.LENGTH_LONG).show();
                return;
            }
            chosenOutputDir = dir;
            chosenOutputName = name;
            customOutputName = true;
            dialog.dismiss();
            if (onUpdated != null) onUpdated.run();
        }));
        dialog.show();
    }

    private static boolean hasMatroskaExtension(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".mkv") || lower.endsWith(".mka") || lower.endsWith(".mks");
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
            boolean isBatchExtract,
            List<ToolModels.TrackInfo> extractTracks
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
                    if (extractTracks != null && !extractTracks.isEmpty()) {
                        startExtractConfirmForTracks(extractTracks);
                    } else {
                        startBatchExtractConfirm();
                    }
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
                List<String> parsed;
                try {
                    parsed = CommandBuilder.tokenizeCommand(currentText);
                } catch (IllegalArgumentException ex) {
                    Toast.makeText(this, ex.getMessage(), Toast.LENGTH_LONG).show();
                    return;
                }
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
        mainHandler.removeCallbacksAndMessages(null);
        activeExternalPathEdit = null;
        activeExternalPathCallback = null;
        if (receiverRegistered) {
            try {
                unregisterReceiver(jobReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
        if (executor != null) executor.shutdownNow();
        if (previewExecutor != null && !previewExecutor.isShutdown()) {
            previewExecutor.execute(() -> {
                if (trimRetriever != null) {
                    try {
                        trimRetriever.release();
                    } catch (Exception ignored) {
                    }
                    trimRetriever = null;
                }
            });
            previewExecutor.shutdown();
        }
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
        interface DefaultListener { void onDefaultChanged(ToolModels.TrackInfo track, boolean isDefault); }
        interface ExtractListener { void onExtract(ToolModels.TrackInfo track); }

        private final List<ToolModels.TrackInfo> list;
        private final Set<Integer> expandedIds;
        private final List<String> langOptions;
        private final DefaultListener defaultListener;
        private final ExtractListener extractListener;

        TrackAdapter(
                List<ToolModels.TrackInfo> list,
                Set<Integer> expandedIds,
                List<String> langOptions,
                DefaultListener defaultListener,
                ExtractListener extractListener
        ) {
            this.list = list;
            this.expandedIds = expandedIds;
            this.langOptions = langOptions;
            this.defaultListener = defaultListener;
            this.extractListener = extractListener;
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

            h.binding = true;

            if (h.titleWatcher != null) h.editTitle.removeTextChangedListener(h.titleWatcher);
            if (h.langWatcher != null) h.autoLang.removeTextChangedListener(h.langWatcher);
            if (h.delayWatcher != null) h.editDelay.removeTextChangedListener(h.delayWatcher);

            updateTrackHeaderLabel(h.title, t);
            bindPills(ctx, h.layoutPills, t);

            h.checkSelect.setOnCheckedChangeListener(null);
            h.checkSelect.setChecked(t.keep);
            h.checkSelect.setOnCheckedChangeListener((btn, checked) -> t.keep = checked);

            boolean expanded = expandedIds.contains(t.id);
            h.layoutSettings.setVisibility(expanded ? View.VISIBLE : View.GONE);
            h.btnSettings.setText(expanded ? "Hide" : "Settings");

            View.OnClickListener toggleExpand = v -> {
                if (expandedIds.contains(t.id)) {
                    expandedIds.remove(t.id);
                } else {
                    expandedIds.add(t.id);
                }
                int pos = h.getAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos);
                } else {
                    notifyDataSetChanged();
                }
            };
            h.btnSettings.setOnClickListener(toggleExpand);
            h.layoutHeader.setOnClickListener(toggleExpand);
            h.btnExtract.setOnClickListener(v -> extractListener.onExtract(t));

            if (expanded) {
                h.editTitle.setText(t.title != null ? t.title : "");
                h.titleWatcher = new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                    @Override public void afterTextChanged(Editable s) {
                        if (h.binding) return;
                        t.title = s != null ? s.toString().trim() : "";
                        updateTrackHeaderLabel(h.title, t);
                    }
                };
                h.editTitle.addTextChangedListener(h.titleWatcher);

                ArrayAdapter<String> langAdapter = new ArrayAdapter<>(
                        ctx, android.R.layout.simple_dropdown_item_1line, langOptions);
                h.autoLang.setAdapter(langAdapter);
                h.autoLang.setText(t.lang != null && !t.lang.isEmpty() ? t.lang : "und", false);
                h.langWatcher = new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                    @Override public void afterTextChanged(Editable s) {
                        if (h.binding) return;
                        String val = s != null ? s.toString().trim().toLowerCase(Locale.US) : "";
                        t.lang = val.isEmpty() ? "und" : val;
                        updateTrackHeaderLabel(h.title, t);
                    }
                };
                h.autoLang.addTextChangedListener(h.langWatcher);

                h.switchDefault.setOnCheckedChangeListener(null);
                h.switchDefault.setEnabled(true);
                h.switchDefault.setChecked(t.setDefault || t.isDefault);
                h.switchDefault.setOnCheckedChangeListener((btn, checked) -> {
                    if (h.binding) return;
                    defaultListener.onDefaultChanged(t, checked);
                });

                h.delayRow.setVisibility(isAudioOrSub ? View.VISIBLE : View.GONE);
                if (isAudioOrSub) {
                    h.editDelay.setText(String.valueOf(t.delayMs));
                    h.delayWatcher = new TextWatcher() {
                        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                        @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                        @Override public void afterTextChanged(Editable s) {
                            if (h.binding) return;
                            t.delayMs = parseDelay(s != null ? s.toString() : "0");
                            bindPills(ctx, h.layoutPills, t);
                        }
                    };
                    h.editDelay.addTextChangedListener(h.delayWatcher);

                    h.btnM500.setOnClickListener(v -> nudgeDelay(ctx, h, t, -500));
                    h.btnM100.setOnClickListener(v -> nudgeDelay(ctx, h, t, -100));
                    h.btnZero.setOnClickListener(v -> setDelay(ctx, h, t, 0));
                    h.btnP100.setOnClickListener(v -> nudgeDelay(ctx, h, t, 100));
                    h.btnP500.setOnClickListener(v -> nudgeDelay(ctx, h, t, 500));
                }
            }

            h.binding = false;
        }

        private void nudgeDelay(Context ctx, VH h, ToolModels.TrackInfo t, int delta) {
            setDelay(ctx, h, t, t.delayMs + delta);
        }

        private void setDelay(Context ctx, VH h, ToolModels.TrackInfo t, int newDelay) {
            t.delayMs = newDelay;
            h.binding = true;
            h.editDelay.setText(String.valueOf(t.delayMs));
            h.binding = false;
            bindPills(ctx, h.layoutPills, t);
        }

        private static void updateTrackHeaderLabel(TextView tv, ToolModels.TrackInfo t) {
            StringBuilder label = new StringBuilder(formatTrackTypeLabel(t.type));
            if (t.lang != null && !t.lang.isEmpty() && !"und".equalsIgnoreCase(t.lang)) {
                label.append(" • ").append(StorageHelper.langLabel(t.lang));
            }
            if (t.title != null && !t.title.trim().isEmpty()) {
                label.append(" — ").append(t.title.trim());
            }
            tv.setText(label.toString());
        }

        private void bindPills(Context ctx, LinearLayout container, ToolModels.TrackInfo t) {
            container.removeAllViews();
            String codecLabel = shortenCodecPill(t.codec);
            if (!codecLabel.isEmpty()) addPill(ctx, container, codecLabel);
            if (t.width > 0 && t.height > 0) addPill(ctx, container, t.height + "p");
            if (t.channels > 0) {
                addPill(ctx, container, t.channels == 6 ? "5.1" : (t.channels == 8 ? "7.1" : (t.channels + "ch")));
            }
            if (t.isDefault || t.setDefault) addPill(ctx, container, "DEFAULT");
            if (t.isForced) addPill(ctx, container, "FORCED");
            if (t.delayMs != 0) {
                addPill(ctx, container, (t.delayMs > 0 ? "+" : "") + t.delayMs + "ms");
            }
        }

        private static String shortenCodecPill(String codec) {
            if (codec == null) return "";
            String trimmed = codec.trim();
            if (trimmed.isEmpty()) return "";
            String upper = trimmed.toUpperCase(Locale.US);
            if (upper.contains("HEVC") || upper.contains("H.265") || upper.contains("MPEG-H")) {
                return "HEVC";
            }
            if (upper.contains("AVC") || upper.contains("H.264") || upper.contains("MPEG-4P10")) {
                return "AVC";
            }
            if (upper.contains("SUBRIP") || upper.equals("SRT") || upper.contains("/SRT")) {
                return "SRT";
            }
            if (upper.contains("SUBSTATIONALPHA") || upper.contains("SUBSTATION ALPHA")) {
                return "ASS";
            }
            if (upper.contains("HDMV PGS") || upper.equals("PGS")) {
                return "PGS";
            }
            return upper;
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
            final LinearLayout layoutHeader;
            final CheckBox checkSelect;
            final TextView title;
            final LinearLayout layoutPills;
            final MaterialButton btnSettings;
            final MaterialButton btnExtract;
            final LinearLayout layoutSettings;
            final TextInputEditText editTitle;
            final MaterialAutoCompleteTextView autoLang;
            final MaterialSwitch switchDefault;
            final LinearLayout delayRow;
            final MaterialButton btnM500;
            final MaterialButton btnM100;
            final MaterialButton btnZero;
            final MaterialButton btnP100;
            final MaterialButton btnP500;
            final EditText editDelay;
            TextWatcher titleWatcher;
            TextWatcher langWatcher;
            TextWatcher delayWatcher;
            boolean binding = false;

            VH(@NonNull View v) {
                super(v);
                layoutHeader = v.findViewById(R.id.layoutTrackHeader);
                checkSelect = v.findViewById(R.id.checkTrackSelect);
                title = v.findViewById(R.id.txtTrackTitle);
                layoutPills = v.findViewById(R.id.layoutTrackPills);
                btnSettings = v.findViewById(R.id.btnTrackSettings);
                btnExtract = v.findViewById(R.id.btnTrackExtract);
                layoutSettings = v.findViewById(R.id.layoutTrackSettings);
                editTitle = v.findViewById(R.id.editTrackTitle);
                autoLang = v.findViewById(R.id.autoTrackLang);
                switchDefault = v.findViewById(R.id.switchTrackDefault);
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
