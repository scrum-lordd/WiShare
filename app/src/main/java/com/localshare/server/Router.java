package com.localshare.server;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Router {
    private final List<Route> routes = new ArrayList<>();

    private static final class Route {
        final String method;
        final Pattern pattern;
        final RouteHandler handler;

        Route(String method, String regex, RouteHandler handler) {
            this.method = method;
            this.pattern = Pattern.compile(regex);
            this.handler = handler;
        }
    }

    public void add(String method, String regex, RouteHandler handler) {
        routes.add(new Route(method, regex, handler));
    }

    public HttpResponse dispatch(HttpRequest request) throws Exception {
        for (Route route : routes) {
            if (!route.method.equals(request.method)) continue;
            Matcher matcher = route.pattern.matcher(request.path);
            if (matcher.matches()) return route.handler.handle(request, matcher);
        }
        return HttpResponse.text(404, "Not Found");
    }
}
