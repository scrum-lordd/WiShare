package com.localshare.server;

import android.content.Context;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.localshare.persistence.DbHelper;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Live counters and the in-memory activity log shared by the HTTP server, the FTP server and the UI. */
public class ServerRuntime {
    private static final String TAG = "ServerRuntime";
    private static final long ACTIVE_DEVICE_WINDOW_MS = 60_000;
    private static final long REQUEST_WINDOW_MS = 3_000;
    private static final long RATE_IDLE_MS = 2_500;
    private static final double FULL_LOAD_BYTES_PER_SEC = 20 * 1024 * 1024;
    private static final int MAX_LOG_ENTRIES = 300;
    private static ServerRuntime instance;

    private final AtomicInteger activeConnections = new AtomicInteger();
    private final AtomicLong totalRequests = new AtomicLong();
    private final ConcurrentHashMap<String, Long> activeClientIps = new ConcurrentHashMap<>();
    private final LinkedList<Long> recentRequests = new LinkedList<>();
    private final AtomicLong intervalBytes = new AtomicLong();
    private volatile long lastRateTime = System.currentTimeMillis();
    private volatile double currentRate;
    private final LinkedList<LogEntry> logs = new LinkedList<>();
    private final List<LogListener> logListeners = new CopyOnWriteArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface LogListener {
        void onNewLog(LogEntry entry);

        void onLogsCleared();
    }

    public static class LogEntry {
        public final long timestamp;
        public final String tag;
        public final String message;
        public final String clientIp;

        public LogEntry(long timestamp, String tag, String message, String clientIp) {
            this.timestamp = timestamp;
            this.tag = tag;
            this.message = message;
            this.clientIp = clientIp == null ? "127.0.0.1" : clientIp;
        }
    }

    public static class DayStat {
        public final String dayName;
        public final String date;
        public final int downloadCount;
        public final long totalBytes;

        public DayStat(String dayName, String date, int downloadCount, long totalBytes) {
            this.dayName = dayName;
            this.date = date;
            this.downloadCount = downloadCount;
            this.totalBytes = totalBytes;
        }
    }

    private ServerRuntime() {}

    public static synchronized ServerRuntime getInstance() {
        if (instance == null) instance = new ServerRuntime();
        return instance;
    }

    public void onServerStarted() {
        resetLiveCounters();
        log("SERVER", "Server started", null);
    }

    public void onServerStopped() {
        resetLiveCounters();
        intervalBytes.set(0);
        currentRate = 0;
        log("STOPPED", "Server stopped", null);
    }

    private void resetLiveCounters() {
        activeConnections.set(0);
        activeClientIps.clear();
        synchronized (recentRequests) {
            recentRequests.clear();
        }
    }

    public void incActiveConnections() {
        activeConnections.incrementAndGet();
    }

    public void decActiveConnections() {
        activeConnections.updateAndGet(n -> Math.max(0, n - 1));
    }

    public void recordClientActivity(String ip) {
        long now = System.currentTimeMillis();
        if (ip != null && !ip.isEmpty()) activeClientIps.put(ip, now);
        synchronized (recentRequests) {
            recentRequests.addLast(now);
            dropOldRequests(now);
        }
    }

    private void dropOldRequests(long now) {
        while (!recentRequests.isEmpty() && now - recentRequests.peekFirst() > REQUEST_WINDOW_MS) recentRequests.removeFirst();
    }

    public int getActiveDevicesCount() {
        long now = System.currentTimeMillis();
        activeClientIps.values().removeIf(seen -> now - seen > ACTIVE_DEVICE_WINDOW_MS);
        return activeClientIps.size();
    }

    public void incTotalRequests() {
        totalRequests.incrementAndGet();
    }

    public long getTotalRequests() {
        return totalRequests.get();
    }

    public void addBytesServed(long bytes) {
        if (bytes <= 0) return;
        intervalBytes.addAndGet(bytes);
        updateRate(500);
    }

    private synchronized void updateRate(long minIntervalMs) {
        long now = System.currentTimeMillis();
        long elapsed = now - lastRateTime;
        if (elapsed < minIntervalMs) return;
        long bytes = intervalBytes.getAndSet(0);
        if (bytes > 0 || elapsed > RATE_IDLE_MS) {
            currentRate = bytes * 1000.0 / Math.max(elapsed, 1);
            lastRateTime = now;
        }
    }

    public double getCurrentServingRate() {
        updateRate(200);
        return currentRate;
    }

    /** The highest of worker usage, request rate and bandwidth, as a percentage. */
    public int getServerLoadPercent() {
        int connections = activeConnections.get();
        int recent;
        synchronized (recentRequests) {
            dropOldRequests(System.currentTimeMillis());
            recent = recentRequests.size();
        }
        double load = Math.max(connections * 100.0 / ServerConfig.MAX_THREADS,
                Math.max(recent * 5.0, currentRate / FULL_LOAD_BYTES_PER_SEC * 100));
        if (connections > 0 || currentRate > 0) load = Math.max(load, 5);
        return (int) Math.min(100, Math.round(load));
    }

    public void log(String tag, String message, String clientIp) {
        LogEntry entry = new LogEntry(System.currentTimeMillis(), tag, message, clientIp);
        synchronized (logs) {
            if (logs.size() >= MAX_LOG_ENTRIES) logs.removeLast();
            logs.addFirst(entry);
        }
        mainHandler.post(() -> {
            for (LogListener listener : logListeners) listener.onNewLog(entry);
        });
    }

    /** Newest first. */
    public List<LogEntry> getLogs() {
        synchronized (logs) {
            return new ArrayList<>(logs);
        }
    }

    public void clearLogs() {
        synchronized (logs) {
            logs.clear();
        }
        mainHandler.post(() -> {
            for (LogListener listener : logListeners) listener.onLogsCleared();
        });
    }

    public void addLogListener(LogListener listener) {
        logListeners.add(listener);
    }

    public void removeLogListener(LogListener listener) {
        logListeners.remove(listener);
    }

    /** Adds one download to today's total. Call from a server thread. */
    public void recordDownload(Context context, long bytes) {
        try {
            String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            android.database.sqlite.SQLiteDatabase db = DbHelper.get(context).getWritableDatabase();
            db.execSQL("INSERT OR IGNORE INTO download_stats (day_date, download_count, total_bytes) VALUES (?,0,0)", new Object[]{today});
            db.execSQL("UPDATE download_stats SET download_count=download_count+1, total_bytes=total_bytes+? WHERE day_date=?", new Object[]{bytes, today});
        } catch (Exception e) {
            Log.w(TAG, "Could not record download", e);
        }
    }

    /** The last seven days, oldest first. */
    public List<DayStat> getWeeklyStats(Context context) {
        SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        SimpleDateFormat dayFormat = new SimpleDateFormat("EEE", Locale.US);
        Calendar day = Calendar.getInstance();
        day.add(Calendar.DAY_OF_YEAR, -6);
        Map<String, long[]> totals = new HashMap<>();
        try (Cursor c = DbHelper.get(context).getReadableDatabase().rawQuery(
                "SELECT day_date, download_count, total_bytes FROM download_stats WHERE day_date>=?", new String[]{dateFormat.format(day.getTime())})) {
            while (c.moveToNext()) totals.put(c.getString(0), new long[]{c.getLong(1), c.getLong(2)});
        }
        List<DayStat> stats = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            String date = dateFormat.format(day.getTime());
            long[] total = totals.containsKey(date) ? totals.get(date) : new long[2];
            stats.add(new DayStat(dayFormat.format(day.getTime()), date, (int) total[0], total[1]));
            day.add(Calendar.DAY_OF_YEAR, 1);
        }
        return stats;
    }
}
