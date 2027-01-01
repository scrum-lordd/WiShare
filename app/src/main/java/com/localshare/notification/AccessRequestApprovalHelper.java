package com.localshare.notification;

import android.content.Context;
import android.util.Log;

import com.localshare.domain.model.AccessRequest;
import com.localshare.domain.model.SharedResource;
import com.localshare.domain.service.AccessControlService;
import com.localshare.persistence.AccessRequestDao;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.persistence.UserDao;

public class AccessRequestApprovalHelper {
    private static final String TAG = "AccessApproval";

    /** Approves the user and grants explicit read permission on every item shared right now, except those the owner denied them. */
    public static boolean approve(Context context, String userId, String username) {
        if (context == null || userId == null) return false;
        try {
            DbHelper dbHelper = DbHelper.get(context);
            AccessControlService acs = new AccessControlService(dbHelper);
            for (SharedResource root : new SharedResourceDao(dbHelper).listRoots()) {
                acs.grantReadUnlessDenied(userId, root.opaqueId);
            }
            new UserDao(dbHelper).setApproved(userId, true);
            finish(context, dbHelper, userId, "APPROVED");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Approve failed", e);
            return false;
        }
    }

    /** Declines or revokes the user and removes every permission they held. Denials are remembered. */
    public static boolean reject(Context context, String userId, String username) {
        if (context == null || userId == null) return false;
        try {
            DbHelper dbHelper = DbHelper.get(context);
            new UserDao(dbHelper).setApproved(userId, false);
            new AccessControlService(dbHelper).revokeAll(userId);
            finish(context, dbHelper, userId, "DENIED");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Reject failed", e);
            return false;
        }
    }

    private static void finish(Context context, DbHelper dbHelper, String userId, String status) {
        AccessRequestDao requests = new AccessRequestDao(dbHelper);
        AccessRequest request = requests.findByUserId(userId);
        if (request != null) requests.updateStatus(request.id, status);
        AccessRequestNotifier.cancelNotification(context, userId);
        AccessRequestNotifier.notifyChanged(context);
    }
}
