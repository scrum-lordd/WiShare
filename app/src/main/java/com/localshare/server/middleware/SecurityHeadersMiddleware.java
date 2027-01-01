package com.localshare.server.middleware;

import com.localshare.server.HttpRequest;
import com.localshare.server.HttpResponse;

public class SecurityHeadersMiddleware implements Middleware {
    @Override
    public HttpResponse intercept(HttpRequest request, Chain chain) throws Exception {
        HttpResponse response = chain.proceed(request);
        response.headers.putIfAbsent("X-Content-Type-Options", "nosniff");
        response.headers.putIfAbsent("X-Frame-Options", "SAMEORIGIN");
        response.headers.putIfAbsent("Referrer-Policy", "no-referrer");
        response.headers.putIfAbsent("Content-Security-Policy", "default-src 'self'; frame-ancestors 'self'; base-uri 'none'; form-action 'self'; "
                + "object-src 'none'; img-src 'self'; media-src 'self'; frame-src 'self'");
        response.headers.putIfAbsent("Cache-Control", "no-store");
        return response;
    }
}
