package com.localshare.server.controller;

import com.localshare.domain.model.PermissionType;
import com.localshare.domain.service.AccessControlService;
import com.localshare.security.StreamTokenStore;
import com.localshare.server.HttpResponse;
import com.localshare.server.RouteHandler;
import com.localshare.storage.SafStorageGateway;

import java.io.FileNotFoundException;

public class StreamTokenController {
    private final AccessControlService acs;
    private final SafStorageGateway gateway;

    public StreamTokenController(AccessControlService acs, SafStorageGateway gateway) {
        this.acs = acs;
        this.gateway = gateway;
    }

    public RouteHandler createTokenHandler() {
        return (request, path) -> {
            if (!acs.hasPermission(request.authenticatedUserId, path.group(1), PermissionType.VIEW)) return HttpResponse.text(403, "You don't have access to this file.");
            String token = StreamTokenStore.getInstance().createToken(request.authenticatedUserId, path.group(1));
            return HttpResponse.json("{\"token\":\"" + token + "\",\"url\":\"/api/stream/" + token + "\"}");
        };
    }

    public RouteHandler streamHandler() {
        return (request, path) -> {
            StreamTokenStore.Entry entry = StreamTokenStore.getInstance().resolve(path.group(1));
            // Checked again here so revoking access also stops links that were already handed out.
            if (entry == null || !acs.hasPermission(entry.userId, entry.fileId, PermissionType.VIEW)) {
                return HttpResponse.text(403, "This stream link has expired. Open the file again from the browser.");
            }
            try {
                return HttpResponse.file(gateway.openForDownload(entry.fileId, request.header("range")), true);
            } catch (FileNotFoundException e) {
                return HttpResponse.text(404, "This file is no longer available.");
            }
        };
    }
}
