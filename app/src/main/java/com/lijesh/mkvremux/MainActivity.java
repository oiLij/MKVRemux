package com.lijesh.mkvremux;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends AppCompatActivity {

    private static final int REQ_POST_NOTIF = 101;
    private static final String FILTER_ALL = "__ALL__";

    private MaterialCardView cardJobStatus;
    private TextView txtJobTitle;
    private TextView txtJobMessage;
    private LinearProgressIndicator progressJob;
    private MaterialButton btnJobLog;
    private MaterialButton btnJobCancel;
    private MaterialButton btnJobDismiss;
    private LinearLayout searchContainer;
    private TextInputEditText editSearch;
    private MaterialButton btnSort;
    private ChipGroup chipGroupFolders;
    private TextView txtActiveFolder;
    private TextView txtEmptyState;
    private MaterialButton btnGrantAllFilesEmpty;
    private RecyclerView recyclerFiles;

    private FileAdapter adapter;
    private ExecutorService executor;
    private final List<ToolModels.FileItem> allFiles = new ArrayList<>();
    private final List<ToolModels.FileItem> shownFiles = new ArrayList<>();
    private final List<String> customDirs = new ArrayList<>();
    private final AtomicInteger refreshGeneration = new AtomicInteger(0);

    private String activeFolderPath = null; // null = All Videos
    private int sortMode = 0; // 0=Newest, 1=Name, 2=Size
    private boolean receiverRegistered = false;
    private boolean hadAllFilesAccess = false;
    private AlertDialog activeFolderDialog = null;

    private final ActivityResultLauncher<String[]> openDocumentLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null || isFinishing() || isDestroyed()) return;
                String resolved = StorageHelper.resolveSafUriToPath(this, uri);
                if (resolved != null && !resolved.trim().isEmpty()) {
                    File target = new File(resolved);
                    if (target.exists() && target.isFile()) {
                        dismissActiveFolderDialog();
                        openRemuxActivity(target.getAbsolutePath());
                        return;
                    }
                }
                Toast.makeText(this,
                        "Could not resolve file path. Grant All Files Access or use the in-app folder browser.",
                        Toast.LENGTH_LONG).show();
            });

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
        searchContainer = findViewById(R.id.searchContainer);
        editSearch = findViewById(R.id.editSearch);
        btnSort = findViewById(R.id.btnSort);
        chipGroupFolders = findViewById(R.id.chipGroupFolders);
        txtActiveFolder = findViewById(R.id.txtActiveFolder);
        txtEmptyState = findViewById(R.id.txtEmptyState);
        btnGrantAllFilesEmpty = findViewById(R.id.btnGrantAllFilesEmpty);
        recyclerFiles = findViewById(R.id.recyclerFiles);

        if (btnGrantAllFilesEmpty != null) {
            btnGrantAllFilesEmpty.setOnClickListener(v -> launchAllFilesAccessSettings());
        }

        recyclerFiles.setLayoutManager(new LinearLayoutManager(this));
        adapter = new FileAdapter(shownFiles, item -> openRemuxActivity(item.path));
        recyclerFiles.setAdapter(adapter);

        findViewById(R.id.btnSearchToggle).setOnClickListener(v -> toggleSearchBar());
        findViewById(R.id.btnGuide).setOnClickListener(v -> showGuideDialog());
        findViewById(R.id.btnHistory).setOnClickListener(v -> showHistoryDialog());
        findViewById(R.id.btnMergeQueue).setOnClickListener(v -> showMergeDialog());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> {
            loadFolderChips();
            refreshFiles();
        });

        btnJobCancel.setOnClickListener(v -> RemuxService.cancelActive(this));
        btnJobDismiss.setOnClickListener(v -> RemuxService.clearLastState(this));
        btnJobLog.setOnClickListener(v -> showLogDialog(RemuxService.getLastState()));

        btnSort.setOnClickListener(v -> {
            sortMode = (sortMode + 1) % 3;
            btnSort.setText(sortMode == 0 ? "Newest" : (sortMode == 1 ? "Name" : "Size"));
            applyFilters();
        });

        if (editSearch != null) {
            editSearch.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int before, int count, int after) { applyFilters(); }
                @Override public void afterTextChanged(Editable s) {}
            });
        }

        IntentFilter filter = new IntentFilter(RemuxService.ACTION_JOB_UPDATE);
        ContextCompat.registerReceiver(this, jobReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        receiverRegistered = true;

        hadAllFilesAccess = hasAllFilesAccess();
        updateEmptyStateViews();

        if (!PrefsAndGuide.isOnboardingDone(this)) {
            showWelcomeDialog();
        }
        renderJobState(RemuxService.getLastState());
        loadFolderChips();
        refreshFiles();
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderJobState(RemuxService.getLastState());
        boolean nowHasAccess = hasAllFilesAccess();
        if (nowHasAccess && !hadAllFilesAccess) {
            hadAllFilesAccess = true;
            loadFolderChips();
            refreshFiles();
        } else {
            hadAllFilesAccess = nowHasAccess;
        }
        updateEmptyStateViews();
    }

    private boolean hasAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void launchAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception ignored) {
                    Toast.makeText(this, "Could not open All Files Access settings.", Toast.LENGTH_SHORT).show();
                }
            }
        } else {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 100);
        }
    }

    private void updateEmptyStateViews() {
        boolean isEmpty = shownFiles.isEmpty();
        boolean missingPerm = !hasAllFilesAccess();
        if (txtEmptyState != null) {
            txtEmptyState.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        }
        if (btnGrantAllFilesEmpty != null) {
            btnGrantAllFilesEmpty.setVisibility(missingPerm ? View.VISIBLE : View.GONE);
        }
    }

    private void openRemuxActivity(String videoPath) {
        if (videoPath == null || videoPath.trim().isEmpty()) return;
        Intent i = new Intent(MainActivity.this, RemuxActivity.class);
        i.putExtra(RemuxActivity.EXTRA_VIDEO_PATH, videoPath);
        startActivity(i);
    }

    private void toggleSearchBar() {
        if (searchContainer == null) return;
        boolean showing = searchContainer.getVisibility() == View.VISIBLE;
        if (showing) {
            searchContainer.setVisibility(View.GONE);
            if (editSearch != null) {
                editSearch.setText("");
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.hideSoftInputFromWindow(editSearch.getWindowToken(), 0);
                }
            }
        } else {
            searchContainer.setVisibility(View.VISIBLE);
            if (editSearch != null) {
                editSearch.requestFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(editSearch, InputMethodManager.SHOW_IMPLICIT);
                }
            }
        }
    }

    private void loadFolderChips() {
        if (executor == null || executor.isShutdown()) return;
        executor.execute(() -> {
            List<StorageHelper.FolderInfo> discovered = StorageHelper.discoverVideoFolders();
            if (discovered == null) discovered = Collections.emptyList();
            final List<StorageHelper.FolderInfo> finalDiscovered = discovered;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || chipGroupFolders == null) return;
                renderFolderChips(finalDiscovered);
            });
        });
    }

    private void renderFolderChips(List<StorageHelper.FolderInfo> discovered) {
        chipGroupFolders.removeAllViews();

        Set<String> addedPaths = new HashSet<>();
        addFilterChip("All Videos", FILTER_ALL, activeFolderPath == null);

        String dlRoot = StorageHelper.DOWNLOAD_ROOT;
        addFilterChip("Downloads", dlRoot, dlRoot.equals(activeFolderPath));
        addedPaths.add(dlRoot);

        String mvRoot = StorageHelper.MOVIES_ROOT;
        addFilterChip("Movies", mvRoot, mvRoot.equals(activeFolderPath));
        addedPaths.add(mvRoot);
        addedPaths.add(StorageHelper.STORAGE_ROOT);

        for (StorageHelper.FolderInfo info : discovered) {
            if (info == null || info.path == null || info.path.isEmpty()) continue;
            if (addedPaths.contains(info.path)) continue;
            addedPaths.add(info.path);
            String label = (info.name != null && !info.name.isEmpty())
                    ? info.name
                    : StorageHelper.shortDisplayName(info.path);
            if (info.videoCount > 0) {
                label = label + " (" + info.videoCount + ")";
            }
            addFilterChip(label, info.path, info.path.equals(activeFolderPath));
        }

        Chip browseChip = new Chip(this);
        browseChip.setId(View.generateViewId());
        browseChip.setText("Browse");
        browseChip.setCheckable(false);
        browseChip.setClickable(true);
        browseChip.setOnClickListener(v -> showFolderBrowserDialog(
                activeFolderPath != null ? activeFolderPath : StorageHelper.DOWNLOAD_ROOT));
        chipGroupFolders.addView(browseChip);

        updateActiveFolderBanner();
    }

    private void addFilterChip(String label, String folderPath, boolean checked) {
        Chip chip = new Chip(this);
        chip.setId(View.generateViewId());
        chip.setText(label);
        chip.setCheckable(true);
        chip.setChecked(checked);
        chip.setOnClickListener(v -> {
            if (FILTER_ALL.equals(folderPath)) {
                activeFolderPath = null;
                customDirs.clear();
            } else {
                activeFolderPath = folderPath;
                customDirs.clear();
                customDirs.add(folderPath);
            }
            updateActiveFolderBanner();
            refreshFiles();
        });
        chipGroupFolders.addView(chip);
    }

    private void updateActiveFolderBanner() {
        if (txtActiveFolder == null) return;
        if (activeFolderPath == null) {
            txtActiveFolder.setVisibility(View.GONE);
        } else {
            txtActiveFolder.setVisibility(View.VISIBLE);
            txtActiveFolder.setText("Showing: " + formatShortBreadcrumb(activeFolderPath));
        }
    }

    private void applySelectedFolder(String folderPath) {
        if (folderPath == null || folderPath.trim().isEmpty()) return;
        activeFolderPath = folderPath;
        customDirs.clear();
        customDirs.add(folderPath);
        updateActiveFolderBanner();
        loadFolderChips();
        refreshFiles();
        Toast.makeText(this, "Folder: " + StorageHelper.shortDisplayName(folderPath), Toast.LENGTH_SHORT).show();
    }

    private void dismissActiveFolderDialog() {
        if (activeFolderDialog != null && activeFolderDialog.isShowing()) {
            try {
                activeFolderDialog.dismiss();
            } catch (Exception ignored) {
            }
        }
        activeFolderDialog = null;
    }

    public void showFolderBrowserDialog(String startDir) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_folder_browser, null);
        MaterialButton btnUp = view.findViewById(R.id.btnFolderUp);
        TextView txtBreadcrumb = view.findViewById(R.id.txtFolderBreadcrumb);
        HorizontalScrollView scrollBreadcrumb = view.findViewById(R.id.scrollBreadcrumb);
        LinearLayout breadcrumbContainer = view.findViewById(R.id.breadcrumbContainer);
        RecyclerView recyclerFolders = view.findViewById(R.id.recyclerFolders);
        TextView txtFolderEmpty = view.findViewById(R.id.txtFolderEmpty);
        MaterialButton btnSystemPicker = view.findViewById(R.id.btnSystemPicker);
        MaterialButton btnUseThisFolder = view.findViewById(R.id.btnUseThisFolder);

        if (txtFolderEmpty != null) {
            txtFolderEmpty.setText("No folders or videos here.");
        }

        if (scrollBreadcrumb != null && breadcrumbContainer != null) {
            if (txtBreadcrumb != null) txtBreadcrumb.setVisibility(View.GONE);
            scrollBreadcrumb.setVisibility(View.VISIBLE);
        }

        String initial = (startDir != null && !startDir.trim().isEmpty())
                ? startDir : StorageHelper.DOWNLOAD_ROOT;
        File initFile = new File(initial);
        if (!initFile.exists() || !initFile.isDirectory()) {
            initial = StorageHelper.STORAGE_ROOT;
        }
        final String[] currentDir = new String[]{StorageHelper.normalizePath(initial)};
        final List<BrowserEntry> browserItems = new ArrayList<>();
        final Map<String, List<BrowserEntry>> browserCache = new HashMap<>();
        final AtomicInteger loadGeneration = new AtomicInteger(0);
        final ExecutorService dialogExecutor = Executors.newSingleThreadExecutor();
        final AlertDialog[] dialogHolder = new AlertDialog[1];

        if (recyclerFolders != null) {
            recyclerFolders.setLayoutManager(new LinearLayoutManager(this));
        }
        FolderBrowserAdapter[] adapterHolder = new FolderBrowserAdapter[1];

        Runnable updateEmptyVisibility = () -> {
            boolean empty = browserItems.isEmpty();
            if (txtFolderEmpty != null) {
                txtFolderEmpty.setText("No folders or videos here.");
                txtFolderEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
            }
            if (recyclerFolders != null) {
                recyclerFolders.setVisibility(empty ? View.GONE : View.VISIBLE);
            }
        };

        Runnable[] loadDirHolder = new Runnable[1];
        loadDirHolder[0] = () -> {
            final String targetDir = currentDir[0];
            final int gen = loadGeneration.incrementAndGet();

            if (scrollBreadcrumb != null && breadcrumbContainer != null) {
                renderClickableBreadcrumbs(scrollBreadcrumb, breadcrumbContainer, targetDir, path -> {
                    if (path != null && !path.equals(currentDir[0])) {
                        currentDir[0] = path;
                        loadDirHolder[0].run();
                    }
                });
            } else if (txtBreadcrumb != null) {
                txtBreadcrumb.setText(formatShortBreadcrumb(targetDir));
            }

            String parent = StorageHelper.getParentFolder(targetDir);
            boolean canGoUp = parent != null
                    && !parent.equals(targetDir)
                    && !StorageHelper.STORAGE_ROOT.equals(targetDir);
            if (btnUp != null) {
                btnUp.setEnabled(canGoUp);
            }

            List<BrowserEntry> cached = browserCache.get(targetDir);
            if (cached != null) {
                browserItems.clear();
                browserItems.addAll(cached);
                if (adapterHolder[0] != null) adapterHolder[0].notifyDataSetChanged();
                updateEmptyVisibility.run();
                return;
            }

            List<StorageHelper.FolderInfo> fastFolders = StorageHelper.listChildDirsFast(targetDir);
            List<File> directVideos = StorageHelper.listDirectVideos(targetDir);
            List<BrowserEntry> fastEntries = new ArrayList<>(fastFolders.size() + directVideos.size());
            for (StorageHelper.FolderInfo info : fastFolders) {
                fastEntries.add(BrowserEntry.ofFolder(info));
            }
            for (File vf : directVideos) {
                fastEntries.add(BrowserEntry.ofVideo(vf));
            }

            browserItems.clear();
            browserItems.addAll(fastEntries);
            if (adapterHolder[0] != null) adapterHolder[0].notifyDataSetChanged();
            updateEmptyVisibility.run();

            if (fastFolders.isEmpty() || dialogExecutor.isShutdown()) {
                browserCache.put(targetDir, new ArrayList<>(fastEntries));
                return;
            }

            final List<StorageHelper.FolderInfo> folderSnapshot = new ArrayList<>(fastFolders);
            final List<File> videoSnapshot = new ArrayList<>(directVideos);
            dialogExecutor.execute(() -> {
                List<BrowserEntry> counted = new ArrayList<>(folderSnapshot.size() + videoSnapshot.size());
                for (StorageHelper.FolderInfo info : folderSnapshot) {
                    if (loadGeneration.get() != gen || dialogExecutor.isShutdown()) return;
                    int count = StorageHelper.countDirectVideos(info.path);
                    counted.add(BrowserEntry.ofFolder(new StorageHelper.FolderInfo(info.name, info.path, count)));
                }
                for (File vf : videoSnapshot) {
                    counted.add(BrowserEntry.ofVideo(vf));
                }
                if (loadGeneration.get() != gen) return;
                final List<BrowserEntry> finalCounted = counted;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    browserCache.put(targetDir, finalCounted);
                    if (loadGeneration.get() != gen) return;
                    browserItems.clear();
                    browserItems.addAll(finalCounted);
                    if (adapterHolder[0] != null) adapterHolder[0].notifyDataSetChanged();
                    updateEmptyVisibility.run();
                });
            });
        };

        adapterHolder[0] = new FolderBrowserAdapter(
                browserItems,
                folder -> {
                    if (folder != null && folder.path != null && !folder.path.isEmpty()) {
                        currentDir[0] = StorageHelper.normalizePath(folder.path);
                        loadDirHolder[0].run();
                    }
                },
                videoFile -> {
                    if (videoFile != null && videoFile.exists() && videoFile.isFile()) {
                        if (dialogHolder[0] != null && dialogHolder[0].isShowing()) {
                            dialogHolder[0].dismiss();
                        } else {
                            dismissActiveFolderDialog();
                        }
                        openRemuxActivity(videoFile.getAbsolutePath());
                    }
                }
        );
        if (recyclerFolders != null) {
            recyclerFolders.setAdapter(adapterHolder[0]);
        }

        if (btnUp != null) {
            btnUp.setOnClickListener(v -> {
                String parent = StorageHelper.getParentFolder(currentDir[0]);
                if (parent != null && !parent.equals(currentDir[0])) {
                    currentDir[0] = parent;
                    loadDirHolder[0].run();
                }
            });
        }

        if (btnSystemPicker != null) {
            btnSystemPicker.setOnClickListener(v -> {
                try {
                    openDocumentLauncher.launch(new String[]{"video/*", "application/octet-stream", "*/*"});
                } catch (Exception e) {
                    Toast.makeText(this,
                            "System picker unavailable. Use the in-app folder browser.",
                            Toast.LENGTH_SHORT).show();
                }
            });
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("Browse Folders")
                .setView(view)
                .setNegativeButton(R.string.action_close, null)
                .create();
        dialogHolder[0] = dialog;

        if (btnUseThisFolder != null) {
            btnUseThisFolder.setOnClickListener(v -> {
                applySelectedFolder(currentDir[0]);
                dialog.dismiss();
            });
        }

        dialog.setOnDismissListener(d -> {
            loadGeneration.incrementAndGet();
            dialogExecutor.shutdownNow();
            if (activeFolderDialog == dialog) activeFolderDialog = null;
        });

        activeFolderDialog = dialog;
        loadDirHolder[0].run();
        dialog.show();
    }

    private interface OnBreadcrumbClick {
        void onJump(String path);
    }

    private void renderClickableBreadcrumbs(
            HorizontalScrollView scrollView,
            LinearLayout container,
            String dirPath,
            OnBreadcrumbClick listener
    ) {
        container.removeAllViews();
        List<String[]> segments = new ArrayList<>();
        String normalized = StorageHelper.normalizePath(dirPath);
        if (normalized.isEmpty() || StorageHelper.STORAGE_ROOT.equals(normalized)) {
            segments.add(new String[]{"Storage", StorageHelper.STORAGE_ROOT});
        } else if (normalized.startsWith(StorageHelper.STORAGE_ROOT + "/")) {
            segments.add(new String[]{"Storage", StorageHelper.STORAGE_ROOT});
            String rel = normalized.substring(StorageHelper.STORAGE_ROOT.length() + 1);
            String[] parts = rel.split("/");
            StringBuilder acc = new StringBuilder(StorageHelper.STORAGE_ROOT);
            for (String part : parts) {
                if (part == null || part.isEmpty()) continue;
                acc.append('/').append(part);
                segments.add(new String[]{part, acc.toString()});
            }
        } else {
            segments.add(new String[]{StorageHelper.shortDisplayName(normalized), normalized});
        }

        TypedValue ripple = new TypedValue();
        boolean hasRipple = getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);

        for (int i = 0; i < segments.size(); i++) {
            if (i > 0) {
                TextView sep = new TextView(this);
                sep.setText("›");
                sep.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                sep.setPadding(dp(this, 2), 0, dp(this, 2), 0);
                sep.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                container.addView(sep);
            }

            final String segLabel = segments.get(i)[0];
            final String segPath = segments.get(i)[1];
            final boolean isLast = (i == segments.size() - 1);

            TextView tv = new TextView(this);
            tv.setText(segLabel);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setSingleLine(true);
            tv.setPadding(dp(this, 6), dp(this, 4), dp(this, 6), dp(this, 4));
            tv.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (isLast) {
                tv.setTypeface(null, Typeface.BOLD);
            } else {
                tv.setClickable(true);
                tv.setFocusable(true);
                if (hasRipple) {
                    tv.setBackgroundResource(ripple.resourceId);
                }
                tv.setOnClickListener(v -> listener.onJump(segPath));
            }
            container.addView(tv);
        }

        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_RIGHT));
    }

    public static String formatShortBreadcrumb(String dirPath) {
        if (dirPath == null || dirPath.trim().isEmpty()) return "Storage";
        String normalized = dirPath.endsWith("/") && dirPath.length() > 1
                ? dirPath.substring(0, dirPath.length() - 1)
                : dirPath;
        if (StorageHelper.STORAGE_ROOT.equals(normalized)) {
            return "Storage";
        }
        if (normalized.startsWith(StorageHelper.STORAGE_ROOT + "/")) {
            String rel = normalized.substring(StorageHelper.STORAGE_ROOT.length() + 1);
            String[] parts = rel.split("/");
            StringBuilder sb = new StringBuilder("Storage");
            for (String part : parts) {
                if (part != null && !part.isEmpty()) {
                    sb.append(" › ").append(part);
                }
            }
            return sb.toString();
        }
        return StorageHelper.shortDisplayName(normalized);
    }

    private void refreshFiles() {
        if (executor == null || executor.isShutdown()) return;
        final List<String> dirsSnapshot = new ArrayList<>(customDirs);
        final int gen = refreshGeneration.incrementAndGet();
        executor.execute(() -> {
            List<ToolModels.FileItem> scanned = StorageHelper.listFilesRecursive(
                    StorageHelper.VIDEO_EXTS, dirsSnapshot, 4);
            if (scanned == null) scanned = Collections.emptyList();
            final List<ToolModels.FileItem> finalScanned = scanned;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (refreshGeneration.get() != gen) return;
                allFiles.clear();
                allFiles.addAll(finalScanned);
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
            if (item == null || item.name == null) continue;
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
        updateEmptyStateViews();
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
                    : (state.outputPath != null ? StorageHelper.shortDisplayName(state.outputPath) : "");
            txtJobMessage.setText(msg);
        }
    }

    private void showLogDialog(ToolModels.JobState state) {
        if (state == null) return;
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

        btnStorage.setOnClickListener(v -> launchAllFilesAccessSettings());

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
                    loadFolderChips();
                    refreshFiles();
                })
                .setNegativeButton(R.string.action_skip, (d, w) -> PrefsAndGuide.setOnboardingDone(this, true))
                .show();
    }

    private void showGuideDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_guide, null);
        MaterialButton btnGuideGrant = view.findViewById(R.id.btnGuideGrantAllFiles);
        MaterialSwitch switchFlush = view.findViewById(R.id.switchFlushOnClose);
        TextView txtGuide = view.findViewById(R.id.txtGuideContent);
        MaterialButton btnTest = view.findViewById(R.id.btnTestBinaries);
        TextView txtOut = view.findViewById(R.id.txtBinaryTestOutput);

        if (btnGuideGrant != null) {
            btnGuideGrant.setVisibility(hasAllFilesAccess() ? View.GONE : View.VISIBLE);
            btnGuideGrant.setOnClickListener(v -> launchAllFilesAccessSettings());
        }

        if (switchFlush != null) {
            switchFlush.setText(PrefsAndGuide.LABEL_FLUSH_ON_CLOSE);
            switchFlush.setChecked(PrefsAndGuide.isFlushOnClose(this));
            switchFlush.setOnCheckedChangeListener((buttonView, isChecked) ->
                    PrefsAndGuide.setFlushOnClose(this, isChecked));
        }

        txtGuide.setText(PrefsAndGuide.buildGuideText());

        btnTest.setOnClickListener(v -> {
            txtOut.setText("Running --version checks…");
            if (executor == null || executor.isShutdown()) return;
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
                .setTitle("Guide & Settings")
                .setView(view)
                .setNeutralButton("Permissions", (d, w) -> showWelcomeDialog())
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    private void showHistoryDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_history, null);
        TextView txtBody = view.findViewById(R.id.txtHistoryBody);
        List<ToolModels.HistoryEntry> list = PrefsAndGuide.getHistory(this);
        if (list == null || list.isEmpty()) {
            txtBody.setText("No jobs yet.");
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            StringBuilder sb = new StringBuilder();
            for (ToolModels.HistoryEntry h : list) {
                if (h == null) continue;
                sb.append('[').append(h.status).append("] ")
                        .append(fmt.format(new Date(h.timestamp))).append('\n')
                        .append(h.action).append('\n');
                if (h.outputPath != null && !h.outputPath.isEmpty()) {
                    sb.append(StorageHelper.shortDisplayName(h.outputPath)).append('\n');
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
                if (executor == null || executor.isShutdown()) return;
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
                .setTitle("Merge Videos")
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
            String outDir = StorageHelper.resolveOutputDir(StorageHelper.OUTPUT_DEFAULT_DIR, selected.get(0).path);
            if (outDir == null || outDir.trim().isEmpty()) {
                outDir = StorageHelper.OUTPUT_DEFAULT_DIR;
            }
            StorageHelper.ensureDir(outDir);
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
            boolean flushOnClose = PrefsAndGuide.isFlushOnClose(this);
            ArrayList<String> cmd = new ArrayList<>(
                    CommandBuilder.buildMergeCommand(this, paths, outPath, flushOnClose));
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
        dismissActiveFolderDialog();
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

    private static int dp(Context ctx, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }

    private static final class BrowserEntry {
        final boolean isFolder;
        final StorageHelper.FolderInfo folder;
        final File videoFile;

        private BrowserEntry(boolean isFolder, StorageHelper.FolderInfo folder, File videoFile) {
            this.isFolder = isFolder;
            this.folder = folder;
            this.videoFile = videoFile;
        }

        static BrowserEntry ofFolder(StorageHelper.FolderInfo folder) {
            return new BrowserEntry(true, folder, null);
        }

        static BrowserEntry ofVideo(File videoFile) {
            return new BrowserEntry(false, null, videoFile);
        }
    }

    private static class FileAdapter extends RecyclerView.Adapter<FileAdapter.VH> {
        interface OnFileClick { void onClick(ToolModels.FileItem item); }
        private final List<ToolModels.FileItem> items;
        private final OnFileClick listener;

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
            String ext = item.ext != null ? item.ext : "";
            String extLabel = ext.replace(".", "").toUpperCase(Locale.US);
            h.badge.setText(extLabel.isEmpty() ? "VID" : extLabel);
            int colorRes = ".mp4".equalsIgnoreCase(ext) ? R.color.badge_mp4
                    : (".webm".equalsIgnoreCase(ext) ? R.color.badge_webm : R.color.badge_mkv);
            h.cardBadge.setCardBackgroundColor(ContextCompat.getColor(h.itemView.getContext(), colorRes));
            h.name.setText(item.name);
            h.sizePill.setText(StorageHelper.formatSize(item.sizeBytes));

            String folderLabel = item.parentName;
            if (item.path != null && !item.path.isEmpty()) {
                File parent = new File(item.path).getParentFile();
                if (parent != null) {
                    folderLabel = StorageHelper.shortDisplayName(parent.getAbsolutePath());
                }
            }
            h.folderPill.setText(folderLabel != null && !folderLabel.isEmpty() ? folderLabel : "Storage");
            h.itemView.setOnClickListener(v -> listener.onClick(item));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final MaterialCardView cardBadge;
            final TextView badge;
            final TextView name;
            final TextView sizePill;
            final TextView folderPill;

            VH(@NonNull View v) {
                super(v);
                cardBadge = v.findViewById(R.id.cardContainerBadge);
                badge = v.findViewById(R.id.txtContainerBadge);
                name = v.findViewById(R.id.txtItemName);
                sizePill = v.findViewById(R.id.txtSizePill);
                folderPill = v.findViewById(R.id.txtFolderPill);
            }
        }
    }

    private static class FolderBrowserAdapter extends RecyclerView.Adapter<FolderBrowserAdapter.VH> {
        interface OnFolderClick { void onFolderClick(StorageHelper.FolderInfo folder); }
        interface OnVideoClick { void onVideoClick(File videoFile); }
        private final List<BrowserEntry> items;
        private final OnFolderClick folderListener;
        private final OnVideoClick videoListener;

        FolderBrowserAdapter(List<BrowserEntry> items, OnFolderClick folderListener, OnVideoClick videoListener) {
            this.items = items;
            this.folderListener = folderListener;
            this.videoListener = videoListener;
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
            return new VH(card, icon, title, badge, pillBg);
        }

        @Override
        public void onBindViewHolder(@NonNull VH h, int position) {
            BrowserEntry entry = items.get(position);
            Context ctx = h.itemView.getContext();
            if (entry != null && entry.isFolder && entry.folder != null) {
                StorageHelper.FolderInfo info = entry.folder;
                h.icon.setImageResource(android.R.drawable.ic_menu_agenda);
                String label = (info.name != null && !info.name.isEmpty())
                        ? info.name
                        : StorageHelper.shortDisplayName(info.path);
                h.title.setText(label);
                h.badgeBg.setColor(ContextCompat.getColor(ctx, R.color.badge_mkv));
                if (info.videoCount < 0) {
                    h.badge.setVisibility(View.VISIBLE);
                    h.badge.setText("…");
                } else if (info.videoCount > 0) {
                    h.badge.setVisibility(View.VISIBLE);
                    h.badge.setText(info.videoCount == 1 ? "1 video" : info.videoCount + " videos");
                } else {
                    h.badge.setVisibility(View.GONE);
                }
                h.itemView.setOnClickListener(v -> {
                    if (folderListener != null) folderListener.onFolderClick(info);
                });
            } else if (entry != null && entry.videoFile != null) {
                File vf = entry.videoFile;
                h.icon.setImageResource(android.R.drawable.ic_media_play);
                String fileName = vf.getName();
                h.title.setText(fileName != null && !fileName.isEmpty() ? fileName : vf.getAbsolutePath());
                String ext = StorageHelper.getExtension(fileName);
                int colorRes = ".mp4".equalsIgnoreCase(ext) ? R.color.badge_mp4
                        : (".webm".equalsIgnoreCase(ext) ? R.color.badge_webm : R.color.badge_mkv);
                h.badgeBg.setColor(ContextCompat.getColor(ctx, colorRes));
                h.badge.setVisibility(View.VISIBLE);
                h.badge.setText(StorageHelper.formatSize(vf.length()));
                h.itemView.setOnClickListener(v -> {
                    if (videoListener != null) videoListener.onVideoClick(vf);
                });
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static class VH extends RecyclerView.ViewHolder {
            final ImageView icon;
            final TextView title;
            final TextView badge;
            final GradientDrawable badgeBg;

            VH(@NonNull View itemView, ImageView icon, TextView title, TextView badge, GradientDrawable badgeBg) {
                super(itemView);
                this.icon = icon;
                this.title = title;
                this.badge = badge;
                this.badgeBg = badgeBg;
            }
        }
    }
}
