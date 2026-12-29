package com.localshare.server;

import java.util.regex.Matcher;

public interface RouteHandler {
    HttpResponse handle(HttpRequest request, Matcher path) throws Exception;
}
