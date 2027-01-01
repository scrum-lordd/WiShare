package com.localshare;

import android.database.Cursor;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.localshare.domain.model.Session;
import com.localshare.domain.model.User;
import com.localshare.domain.service.AuthService;
import com.localshare.notification.AccessRequestApprovalHelper;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SessionDao;
import com.localshare.persistence.UserDao;
import com.localshare.ui.AccessDialogs;
import com.localshare.ui.AccountDialog;
import com.localshare.ui.UiUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class UserDetailActivity extends AppCompatActivity {
    public static final String EXTRA_USER_ID = "USER_ID";
    private static final long HOUR_MS = 60 * 60 * 1000L;
    private static final long BLOCK_FOREVER = -1;

    private DbHelper db;
    private UserDao users;
    private String userId;
    private User user;
    private MaterialButton btnApprove, btnRemoveAccess, btnToggleBlock;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_user_detail);
        ((MaterialToolbar) findViewById(R.id.toolbar)).setNavigationOnClickListener(v -> finish());
        userId = getIntent().getStringExtra(EXTRA_USER_ID);
        db = DbHelper.get(this);
        users = new UserDao(db);
        btnApprove = findViewById(R.id.btnApprove);
        btnRemoveAccess = findViewById(R.id.btnRemoveAccess);
        btnToggleBlock = findViewById(R.id.btnToggleBlock);
        btnApprove.setOnClickListener(v -> apply(() -> AccessRequestApprovalHelper.approve(this, userId, user.username)));
        btnRemoveAccess.setOnClickListener(v -> confirmRemoveAccess());
        btnToggleBlock.setOnClickListener(v -> toggleBlock());
        findViewById(R.id.btnFileAccess).setOnClickListener(v -> AccessDialogs.forUser(this, user));
        findViewById(R.id.btnResetPassword).setOnClickListener(v -> AccountDialog.show(this, "New password for " + user.username, "Save", false,
                (name, password) -> new AuthService(users, new SessionDao(db)).resetPassword(userId, password),
                () -> Toast.makeText(this, "Password changed. " + user.username + " needs to sign in again.", Toast.LENGTH_LONG).show()));
        findViewById(R.id.btnDeleteUser).setOnClickListener(v -> confirm("Delete " + user.username + "?",
                "Their account, permissions and download history are removed for good.", "Delete", () -> {
                    users.delete(userId);
                    runOnUiThread(this::finish);
                }));
        load();
    }

    /** Runs the change off the main thread, then refreshes the screen. */
    private void apply(Runnable change) {
        new Thread(() -> {
            change.run();
            runOnUiThread(this::load);
        }).start();
    }

    private void confirm(String title, String message, String action, Runnable change) {
        new MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message)
                .setPositiveButton(action, (d, w) -> apply(change))
                .setNegativeButton("Cancel", null).show();
    }

    private void confirmRemoveAccess() {
        confirm("Remove access for " + user.username + "?", "They can no longer open any file until you approve them again.", "Remove access",
                () -> AccessRequestApprovalHelper.reject(this, userId, user.username));
    }

    private void toggleBlock() {
        if (user.isBlocked()) {
            apply(() -> users.setBlockedUntil(userId, 0));
            return;
        }
        new MaterialAlertDialogBuilder(this).setTitle("Block " + user.username)
                .setItems(new String[]{"For 1 hour", "For 24 hours", "Until I unblock them"}, (d, which) -> {
                    long until = which == 2 ? BLOCK_FOREVER : System.currentTimeMillis() + (which == 0 ? HOUR_MS : 24 * HOUR_MS);
                    apply(() -> users.setBlockedUntil(userId, until));
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void load() {
        new Thread(() -> {
            User loaded = userId == null ? null : users.findById(userId);
            if (loaded == null) {
                runOnUiThread(this::finish);
                return;
            }
            Session session = new SessionDao(db).findLatestByUserId(userId);
            String totals = "Nothing downloaded yet.";
            try (Cursor c = db.getReadableDatabase().rawQuery("SELECT COUNT(*), SUM(bytes) FROM transfer_logs WHERE user_id=? AND type='DOWNLOAD'", new String[]{userId})) {
                if (c.moveToFirst() && c.getInt(0) > 0) {
                    totals = c.getInt(0) + (c.getInt(0) == 1 ? " download, " : " downloads, ") + Formatter.formatShortFileSize(this, c.getLong(1));
                }
            }
            List<String> recent = new ArrayList<>();
            try (Cursor c = db.getReadableDatabase().rawQuery("SELECT t.type, t.started_at, s.display_name FROM transfer_logs t "
                    + "LEFT JOIN shared_resources s ON t.resource_opaque_id=s.opaque_id WHERE t.user_id=? ORDER BY t.started_at DESC LIMIT 10", new String[]{userId})) {
                while (c.moveToNext()) {
                    recent.add((c.isNull(2) ? "A file no longer shared" : c.getString(2)) + "\n"
                            + ("VIEW".equals(c.getString(0)) ? "Viewed " : "Downloaded ") + DateUtils.getRelativeTimeSpanString(c.getLong(1)));
                }
            }
            String totalsText = totals;
            runOnUiThread(() -> render(loaded, session, totalsText, recent));
        }).start();
    }

    private void render(User loaded, Session session, String totals, List<String> recent) {
        user = loaded;
        setText(R.id.tvAvatarInitial, UiUtil.initial(user.username));
        setText(R.id.tvDetailUsername, user.username);
        UserListActivity.bindStatus(findViewById(R.id.tvDetailStatusBadge), user);

        setText(R.id.tvAccessSummary, !user.isApproved ? "Can’t open anything until you approve them."
                : user.isAdmin ? "Admins can open and change every shared file." : "Can only open files you give them access to.");
        btnApprove.setVisibility(user.isApproved ? View.GONE : View.VISIBLE);
        btnRemoveAccess.setVisibility(user.isApproved ? View.VISIBLE : View.GONE);
        findViewById(R.id.btnFileAccess).setVisibility(user.isApproved && !user.isAdmin ? View.VISIBLE : View.GONE);
        btnToggleBlock.setText(user.isBlocked() ? "Unblock" : "Block");

        setText(R.id.tvInfoCreated, date(user.createdAt));
        setText(R.id.tvInfoLastLogin, session == null ? "Not signed in" : date(session.createdAt));
        setText(R.id.tvInfoLastIp, session == null || session.ip == null ? "Unknown" : session.ip);
        setText(R.id.tvInfoDeviceInfo, session == null ? "Unknown" : describeDevice(session.userAgent));

        setText(R.id.tvStatTotals, totals);
        LinearLayout list = findViewById(R.id.llRecentTransfers);
        list.removeAllViews();
        for (String line : recent) {
            TextView row = new TextView(this);
            row.setText(line);
            row.setTextColor(getColor(R.color.text));
            row.setPadding(0, getResources().getDimensionPixelSize(R.dimen.card_gap), 0, 0);
            list.addView(row);
        }
    }

    private void setText(int id, String text) {
        ((TextView) findViewById(id)).setText(text);
    }

    private String date(long time) {
        return DateUtils.formatDateTime(this, time, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_YEAR | DateUtils.FORMAT_ABBREV_MONTH);
    }

    private static String describeDevice(String userAgent) {
        if (userAgent == null) return "Unknown";
        String ua = userAgent.toLowerCase(Locale.US);
        String os = ua.contains("android") ? "Android" : ua.contains("iphone") || ua.contains("ipad") ? "iPhone or iPad" : ua.contains("windows") ? "Windows"
                : ua.contains("mac os") ? "Mac" : ua.contains("linux") ? "Linux" : "Unknown device";
        // Order matters: Edge also says Chrome, and Chrome also says Safari.
        String browser = ua.contains("edg") ? "Edge" : ua.contains("firefox") ? "Firefox" : ua.contains("chrome") ? "Chrome" : ua.contains("safari") ? "Safari" : null;
        return browser == null ? os : os + ", " + browser;
    }
}
