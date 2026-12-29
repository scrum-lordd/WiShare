package com.localshare;

import android.app.Application;

import com.localshare.persistence.DbHelper;
import com.localshare.util.AppPreferences;

public class LocalShareApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        AppPreferences.applyTheme(AppPreferences.getTheme(this));
        // Opening the database here runs any pending migration before the UI or servers use it.
        DbHelper.get(this).getWritableDatabase();
        new Thread(() -> AppPreferences.migrateLegacyFtpSettings(this), "settings-migration").start();
    }
}
