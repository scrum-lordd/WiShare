package com.localshare.ftp;

import android.content.Context;
import android.content.Intent;

import com.localshare.persistence.DbHelper;
import com.localshare.util.AppPreferences;
import com.localshare.util.NetworkUtil;

import java.io.IOException;

public class FtpServerManager {
    public static final String BROADCAST_FTP_STATUS = "com.localshare.FTP_STATUS";
    private static final FtpServerManager INSTANCE = new FtpServerManager();
    private FtpServer ftpServer;

    public static FtpServerManager getInstance() {
        return INSTANCE;
    }

    private FtpServerManager() {}

    public synchronized boolean isRunning() {
        return ftpServer != null && ftpServer.isRunning();
    }

    public synchronized int getPort() {
        return ftpServer != null ? ftpServer.getPort() : AppPreferences.DEFAULT_FTP_PORT;
    }

    public synchronized boolean isSecure() {
        return ftpServer != null && ftpServer.isSecure();
    }

    public synchronized void start(Context context) throws IOException {
        if (isRunning()) return;
        FtpServer starting = new FtpServer(context, DbHelper.get(context));
        starting.start();
        ftpServer = starting;
        broadcastStatus(context);
    }

    public synchronized void stop(Context context) {
        if (ftpServer != null) ftpServer.stop();
        ftpServer = null;
        broadcastStatus(context);
    }

    private void broadcastStatus(Context context) {
        context.sendBroadcast(new Intent(BROADCAST_FTP_STATUS).setPackage(context.getPackageName()));
    }

    public synchronized String getFtpUrl(Context context) {
        String ip = NetworkUtil.getLocalIpv4();
        // The server speaks explicit TLS (AUTH TLS), which clients address as ftp:// or ftpes://, never ftps://.
        boolean secure = isRunning() ? isSecure() : AppPreferences.isFtpSecure(context);
        int port = isRunning() ? getPort() : AppPreferences.getFtpPort(context);
        return (secure ? "ftpes://" : "ftp://") + (ip == null ? "127.0.0.1" : ip) + ":" + port;
    }
}
