package com.localshare.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import com.localshare.MainActivity;
import com.localshare.R;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SessionDao;
import com.localshare.server.HttpRoutes;
import com.localshare.server.LocalHttpServer;
import com.localshare.server.ServerConfig;
import com.localshare.server.ServerRuntime;
import com.localshare.util.AppPreferences;
import com.localshare.util.NetworkUtil;

import java.io.IOException;

public class FileShareService extends Service {
    public static final String ACTION_START = "START";
    public static final String ACTION_STOP = "STOP";
    public static final String BROADCAST_STATUS = "com.localshare.STATUS";
    public static final String BROADCAST_REQUESTS_UPDATED = "com.localshare.REQUESTS_UPDATED";
    private static final String TAG = "FileShareService";
    private static final String CHANNEL = "server_channel";
    private static final int NOTIF_ID = 1001;

    /** Port of the running server, or 0. Lets a recreated activity show the real state. */
    private static volatile int runningPort;
    private LocalHttpServer server;

    public static boolean isRunning() {
        return runningPort != 0;
    }

    public static int getRunningPort() {
        return runningPort;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Server status", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Shown while WiShare is serving files");
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_START.equals(intent.getAction())) startServer();
        else stopSelf();
        return START_NOT_STICKY;
    }

    private void startServer() {
        // Android requires the notification within seconds of startForegroundService, whatever happens next.
        showNotification("Starting…");
        if (server != null) {
            broadcastStatus(null);
            return;
        }
        try {
            DbHelper db = DbHelper.get(this);
            new SessionDao(db).deleteExpired(System.currentTimeMillis());
            LocalHttpServer starting = HttpRoutes.createServer(this, db, AppPreferences.getServerPort(this));
            runningPort = starting.start();
            server = starting;
            ServerRuntime.getInstance().onServerStarted();
            String ip = NetworkUtil.getLocalIpv4();
            showNotification("http://" + (ip == null ? ServerConfig.BIND_HOST : ip) + ":" + runningPort + "/");
            broadcastStatus(null);
        } catch (IOException e) {
            Log.e(TAG, "Server failed to start", e);
            broadcastStatus("No free port. Choose another one in Settings.");
            stopSelf();
        }
    }

    private void showNotification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification = new NotificationCompat.Builder(this, CHANNEL)
                .setContentTitle("WiShare is sharing files")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    @Override
    public void onDestroy() {
        if (server != null) {
            server.stop();
            server = null;
            runningPort = 0;
            ServerRuntime.getInstance().onServerStopped();
            broadcastStatus(null);
        }
        super.onDestroy();
    }

    private void broadcastStatus(String error) {
        Intent intent = new Intent(BROADCAST_STATUS).setPackage(getPackageName());
        if (error != null) intent.putExtra("error", error);
        sendBroadcast(intent);
    }
}
