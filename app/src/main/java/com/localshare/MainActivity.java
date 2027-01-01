package com.localshare;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.format.Formatter;
import android.transition.TransitionManager;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.documentfile.provider.DocumentFile;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.switchmaterial.SwitchMaterial;
import com.google.android.material.textfield.TextInputLayout;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.journeyapps.barcodescanner.BarcodeEncoder;
import com.localshare.domain.model.AccessRequest;
import com.localshare.domain.model.SharedResource;
import com.localshare.domain.model.User;
import com.localshare.domain.service.AccessControlService;
import com.localshare.domain.service.AuthService;
import com.localshare.ftp.FtpServerManager;
import com.localshare.notification.AccessRequestApprovalHelper;
import com.localshare.notification.AccessRequestNotifier;
import com.localshare.persistence.AccessRequestDao;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SessionDao;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.persistence.UserDao;
import com.localshare.server.ServerRuntime;
import com.localshare.server.controller.AdminFileSystemController;
import com.localshare.service.FileShareService;
import com.localshare.storage.SafStorageGateway;
import com.localshare.ui.AccessDialogs;
import com.localshare.ui.AccessRequestAdapter;
import com.localshare.ui.AccountDialog;
import com.localshare.ui.DailyDownloadsChartView;
import com.localshare.ui.LogAdapter;
import com.localshare.ui.SharedResourceAdapter;
import com.localshare.util.AppPreferences;
import com.localshare.util.NetworkUtil;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements AccessRequestNotifier.OnAccessRequestsChangeListener {
    private static final String TAG = "MainActivity";
    private static final long POLL_MS = 1500;
    private static final int[] TABS = {R.id.tabHome, R.id.tabShared, R.id.tabLogs, R.id.tabSettings};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Folders opened in the Shared tab, innermost first. */
    private final Deque<SharedResource> openFolders = new ArrayDeque<>();
    private final LogAdapter logAdapter = new LogAdapter();

    private DbHelper db;
    private SharedResourceDao resources;
    private SharedResourceAdapter sharedAdapter;
    private AccessRequestAdapter requestAdapter;
    private BottomNavigationView bottomNav;
    private String shownQrUrl;
    private String shownRequests = "";

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            refreshHome();
            handler.postDelayed(this, POLL_MS);
        }
    };

    private final OnBackPressedCallback leaveFolder = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            closeFolder();
        }
    };

    private final ServerRuntime.LogListener logListener = new ServerRuntime.LogListener() {
        @Override
        public void onNewLog(ServerRuntime.LogEntry entry) {
            logAdapter.addEntry(entry);
            show(R.id.tvNoLogs, false);
        }

        @Override
        public void onLogsCleared() {
            refreshLogs();
        }
    };

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            renderServer();
            renderFtp();
            String error = intent.getStringExtra("error");
            if (error != null) setText(R.id.tvStatusHint, error);
        }
    };

    private final ActivityResultLauncher<Intent> pickFolder = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> onPicked(result.getResultCode(), result.getData(), true));
    private final ActivityResultLauncher<Intent> pickFile = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> onPicked(result.getResultCode(), result.getData(), false));

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!IntroActivity.wasShown(this)) {
            startActivity(new Intent(this, IntroActivity.class));
            finish();
            return;
        }
        setContentView(R.layout.activity_main);
        db = DbHelper.get(this);
        resources = new SharedResourceDao(db);

        AccessRequestNotifier.createNotificationChannel(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
        }

        setupNavigation();
        setupHome();
        setupShared();
        setupLogs();
        setupSettings();

        IntentFilter filter = new IntentFilter(FileShareService.BROADCAST_STATUS);
        filter.addAction(FtpServerManager.BROADCAST_FTP_STATUS);
        ContextCompat.registerReceiver(this, statusReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        ServerRuntime.getInstance().addLogListener(logListener);
        getOnBackPressedDispatcher().addCallback(this, leaveFolder);
    }

    // --- Helpers -----------------------------------------------------------------------------

    private void setText(int id, CharSequence text) {
        TextView view = findViewById(id);
        // Rewriting identical text would make screen readers repeat live regions.
        if (!text.toString().contentEquals(view.getText())) view.setText(text);
    }

    private void show(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void onClick(int id, Runnable action) {
        findViewById(id).setOnClickListener(v -> action.run());
    }

    private void message(String text) {
        Snackbar.make(bottomNav, text, Snackbar.LENGTH_LONG).setAnchorView(bottomNav).show();
    }

    private void onUi(Runnable action) {
        runOnUiThread(() -> {
            if (!isDestroyed()) action.run();
        });
    }

    private void copy(int id, String label) {
        CharSequence text = ((TextView) findViewById(id)).getText();
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(label, text));
        message(label + " copied");
    }

    private static String count(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    // --- Navigation --------------------------------------------------------------------------

    private void setupNavigation() {
        bottomNav = findViewById(R.id.bottomNav);
        bottomNav.setOnItemSelectedListener(item -> {
            int id = item.getItemId();
            showTab(id);
            if (id == R.id.nav_home) refreshHome();
            else if (id == R.id.nav_shared) refreshShared();
            else if (id == R.id.nav_logs) refreshLogs();
            else refreshSettings();
            return true;
        });
        // The menu restores its own selection after rotation, but not which panel is visible.
        bottomNav.post(() -> showTab(bottomNav.getSelectedItemId()));
    }

    private void showTab(int navId) {
        int[] navIds = {R.id.nav_home, R.id.nav_shared, R.id.nav_logs, R.id.nav_settings};
        for (int i = 0; i < TABS.length; i++) show(TABS[i], navIds[i] == navId);
        leaveFolder.setEnabled(navId == R.id.nav_shared && !openFolders.isEmpty());
    }

    // --- Home --------------------------------------------------------------------------------

    private void setupHome() {
        onClick(R.id.btnStart, () -> {
            findViewById(R.id.btnStart).setEnabled(false);
            startForegroundService(new Intent(this, FileShareService.class).setAction(FileShareService.ACTION_START));
        });
        onClick(R.id.btnStop, () -> stopService(new Intent(this, FileShareService.class)));
        onClick(R.id.btnCopyUrl, () -> copy(R.id.tvUrl, "Sharing address"));
        onClick(R.id.btnCopyFtpUrl, () -> copy(R.id.tvFtpUrl, "FTP address"));
        onClick(R.id.btnShareUrl, () -> startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ((TextView) findViewById(R.id.tvUrl)).getText().toString()), null)));
        onClick(R.id.ivQr, this::enlargeQr);
        onClick(R.id.rowSharedFiles, () -> bottomNav.setSelectedItemId(R.id.nav_shared));
        onClick(R.id.rowPeople, () -> startActivity(new Intent(this, UserListActivity.class)));
        onClick(R.id.btnStartFtp, () -> io.execute(() -> {
            try {
                FtpServerManager.getInstance().start(this);
            } catch (IOException e) {
                Log.w(TAG, "FTP failed to start", e);
                onUi(() -> message("FTP couldn’t start. Port " + AppPreferences.getFtpPort(this) + " may be in use; choose another in Settings."));
            }
        }));
        onClick(R.id.btnStopFtp, () -> io.execute(() -> FtpServerManager.getInstance().stop(this)));

        requestAdapter = new AccessRequestAdapter(new AccessRequestAdapter.Listener() {
            @Override
            public void onApprove(AccessRequest request) {
                decide(request, true);
            }

            @Override
            public void onReject(AccessRequest request) {
                decide(request, false);
            }
        });
        RecyclerView rvRequests = findViewById(R.id.rvRequests);
        rvRequests.setLayoutManager(new LinearLayoutManager(this));
        rvRequests.setAdapter(requestAdapter);
    }

    private void decide(AccessRequest request, boolean approve) {
        io.execute(() -> {
            boolean ok = approve ? AccessRequestApprovalHelper.approve(this, request.userId, request.username)
                    : AccessRequestApprovalHelper.reject(this, request.userId, request.username);
            if (ok) ServerRuntime.getInstance().log(approve ? "APPROVED" : "DENIED", (approve ? "Approved " : "Declined ") + request.username, null);
            onUi(() -> message(ok ? request.username + (approve ? " can now open your shared files" : " was declined") : "That didn’t work. Try again."));
        });
    }

    private void renderServer() {
        boolean running = FileShareService.isRunning();
        String ip = NetworkUtil.getLocalIpv4();
        boolean wasRunning = findViewById(R.id.btnStop).getVisibility() == View.VISIBLE;
        if (running != wasRunning) TransitionManager.beginDelayedTransition((ViewGroup) findViewById(R.id.serverCard));

        setText(R.id.tvStatus, running ? "Sharing is on" : "Sharing is off");
        setText(R.id.tvStatusHint, ip == null ? "This phone isn’t on a network. Connect to Wi-Fi or turn on a hotspot."
                : running ? "Anyone on this network can open the address and ask for access." : "Start sharing to get an address and QR code for people on your network.");
        setText(R.id.tvTopStatusBadge, running ? "Online" : "Offline");
        findViewById(R.id.dotStatus).setBackgroundTintList(ColorStateList.valueOf(getColor(running ? R.color.success : R.color.text_muted)));
        show(R.id.btnStart, !running);
        findViewById(R.id.btnStart).setEnabled(true);
        show(R.id.btnStop, running);
        show(R.id.groupAddress, running && ip != null);
        if (running && ip != null) {
            String url = "http://" + ip + ":" + FileShareService.getRunningPort() + "/";
            setText(R.id.tvUrl, url);
            if (!url.equals(shownQrUrl)) {
                ((ImageView) findViewById(R.id.ivQr)).setImageBitmap(createQr(url));
                shownQrUrl = url;
            }
        }
    }

    private static Bitmap createQr(String url) {
        try {
            return new BarcodeEncoder().encodeBitmap(url, BarcodeFormat.QR_CODE, 512, 512);
        } catch (WriterException e) {
            throw new IllegalStateException(e);
        }
    }

    private void enlargeQr() {
        ImageView large = new ImageView(this);
        large.setImageDrawable(((ImageView) findViewById(R.id.ivQr)).getDrawable());
        large.setAdjustViewBounds(true);
        large.setBackgroundColor(getColor(R.color.white));
        large.setContentDescription("QR code for " + shownQrUrl);
        new MaterialAlertDialogBuilder(this).setTitle("Scan to open").setView(large).setPositiveButton("Close", null).show();
    }

    private void renderFtp() {
        FtpServerManager ftp = FtpServerManager.getInstance();
        boolean running = ftp.isRunning();
        setText(R.id.tvFtpStatus, !running ? "Off. For file managers and FTP apps." : ftp.isSecure() ? "On, encryption required" : "On, not encrypted");
        setText(R.id.tvFtpUrl, ftp.getFtpUrl(this));
        show(R.id.rowFtpUrl, running);
        show(R.id.btnStartFtp, !running);
        show(R.id.btnStopFtp, running);
    }

    private void refreshHome() {
        renderServer();
        renderFtp();
        ServerRuntime runtime = ServerRuntime.getInstance();
        setText(R.id.tvStatDevices, String.valueOf(runtime.getActiveDevicesCount()));
        setText(R.id.tvStatLoad, runtime.getServerLoadPercent() + "%");
        setText(R.id.tvStatRate, Formatter.formatShortFileSize(this, (long) runtime.getCurrentServingRate()) + "/s");
        setText(R.id.tvStatRequests, String.valueOf(runtime.getTotalRequests()));
        io.execute(() -> {
            List<AccessRequest> pending = new AccessRequestDao(db).listPending();
            List<ServerRuntime.DayStat> week = runtime.getWeeklyStats(this);
            int shared = resources.listRoots().size();
            int people = new UserDao(db).listAll().size();
            StatFs storage = new StatFs(Environment.getDataDirectory().getPath());
            onUi(() -> renderHomeData(pending, week, shared, people, storage));
        });
    }

    private void renderHomeData(List<AccessRequest> pending, List<ServerRuntime.DayStat> week, int shared, int people, StatFs storage) {
        StringBuilder key = new StringBuilder();
        for (AccessRequest request : pending) key.append(request.id).append(request.createdAt / 60000).append(',');
        // Rebinding on every poll would steal focus from the buttons.
        if (!key.toString().equals(shownRequests)) {
            shownRequests = key.toString();
            requestAdapter.setItems(pending);
        }
        show(R.id.tvNoRequests, pending.isEmpty());

        int downloads = 0;
        long bytes = 0;
        for (ServerRuntime.DayStat day : week) {
            downloads += day.downloadCount;
            bytes += day.totalBytes;
        }
        ((DailyDownloadsChartView) findViewById(R.id.chartWeeklyDownloads)).setStats(week);
        setText(R.id.tvWeeklyTotalBadge, downloads == 0 ? "None yet" : count(downloads, "file") + ", " + Formatter.formatShortFileSize(this, bytes));

        setText(R.id.tvSharedSummary, shared == 0 ? "Nothing shared yet" : count(shared, "item") + " shared");
        setText(R.id.tvPeopleSummary, people == 0 ? "No accounts yet" : count(people, "account") + (pending.isEmpty() ? "" : ", " + pending.size() + " waiting"));
        setText(R.id.tvStorage, Formatter.formatShortFileSize(this, storage.getAvailableBytes()) + " free of "
                + Formatter.formatShortFileSize(this, storage.getTotalBytes()) + " on this phone");
        ((LinearProgressIndicator) findViewById(R.id.progressStorage)).setProgress((int) (100 - storage.getAvailableBytes() * 100 / storage.getTotalBytes()));
    }

    // --- Shared files ------------------------------------------------------------------------

    private void setupShared() {
        sharedAdapter = new SharedResourceAdapter(new SharedResourceAdapter.Listener() {
            @Override
            public void onItemClick(SharedResource resource, View anchor) {
                if (!resource.isFolder) {
                    onMenu(resource, anchor);
                    return;
                }
                openFolders.push(resource);
                refreshShared();
            }

            @Override
            public void onMenu(SharedResource resource, View anchor) {
                PopupMenu menu = new PopupMenu(MainActivity.this, anchor);
                menu.getMenu().add("Who can open this").setOnMenuItemClickListener(item -> {
                    AccessDialogs.forResource(MainActivity.this, resource);
                    return true;
                });
                menu.getMenu().add("Stop sharing").setOnMenuItemClickListener(item -> {
                    confirmStopSharing(resource);
                    return true;
                });
                menu.show();
            }
        });
        RecyclerView rvShared = findViewById(R.id.rvSharedTab);
        rvShared.setLayoutManager(new LinearLayoutManager(this));
        rvShared.setAdapter(sharedAdapter);
        onClick(R.id.btnBackShared, this::closeFolder);
        onClick(R.id.btnSharedAddFolder, () -> pickFolder.launch(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)));
        onClick(R.id.btnSharedAddFile, () -> pickFile.launch(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")));
    }

    private void closeFolder() {
        openFolders.poll();
        refreshShared();
    }

    private void refreshShared() {
        SharedResource folder = openFolders.peek();
        leaveFolder.setEnabled(folder != null && bottomNav.getSelectedItemId() == R.id.nav_shared);
        show(R.id.btnBackShared, folder != null);
        show(R.id.rowShareActions, folder == null);
        setText(R.id.tvSharedTitle, folder == null ? "Shared files" : folder.displayName);
        show(R.id.progressShared, true);
        show(R.id.layoutEmptyShared, false);
        io.execute(() -> {
            List<SharedResource> items = new ArrayList<>();
            String empty = folder == null ? "Nothing is shared yet. Share a folder or file to make it available to people you approve." : "This folder is empty.";
            try {
                items = folder == null ? resources.listRoots() : listFolder(folder);
            } catch (IOException e) {
                Log.w(TAG, "Folder unavailable", e);
                empty = "This folder can’t be opened. It may have been moved or deleted.";
            }
            List<SharedResource> loaded = items;
            String emptyText = empty;
            onUi(() -> {
                if (folder != openFolders.peek()) return;
                sharedAdapter.setItems(loaded);
                show(R.id.progressShared, false);
                show(R.id.layoutEmptyShared, loaded.isEmpty());
                setText(R.id.layoutEmptyShared, emptyText);
                setText(R.id.tvSharedPath, (folder == null ? "" : folderPath() + " · ") + count(loaded.size(), "item"));
            });
        });
    }

    private String folderPath() {
        StringBuilder path = new StringBuilder("Shared files");
        for (Iterator<SharedResource> it = openFolders.descendingIterator(); it.hasNext(); ) path.append(" › ").append(it.next().displayName);
        return path.toString();
    }

    private List<SharedResource> listFolder(SharedResource folder) throws IOException {
        List<SharedResource> items = new ArrayList<>();
        for (SafStorageGateway.ChildItem child : new SafStorageGateway(this, db).listChildren(folder.opaqueId)) {
            SharedResource item = new SharedResource();
            item.opaqueId = child.opaqueId;
            item.displayName = child.displayName;
            item.isFolder = child.isFolder;
            item.size = child.size;
            item.addedAt = child.lastModified;
            item.parentOpaqueId = folder.opaqueId;
            items.add(item);
        }
        return items;
    }

    private void confirmStopSharing(SharedResource resource) {
        new MaterialAlertDialogBuilder(this)
                .setTitle("Stop sharing “" + resource.displayName + "”?")
                .setMessage("People lose access right away. The " + (resource.isFolder ? "folder" : "file") + " stays on your phone.")
                .setPositiveButton("Stop sharing", (d, w) -> io.execute(() -> {
                    if (resource.parentOpaqueId == null) {
                        resources.delete(resource.opaqueId);
                    } else {
                        Uri uri = new SafStorageGateway(this, db).resolveUri(resource.opaqueId);
                        resources.excludeResource(resource.opaqueId, uri == null ? null : uri.toString());
                    }
                    onUi(() -> {
                        message("Stopped sharing " + resource.displayName);
                        refreshShared();
                    });
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void onPicked(int resultCode, Intent data, boolean isFolder) {
        Uri uri = data == null ? null : data.getData();
        if (resultCode != RESULT_OK || uri == null) return;
        boolean canWrite = (data.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0;
        int granted = canWrite ? Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION : Intent.FLAG_GRANT_READ_URI_PERMISSION;
        io.execute(() -> {
            try {
                getContentResolver().takePersistableUriPermission(uri, granted);
            } catch (SecurityException e) {
                Log.w(TAG, "Provider does not allow lasting access", e);
                onUi(() -> message("That location can’t be shared. Choose something stored on this phone."));
                return;
            }
            DocumentFile document = isFolder ? DocumentFile.fromTreeUri(this, uri) : DocumentFile.fromSingleUri(this, uri);
            String name = document != null && document.getName() != null ? document.getName() : uri.getLastPathSegment();
            String id = resources.addRoot(SafStorageGateway.cleanDisplayName(name), uri.toString(), isFolder);
            int leftOut = id == null ? 0 : new AccessControlService(db).grantReadToApprovedUsers(id);
            onUi(() -> {
                message(id == null ? "That’s already shared" : leftOut == 0 ? "Shared with everyone you’ve approved" : "Shared. People you set to “No access” still can’t open it.");
                refreshShared();
            });
        });
    }

    // --- Activity ----------------------------------------------------------------------------

    private void setupLogs() {
        RecyclerView rvLogs = findViewById(R.id.rvLogsTab);
        rvLogs.setLayoutManager(new LinearLayoutManager(this));
        rvLogs.setAdapter(logAdapter);
        onClick(R.id.btnClearLogs, this::clearLogs);
        refreshLogs();
    }

    private void refreshLogs() {
        logAdapter.setItems(ServerRuntime.getInstance().getLogs());
        show(R.id.tvNoLogs, logAdapter.getItemCount() == 0);
    }

    private void clearLogs() {
        ServerRuntime.getInstance().clearLogs();
        message("Activity cleared");
    }

    // --- Settings ----------------------------------------------------------------------------

    private EditText field(int layoutId) {
        return ((TextInputLayout) findViewById(layoutId)).getEditText();
    }

    /** Returns the port, or -1 after showing the error on the field. */
    private int readPort(int layoutId) {
        int port;
        try {
            port = Integer.parseInt(field(layoutId).getText().toString().trim());
        } catch (NumberFormatException e) {
            port = -1;
        }
        boolean valid = port >= AppPreferences.MIN_PORT && port <= AppPreferences.MAX_PORT;
        ((TextInputLayout) findViewById(layoutId)).setError(valid ? null : "Enter a number from " + AppPreferences.MIN_PORT + " to " + AppPreferences.MAX_PORT);
        return valid ? port : -1;
    }

    private void setupSettings() {
        onClick(R.id.btnSavePort, () -> {
            int port = readPort(R.id.tilSettingsPort);
            if (port < 0) return;
            AppPreferences.setServerPort(this, port);
            message(FileShareService.isRunning() ? "Saved. Stop and start sharing to use the new port." : "Port saved");
        });
        onClick(R.id.btnSaveFtpSettings, this::saveFtpSettings);
        onClick(R.id.btnManageUsers, () -> startActivity(new Intent(this, UserListActivity.class)));
        onClick(R.id.btnCreateAdminAccount, () -> AccountDialog.show(this, "Add admin", "Add", true,
                (username, password) -> new AuthService(new UserDao(db), new SessionDao(db)).createAdmin(username, password),
                () -> {
                    message("Admin added");
                    refreshAdminStatus();
                }));
        onClick(R.id.btnGrantAllFilesAccess, this::requestAllFilesAccess);
        onClick(R.id.btnClearAllLogsSettings, this::clearLogs);
        onClick(R.id.btnResetDatabase, () -> new MaterialAlertDialogBuilder(this)
                .setTitle("Stop sharing everything?")
                .setMessage("Removes every shared item, its permissions and the download statistics. Your files and people’s accounts are kept, and anyone you set to “No access” for an item stays that way.")
                .setPositiveButton("Stop sharing", (d, w) -> io.execute(() -> {
                    resources.reset();
                    ServerRuntime.getInstance().clearLogs();
                    onUi(() -> {
                        openFolders.clear();
                        message("Nothing is shared now");
                    });
                }))
                .setNegativeButton("Cancel", null)
                .show());

        String theme = AppPreferences.getTheme(this);
        MaterialButtonToggleGroup themes = findViewById(R.id.groupTheme);
        themes.check(AppPreferences.THEME_LIGHT.equals(theme) ? R.id.btnThemeLight : AppPreferences.THEME_DARK.equals(theme) ? R.id.btnThemeDark : R.id.btnThemeSystem);
        themes.addOnButtonCheckedListener((group, id, checked) -> {
            if (checked) AppPreferences.setTheme(this, id == R.id.btnThemeLight ? AppPreferences.THEME_LIGHT
                    : id == R.id.btnThemeDark ? AppPreferences.THEME_DARK : AppPreferences.THEME_SYSTEM);
        });
    }

    private void saveFtpSettings() {
        int port = readPort(R.id.tilSettingsFtpPort);
        String user = field(R.id.tilSettingsFtpUser).getText().toString().trim();
        String pass = field(R.id.tilSettingsFtpPass).getText().toString();
        TextInputLayout tilPass = findViewById(R.id.tilSettingsFtpPass);
        TextInputLayout tilUser = findViewById(R.id.tilSettingsFtpUser);
        tilUser.setError(user.isEmpty() ? "Enter a username" : null);
        tilPass.setError(!pass.isEmpty() && pass.length() < AuthService.MIN_PASSWORD_LENGTH ? "Use at least " + AuthService.MIN_PASSWORD_LENGTH + " characters" : null);
        if (port < 0 || tilUser.getError() != null || tilPass.getError() != null) return;

        AppPreferences.setFtpPort(this, port);
        AppPreferences.setFtpSecure(this, ((SwitchMaterial) findViewById(R.id.switchFtpSecure)).isChecked());
        AppPreferences.setFtpAnonymousAllowed(this, ((SwitchMaterial) findViewById(R.id.switchFtpAnonymous)).isChecked());
        AppPreferences.setFtpUsername(this, user);
        io.execute(() -> {
            if (!pass.isEmpty()) AppPreferences.setFtpPassword(this, pass);
            onUi(() -> {
                refreshSettings();
                message(FtpServerManager.getInstance().isRunning() ? "Saved. Stop and start FTP to use a new port or encryption setting." : "FTP settings saved");
            });
        });
    }

    private void refreshSettings() {
        field(R.id.tilSettingsPort).setText(String.valueOf(AppPreferences.getServerPort(this)));
        field(R.id.tilSettingsFtpPort).setText(String.valueOf(AppPreferences.getFtpPort(this)));
        field(R.id.tilSettingsFtpUser).setText(AppPreferences.getFtpUsername(this));
        field(R.id.tilSettingsFtpPass).setText("");
        ((SwitchMaterial) findViewById(R.id.switchFtpSecure)).setChecked(AppPreferences.isFtpSecure(this));
        ((SwitchMaterial) findViewById(R.id.switchFtpAnonymous)).setChecked(AppPreferences.isFtpAnonymousAllowed(this));
        setText(R.id.tvFtpPasswordStatus, AppPreferences.hasFtpPassword(this) ? "An owner password is set. Leave the field empty to keep it."
                : "No owner password set, so the owner login is off. Approved people can still use their own accounts.");
        refreshAdminStatus();
    }

    private void refreshAdminStatus() {
        boolean granted = AdminFileSystemController.hasAllFilesAccess(this);
        setText(R.id.tvStorageAccessStatus, granted ? "Storage access is on." : "Storage access is off. Admins only see shared files.");
        ((MaterialButton) findViewById(R.id.btnGrantAllFilesAccess)).setText(granted ? "Change storage access" : "Allow storage access");
        io.execute(() -> {
            StringBuilder names = new StringBuilder();
            for (User admin : new UserDao(db).listAdmins()) names.append(names.length() == 0 ? "" : ", ").append(admin.username);
            onUi(() -> setText(R.id.tvAdminStatus, names.length() == 0 ? "No admin yet." : "Admins: " + names));
        });
    }

    private void requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 102);
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (android.content.ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    // --- Lifecycle ---------------------------------------------------------------------------

    @Override
    protected void onResume() {
        super.onResume();
        if (db == null) return;
        AccessRequestNotifier.addListener(this);
        refreshAdminStatus();
        handler.post(poll);
    }

    @Override
    protected void onPause() {
        super.onPause();
        AccessRequestNotifier.removeListener(this);
        handler.removeCallbacks(poll);
    }

    @Override
    public void onRequestsChanged() {
        runOnUiThread(this::refreshHome);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (db != null) {
            unregisterReceiver(statusReceiver);
            ServerRuntime.getInstance().removeLogListener(logListener);
        }
        io.shutdown();
    }
}
