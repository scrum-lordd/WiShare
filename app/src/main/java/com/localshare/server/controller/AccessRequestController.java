package com.localshare.server.controller;

import android.content.Context;

import com.localshare.domain.model.User;
import com.localshare.notification.AccessRequestNotifier;
import com.localshare.persistence.AccessRequestDao;
import com.localshare.persistence.UserDao;
import com.localshare.server.HttpResponse;
import com.localshare.server.RouteHandler;

public class AccessRequestController {
    private final AccessRequestDao requests;
    private final UserDao users;
    private final Context context;

    public AccessRequestController(AccessRequestDao requests, UserDao users, Context context) {
        this.requests = requests;
        this.users = users;
        this.context = context;
    }

    public RouteHandler requestAccessHandler() {
        return (request, path) -> {
            User user = users.findById(request.authenticatedUserId);
            if (user.isApproved) return HttpResponse.json("{\"ok\":true,\"approved\":true}");
            requests.upsertPending(user.id, user.username);
            AccessRequestNotifier.notifyNewRequest(context, user.id, user.username);
            return HttpResponse.json("{\"ok\":true,\"status\":\"PENDING\"}");
        };
    }
}
