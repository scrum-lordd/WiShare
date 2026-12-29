package com.localshare.server.controller;

import android.content.Context;

import com.localshare.domain.model.AccessRequest;
import com.localshare.domain.model.User;
import com.localshare.domain.service.AuthService;
import com.localshare.notification.AccessRequestNotifier;
import com.localshare.persistence.AccessRequestDao;
import com.localshare.persistence.UserDao;
import com.localshare.security.LoginThrottle;
import com.localshare.server.HttpResponse;
import com.localshare.server.RouteHandler;
import com.localshare.server.ServerConfig;
import com.localshare.server.ServerRuntime;
import com.localshare.server.middleware.AuthMiddleware;
import com.localshare.server.middleware.RateLimitMiddleware;

import org.json.JSONObject;

public class AuthController {
    private static final int MAX_BODY = 4096;
    private final AuthService authService;
    private final UserDao users;
    private final AccessRequestDao requests;
    private final Context context;

    public AuthController(AuthService authService, UserDao users, AccessRequestDao requests, Context context) {
        this.authService = authService;
        this.users = users;
        this.requests = requests;
        this.context = context;
    }

    public RouteHandler registerHandler() {
        return (request, path) -> {
            JSONObject body = request.readJson(MAX_BODY);
            try {
                User user = authService.register(body.optString("username"), body.optString("password").toCharArray());
                requestApproval(user);
                return HttpResponse.json("{\"ok\":true}");
            } catch (IllegalArgumentException e) {
                return HttpResponse.text(400, e.getMessage());
            } catch (IllegalStateException e) {
                return HttpResponse.text(409, e.getMessage());
            }
        };
    }

    public RouteHandler loginHandler() {
        return (request, path) -> {
            JSONObject body = request.readJson(MAX_BODY);
            String username = body.optString("username").trim();
            long wait = LoginThrottle.LOGIN.tryAcquire(request.remoteIp, username);
            if (wait > 0) return RateLimitMiddleware.tooManyAttempts(wait);
            String token = null;
            try {
                token = authService.login(username, body.optString("password").toCharArray(), request.remoteIp, request.header("user-agent"));
            } finally {
                LoginThrottle.LOGIN.finish(request.remoteIp, username, token != null);
            }
            if (token == null) {
                ServerRuntime.getInstance().log("DENIED", "Failed sign-in", request.remoteIp);
                return HttpResponse.text(401, "Wrong username or password, or this account can’t sign in right now.");
            }
            ServerRuntime.getInstance().log("LOGIN", username + " signed in", request.remoteIp);
            User user = users.findByUsername(username);
            // Someone who was declined has to ask again on purpose, so signing in cannot nag the owner.
            if (user != null && !user.isApproved && requests.findByUserId(user.id) == null) requestApproval(user);
            HttpResponse response = HttpResponse.json("{\"ok\":true}");
            response.headers.put("Set-Cookie", AuthMiddleware.COOKIE + "=" + token + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=" + ServerConfig.SESSION_TTL_MS / 1000);
            return response;
        };
    }

    private void requestApproval(User user) {
        requests.upsertPending(user.id, user.username);
        AccessRequestNotifier.notifyNewRequest(context, user.id, user.username);
    }

    public RouteHandler meHandler() {
        return (request, path) -> {
            User user = users.findById(request.authenticatedUserId);
            AccessRequest pending = user.isApproved ? null : requests.findByUserId(user.id);
            JSONObject me = new JSONObject();
            me.put("userId", user.id);
            me.put("username", user.username);
            me.put("isAdmin", user.isAdmin && user.isApproved);
            me.put("isApproved", user.isApproved);
            me.put("requestStatus", user.isApproved ? "APPROVED" : pending == null ? "NONE" : pending.status);
            me.put("hasAllFilesAccess", AdminFileSystemController.hasAllFilesAccess(context));
            return HttpResponse.json(me.toString());
        };
    }

    public RouteHandler logoutHandler() {
        return (request, path) -> {
            authService.logout(request.cookie(AuthMiddleware.COOKIE));
            HttpResponse response = HttpResponse.json("{\"ok\":true}");
            response.headers.put("Set-Cookie", AuthMiddleware.CLEAR_COOKIE);
            return response;
        };
    }
}
