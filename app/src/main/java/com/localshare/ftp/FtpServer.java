package com.localshare.ftp;

import android.content.Context;
import android.util.Log;

import com.localshare.persistence.DbHelper;
import com.localshare.server.ServerRuntime;
import com.localshare.util.AppPreferences;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class FtpServer {
    private static final String TAG = "FtpServer";
    private static final int MAX_SESSIONS = 32;
    private final Context context;
    private final DbHelper dbHelper;
    private final int port;
    private final boolean secure;
    private final Set<FtpSessionHandler> sessions = ConcurrentHashMap.newKeySet();
    private ServerSocket serverSocket;
    private ExecutorService threadPool;
    private volatile boolean running;

    public FtpServer(Context context, DbHelper dbHelper) {
        this.context = context.getApplicationContext();
        this.dbHelper = dbHelper;
        this.port = AppPreferences.getFtpPort(this.context);
        this.secure = AppPreferences.isFtpSecure(this.context);
    }

    public synchronized void start() throws IOException {
        if (running) return;
        serverSocket = new ServerSocket(port);
        threadPool = Executors.newCachedThreadPool();
        running = true;
        new Thread(this::acceptLoop, "ftp-accept").start();
        ServerRuntime.getInstance().log("SERVER", "FTP server started on port " + port + (secure ? " (TLS required)" : ""), null);
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                if (sessions.size() >= MAX_SESSIONS) {
                    socket.close();
                    continue;
                }
                FtpSessionHandler session = new FtpSessionHandler(socket, context, dbHelper, this);
                sessions.add(session);
                try {
                    threadPool.execute(session);
                } catch (RejectedExecutionException stopped) {
                    session.close();
                }
            } catch (IOException e) {
                if (running) Log.w(TAG, "Could not accept FTP connection", e);
            }
        }
    }

    public synchronized void stop() {
        if (!running) return;
        running = false;
        try {
            serverSocket.close();
        } catch (IOException ignore) {
        }
        for (FtpSessionHandler session : sessions) session.close();
        threadPool.shutdownNow();
        ServerRuntime.getInstance().log("STOPPED", "FTP server stopped", null);
    }

    void removeSession(FtpSessionHandler session) {
        sessions.remove(session);
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return port;
    }

    public boolean isSecure() {
        return secure;
    }
}
