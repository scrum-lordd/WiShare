package com.localshare.persistence;

import com.localshare.security.SecureTokenGenerator;

public class TransferLogDao {
    private final DbHelper helper;

    public TransferLogDao(DbHelper helper) {
        this.helper = helper;
    }

    public void record(String userId, String resourceId, String type, long bytes) {
        helper.getWritableDatabase().execSQL("INSERT INTO transfer_logs (id, user_id, resource_opaque_id, type, bytes, started_at, status) VALUES (?,?,?,?,?,?,?)",
                new Object[]{SecureTokenGenerator.generateOpaqueId(), userId, resourceId, type, Math.max(bytes, 0), System.currentTimeMillis(), "COMPLETED"});
    }
}
