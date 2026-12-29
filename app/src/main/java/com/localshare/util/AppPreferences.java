package com.localshare.util;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;

import com.localshare.security.PasswordHasher;

public final class AppPreferences {
    public static final int DEFAULT_PORT = 8080;
    public static final int DEFAULT_FTP_PORT = 2121;
    public static final String DEFAULT_FTP_USER = "admin";
    public static final int MIN_PORT = 1024;
    public static final int MAX_PORT = 65535;
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";
    public static final String THEME_SYSTEM = "system";

    private static final String PREFS_NAME = "localshare_settings";
    private static final String KEY_PORT = "server_port";
    private static final String KEY_THEME = "app_theme";
    private static final String KEY_FTP_PORT = "ftp_port";
    private static final String KEY_FTP_SECURE = "ftp_secure";
    private static final String KEY_FTP_USER = "ftp_user";
    private static final String KEY_FTP_PASS_HASH = "ftp_pass_hash";
    // Anonymous FTP used to default to on and was saved that way without a choice being made,
    // so the opt-in lives under a new key and the old one is dropped.
    private static final String KEY_FTP_ANONYMOUS = "ftp_anonymous_opt_in";
    private static final String LEGACY_KEY_FTP_ANONYMOUS = "ftp_anonymous";
    private static final String LEGACY_KEY_FTP_PASS = "ftp_pass";
    private static final String LEGACY_DEFAULT_FTP_PASS = "wishare123";

    private AppPreferences() {}

    private static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Hashes an FTP password saved by an older version and removes the plaintext. Slow: call off the main thread. */
    public static synchronized void migrateLegacyFtpSettings(Context context) {
        SharedPreferences prefs = getPrefs(context);
        String legacy = prefs.getString(LEGACY_KEY_FTP_PASS, null);
        if (legacy == null && !prefs.contains(LEGACY_KEY_FTP_ANONYMOUS)) return;
        SharedPreferences.Editor editor = prefs.edit();
        // The old shipped default was public knowledge, so it must not survive as a valid login.
        if (legacy != null && !legacy.isEmpty() && !legacy.equals(LEGACY_DEFAULT_FTP_PASS)) {
            editor.putString(KEY_FTP_PASS_HASH, PasswordHasher.hashToString(legacy.toCharArray()));
        }
        editor.remove(LEGACY_KEY_FTP_PASS).remove(LEGACY_KEY_FTP_ANONYMOUS).commit();
    }

    public static int getServerPort(Context context) {
        return getPrefs(context).getInt(KEY_PORT, DEFAULT_PORT);
    }

    public static void setServerPort(Context context, int port) {
        getPrefs(context).edit().putInt(KEY_PORT, port).apply();
    }

    public static int getFtpPort(Context context) {
        return getPrefs(context).getInt(KEY_FTP_PORT, DEFAULT_FTP_PORT);
    }

    public static void setFtpPort(Context context, int port) {
        getPrefs(context).edit().putInt(KEY_FTP_PORT, port).apply();
    }

    public static boolean isFtpSecure(Context context) {
        return getPrefs(context).getBoolean(KEY_FTP_SECURE, false);
    }

    public static void setFtpSecure(Context context, boolean secure) {
        getPrefs(context).edit().putBoolean(KEY_FTP_SECURE, secure).apply();
    }

    public static boolean isFtpAnonymousAllowed(Context context) {
        return getPrefs(context).getBoolean(KEY_FTP_ANONYMOUS, false);
    }

    public static void setFtpAnonymousAllowed(Context context, boolean allowed) {
        getPrefs(context).edit().putBoolean(KEY_FTP_ANONYMOUS, allowed).apply();
    }

    public static String getFtpUsername(Context context) {
        return getPrefs(context).getString(KEY_FTP_USER, DEFAULT_FTP_USER);
    }

    public static void setFtpUsername(Context context, String username) {
        getPrefs(context).edit().putString(KEY_FTP_USER, username).apply();
    }

    public static boolean hasFtpPassword(Context context) {
        return getPrefs(context).contains(KEY_FTP_PASS_HASH);
    }

    /** Stores only a salted hash. Slow: call off the main thread. */
    public static void setFtpPassword(Context context, String password) {
        getPrefs(context).edit()
                .putString(KEY_FTP_PASS_HASH, PasswordHasher.hashToString(password.toCharArray()))
                .remove(LEGACY_KEY_FTP_PASS)
                .apply();
    }

    /** The owner login stays disabled until the owner sets a password. */
    public static boolean verifyFtpOwner(Context context, String username, String password) {
        migrateLegacyFtpSettings(context);
        String hash = getPrefs(context).getString(KEY_FTP_PASS_HASH, null);
        return PasswordHasher.verify(password.toCharArray(), getFtpUsername(context).equalsIgnoreCase(username) ? hash : null);
    }

    public static String getTheme(Context context) {
        return getPrefs(context).getString(KEY_THEME, THEME_SYSTEM);
    }

    public static void setTheme(Context context, String theme) {
        getPrefs(context).edit().putString(KEY_THEME, theme).apply();
        applyTheme(theme);
    }

    public static void applyTheme(String theme) {
        int mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        if (THEME_LIGHT.equals(theme)) mode = AppCompatDelegate.MODE_NIGHT_NO;
        else if (THEME_DARK.equals(theme)) mode = AppCompatDelegate.MODE_NIGHT_YES;
        AppCompatDelegate.setDefaultNightMode(mode);
    }
}
