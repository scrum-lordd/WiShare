package com.localshare.ftp;

import android.content.Context;
import android.util.Log;

import com.localshare.domain.model.PermissionType;
import com.localshare.domain.model.SharedResource;
import com.localshare.domain.model.User;
import com.localshare.domain.service.AccessControlService;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.persistence.TransferLogDao;
import com.localshare.persistence.UserDao;
import com.localshare.security.LoginThrottle;
import com.localshare.security.PasswordHasher;
import com.localshare.server.ServerRuntime;
import com.localshare.storage.SafStorageGateway;
import com.localshare.util.AppPreferences;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/** One FTP control connection. Read-only: files can be listed and downloaded, never changed. */
public class FtpSessionHandler implements Runnable {
    private static final String TAG = "FtpSessionHandler";
    private static final int IDLE_TIMEOUT_MS = 5 * 60 * 1000;
    private static final int DATA_TIMEOUT_MS = 15_000;
    private static final Set<String> COMMANDS_BEFORE_LOGIN = new HashSet<>(Arrays.asList(
            "USER", "PASS", "AUTH", "PBSZ", "PROT", "FEAT", "OPTS", "SYST", "NOOP", "QUIT"));

    private enum Login { NONE, USER, ANONYMOUS, OWNER }

    private static final class DirEntry {
        final String opaqueId;
        final String name;

        DirEntry(String opaqueId, String name) {
            this.opaqueId = opaqueId;
            this.name = name;
        }
    }

    private final Context context;
    private final FtpServer server;
    private final SafStorageGateway gateway;
    private final AccessControlService acs;
    private final SharedResourceDao resources;
    private final UserDao users;
    private final TransferLogDao transfers;
    private final InetAddress client;
    private volatile Socket controlSocket;
    private BufferedReader reader;
    private BufferedWriter writer;

    private Login login = Login.NONE;
    private String userId;
    private String userCandidate;
    private boolean controlTls;
    private boolean dataTls;
    private volatile ServerSocket passiveSocket;
    private int activePort;
    private long restOffset;
    private final List<DirEntry> path = new ArrayList<>();

    FtpSessionHandler(Socket socket, Context context, DbHelper db, FtpServer server) {
        this.controlSocket = socket;
        this.client = socket.getInetAddress();
        this.context = context;
        this.server = server;
        this.gateway = new SafStorageGateway(context, db);
        this.acs = new AccessControlService(db);
        this.resources = new SharedResourceDao(db);
        this.users = new UserDao(db);
        this.transfers = new TransferLogDao(db);
    }

    @Override
    public void run() {
        ServerRuntime runtime = ServerRuntime.getInstance();
        runtime.incActiveConnections();
        try {
            controlSocket.setSoTimeout(IDLE_TIMEOUT_MS);
            openStreams();
            reply("220 WiShare FTP server ready");
            for (String line; (line = reader.readLine()) != null; ) {
                line = line.trim();
                if (line.isEmpty()) continue;
                runtime.incTotalRequests();
                runtime.recordClientActivity(client.getHostAddress());
                int space = line.indexOf(' ');
                String command = (space < 0 ? line : line.substring(0, space)).toUpperCase(Locale.US);
                try {
                    handle(command, space < 0 ? "" : line.substring(space + 1).trim());
                } catch (RuntimeException e) {
                    // Storage providers are other apps and may throw anything. Uncaught, it would close WiShare.
                    Log.e(TAG, command + " failed", e);
                    reply("451 The phone couldn't complete that.");
                }
                if (command.equals("QUIT")) break;
            }
        } catch (IOException e) {
            Log.d(TAG, "FTP session ended: " + e.getMessage());
        } finally {
            runtime.decActiveConnections();
            close();
            server.removeSession(this);
        }
    }

    void close() {
        closeQuietly(passiveSocket);
        closeQuietly(controlSocket);
    }

    private void openStreams() throws IOException {
        reader = new BufferedReader(new InputStreamReader(controlSocket.getInputStream(), StandardCharsets.UTF_8));
        writer = new BufferedWriter(new OutputStreamWriter(controlSocket.getOutputStream(), StandardCharsets.UTF_8));
    }

    private void reply(String text) throws IOException {
        writer.write(text + "\r\n");
        writer.flush();
    }

    private void handle(String command, String arg) throws IOException {
        if (login == Login.NONE && !COMMANDS_BEFORE_LOGIN.contains(command)) {
            reply("530 Please log in with USER and PASS.");
            return;
        }
        switch (command) {
            case "USER": handleUser(arg); break;
            case "PASS": handlePass(arg); break;
            case "AUTH": handleAuth(arg); break;
            case "PBSZ": reply("200 PBSZ=0"); break;
            case "PROT": handleProt(arg); break;
            case "FEAT": reply("211-Features:\r\n UTF8\r\n AUTH TLS\r\n PBSZ\r\n PROT\r\n EPSV\r\n PASV\r\n REST STREAM\r\n SIZE\r\n MLST type*;size*;modify*;\r\n211 End"); break;
            case "OPTS": reply(arg.toUpperCase(Locale.US).startsWith("UTF8") ? "200 UTF8 mode enabled" : "501 Option not supported"); break;
            case "SYST": reply("215 UNIX Type: L8"); break;
            case "NOOP": case "MODE": case "STRU": reply("200 OK"); break;
            case "TYPE": reply("200 Type set"); break;
            case "QUIT": reply("221 Goodbye."); break;
            case "PWD": case "XPWD": reply("257 \"" + currentPath().replace("\"", "\"\"") + "\" is current directory."); break;
            case "CWD": case "XCWD": handleCwd(arg); break;
            case "CDUP": case "XCUP": handleCwd(".."); break;
            case "PASV": handlePasv(); break;
            case "EPSV": handleEpsv(); break;
            case "PORT": handlePort(arg); break;
            case "REST": handleRest(arg); break;
            case "LIST": case "NLST": case "MLSD": handleList(command); break;
            case "SIZE": handleSize(arg); break;
            case "RETR": handleRetr(arg); break;
            case "STOR": case "APPE": case "STOU": case "DELE": case "RMD": case "XRMD": case "MKD": case "XMKD": case "RNFR": case "RNTO":
                reply("550 This server is read-only.");
                break;
            default: reply("502 Command not implemented.");
        }
    }

    // --- Login -------------------------------------------------------------------------------

    private void resetLogin() {
        login = Login.NONE;
        userId = null;
        userCandidate = null;
        path.clear();
        restOffset = 0;
    }

    private void handleUser(String name) throws IOException {
        resetLogin();
        if (server.isSecure() && !controlTls) {
            reply("530 This server requires TLS. Use explicit FTP over TLS.");
            return;
        }
        userCandidate = name;
        reply("331 Password required.");
    }

    private void handlePass(String password) throws IOException {
        if (userCandidate == null) {
            reply("503 Log in with USER first.");
            return;
        }
        String name = userCandidate;
        resetLogin();
        if ("anonymous".equalsIgnoreCase(name) && AppPreferences.isFtpAnonymousAllowed(context)) {
            login = Login.ANONYMOUS;
        } else {
            String ip = client.getHostAddress();
            if (LoginThrottle.LOGIN.tryAcquire(ip, name) > 0) {
                reply("421 Too many attempts. Try again later.");
                close();
                return;
            }
            try {
                // Both checks always run, so the time taken does not reveal which accounts exist.
                boolean owner = AppPreferences.verifyFtpOwner(context, name, password);
                User user = users.findByUsername(name);
                boolean correct = PasswordHasher.verify(password.toCharArray(), user == null ? null : user.passwordHash);
                if (owner) {
                    login = Login.OWNER;
                } else if (correct && acs.isUserApproved(user.id)) {
                    login = Login.USER;
                    userId = user.id;
                }
            } finally {
                LoginThrottle.LOGIN.finish(ip, name, login != Login.NONE);
            }
            if (login == Login.NONE) {
                ServerRuntime.getInstance().log("DENIED", "Failed FTP sign-in", ip);
                reply("530 Login failed.");
                return;
            }
        }
        ServerRuntime.getInstance().log("LOGIN", name + " signed in over FTP", client.getHostAddress());
        reply("230 Logged in.");
    }

    private void handleAuth(String mechanism) throws IOException {
        if (controlTls || !("TLS".equalsIgnoreCase(mechanism) || "SSL".equalsIgnoreCase(mechanism))) {
            reply("504 Unsupported security mechanism");
            return;
        }
        SSLContext tls = FtpSslHelper.getSslContext();
        if (tls == null) {
            reply("431 TLS is unavailable");
            return;
        }
        reply("234 Enabling TLS");
        controlSocket = startTls(tls, controlSocket);
        controlTls = true;
        // Nothing sent before encryption may carry over, including a login.
        resetLogin();
        openStreams();
    }

    private static SSLSocket startTls(SSLContext tls, Socket socket) throws IOException {
        SSLSocket secured = (SSLSocket) tls.getSocketFactory().createSocket(socket, socket.getInetAddress().getHostAddress(), socket.getPort(), true);
        secured.setUseClientMode(false);
        secured.startHandshake();
        return secured;
    }

    private void handleProt(String level) throws IOException {
        if ("P".equalsIgnoreCase(level) && controlTls) dataTls = true;
        else if ("C".equalsIgnoreCase(level) && !server.isSecure()) dataTls = false;
        else {
            reply("504 Protection level not supported");
            return;
        }
        reply("200 Protection level set");
    }

    // --- Authorization -----------------------------------------------------------------------

    /** Checked on every operation, so revoking access takes effect in sessions that are already open. */
    private boolean allowed(String resourceId, PermissionType required) {
        switch (login) {
            case USER: return acs.hasPermission(userId, resourceId, required);
            case ANONYMOUS: return AppPreferences.isFtpAnonymousAllowed(context);
            case OWNER: return true;
            default: return false;
        }
    }

    /** What this login may see in the current folder. */
    private List<SafStorageGateway.ChildItem> visibleItems() {
        List<SafStorageGateway.ChildItem> items = new ArrayList<>();
        try {
            if (path.isEmpty()) {
                for (SharedResource root : resources.listRoots()) {
                    if (allowed(root.opaqueId, PermissionType.VIEW)) items.add(toItem(root));
                }
            } else {
                String folderId = path.get(path.size() - 1).opaqueId;
                if (!allowed(folderId, PermissionType.VIEW)) return items;
                for (SafStorageGateway.ChildItem child : gateway.listChildren(folderId)) {
                    if (allowed(child.opaqueId, PermissionType.VIEW)) items.add(child);
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "Folder unavailable", e);
        }
        return items;
    }

    private SafStorageGateway.ChildItem toItem(SharedResource root) {
        SafStorageGateway.ChildItem item = new SafStorageGateway.ChildItem();
        item.opaqueId = root.opaqueId;
        item.displayName = SafStorageGateway.cleanDisplayName(root.displayName);
        item.isFolder = root.isFolder;
        item.lastModified = root.addedAt;
        if (!root.isFolder) {
            try {
                item.size = gateway.getMeta(root.opaqueId).size;
            } catch (IOException missing) {
                item.size = 0;
            }
        }
        return item;
    }

    private SafStorageGateway.ChildItem find(String name, boolean folder) {
        SafStorageGateway.ChildItem ignoringCase = null;
        for (SafStorageGateway.ChildItem item : visibleItems()) {
            if (item.isFolder != folder) continue;
            if (item.displayName.equals(name)) return item;
            if (item.displayName.equalsIgnoreCase(name)) ignoringCase = item;
        }
        return ignoringCase;
    }

    // --- Navigation --------------------------------------------------------------------------

    private String currentPath() {
        StringBuilder sb = new StringBuilder();
        for (DirEntry entry : path) sb.append('/').append(entry.name);
        return sb.length() == 0 ? "/" : sb.toString();
    }

    /** Walks by name through folders this login can see. ".." stops at the root, so no path leads outside the share. */
    private void handleCwd(String target) throws IOException {
        List<DirEntry> before = new ArrayList<>(path);
        if (target.startsWith("/")) path.clear();
        for (String segment : target.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (segment.equals("..")) {
                if (!path.isEmpty()) path.remove(path.size() - 1);
                continue;
            }
            SafStorageGateway.ChildItem folder = find(segment, true);
            if (folder == null) {
                path.clear();
                path.addAll(before);
                reply("550 Folder not found.");
                return;
            }
            path.add(new DirEntry(folder.opaqueId, folder.displayName));
        }
        reply("250 Directory changed to " + currentPath());
    }

    // --- Data connections --------------------------------------------------------------------

    private int openPassive() throws IOException {
        closeQuietly(passiveSocket);
        activePort = 0;
        passiveSocket = new ServerSocket(0, 1, controlSocket.getLocalAddress());
        passiveSocket.setSoTimeout(DATA_TIMEOUT_MS);
        return passiveSocket.getLocalPort();
    }

    private void handlePasv() throws IOException {
        byte[] ip = controlSocket.getLocalAddress().getAddress();
        if (ip.length != 4) {
            reply("425 Use EPSV instead.");
            return;
        }
        int port = openPassive();
        reply(String.format(Locale.US, "227 Entering Passive Mode (%d,%d,%d,%d,%d,%d)", ip[0] & 255, ip[1] & 255, ip[2] & 255, ip[3] & 255, port >> 8, port & 255));
    }

    private void handleEpsv() throws IOException {
        reply("229 Entering Extended Passive Mode (|||" + openPassive() + "|)");
    }

    /** Only the client's own address is accepted, so the phone cannot be used to reach third parties. */
    private void handlePort(String arg) throws IOException {
        try {
            String[] p = arg.split(",");
            InetAddress host = InetAddress.getByName(p[0] + "." + p[1] + "." + p[2] + "." + p[3]);
            int port = Integer.parseInt(p[4]) * 256 + Integer.parseInt(p[5]);
            if (p.length == 6 && host.equals(client) && port >= 1024 && port <= 65535) {
                closeQuietly(passiveSocket);
                passiveSocket = null;
                activePort = port;
                reply("200 PORT command successful");
                return;
            }
        } catch (RuntimeException | IOException malformed) {
            Log.d(TAG, "Rejected PORT command");
        }
        reply("501 Illegal PORT command");
    }

    private Socket openData() throws IOException {
        Socket socket;
        if (passiveSocket != null) {
            try (ServerSocket listening = passiveSocket) {
                socket = listening.accept();
            } finally {
                passiveSocket = null;
            }
            if (!socket.getInetAddress().equals(client)) {
                socket.close();
                throw new IOException("Data connection came from another host");
            }
        } else if (activePort > 0) {
            socket = new Socket();
            socket.connect(new InetSocketAddress(client, activePort), DATA_TIMEOUT_MS);
            activePort = 0;
        } else {
            throw new IOException("No data connection requested");
        }
        if (!dataTls) return socket;
        try {
            return startTls(FtpSslHelper.getSslContext(), socket);
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    private boolean dataMayBeSent() throws IOException {
        if (!server.isSecure() || dataTls) return true;
        reply("521 Data connections must be encrypted. Send PROT P.");
        return false;
    }

    private void handleRest(String arg) throws IOException {
        try {
            long offset = Long.parseLong(arg);
            if (offset < 0) throw new NumberFormatException();
            restOffset = offset;
            reply("350 Restarting at " + offset);
        } catch (NumberFormatException e) {
            reply("501 Invalid offset");
        }
    }

    // --- Transfers ---------------------------------------------------------------------------

    private void handleList(String command) throws IOException {
        if (!dataMayBeSent()) return;
        List<SafStorageGateway.ChildItem> items = visibleItems();
        reply("150 Opening data connection");
        try (Socket data = openData(); BufferedWriter out = new BufferedWriter(new OutputStreamWriter(data.getOutputStream(), StandardCharsets.UTF_8))) {
            for (SafStorageGateway.ChildItem item : items) out.write(describe(command, item) + "\r\n");
        } catch (IOException e) {
            reply("425 Can't complete the data connection.");
            return;
        }
        reply("226 Transfer complete");
    }

    private static String describe(String command, SafStorageGateway.ChildItem item) {
        if (command.equals("NLST")) return item.displayName;
        Date modified = new Date(item.lastModified);
        if (command.equals("MLSD")) {
            SimpleDateFormat utc = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
            utc.setTimeZone(TimeZone.getTimeZone("UTC"));
            return (item.isFolder ? "type=dir;" : "type=file;size=" + item.size + ";") + "modify=" + utc.format(modified) + "; " + item.displayName;
        }
        return String.format(Locale.US, "%s 1 owner group %12d %s %s", item.isFolder ? "dr-xr-xr-x" : "-r--r--r--", item.size,
                new SimpleDateFormat("MMM dd HH:mm", Locale.US).format(modified), item.displayName);
    }

    private void handleSize(String name) throws IOException {
        SafStorageGateway.ChildItem file = find(name, false);
        reply(file == null ? "550 File not found." : "213 " + file.size);
    }

    private void handleRetr(String name) throws IOException {
        long offset = restOffset;
        restOffset = 0;
        if (!dataMayBeSent()) return;
        SafStorageGateway.ChildItem file = find(name, false);
        if (file == null || !allowed(file.opaqueId, PermissionType.DOWNLOAD)) {
            reply("550 File not found.");
            return;
        }
        SafStorageGateway.StreamResult content;
        try {
            content = gateway.openForDownload(file.opaqueId, offset > 0 ? "bytes=" + offset + "-" : null);
        } catch (IOException e) {
            reply("550 File unavailable.");
            return;
        }
        long sent = 0;
        try (InputStream in = content.inputStream) {
            if (offset > 0 && !content.isPartial) {
                reply("554 Can't resume at that position.");
                return;
            }
            reply("150 Opening data connection for " + file.displayName);
            try (Socket data = openData(); OutputStream out = data.getOutputStream()) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) != -1; sent += n) {
                    out.write(buffer, 0, n);
                    ServerRuntime.getInstance().addBytesServed(n);
                }
            }
        } catch (IOException e) {
            reply("426 Transfer aborted.");
            return;
        }
        ServerRuntime.getInstance().recordDownload(context, sent);
        ServerRuntime.getInstance().log("DOWNLOAD", file.displayName + " (FTP)", client.getHostAddress());
        transfers.record(userId != null ? userId : "ftp", file.opaqueId, "DOWNLOAD", sent);
        reply("226 Transfer complete");
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        try {
            if (closeable != null) closeable.close();
        } catch (IOException ignore) {
        }
    }
}
