package com.localshare.persistence;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

public class DbHelper extends SQLiteOpenHelper {
    public static final String DB = "localshare.db";
    public static final int VER = 7;

    /** Selects an item and all of its descendants. Takes the item's opaque id as its only argument. */
    static final String SUBTREE_SQL = "WITH RECURSIVE tree(id) AS (VALUES(?) UNION "
            + "SELECT r.opaque_id FROM shared_resources r JOIN tree ON r.parent_opaque_id = tree.id) SELECT id FROM tree";

    private static DbHelper instance;
    private boolean scrubbedPlaintext;

    /** One shared connection pool per process, so the UI, HTTP and FTP threads never lock each other out. */
    public static synchronized DbHelper get(Context ctx){
        if(instance == null) instance = new DbHelper(ctx.getApplicationContext(), DB);
        return instance;
    }

    public DbHelper(Context ctx, String name){ super(ctx, name, null, VER); }

    @Override public void onConfigure(SQLiteDatabase db){
        // Overwrite deleted content with zeros so cleared passwords cannot be recovered from free pages.
        try(Cursor c = db.rawQuery("PRAGMA secure_delete=ON", null)){ c.moveToFirst(); }
    }

    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE users (id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, password_hash TEXT NOT NULL, created_at INTEGER NOT NULL, is_approved INTEGER NOT NULL DEFAULT 0, is_admin INTEGER NOT NULL DEFAULT 0, blocked_until INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE sessions (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, created_at INTEGER, expires_at INTEGER, last_seen INTEGER, ip TEXT, user_agent TEXT, FOREIGN KEY(user_id) REFERENCES users(id))");
        db.execSQL("CREATE TABLE access_requests (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, username TEXT, status TEXT NOT NULL, created_at INTEGER)");
        db.execSQL("CREATE TABLE shared_resources (opaque_id TEXT PRIMARY KEY, display_name TEXT NOT NULL, saf_uri TEXT NOT NULL, is_folder INTEGER NOT NULL, parent_opaque_id TEXT, added_at INTEGER)");
        db.execSQL("CREATE TABLE permissions (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, resource_opaque_id TEXT NOT NULL, grants TEXT NOT NULL, created_at INTEGER, UNIQUE(user_id, resource_opaque_id))");
        db.execSQL("CREATE TABLE transfer_logs (id TEXT PRIMARY KEY, user_id TEXT, resource_opaque_id TEXT, type TEXT, bytes INTEGER, started_at INTEGER, ended_at INTEGER, status TEXT)");
        db.execSQL("CREATE INDEX idx_sessions_user ON sessions(user_id)");
        db.execSQL("CREATE INDEX idx_permissions_user ON permissions(user_id)");
        createAuxTables(db);
        createDenialsTable(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldV, int newV){
        if(oldV<3){ db.execSQL("DROP TABLE IF EXISTS transfer_logs"); db.execSQL("CREATE TABLE transfer_logs (id TEXT PRIMARY KEY, user_id TEXT, resource_opaque_id TEXT, type TEXT, bytes INTEGER, started_at INTEGER, ended_at INTEGER, status TEXT)"); }
        if(oldV<6){
            addColumnIfMissing(db, "users", "is_admin", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(db, "users", "blocked_until", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(db, "sessions", "user_agent", "TEXT");
            createAuxTables(db);
            // DROP COLUMN needs a newer SQLite than minSdk ships, so the legacy column stays but is emptied and never used.
            if(hasColumn(db, "users", "plain_password")){
                db.execSQL("UPDATE users SET plain_password=NULL");
                scrubbedPlaintext = true;
            }
        }
        if(oldV<7){
            createDenialsTable(db);
            try(Cursor c = db.rawQuery("SELECT p.user_id, r.saf_uri FROM permissions p JOIN shared_resources r ON r.opaque_id=p.resource_opaque_id WHERE p.grants=''", null)){
                while(c.moveToNext()) db.execSQL("INSERT OR IGNORE INTO access_denials (user_id, item_key) VALUES (?,?)",
                        new Object[]{c.getString(0), SharedResourceDao.itemKey(c.getString(1))});
            }
        }
    }

    @Override public void onOpen(SQLiteDatabase db){
        super.onOpen(db);
        if(scrubbedPlaintext){
            // Old pages would otherwise linger in the write-ahead log.
            try(Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)){ c.moveToFirst(); }
            scrubbedPlaintext = false;
        }
    }

    private static void createAuxTables(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS excluded_resources (saf_uri TEXT PRIMARY KEY, opaque_id TEXT, excluded_at INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS download_stats (day_date TEXT PRIMARY KEY, download_count INTEGER, total_bytes INTEGER)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_resources_parent ON shared_resources(parent_opaque_id)");
    }

    /** Items the owner set to "No access" for someone. Kept apart from permissions, which go when a share ends. */
    private static void createDenialsTable(SQLiteDatabase db){
        db.execSQL("CREATE TABLE access_denials (user_id TEXT NOT NULL, item_key TEXT NOT NULL, PRIMARY KEY(user_id, item_key))");
    }

    private static void addColumnIfMissing(SQLiteDatabase db, String table, String column, String type){
        if(!hasColumn(db, table, column)) db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
    }

    static boolean hasColumn(SQLiteDatabase db, String table, String column){
        try(Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")", null)){
            int nameIdx = c.getColumnIndexOrThrow("name");
            while(c.moveToNext()) if(column.equals(c.getString(nameIdx))) return true;
            return false;
        }
    }
}
