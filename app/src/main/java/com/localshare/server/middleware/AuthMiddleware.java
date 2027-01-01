package com.localshare.server.middleware;

import com.localshare.domain.model.Session;
import com.localshare.domain.service.AuthService;
import com.localshare.server.HttpRequest;
import com.localshare.server.HttpResponse;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Everything needs a valid session except the pages and calls used to get one. */
public class AuthMiddleware implements Middleware {
    public static final String COOKIE = "ls_session";
    public static final String CLEAR_COOKIE = COOKIE + "=; Max-Age=0; Path=/; HttpOnly; SameSite=Strict";
    private static final Set<String> PUBLIC_PATHS = new HashSet<>(Arrays.asList("/", "/login", "/register", "/api/login", "/api/register"));
    private final AuthService authService;

    public AuthMiddleware(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public HttpResponse intercept(HttpRequest request, Chain chain) throws Exception {
        // Stream links carry their own token, which StreamTokenController checks.
        if (PUBLIC_PATHS.contains(request.path) || request.path.startsWith("/static/") || request.path.startsWith("/api/stream/")) {
            return chain.proceed(request);
        }
        String token = request.cookie(COOKIE);
        if (token == null) {
            String authorization = request.header("authorization");
            if (authorization != null && authorization.startsWith("Bearer ")) token = authorization.substring(7);
        }
        Session session = authService.validateSession(token);
        if (session == null) {
            HttpResponse denied = HttpResponse.text(401, token == null ? "Sign in required" : "Session expired");
            if (token != null) denied.headers.put("Set-Cookie", CLEAR_COOKIE);
            return denied;
        }
        request.authenticatedUserId = session.userId;
        return chain.proceed(request);
    }
}
