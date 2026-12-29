package com.localshare;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.localshare.domain.model.PermissionType;
import com.localshare.domain.model.User;
import com.localshare.domain.service.AccessControlService;
import com.localshare.domain.service.AuthService;
import com.localshare.ftp.FtpServerManager;
import com.localshare.notification.AccessRequestApprovalHelper;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SessionDao;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.persistence.UserDao;
import com.localshare.security.LoginThrottle;
import com.localshare.security.PasswordHasher;
import com.localshare.server.HttpRoutes;
import com.localshare.server.LocalHttpServer;
import com.localshare.server.controller.AdminFileSystemController;
import com.localshare.util.AppPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Drives the real HTTP and FTP servers over sockets, with real files behind them. Uses the app's own database. */
@RunWith(AndroidJUnit4.class)
public class ServerSecurityTest {
    private static final String PASSWORD = "correct horse";
    private static final int FTP_PORT = 2199;
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final DbHelper db = DbHelper.get(context);
    private final SharedResourceDao resources = new SharedResourceDao(db);
    private final AccessControlService acs = new AccessControlService(db);
    private final UserDao users = new UserDao(db);
    private final AuthService auth = new AuthService(users, new SessionDao(db));
    private static String passwordHash; // hashing is slow on purpose, so the fixture does it once
    private LocalHttpServer server;
    private int port;
    private String shareId, privateId;
    private User anna;

    @Before
    public void setUp() throws Exception {
        for (User user : users.listAll()) users.delete(user.id);
        resources.reset();
        resetThrottle();
        context.getContentResolver().call(Uri.parse("content://com.localshare.test.setup"), "reset", null, null);
        shareId = share("share");
        if (passwordHash == null) passwordHash = PasswordHasher.hashToString(PASSWORD.toCharArray());
        anna = new User();
        anna.id = anna.username = "anna";
        anna.passwordHash = passwordHash;
        anna.createdAt = System.currentTimeMillis();
        users.insert(anna);
        server = HttpRoutes.createServer(context, db, 18080);
        port = server.start();
        AppPreferences.setFtpPort(context, FTP_PORT);
        AppPreferences.setFtpSecure(context, false);
        AppPreferences.setFtpAnonymousAllowed(context, false);
        AppPreferences.setFtpUsername(context, AppPreferences.DEFAULT_FTP_USER);
    }

    @After
    public void tearDown() {
        server.stop();
        FtpServerManager.getInstance().stop(context);
        for (User user : users.listAll()) users.delete(user.id);
        resources.reset();
        AppPreferences.setFtpPort(context, AppPreferences.DEFAULT_FTP_PORT);
        AppPreferences.setFtpSecure(context, false);
        AppPreferences.setFtpAnonymousAllowed(context, false);
    }

    private static void resetThrottle() {
        LoginThrottle.LOGIN.reset();
        LoginThrottle.REGISTER.reset();
    }

    private String share(String root) {
        return resources.addRoot(root, DocumentsContract.buildTreeDocumentUri(TestDocumentsProvider.AUTHORITY, root).toString(), true);
    }

    private void approveAnna() {
        assertTrue(AccessRequestApprovalHelper.approve(context, anna.id, anna.username));
    }

    // --- HTTP client: raw sockets, because HttpURLConnection would tidy up the hostile paths ---

    private static class Reply {
        int status;
        String head = "", body = "";
    }

    private Reply http(String method, String path, String session, String body) throws Exception {
        try (Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
            socket.setSoTimeout(10000);
            byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            String head = method + " " + path + " HTTP/1.1\r\nHost: test\r\nContent-Length: " + bytes.length + "\r\n"
                    + (session == null ? "" : "Cookie: ls_session=" + session + "\r\n") + "\r\n";
            socket.getOutputStream().write(head.getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().write(bytes);
            socket.getOutputStream().flush();
            String raw = readAll(socket.getInputStream());
            Reply reply = new Reply();
            int split = raw.indexOf("\r\n\r\n");
            reply.head = raw.substring(0, split);
            reply.body = raw.substring(split + 4);
            reply.status = Integer.parseInt(reply.head.split(" ")[1]);
            return reply;
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
        return out.toString("UTF-8");
    }

    private String login(String name) throws Exception {
        Reply reply = http("POST", "/api/login", null, new JSONObject().put("username", name).put("password", PASSWORD).toString());
        assertEquals(reply.body, 200, reply.status);
        return reply.head.split("ls_session=")[1].split(";")[0];
    }

    private JSONArray list(String session, String folder) throws Exception {
        Reply reply = http("GET", "/api/files" + (folder == null ? "" : "?folder=" + folder), session, null);
        assertEquals(reply.body, 200, reply.status);
        return new JSONObject(reply.body).getJSONArray("files");
    }

    private String idOf(String session, String folder, String name) throws Exception {
        JSONArray files = list(session, folder);
        for (int i = 0; i < files.length(); i++) if (files.getJSONObject(i).getString("name").equals(name)) return files.getJSONObject(i).getString("id");
        throw new AssertionError(name + " not listed in " + files);
    }

    private void assertStatus(int expected, String method, String path, String session, String body) throws Exception {
        assertEquals(method + " " + path, expected, http(method, path, session, body).status);
    }

    @Test
    public void everythingNeedsASession() throws Exception {
        for (String path : new String[]{"/api/me", "/api/files", "/api/files/" + shareId + "/meta", "/api/download/" + shareId, "/api/view/" + shareId, "/api/admin/fs/list?path="}) {
            assertStatus(401, "GET", path, null, null);
            assertStatus(401, "GET", path, "forged-token", null);
        }
        for (String path : new String[]{"/api/upload/" + shareId + "?filename=a", "/api/files/" + shareId + "/delete", "/api/files/" + shareId + "/rename", "/api/download-zip"}) {
            assertStatus(401, "POST", path, null, "{}");
        }
    }

    @Test
    public void unapprovedUserReachesNothing() throws Exception {
        String session = login("anna");
        assertStatus(403, "GET", "/api/files", session, null);
        assertStatus(403, "GET", "/api/files?folder=" + shareId, session, null);
        assertStatus(403, "GET", "/api/files/" + shareId + "/meta", session, null);
        assertStatus(403, "POST", "/api/download-zip", session, "{\"ids\":[\"" + shareId + "\"]}");
        assertStatus(403, "POST", "/api/stream-token/" + shareId, session, "{}");
    }

    @Test
    public void approvedUserCanReadWhatWasSharedAndNothingElse() throws Exception {
        approveAnna();
        String session = login("anna");
        String file = idOf(session, shareId, "hello.txt");
        assertEquals("hello wishare", http("GET", "/api/download/" + file, session, null).body);
        String sub = idOf(session, shareId, "sub");
        assertEquals("nested file", http("GET", "/api/view/" + idOf(session, sub, "nested.txt"), session, null).body);

        // Shared later without a permission record: default deny.
        privateId = share("private");
        assertFalse(acs.hasPermission(anna.id, privateId, PermissionType.VIEW));
        assertEquals("only the granted root is listed", 1, list(session, null).length());
        assertStatus(403, "GET", "/api/files?folder=" + privateId, session, null);
        Reply zip = http("POST", "/api/download-zip", session, "{\"ids\":[\"" + privateId + "\"]}");
        assertEquals(404, zip.status);

        // Reading does not include changing.
        assertStatus(403, "POST", "/api/upload/" + shareId + "?filename=x.txt", session, "x");
        assertStatus(403, "POST", "/api/files/" + file + "/delete", session, "{}");
        assertStatus(403, "POST", "/api/files/" + file + "/rename", session, "{\"name\":\"x\"}");
        assertStatus(403, "POST", "/api/folders/" + shareId + "/mkdir", session, "{\"name\":\"x\"}");
        assertStatus(403, "GET", "/api/admin/fs/list?path=", session, null);
        assertStatus(403, "POST", "/api/admin/fs/delete", session, "{\"paths\":[\"Download\"]}");

        // The path the app uses when the owner shares something new.
        acs.grantReadToApprovedUsers(privateId);
        assertEquals(2, list(session, null).length());
    }

    @Test
    public void revokedStaysRevoked() throws Exception {
        approveAnna();
        String session = login("anna");
        String file = idOf(session, shareId, "hello.txt");
        String token = new JSONObject(http("POST", "/api/stream-token/" + file, session, "{}").body).getString("url");
        assertStatus(200, "GET", token, null, null);

        acs.revoke(anna.id, shareId);
        assertStatus(403, "GET", "/api/download/" + file, session, null);
        assertStatus(403, "GET", token, null, null);
        assertEquals(0, list(session, null).length());

        // One file revoked inside a folder that is still allowed.
        acs.grantRead(anna.id, shareId);
        acs.revoke(anna.id, file);
        assertStatus(403, "GET", "/api/download/" + file, session, null);
        assertEquals("only the sub folder remains", 1, list(session, shareId).length());

        assertTrue(AccessRequestApprovalHelper.reject(context, anna.id, anna.username));
        assertStatus(403, "GET", "/api/files", session, null);
    }

    @Test
    public void stoppingAShareCutsOffFilesInside() throws Exception {
        approveAnna();
        String session = login("anna");
        String sub = idOf(session, shareId, "sub");
        String nested = idOf(session, sub, "nested.txt");
        acs.grantRead(anna.id, nested);
        resources.excludeResource(sub, resources.findById(sub).safUri);
        assertStatus(403, "GET", "/api/download/" + nested, session, null);
        resources.delete(shareId);
        assertEquals(0, list(session, null).length());
        assertFalse(acs.hasPermission(anna.id, nested, PermissionType.VIEW));
    }

    @Test
    public void blockedAndDeletedUsersLoseTheirSession() throws Exception {
        approveAnna();
        String session = login("anna");
        users.setBlockedUntil(anna.id, -1);
        assertStatus(401, "GET", "/api/files", session, null);
        assertEquals(401, tryLogin("anna", PASSWORD).status);
        users.setBlockedUntil(anna.id, 0);
        session = login("anna");
        users.delete(anna.id);
        assertStatus(401, "GET", "/api/me", session, null);
    }

    @Test
    public void uploadPermissionAndAdminCanChangeFiles() throws Exception {
        approveAnna();
        acs.grant(anna.id, shareId, EnumSet.of(PermissionType.VIEW, PermissionType.DOWNLOAD, PermissionType.UPLOAD));
        String session = login("anna");
        assertStatus(200, "POST", "/api/upload/" + shareId + "?filename=..%2Fup.txt".replace("..%2F", ""), session, "uploaded");
        assertEquals("uploaded", http("GET", "/api/download/" + idOf(session, shareId, "up.txt"), session, null).body);

        auth.createAdmin("boss", PASSWORD.toCharArray());
        String admin = login("boss");
        String up = idOf(admin, shareId, "up.txt");
        assertStatus(200, "POST", "/api/files/" + up + "/rename", admin, "{\"name\":\"renamed.txt\"}");
        assertEquals("the id survives a rename", up, idOf(admin, shareId, "renamed.txt"));
        assertStatus(200, "POST", "/api/files/" + up + "/delete", admin, "{}");
        assertStatus(200, "POST", "/api/folders/" + shareId + "/mkdir", admin, "{\"name\":\"made\"}");
        idOf(admin, shareId, "made");
    }

    @Test
    public void traversalAndMalformedInputAreRejected() throws Exception {
        for (String path : new String[]{"/static/../AndroidManifest.xml", "/static/..%2f..%2fclasses.dex", "/../../etc/hosts", "/api/download/../../etc/hosts"}) {
            int status = http("GET", path, null, null).status;
            assertTrue(path + " gave " + status, status == 400 || status == 401 || status == 404);
        }
        auth.createAdmin("boss", PASSWORD.toCharArray());
        String admin = login("boss");
        for (String name : new String[]{"..", "..%2F..%2Fevil.txt", ""}) {
            assertStatus(400, "POST", "/api/upload/" + shareId + "?filename=" + name, admin, "x");
        }
        assertStatus(400, "POST", "/api/files/" + shareId + "/rename", admin, "{\"name\":\"../evil\"}");
        assertStatus(400, "POST", "/api/login", null, "not json");
        assertStatus(400, "GET", "/api/files?folder=%zz", admin, null);
        assertStatus(200, "GET", "/login", null, null);
    }

    /** Runs with storage access on and real files on both sides of the boundary, so only the path check can refuse. */
    @Test
    public void adminCannotLeaveSharedStorage() throws Exception {
        allowStorageAccess();
        File storage = Environment.getExternalStorageDirectory();
        File folder = new File(storage, "Documents/WiShareTest");
        File allowed = new File(folder, "allowed.txt");
        File secret = new File(context.getFilesDir(), "protected.txt");
        try {
            assertTrue(folder.isDirectory() || folder.mkdirs());
            write(allowed, "you may read this");
            write(secret, "you may not read this");
            String up = "Documents/WiShareTest/../../../../..";
            String escape = up + secret.getCanonicalPath();
            assertEquals("the app itself can reach the file by this path, or this test proves nothing",
                    "you may not read this", readAll(new FileInputStream(new File(storage, escape))));

            auth.createAdmin("boss", PASSWORD.toCharArray());
            String admin = login("boss");
            Reply ok = http("GET", "/api/admin/fs/download?path=Documents/WiShareTest/allowed.txt", admin, null);
            assertEquals(ok.body, 200, ok.status);
            assertEquals("you may read this", ok.body);

            for (String path : new String[]{escape, "/" + escape, escape.replace("..", "./..")}) {
                String query = "?path=" + Uri.encode(path);
                assertOutsideStorage(http("GET", "/api/admin/fs/download" + query, admin, null));
                assertOutsideStorage(http("GET", "/api/admin/fs/view" + query, admin, null));
                assertOutsideStorage(http("POST", "/api/admin/fs/rename", admin, new JSONObject().put("path", path).put("name", "moved.txt").toString()));
                assertOutsideStorage(http("POST", "/api/admin/fs/delete", admin, new JSONObject().put("paths", new JSONArray().put(path)).toString()));
            }
            String outside = up + context.getFilesDir().getCanonicalPath();
            assertOutsideStorage(http("GET", "/api/admin/fs/list?path=" + Uri.encode(outside), admin, null));
            assertOutsideStorage(http("POST", "/api/admin/fs/mkdir", admin, new JSONObject().put("path", outside).put("name", "made").toString()));
            assertOutsideStorage(http("POST", "/api/admin/fs/upload?filename=up.txt&path=" + Uri.encode(outside), admin, "x"));
            assertEquals("untouched", "you may not read this", readAll(new FileInputStream(secret)));
            assertFalse(new File(context.getFilesDir(), "made").exists());
            assertFalse(new File(context.getFilesDir(), "up.txt").exists());
        } finally {
            secret.delete();
            allowed.delete();
            folder.delete();
        }
    }

    private static void assertOutsideStorage(Reply reply) {
        assertEquals(reply.body, 403, reply.status);
        assertEquals("That location is outside shared storage.", reply.body);
    }

    private static void write(File file, String text) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void allowStorageAccess() throws Exception {
        android.app.UiAutomation shell = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            shell.grantRuntimePermission(context.getPackageName(), android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
        } else if (!Environment.isExternalStorageManager()) {
            readAll(new ParcelFileDescriptor.AutoCloseInputStream(
                    shell.executeShellCommand("appops set " + context.getPackageName() + " MANAGE_EXTERNAL_STORAGE allow")));
        }
        assertTrue("storage access must be on for this test", AdminFileSystemController.hasAllFilesAccess(context));
    }

    // --- Sign-in limits ----------------------------------------------------------------------

    private Reply tryLogin(String name, String password) throws Exception {
        return http("POST", "/api/login", null, new JSONObject().put("username", name).put("password", password).toString());
    }

    private void addMallory() {
        User mallory = new User();
        mallory.id = mallory.username = "mallory";
        mallory.passwordHash = passwordHash;
        mallory.isApproved = true;
        users.insert(mallory);
    }

    /** The reported bypass: 12 guesses, with a sign-in to the attacker's own account after every fourth. */
    @Test
    public void switchingAccountsDoesNotResetTheHttpLimit() throws Exception {
        addMallory();
        int checked = 0;
        for (int guess = 0; guess < 12; guess++) {
            if (guess > 0 && guess % 4 == 0) tryLogin("mallory", PASSWORD);
            Reply reply = tryLogin("anna", "guess number " + guess);
            assertTrue(reply.body, reply.status == 401 || reply.status == 429);
            if (reply.status == 401) checked++;
        }
        assertEquals("guesses that reached the password check", 5, checked);
        assertEquals("even the right password is refused now", 429, tryLogin("anna", PASSWORD).status);
    }

    @Test
    public void switchingAccountsDoesNotResetTheFtpLimit() throws Exception {
        addMallory();
        FtpServerManager.getInstance().start(context);
        int checked = 0;
        for (int guess = 0; guess < 12; guess++) {
            if (guess > 0 && guess % 4 == 0) try (Ftp own = new Ftp()) { own.login("mallory", PASSWORD); }
            try (Ftp ftp = new Ftp()) {
                ftp.send("USER anna");
                String reply = ftp.send("PASS guess number " + guess);
                assertTrue(reply, reply.startsWith("530") || reply.startsWith("421"));
                if (reply.startsWith("530")) checked++;
            }
        }
        assertEquals("guesses that reached the password check", 5, checked);
    }

    @Test
    public void httpAndFtpShareOneLimit() throws Exception {
        addMallory();
        FtpServerManager.getInstance().start(context);
        for (int i = 0; i < 3; i++) assertEquals(401, tryLogin("anna", "nope").status);
        try (Ftp ftp = new Ftp()) {
            assertTrue(ftp.login("mallory", PASSWORD));
            for (int i = 0; i < 2; i++) assertFalse(ftp.login("anna", "nope"));
            ftp.send("USER anna");
            assertTrue(ftp.send("PASS " + PASSWORD).startsWith("421"));
        }
        assertEquals(429, tryLogin("anna", PASSWORD).status);
    }

    @Test
    public void parallelGuessesCannotPassTheLimit() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(12);
        List<Future<Integer>> replies = new ArrayList<>();
        for (int i = 0; i < 12; i++) replies.add(pool.submit(() -> tryLogin("anna", "nope").status));
        int checked = 0;
        for (Future<Integer> reply : replies) if (reply.get() == 401) checked++;
        pool.shutdown();
        assertTrue(checked + " guesses were checked", checked <= 5);
    }

    @Test
    public void signInDoesNotRevealWhichAccountsExist() throws Exception {
        approveAnna();
        String wrong = answer("anna", "nope");
        assertEquals("unknown account", wrong, answer("nobody", "nope"));
        users.setBlockedUntil(anna.id, -1);
        assertEquals("blocked, wrong password", wrong, answer("anna", "nope"));
        assertEquals("blocked, right password", wrong, answer("anna", PASSWORD));

        long known = 0, unknown = 0;
        for (int i = 0; i < 4; i++) {
            long start = System.nanoTime();
            auth.login("anna", "nope".toCharArray(), "ip");
            long middle = System.nanoTime();
            auth.login("nobody", "nope".toCharArray(), "ip");
            known += middle - start;
            unknown += System.nanoTime() - middle;
        }
        assertTrue("unknown " + unknown + " ns, known " + known + " ns", unknown > known / 2);

        resetThrottle();
        FtpServerManager.getInstance().start(context);
        try (Ftp ftp = new Ftp()) {
            ftp.send("USER anna");
            String blocked = ftp.send("PASS " + PASSWORD);
            ftp.send("USER nobody");
            assertEquals(blocked, ftp.send("PASS nope"));
        }
    }

    private String answer(String name, String password) throws Exception {
        Reply reply = tryLogin(name, password);
        return reply.status + "\n" + reply.head + "\n" + reply.body;
    }

    // --- "No access" outlives shares and approvals -------------------------------------------

    /** What the app does when the owner shares something. */
    private String shareAsOwner(String root) {
        String id = share(root);
        acs.grantReadToApprovedUsers(id);
        return id;
    }

    private void assertAccess(boolean expected, User user, String resourceId) {
        assertEquals(user.username, expected, acs.hasPermission(user.id, resourceId, PermissionType.VIEW));
    }

    @Test
    public void deniedUserStaysDeniedWhenTheFolderIsSharedAgain() throws Exception {
        approveAnna();
        addMallory();
        acs.grantRead("mallory", shareId);
        acs.revoke(anna.id, shareId);
        resources.delete(shareId);
        shareId = shareAsOwner("share");
        assertAccess(false, anna, shareId);
        assertAccess(true, users.findById("mallory"), shareId);
        assertEquals(0, list(login("anna"), null).length());
        assertStatus(403, "GET", "/api/files?folder=" + shareId, login("anna"), null);
        FtpServerManager.getInstance().start(context);
        try (Ftp ftp = new Ftp()) {
            assertTrue(ftp.login("anna", PASSWORD));
            assertEquals("", ftp.transfer("NLST"));
        }

        // "Stop sharing everything" does not forget it either, and only the owner can lift it.
        resources.reset();
        shareId = shareAsOwner("share");
        assertAccess(false, anna, shareId);
        acs.grantRead(anna.id, shareId);
        assertAccess(true, anna, shareId);
        resources.delete(shareId);
        shareId = shareAsOwner("share");
        assertAccess(true, anna, shareId);
    }

    @Test
    public void deniedUserStaysDeniedWhenApprovedAgain() throws Exception {
        approveAnna();
        String other = shareAsOwner("private");
        acs.revoke(anna.id, shareId);
        approveAnna();
        assertAccess(false, anna, shareId);
        assertTrue(AccessRequestApprovalHelper.reject(context, anna.id, anna.username));
        assertAccess(false, anna, other);
        approveAnna();
        assertAccess(false, anna, shareId);
        assertAccess(true, anna, other);
        assertEquals(1, list(login("anna"), null).length());
    }

    @Test
    public void explicitPermissionCanBeRevoked() throws Exception {
        approveAnna();
        acs.grant(anna.id, shareId, EnumSet.of(PermissionType.VIEW, PermissionType.DOWNLOAD, PermissionType.UPLOAD));
        String session = login("anna");
        String file = idOf(session, shareId, "hello.txt");
        acs.revoke(anna.id, shareId);
        assertAccess(false, anna, file);
        assertStatus(403, "GET", "/api/download/" + file, session, null);
        assertStatus(403, "POST", "/api/upload/" + shareId + "?filename=x.txt", session, "x");
    }

    @Test
    public void newUserReceivesNewShares() throws Exception {
        acs.revoke(anna.id, shareId);
        addMallory();
        String fresh = shareAsOwner("private");
        User mallory = users.findById("mallory");
        assertAccess(true, mallory, fresh);
        assertFalse("sharing does not include changing", acs.hasPermission("mallory", fresh, PermissionType.UPLOAD));
        assertAccess(false, mallory, shareId);
        assertTrue(AccessRequestApprovalHelper.approve(context, "mallory", "mallory"));
        assertAccess(true, mallory, shareId);
    }

    @Test
    public void existingUserKeepsExplicitPermissions() throws Exception {
        approveAnna();
        acs.grant(anna.id, shareId, EnumSet.of(PermissionType.VIEW, PermissionType.DOWNLOAD, PermissionType.UPLOAD));
        shareAsOwner("private");
        approveAnna();
        acs.grantReadToApprovedUsers(shareId);
        assertTrue("approving again must not take away uploading", acs.hasPermission(anna.id, shareId, PermissionType.UPLOAD));
    }

    @Test
    public void denialFollowsTheItemThroughOtherSharesAndRenames() throws Exception {
        approveAnna();
        String session = login("anna");
        auth.createAdmin("boss", PASSWORD.toCharArray());
        String admin = login("boss");
        String sub = idOf(session, shareId, "sub");
        acs.revoke(anna.id, idOf(session, sub, "nested.txt"));

        // Denied file, seen again through a new share of the parent folder, after the folder between them was renamed.
        assertStatus(200, "POST", "/api/files/" + sub + "/rename", admin, "{\"name\":\"moved\"}");
        assertEquals(0, list(session, idOf(session, shareId, "moved")).length());
        resources.delete(shareId);
        shareId = shareAsOwner("share");
        assertEquals(0, list(session, idOf(session, shareId, "moved")).length());

        // Denied folder: sharing something inside it on its own does not open it.
        acs.revoke(anna.id, shareId);
        String inside = resources.addRoot("hello.txt", DocumentsContract.buildDocumentUriUsingTree(
                DocumentsContract.buildTreeDocumentUri(TestDocumentsProvider.AUTHORITY, "share"), "share/hello.txt").toString(), false);
        acs.grantReadToApprovedUsers(inside);
        assertAccess(false, anna, inside);
    }

    @Test
    public void loginAttemptsAreLimited() throws Exception {
        for (int i = 0; i < 5; i++) assertStatus(401, "POST", "/api/login", null, "{\"username\":\"anna\",\"password\":\"nope\"}");
        assertStatus(429, "POST", "/api/login", null, "{\"username\":\"anna\",\"password\":\"" + PASSWORD + "\"}");
        resetThrottle();
        login("anna");
    }

    @Test
    public void pagesCarrySecurityHeadersAndNoInlineScript() throws Exception {
        Reply page = http("GET", "/", null, null);
        assertTrue(page.head.contains("Content-Security-Policy: default-src 'self'"));
        assertFalse(page.head.contains("unsafe-inline"));
        assertFalse(page.body.contains("<script>"));
        assertTrue(http("GET", "/static/wishare-icon.png", null, null).head.contains("image/png"));
    }

    // --- FTP ---------------------------------------------------------------------------------

    private class Ftp implements AutoCloseable {
        final Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), FTP_PORT);
        final BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

        Ftp() throws Exception {
            socket.setSoTimeout(20000);
            assertTrue(in.readLine().startsWith("220"));
        }

        String send(String command) throws Exception {
            socket.getOutputStream().write((command + "\r\n").getBytes(StandardCharsets.UTF_8));
            return in.readLine();
        }

        boolean login(String user, String password) throws Exception {
            send("USER " + user);
            return send("PASS " + password).startsWith("230");
        }

        /** Returns the data, or the server's refusal. */
        String transfer(String command) throws Exception {
            String epsv = send("EPSV");
            assertTrue(epsv, epsv.startsWith("229"));
            int dataPort = Integer.parseInt(epsv.replaceAll("\\D+(\\d+)\\D+$", "|$1").split("\\|")[1]);
            try (Socket data = new Socket(InetAddress.getByName("127.0.0.1"), dataPort)) {
                String reply = send(command);
                if (!reply.startsWith("150")) return reply;
                String content = readAll(data.getInputStream());
                assertTrue(in.readLine().startsWith("226"));
                return content;
            }
        }

        @Override
        public void close() throws Exception {
            socket.close();
        }
    }

    @Test
    public void ftpNeedsALogin() throws Exception {
        FtpServerManager.getInstance().start(context);
        try (Ftp ftp = new Ftp()) {
            for (String command : new String[]{"LIST", "CWD share", "RETR hello.txt", "SIZE hello.txt", "PASV", "PWD", "DELE hello.txt"}) {
                assertTrue(command, ftp.send(command).startsWith("530"));
            }
            assertFalse("unapproved account", ftp.login("anna", PASSWORD));
            assertFalse("anonymous is off by default", ftp.login("anonymous", "x"));
            assertFalse("the old built-in password is dead", ftp.login("admin", "wishare123"));
            assertTrue(ftp.send("LIST").startsWith("530"));
        }
    }

    @Test
    public void ftpFollowsTheSamePermissionsAsHttp() throws Exception {
        approveAnna();
        privateId = share("private");
        FtpServerManager.getInstance().start(context);
        try (Ftp ftp = new Ftp(); Ftp stranger = new Ftp()) {
            assertTrue(ftp.login("anna", PASSWORD));
            assertTrue("sessions are separate", stranger.send("LIST").startsWith("530"));

            String root = ftp.transfer("NLST");
            assertTrue(root, root.contains("share"));
            assertFalse(root, root.contains("private"));
            assertTrue(ftp.send("CWD private").startsWith("550"));
            assertTrue(ftp.send("CWD /private").startsWith("550"));
            assertTrue(ftp.send("CWD ../../../etc").startsWith("550"));
            assertTrue(ftp.send("CWD share/sub").startsWith("250"));
            assertEquals("nested file", ftp.transfer("RETR nested.txt"));
            ftp.send("REST 7");
            assertEquals("file", ftp.transfer("RETR nested.txt"));
            assertTrue(ftp.transfer("MLSD").contains("type=file;size=11;"));
            assertTrue(ftp.send("CDUP").startsWith("250"));

            for (String command : new String[]{"STOR x", "DELE hello.txt", "RNFR hello.txt", "MKD x", "RMD sub"}) {
                assertTrue(command, ftp.send(command).startsWith("550"));
            }
            assertTrue("no bouncing to other hosts", ftp.send("PORT 10,0,0,1,31,144").startsWith("501"));
            assertTrue("no low ports", ftp.send("PORT 127,0,0,1,0,80").startsWith("501"));

            acs.revoke(anna.id, shareId);
            assertTrue("revoking applies to open sessions", ftp.transfer("RETR hello.txt").startsWith("550"));
            assertEquals("", ftp.transfer("NLST"));
        }
    }

    @Test
    public void ftpSurvivesAStorageProviderThatThrows() throws Exception {
        approveAnna();
        FtpServerManager.getInstance().start(context);
        String session = login("anna");
        assertStatus(200, "POST", "/api/folders/" + shareId + "/mkdir", adminSession(), "{\"name\":\"broken\"}");
        try (Ftp ftp = new Ftp()) {
            assertTrue(ftp.login("anna", PASSWORD));
            assertTrue(ftp.send("CWD share/broken").startsWith("250"));
            ftp.send("EPSV");
            for (String command : new String[]{"LIST", "SIZE x", "RETR x", "CWD x"}) {
                String reply = ftp.send(command);
                assertTrue(command + " gave " + reply, reply.startsWith("451"));
            }
            assertTrue("the session goes on", ftp.send("CWD /share").startsWith("250"));
            assertTrue(ftp.transfer("NLST").contains("hello.txt"));
        }
        // The same failure while a ZIP is being written must not close the app either.
        http("POST", "/api/download-zip", session, "{\"ids\":[\"" + shareId + "\"]}");
        assertStatus(200, "GET", "/api/me", session, null);
    }

    private String adminSession() throws Exception {
        auth.createAdmin("boss", PASSWORD.toCharArray());
        return login("boss");
    }

    @Test
    public void ftpOwnerPasswordIsHashedAndLegacyValuesAreRemoved() throws Exception {
        android.content.SharedPreferences prefs = context.getSharedPreferences("localshare_settings", Context.MODE_PRIVATE);
        prefs.edit().putString("ftp_pass", "my old owner pass").putBoolean("ftp_anonymous", true).commit();
        FtpServerManager.getInstance().start(context);
        try (Ftp ftp = new Ftp()) {
            assertTrue(ftp.login("admin", "my old owner pass"));
        }
        assertFalse(prefs.contains("ftp_pass"));
        assertFalse(AppPreferences.isFtpAnonymousAllowed(context));
        assertFalse(prefs.getAll().toString().contains("my old owner pass"));

        prefs.edit().remove("ftp_pass_hash").putString("ftp_pass", "wishare123").commit();
        try (Ftp ftp = new Ftp()) {
            assertFalse("the shipped default must not survive", ftp.login("admin", "wishare123"));
        }
        assertFalse(AppPreferences.hasFtpPassword(context));
    }

    @Test
    public void ftpsModeRefusesPlaintextLogin() throws Exception {
        approveAnna();
        AppPreferences.setFtpSecure(context, true);
        FtpServerManager.getInstance().start(context);
        try (Ftp ftp = new Ftp()) {
            assertTrue(ftp.send("USER anna").startsWith("530"));
            assertTrue(ftp.send("AUTH TLS").startsWith("234"));
            javax.net.ssl.SSLContext tls = javax.net.ssl.SSLContext.getInstance("TLS");
            tls.init(null, new javax.net.ssl.TrustManager[]{new TrustEverything()}, null);
            javax.net.ssl.SSLSocket secure = (javax.net.ssl.SSLSocket) tls.getSocketFactory().createSocket(ftp.socket, "127.0.0.1", FTP_PORT, true);
            secure.startHandshake();
            BufferedReader in = new BufferedReader(new InputStreamReader(secure.getInputStream(), StandardCharsets.UTF_8));
            secure.getOutputStream().write(("USER anna\r\nPASS " + PASSWORD + "\r\nLIST\r\n").getBytes(StandardCharsets.UTF_8));
            assertTrue(in.readLine().startsWith("331"));
            assertTrue(in.readLine().startsWith("230"));
            assertTrue("file data must be encrypted too", in.readLine().startsWith("521"));
        }
    }

    /** The server's certificate is self-signed by design. */
    @android.annotation.SuppressLint({"CustomX509TrustManager", "TrustAllX509TrustManager"})
    private static class TrustEverything implements javax.net.ssl.X509TrustManager {
        @Override public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String type) {}
        @Override public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String type) {}
        @Override public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
    }

    @Test
    public void ownerStoppingFtpEndsOpenSessions() throws Exception {
        FtpServerManager.getInstance().start(context);
        try (Ftp ftp = new Ftp()) {
            FtpServerManager.getInstance().stop(context);
            String reply;
            try {
                reply = ftp.send("NOOP");
            } catch (java.io.IOException closed) {
                reply = null;
            }
            assertNotEquals("200 OK", reply);
        }
    }
}
