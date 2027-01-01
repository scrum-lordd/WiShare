package com.localshare.server.middleware;

import com.localshare.security.LoginThrottle;
import com.localshare.server.HttpRequest;
import com.localshare.server.HttpResponse;

/** Limits new accounts per device. Sign-ins are limited in AuthController, which knows the account being tried. */
public class RateLimitMiddleware implements Middleware {
    @Override
    public HttpResponse intercept(HttpRequest request, Chain chain) throws Exception {
        if (!request.path.equals("/api/register")) return chain.proceed(request);
        long wait = LoginThrottle.REGISTER.tryAcquire(request.remoteIp, null);
        if (wait > 0) return tooManyAttempts(wait);
        try {
            return chain.proceed(request);
        } finally {
            LoginThrottle.REGISTER.finish(request.remoteIp, null, false);
        }
    }

    public static HttpResponse tooManyAttempts(long waitMs) {
        long seconds = (waitMs + 999) / 1000;
        long minutes = (seconds + 59) / 60;
        HttpResponse limited = HttpResponse.text(429, "Too many attempts. Try again in " + (minutes == 1 ? "a minute." : minutes + " minutes."));
        limited.headers.put("Retry-After", String.valueOf(seconds));
        return limited;
    }
}
