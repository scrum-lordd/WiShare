package com.localshare.server.controller;

import com.localshare.domain.model.PermissionType;
import com.localshare.domain.model.SharedResource;
import com.localshare.domain.service.AccessControlService;
import com.localshare.persistence.SharedResourceDao;
import com.localshare.server.HttpResponse;
import com.localshare.server.RouteHandler;
import com.localshare.storage.SafStorageGateway;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class FileBrowserController {
    private static final String ROOT_ID = "root";
    private static final String ROOT_NAME = "Shared files";
    private final SharedResourceDao resources;
    private final AccessControlService acs;
    private final SafStorageGateway gateway;

    public FileBrowserController(SharedResourceDao resources, AccessControlService acs, SafStorageGateway gateway) {
        this.resources = resources;
        this.acs = acs;
        this.gateway = gateway;
    }

    public RouteHandler listHandler() {
        return (request, path) -> {
            String userId = request.authenticatedUserId;
            if (!acs.isUserApproved(userId)) return HttpResponse.text(403, "Not approved yet");
            String folderId = request.queryParam("folder");
            if (folderId == null || folderId.isEmpty() || ROOT_ID.equalsIgnoreCase(folderId)) return listRoots(userId);
            if (!acs.hasPermission(userId, folderId, PermissionType.VIEW)) return HttpResponse.text(403, "You don't have access to this folder.");

            JSONArray files = new JSONArray();
            try {
                for (SafStorageGateway.ChildItem child : gateway.listChildren(folderId)) {
                    if (acs.hasPermission(userId, child.opaqueId, PermissionType.VIEW)) {
                        files.put(item(userId, child.opaqueId, child.displayName, child.isFolder, child.size, child.mimeType, child.lastModified));
                    }
                }
            } catch (FileNotFoundException e) {
                return HttpResponse.text(404, "This folder is no longer available.");
            }
            JSONArray breadcrumbs = breadcrumbs(folderId);
            JSONObject parent = breadcrumbs.getJSONObject(breadcrumbs.length() - 2);
            JSONObject current = breadcrumbs.getJSONObject(breadcrumbs.length() - 1);
            return listing(crumb(folderId, current.getString("name")).put("parentId", parent.getString("id")).put("canUpload", canUpload(userId, folderId)), breadcrumbs, files);
        };
    }

    private HttpResponse listRoots(String userId) throws JSONException {
        JSONArray files = new JSONArray();
        for (SharedResource root : resources.listRoots()) {
            if (!acs.hasPermission(userId, root.opaqueId, PermissionType.VIEW)) continue;
            String name = SafStorageGateway.cleanDisplayName(root.displayName);
            long size = 0;
            String mime = root.isFolder ? SafStorageGateway.MIME_FOLDER : SafStorageGateway.getMimeFromExtension(name);
            if (!root.isFolder) {
                try {
                    SafStorageGateway.Meta meta = gateway.getMeta(root.opaqueId);
                    size = meta.size;
                    mime = meta.mime;
                } catch (FileNotFoundException e) {
                    continue;
                }
            }
            files.put(item(userId, root.opaqueId, name, root.isFolder, size, mime, root.addedAt));
        }
        JSONObject root = crumb(ROOT_ID, ROOT_NAME);
        return listing(root, new JSONArray().put(root), files);
    }

    private static HttpResponse listing(JSONObject folder, JSONArray breadcrumbs, JSONArray files) throws JSONException {
        return HttpResponse.json(new JSONObject().put("currentFolder", folder).put("breadcrumbs", breadcrumbs).put("files", files).toString());
    }

    private JSONObject item(String userId, String id, String name, boolean isFolder, long size, String mime, long updatedAt) throws JSONException {
        return crumb(id, name)
                .put("isFolder", isFolder)
                .put("size", size)
                .put("mime", mime)
                .put("updatedAt", updatedAt)
                .put("canDownload", acs.hasPermission(userId, id, PermissionType.DOWNLOAD))
                .put("canUpload", isFolder && canUpload(userId, id));
    }

    private boolean canUpload(String userId, String folderId) {
        return acs.hasPermission(userId, folderId, PermissionType.UPLOAD);
    }

    private JSONArray breadcrumbs(String folderId) throws JSONException {
        List<JSONObject> crumbs = new ArrayList<>();
        for (SharedResource r = resources.findById(folderId); r != null; r = r.parentOpaqueId == null ? null : resources.findById(r.parentOpaqueId)) {
            crumbs.add(crumb(r.opaqueId, SafStorageGateway.cleanDisplayName(r.displayName)));
        }
        crumbs.add(crumb(ROOT_ID, ROOT_NAME));
        Collections.reverse(crumbs);
        return new JSONArray(crumbs);
    }

    private static JSONObject crumb(String id, String name) throws JSONException {
        return new JSONObject().put("id", id).put("name", name);
    }

    public RouteHandler metadataHandler() {
        return (request, path) -> {
            String id = path.group(1);
            if (!acs.hasPermission(request.authenticatedUserId, id, PermissionType.VIEW)) return HttpResponse.text(403, "You don't have access to this file.");
            try {
                SafStorageGateway.Meta meta = gateway.getMeta(id);
                return HttpResponse.json(crumb(id, meta.displayName).put("size", meta.size).put("mime", meta.mime)
                        .put("canDownload", acs.hasPermission(request.authenticatedUserId, id, PermissionType.DOWNLOAD)).toString());
            } catch (FileNotFoundException e) {
                return HttpResponse.text(404, "This file is no longer available.");
            }
        };
    }
}
