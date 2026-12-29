package com.localshare;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.localshare.domain.model.PermissionType;
import com.localshare.domain.service.AccessControlService;
import com.localshare.domain.service.AuthService;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SessionDao;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.persistence.UserDao;
import com.localshare.security.PasswordHasher;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

@RunWith(AndroidJUnit4.class)
public class DbMigrationTest {
    private static final String NAME = "migration-test.db";
    private static final String PASSWORD = "Sup3rSecretPlain";
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Before @After
    public void clean() {
        context.deleteDatabase(NAME);
    }

    /** Recreates a version 5 database. The old app added columns on open, so any of them may be missing. */
    private void createV5(String extraUserColumns) {
        SQLiteDatabase db = context.openOrCreateDatabase(NAME, Context.MODE_PRIVATE, null);
        db.execSQL("CREATE TABLE users (id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, password_hash TEXT NOT NULL, created_at INTEGER NOT NULL, is_approved INTEGER NOT NULL DEFAULT 0" + extraUserColumns + ")");
        db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, created_at INTEGER, expires_at INTEGER, last_seen INTEGER, ip TEXT)");
        db.execSQL("CREATE TABLE access_requests (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, username TEXT, status TEXT NOT NULL, created_at INTEGER)");
        db.execSQL("CREATE TABLE shared_resources (opaque_id TEXT PRIMARY KEY, display_name TEXT NOT NULL, saf_uri TEXT NOT NULL, is_folder INTEGER NOT NULL, parent_opaque_id TEXT, added_at INTEGER)");
        db.execSQL("CREATE TABLE permissions (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, resource_opaque_id TEXT NOT NULL, grants TEXT NOT NULL, created_at INTEGER, UNIQUE(user_id, resource_opaque_id))");
        db.execSQL("CREATE TABLE transfer_logs (id TEXT PRIMARY KEY, user_id TEXT, resource_opaque_id TEXT, type TEXT, bytes INTEGER, started_at INTEGER, ended_at INTEGER, status TEXT)");
        db.execSQL("INSERT INTO users (id, username, password_hash, created_at, is_approved) VALUES ('u1','olduser',?,1,1)",
                new Object[]{PasswordHasher.hashToString(PASSWORD.toCharArray())});
        db.setVersion(5);
        db.close();
    }

    private boolean fileContainsPassword() throws IOException {
        File dir = context.getDatabasePath(NAME).getParentFile();
        for (File file : dir.listFiles((d, name) -> name.startsWith(NAME))) {
            if (new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1).contains(PASSWORD)) return true;
        }
        return false;
    }

    @Test
    public void clearsPlaintextPasswordsAndKeepsLoginWorking() throws Exception {
        createV5(", is_admin INTEGER NOT NULL DEFAULT 0, blocked_until INTEGER NOT NULL DEFAULT 0, plain_password TEXT");
        SQLiteDatabase old = context.openOrCreateDatabase(NAME, Context.MODE_PRIVATE, null);
        old.execSQL("UPDATE users SET plain_password=?", new Object[]{PASSWORD});
        old.close();
        assertTrue("the old file should hold the password, or this test proves nothing", fileContainsPassword());

        try (DbHelper helper = new DbHelper(context, NAME)) {
            try (Cursor c = helper.getWritableDatabase().rawQuery("SELECT COUNT(*) FROM users WHERE plain_password IS NOT NULL", null)) {
                c.moveToFirst();
                assertEquals(0, c.getInt(0));
            }
            assertFalse("password bytes left in the database files", fileContainsPassword());
            AuthService auth = new AuthService(new UserDao(helper), new SessionDao(helper));
            assertNotNull(auth.login("olduser", PASSWORD.toCharArray(), "ip", "agent"));
            assertNull(auth.login("olduser", "wrong password".toCharArray(), "ip", "agent"));
        }
    }

    @Test
    public void upgradesWhenOldColumnsAreMissing() throws Exception {
        createV5("");
        try (DbHelper helper = new DbHelper(context, NAME)) {
            AuthService auth = new AuthService(new UserDao(helper), new SessionDao(helper));
            assertNotNull(auth.login("olduser", PASSWORD.toCharArray(), "ip", "agent"));
            assertFalse(new UserDao(helper).findById("u1").isAdmin);
        }
    }

    /** People approved in 1.0.0 keep their recorded permissions. Items without a record stay closed until the owner opens them. */
    @Test
    public void upgradeKeepsPermissionsAndDenials() throws Exception {
        createV5("");
        SQLiteDatabase old = context.openOrCreateDatabase(NAME, Context.MODE_PRIVATE, null);
        for (String item : new String[]{"granted", "denied", "unrecorded"}) {
            old.execSQL("INSERT INTO shared_resources (opaque_id, display_name, saf_uri, is_folder) VALUES (?,?,?,1)", new Object[]{item, item, uri(item)});
        }
        old.execSQL("INSERT INTO permissions (id, user_id, resource_opaque_id, grants) VALUES ('p1','u1','granted','VIEW,DOWNLOAD'), ('p2','u1','denied','')");
        old.close();
        try (DbHelper helper = new DbHelper(context, NAME)) {
            AccessControlService acs = new AccessControlService(helper);
            assertTrue(acs.hasPermission("u1", "granted", PermissionType.DOWNLOAD));
            assertFalse(acs.hasPermission("u1", "denied", PermissionType.VIEW));
            assertFalse(acs.hasPermission("u1", "unrecorded", PermissionType.VIEW));

            SharedResourceDao resources = new SharedResourceDao(helper);
            resources.delete("denied");
            String again = resources.addRoot("denied", uri("denied"), true);
            acs.grantReadToApprovedUsers(again);
            assertFalse("a denial from before the upgrade also outlives the share", acs.hasPermission("u1", again, PermissionType.VIEW));
        }
    }

    private static String uri(String item) {
        return "content://com.android.externalstorage.documents/tree/primary%3A" + item;
    }

    /** What happens when 1.0.0 is installed over a newer version: it stops with an error but the data is unharmed. */
    @Test
    public void olderVersionRefusesTheDatabaseButKeepsIt() throws Exception {
        try (DbHelper helper = new DbHelper(context, NAME)) {
            new AuthService(new UserDao(helper), new SessionDao(helper)).register("newuser", PASSWORD.toCharArray());
        }
        try (SQLiteOpenHelper version1 = new SQLiteOpenHelper(context, NAME, null, 5) {
            @Override public void onCreate(SQLiteDatabase db) {}
            @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {}
        }) {
            assertThrows(SQLiteException.class, version1::getWritableDatabase);
        }
        try (DbHelper helper = new DbHelper(context, NAME)) {
            assertNotNull(new AuthService(new UserDao(helper), new SessionDao(helper)).login("newuser", PASSWORD.toCharArray(), "ip"));
        }
    }

    @Test
    public void newAccountsAndResetsNeverStoreThePassword() throws Exception {
        try (DbHelper helper = new DbHelper(context, NAME)) {
            AuthService auth = new AuthService(new UserDao(helper), new SessionDao(helper));
            String id = auth.register("newuser", PASSWORD.toCharArray()).id;
            assertFalse(fileContainsPassword());
            String session = auth.login("newuser", PASSWORD.toCharArray(), "ip", "agent");

            auth.resetPassword(id, "Another-Passw0rd".toCharArray());
            assertNull("reset must end open sessions", auth.validateSession(session));
            assertNull(auth.login("newuser", PASSWORD.toCharArray(), "ip", "agent"));
            assertNotNull(auth.login("newuser", "Another-Passw0rd".toCharArray(), "ip", "agent"));
            try (Cursor c = helper.getReadableDatabase().rawQuery("SELECT * FROM users", null)) {
                assertEquals("no plaintext column in new databases", -1, c.getColumnIndex("plain_password"));
            }
        }
    }
}
