package com.localshare.server.middleware;

import com.localshare.server.HttpRequest;
import com.localshare.server.HttpResponse;
import com.localshare.server.ServerConfig;

public class BodyLimitMiddleware implements Middleware {
    @Override
    public HttpResponse intercept(HttpRequest request, Chain chain) throws Exception {
        if (request.contentLength > ServerConfig.MAX_BODY_BYTES) return HttpResponse.text(413, "File is larger than the 2 GB limit");
        return chain.proceed(request);
    }
}
