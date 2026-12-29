package com.localshare.server.controller;

import android.content.Context;

import com.localshare.domain.model.PermissionType;
import com.localshare.domain.service.AccessControlService;
import com.localshare.persistence.TransferLogDao;
import com.localshare.server.HttpRequest;
import com.localshare.server.HttpResponse;
import com.localshare.server.RouteHandler;
import com.localshare.server.ServerRuntime;
import com.localshare.server.ZipResponder;
import com.localshare.storage.SafStorageGateway;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.List;

public class FileTransferController {
    private static final int MAX_NAME_BODY = 4096;
    private static final int MAX_LIST_BODY = 65536;
    private final Context ctx;
    private final TransferLogDao transfers;
    private final AccessControlService acs;
    private final SafStorageGateway gateway;

    public FileTransferController(Context context, TransferLogDao transfers, AccessControlService acs, SafStorageGateway gateway) {
        this.ctx = context;
        this.transfers = transfers;
        this.acs = acs;
        this.gateway = gateway;
    }

    public RouteHandler downloadHandler() {
        return guarded(PermissionType.DOWNLOAD, (request, path) -> {
            SafStorageGateway.StreamResult file = gateway.openForDownload(path.group(1), request.header("range"));
            if (file.isFromStart()) {
                ServerRuntime.getInstance().recordDownload(ctx, Math.max(file.length, 0));
                ServerRuntime.getInstance().log("DOWNLOAD", file.displayName, request.remoteIp);
                transfers.record(request.authenticatedUserId, path.group(1), "DOWNLOAD", file.length);
            }
            return HttpResponse.file(file, false);
        });
    }

    public RouteHandler viewHandler() {
        return guarded(PermissionType.VIEW, (request, path) -> {
            SafStorageGateway.StreamResult file = gateway.openForDownload(path.group(1), request.header("range"));
            boolean thumbnail = request.queryParam("thumb") != null;
            if (file.isFromStart() && !thumbnail) transfers.record(request.authenticatedUserId, path.group(1), "VIEW", file.length);
            return HttpResponse.file(file, true);
        });
    }

    public RouteHandler uploadHandler() {
        return guarded(PermissionType.UPLOAD, (request, path) -> {
            String name = HttpRequest.safeFileName(request.queryParam("filename"));
            if (name == null) return HttpResponse.text(400, "Invalid file name");
            long bytes = gateway.createAndWrite(path.group(1), name, request.bodyStream, request.contentLength);
            ServerRuntime.getInstance().log("UPLOAD", name, request.remoteIp);
            return HttpResponse.json("{\"ok\":true,\"bytes\":" + bytes + "}");
        });
    }

    public RouteHandler renameHandler() {
        return guarded(PermissionType.RENAME, (request, path) -> {
            String name = HttpRequest.safeFileName(request.readJson(MAX_NAME_BODY).optString("name"));
            if (name == null) return HttpResponse.text(400, "Invalid name");
            if (!gateway.renameResource(path.group(1), name)) return HttpResponse.text(500, "This item could not be renamed.");
            ServerRuntime.getInstance().log("ADMIN", "Renamed an item to " + name, request.remoteIp);
            return HttpResponse.json("{\"ok\":true}");
        });
    }

    public RouteHandler deleteHandler() {
        return guarded(PermissionType.DELETE, (request, path) -> {
            String name = gateway.getMeta(path.group(1)).displayName;
            if (!gateway.deleteResource(path.group(1))) return HttpResponse.text(500, "This item could not be deleted.");
            ServerRuntime.getInstance().log("ADMIN", "Deleted " + name, request.remoteIp);
            return HttpResponse.json("{\"ok\":true}");
        });
    }

    public RouteHandler mkdirHandler() {
        return guarded(PermissionType.CREATE_FOLDER, (request, path) -> {
            String name = HttpRequest.safeFileName(request.readJson(MAX_NAME_BODY).optString("name"));
            if (name == null) return HttpResponse.text(400, "Invalid folder name");
            SafStorageGateway.ChildItem folder = gateway.createFolder(path.group(1), name);
            ServerRuntime.getInstance().log("ADMIN", "Created folder " + folder.displayName, request.remoteIp);
            return HttpResponse.json(new JSONObject().put("ok", true).put("id", folder.opaqueId).put("name", folder.displayName).toString());
        });
    }

    /** Runs the handler only when the caller holds the permission on the item named in the path. */
    private RouteHandler guarded(PermissionType required, RouteHandler handler) {
        return (request, path) -> {
            if (!acs.hasPermission(request.authenticatedUserId, path.group(1), required)) {
                ServerRuntime.getInstance().log("DENIED", "Blocked " + required.name().toLowerCase(java.util.Locale.US).replace('_', ' '), request.remoteIp);
                return HttpResponse.text(403, "You don't have permission to do that.");
            }
            try {
                return handler.handle(request, path);
            } catch (FileNotFoundException e) {
                return HttpResponse.text(404, "This item is no longer available.");
            }
        };
    }

    public RouteHandler downloadZipHandler() {
        return (request, path) -> {
            String userId = request.authenticatedUserId;
            if (!acs.isUserApproved(userId)) return HttpResponse.text(403, "Not approved yet");
            JSONArray ids = request.readJson(MAX_LIST_BODY).optJSONArray("ids");
            if (ids == null || ids.length() == 0) return HttpResponse.text(400, "No files selected");

            List<SafStorageGateway.ZipEntrySource> entries = new ArrayList<>();
            for (int i = 0; i < ids.length(); i++) {
                gateway.collectZipEntries(ids.optString(i), "", id -> acs.hasPermission(userId, id, PermissionType.DOWNLOAD), entries);
            }
            if (entries.isEmpty()) return HttpResponse.text(404, "Nothing here can be downloaded.");
            ServerRuntime.getInstance().log("DOWNLOAD", "ZIP of " + entries.size() + " file" + (entries.size() == 1 ? "" : "s"), request.remoteIp);
            return ZipResponder.respond(ctx, "WiShare-files.zip", zip -> {
                for (SafStorageGateway.ZipEntrySource entry : entries) {
                    SafStorageGateway.StreamResult file;
                    try {
                        file = gateway.openForDownload(entry.opaqueId, null);
                    } catch (FileNotFoundException removedMeanwhile) {
                        continue;
                    }
                    zip.add(entry.entryName, file.inputStream);
                    transfers.record(userId, entry.opaqueId, "DOWNLOAD", Math.max(file.length, 0));
                }
            });
        };
    }
}
