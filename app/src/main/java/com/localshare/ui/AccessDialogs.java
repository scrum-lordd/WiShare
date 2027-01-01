package com.localshare.ui;

import android.app.Activity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.localshare.domain.model.PermissionType;
import com.localshare.domain.model.SharedResource;
import com.localshare.domain.model.User;
import com.localshare.domain.service.AccessControlService;
import com.localshare.persistence.DbHelper;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.persistence.UserDao;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/** Lets the owner see and change who can open what. Pick a person or item, then an access level. */
public final class AccessDialogs {
    private static final String[] LEVELS = {"No access", "View and download", "View, download and upload"};

    private AccessDialogs() {}

    public static void forResource(Activity activity, SharedResource resource) {
        List<User> users = new ArrayList<>();
        for (User user : new UserDao(DbHelper.get(activity)).listAll()) {
            if (user.isApproved && !user.isAdmin) users.add(user);
        }
        String[] names = new String[users.size()];
        for (int i = 0; i < names.length; i++) names[i] = users.get(i).username;
        show(activity, "Who can open “" + resource.displayName + "”", "No approved people yet. Approve someone first.", names,
                i -> users.get(i).id, i -> resource);
    }

    public static void forUser(Activity activity, User user) {
        List<SharedResource> roots = new SharedResourceDao(DbHelper.get(activity)).listRoots();
        String[] names = new String[roots.size()];
        for (int i = 0; i < names.length; i++) names[i] = roots.get(i).displayName;
        show(activity, "What " + user.username + " can open", "Nothing is shared yet.", names, i -> user.id, roots::get);
    }

    private interface At<T> {
        T get(int index);
    }

    private static void show(Activity activity, String title, String empty, String[] names, At<String> userAt, At<SharedResource> resourceAt) {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(activity).setTitle(title).setNegativeButton("Done", null);
        if (names.length == 0) {
            dialog.setMessage(empty).show();
            return;
        }
        AccessControlService acs = new AccessControlService(DbHelper.get(activity));
        String[] rows = new String[names.length];
        for (int i = 0; i < rows.length; i++) rows[i] = names[i] + "\n" + LEVELS[level(acs, userAt.get(i), resourceAt.get(i).opaqueId)];
        dialog.setItems(rows, (d, which) -> chooseLevel(activity, acs, names[which], userAt.get(which), resourceAt.get(which),
                () -> show(activity, title, empty, names, userAt, resourceAt))).show();
    }

    private static int level(AccessControlService acs, String userId, String resourceId) {
        if (!acs.hasPermission(userId, resourceId, PermissionType.VIEW)) return 0;
        return acs.hasPermission(userId, resourceId, PermissionType.UPLOAD) ? 2 : 1;
    }

    private static void chooseLevel(Activity activity, AccessControlService acs, String name, String userId, SharedResource resource, Runnable back) {
        String[] levels = resource.isFolder ? LEVELS : new String[]{LEVELS[0], LEVELS[1]};
        new MaterialAlertDialogBuilder(activity)
                .setTitle(name)
                .setSingleChoiceItems(levels, level(acs, userId, resource.opaqueId), (d, which) -> {
                    if (which == 0) acs.revoke(userId, resource.opaqueId);
                    else if (which == 1) acs.grantRead(userId, resource.opaqueId);
                    else acs.grant(userId, resource.opaqueId, EnumSet.of(PermissionType.VIEW, PermissionType.DOWNLOAD, PermissionType.UPLOAD));
                    d.dismiss();
                    back.run();
                })
                .setNegativeButton("Cancel", (d, w) -> back.run())
                .show();
    }
}
