package com.localshare.server.middleware;

import com.localshare.server.HttpRequest;
import com.localshare.server.HttpResponse;

public interface Middleware {
    interface Chain {
        HttpResponse proceed(HttpRequest request) throws Exception;
    }

    HttpResponse intercept(HttpRequest request, Chain chain) throws Exception;
}
