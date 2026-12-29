package com.localshare.domain.service;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.localshare.domain.model.PermissionType;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.security.SecureTokenGenerator;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

/** The single place that decides who may touch a shared item. HTTP and FTP both go through it. */
public class AccessControlService {
    private static final int MAX_DEPTH = 100;
    private static final EnumSet<PermissionType> READ = EnumSet.of(PermissionType.VIEW, PermissionType.DOWNLOAD);

    private final DbHelper dbHelper;

    public AccessControlService(DbHelper h){ dbHelper = h; }

    /**
     * Default deny. The record closest to the item decides: its own, otherwise the nearest parent folder's.
     * With no record anywhere, or if any folder above it is no longer shared, access is refused.
     * The owner's "No access" choices are kept per file rather than per share, so they outlive the share they were made on.
     */
    public boolean hasPermission(String userId, String resourceOpaqueId, PermissionType required){
        if(resourceOpaqueId==null || !isUserApproved(userId)) return false;
        if(isAdmin(userId)) return true;

        SQLiteDatabase db = dbHelper.getReadableDatabase();
        Set<String> denied = deniedItems(userId);
        EnumSet<PermissionType> decision = null;
        String current = resourceOpaqueId;
        for(int depth=0; depth<MAX_DEPTH; depth++){
            String parent;
            try(Cursor c = db.rawQuery("SELECT r.parent_opaque_id, p.grants, e.saf_uri, r.saf_uri FROM shared_resources r "
                    + "LEFT JOIN permissions p ON p.resource_opaque_id=r.opaque_id AND p.user_id=? "
                    + "LEFT JOIN excluded_resources e ON e.saf_uri=r.saf_uri WHERE r.opaque_id=?", new String[]{userId, current})){
                if(!c.moveToFirst() || !c.isNull(2)) return false;
                parent = c.getString(0);
                if(decision==null){
                    if(!denied.isEmpty() && denied.contains(SharedResourceDao.itemKey(c.getString(3)))) decision = EnumSet.noneOf(PermissionType.class);
                    else if(!c.isNull(1)) decision = parse(c.getString(1));
                }
            }
            if(parent==null || parent.isEmpty()) return decision!=null && decision.contains(required);
            current = parent;
        }
        return false;
    }

    /** The owner's own choice for this person and item. It replaces an earlier "No access". */
    public void grant(String userId, String resourceId, EnumSet<PermissionType> grants){
        SQLiteDatabase db = dbHelper.getWritableDatabase();
        db.beginTransaction();
        try{
            db.delete("access_denials", "user_id=? AND item_key=?", new String[]{userId, keyOf(resourceId)});
            save(db, "REPLACE", userId, resourceId, grants);
            db.setTransactionSuccessful();
        }finally{
            db.endTransaction();
        }
    }

    private static void save(SQLiteDatabase db, String onConflict, String userId, String resourceId, EnumSet<PermissionType> grants){
        db.execSQL("INSERT OR " + onConflict + " INTO permissions (id, user_id, resource_opaque_id, grants, created_at) VALUES (?,?,?,?,?)",
                new Object[]{SecureTokenGenerator.generateOpaqueId(), userId, resourceId, serialize(grants), System.currentTimeMillis()});
    }

    public void grantRead(String userId, String resourceId){
        grant(userId, resourceId, READ);
    }

    /**
     * The automatic grant made when an item is shared or a person is approved. It never touches a choice the owner made:
     * an existing record is kept, and nothing is granted on an item the person was denied, or on one inside it.
     * Returns whether the person was left out because of such a denial.
     */
    public boolean grantReadUnlessDenied(String userId, String resourceId){
        String key = keyOf(resourceId);
        for(String denied: deniedItems(userId)) if(key.equals(denied) || key.startsWith(denied + "/")) return false;
        save(dbHelper.getWritableDatabase(), "IGNORE", userId, resourceId, READ);
        return true;
    }

    /**
     * Called when the owner shares a new item: everyone already approved gets an explicit read permission on it, except
     * people the owner denied it to before. Returns how many were left out.
     */
    public int grantReadToApprovedUsers(String resourceId){
        int leftOut = 0;
        try(Cursor c = dbHelper.getReadableDatabase().rawQuery("SELECT id FROM users WHERE is_approved=1 AND is_admin=0", null)){
            while(c.moveToNext()) if(!grantReadUnlessDenied(c.getString(0), resourceId)) leftOut++;
        }
        return leftOut;
    }

    /** Keeps denials attached to an item, and to anything inside it, when it is renamed. */
    public void itemRenamed(String oldKey, String newKey){
        dbHelper.getWritableDatabase().execSQL("UPDATE OR REPLACE access_denials SET item_key=? || substr(item_key, length(?)+1) "
                + "WHERE item_key=? OR instr(item_key, ? || '/')=1", new Object[]{newKey, oldKey, oldKey, oldKey});
    }

    private Set<String> deniedItems(String userId){
        Set<String> keys = new HashSet<>();
        try(Cursor c = dbHelper.getReadableDatabase().rawQuery("SELECT item_key FROM access_denials WHERE user_id=?", new String[]{userId})){
            while(c.moveToNext()) keys.add(c.getString(0));
        }
        return keys;
    }

    private String keyOf(String resourceId){
        try(Cursor c = dbHelper.getReadableDatabase().rawQuery("SELECT saf_uri FROM shared_resources WHERE opaque_id=?", new String[]{resourceId})){
            return c.moveToFirst() ? SharedResourceDao.itemKey(c.getString(0)) : "";
        }
    }

    /** Records an explicit denial, and drops any permission the user held on items inside. */
    public void revoke(String userId, String resourceId){
        SQLiteDatabase db = dbHelper.getWritableDatabase();
        db.beginTransaction();
        try{
            SharedResourceDao.deletePermissionsInSubtree(db, resourceId, userId);
            save(db, "REPLACE", userId, resourceId, EnumSet.noneOf(PermissionType.class));
            String key = keyOf(resourceId);
            if(!key.isEmpty()) db.execSQL("INSERT OR IGNORE INTO access_denials (user_id, item_key) VALUES (?,?)", new Object[]{userId, key});
            db.setTransactionSuccessful();
        }finally{
            db.endTransaction();
        }
    }

    /** Drops what the person was given. What the owner denied them stays on record, in case they are approved again. */
    public void revokeAll(String userId){
        dbHelper.getWritableDatabase().delete("permissions", "user_id=?", new String[]{userId});
    }

    private static EnumSet<PermissionType> parse(String s){
        EnumSet<PermissionType> set = EnumSet.noneOf(PermissionType.class);
        for(String p: s.split(",")){
            try{ set.add(PermissionType.valueOf(p.trim())); }catch(IllegalArgumentException unknownGrantIsNotAGrant){}
        }
        return set;
    }

    private static String serialize(EnumSet<PermissionType> set){
        StringBuilder sb = new StringBuilder();
        for(PermissionType t: set){ if(sb.length()>0) sb.append(","); sb.append(t.name()); }
        return sb.toString();
    }

    public boolean isAdmin(String userId){
        return hasActiveFlag(userId, "is_admin=1 AND is_approved=1");
    }

    public boolean isUserApproved(String userId){
        return hasActiveFlag(userId, "is_approved=1");
    }

    /** blocked_until: 0 = not blocked, -1 = for good, otherwise a timestamp. */
    private boolean hasActiveFlag(String userId, String condition){
        if(userId==null) return false;
        try(Cursor c = dbHelper.getReadableDatabase().rawQuery("SELECT 1 FROM users WHERE id=? AND " + condition
                + " AND blocked_until<>-1 AND blocked_until<=CAST(? AS INTEGER)", new String[]{userId, String.valueOf(System.currentTimeMillis())})){
            return c.moveToFirst();
        }
    }
}
