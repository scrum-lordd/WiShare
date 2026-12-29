package com.localshare.persistence;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import com.localshare.domain.model.SharedResource;
import com.localshare.security.SecureTokenGenerator;

import java.util.ArrayList;
import java.util.List;

public class SharedResourceDao {
    private final DbHelper h;

    public SharedResourceDao(DbHelper h) {
        this.h = h;
    }

    public String insert(String displayName, String safUri, boolean isFolder, String parentOpaqueId) {
        String opaqueId = SecureTokenGenerator.generateOpaqueId();
        ContentValues cv = new ContentValues();
        cv.put("opaque_id", opaqueId);
        cv.put("display_name", displayName);
        cv.put("saf_uri", safUri);
        cv.put("is_folder", isFolder ? 1 : 0);
        cv.put("parent_opaque_id", parentOpaqueId);
        cv.put("added_at", System.currentTimeMillis());
        this.h.getWritableDatabase().insertOrThrow("shared_resources", null, cv);
        return opaqueId;
    }

    public List<SharedResource> listAll() {
        List<SharedResource> list = new ArrayList<>();
        SQLiteDatabase db = this.h.getReadableDatabase();
        try (Cursor c = db.query("shared_resources", null, null, null, null, null, "added_at DESC")) {
            while (c.moveToNext()) {
                list.add(fromCursor(c));
            }
        }
        return list;
    }

    public List<SharedResource> listRoots() {
        List<SharedResource> list = new ArrayList<>();
        SQLiteDatabase db = this.h.getReadableDatabase();
        try (Cursor c = db.query("shared_resources", null, "parent_opaque_id IS NULL OR parent_opaque_id=''", null, null, null, "added_at DESC")) {
            while (c.moveToNext()) {
                list.add(fromCursor(c));
            }
        }
        return list;
    }

    /**
     * Names the file or folder itself: storage provider plus document id. Unlike the opaque id it survives sharing the item
     * again, and unlike the URI it is the same whether the item is shared directly or reached through a parent folder.
     */
    public static String itemKey(String safUri) {
        Uri uri = Uri.parse(safUri);
        List<String> path = uri.getPathSegments();
        int last = path.size() - 1;
        boolean document = last > 0 && (path.get(last - 1).equals("document") || path.get(last - 1).equals("tree"));
        return document ? uri.getAuthority() + "/" + path.get(last) : safUri;
    }

    /** Shares a top-level item and returns its id, or null when it is already shared. */
    public String addRoot(String displayName, String safUri, boolean isFolder) {
        SQLiteDatabase db = this.h.getWritableDatabase();
        try (Cursor c = db.rawQuery("SELECT 1 FROM shared_resources WHERE saf_uri=? AND parent_opaque_id IS NULL", new String[]{safUri})) {
            if (c.moveToFirst()) return null;
        }
        String id = SecureTokenGenerator.generateOpaqueId();
        db.delete("excluded_resources", "saf_uri=?", new String[]{safUri});
        db.execSQL("INSERT INTO shared_resources (opaque_id, display_name, saf_uri, is_folder, added_at) VALUES (?,?,?,?,?)",
                new Object[]{id, displayName, safUri, isFolder ? 1 : 0, System.currentTimeMillis()});
        return id;
    }

    /** Stops sharing everything and clears statistics. Accounts, "No access" choices and the files themselves are kept. */
    public void reset() {
        SQLiteDatabase db = this.h.getWritableDatabase();
        db.beginTransaction();
        try {
            for (String table : new String[]{"shared_resources", "permissions", "excluded_resources", "download_stats"}) db.delete(table, null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public SharedResource findById(String opaqueId) {
        try (Cursor c = this.h.getReadableDatabase().query("shared_resources", null, "opaque_id=?", new String[]{opaqueId}, null, null, null)) {
            return c.moveToFirst() ? fromCursor(c) : null;
        }
    }

    private static SharedResource fromCursor(Cursor c) {
        SharedResource r = new SharedResource();
        r.opaqueId = c.getString(c.getColumnIndexOrThrow("opaque_id"));
        r.displayName = c.getString(c.getColumnIndexOrThrow("display_name"));
        r.safUri = c.getString(c.getColumnIndexOrThrow("saf_uri"));
        r.isFolder = c.getInt(c.getColumnIndexOrThrow("is_folder")) == 1;
        r.parentOpaqueId = c.getString(c.getColumnIndexOrThrow("parent_opaque_id"));
        r.addedAt = c.getLong(c.getColumnIndexOrThrow("added_at"));
        return r;
    }

    public static void deletePermissionsInSubtree(SQLiteDatabase db, String opaqueId, String userId) {
        db.execSQL("DELETE FROM permissions WHERE resource_opaque_id IN (" + DbHelper.SUBTREE_SQL + ") AND user_id=?", new Object[]{opaqueId, userId});
    }

    /** Removes an item, everything cached beneath it, and every permission on them. Files on storage are untouched. */
    public void delete(String opaqueId) {
        SQLiteDatabase db = this.h.getWritableDatabase();
        db.beginTransaction();
        try {
            db.execSQL("DELETE FROM permissions WHERE resource_opaque_id IN (" + DbHelper.SUBTREE_SQL + ")", new Object[]{opaqueId});
            db.execSQL("DELETE FROM shared_resources WHERE opaque_id IN (" + DbHelper.SUBTREE_SQL + ")", new Object[]{opaqueId});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void excludeResource(String opaqueId, String safUri) {
        SQLiteDatabase db = this.h.getWritableDatabase();
        if (safUri != null && !safUri.isEmpty()) {
            ContentValues cv = new ContentValues();
            cv.put("saf_uri", safUri);
            cv.put("opaque_id", opaqueId);
            cv.put("excluded_at", System.currentTimeMillis());
            db.insertWithOnConflict("excluded_resources", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
        if (opaqueId != null && !opaqueId.isEmpty()) {
            delete(opaqueId);
        }
    }
}
