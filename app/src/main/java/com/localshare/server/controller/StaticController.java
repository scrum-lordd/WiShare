package com.localshare.server.controller;

import android.content.Context;

import com.localshare.server.HttpResponse;
import com.localshare.server.RouteHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

public class StaticController {
    private final Context ctx;

    public StaticController(Context context) {
        this.ctx = context;
    }

    public RouteHandler page(String fileName) {
        return (request, path) -> asset(fileName);
    }

    public RouteHandler assets() {
        return (request, path) -> asset(path.group(1));
    }

    private HttpResponse asset(String name) {
        if (name.contains("..")) return HttpResponse.text(400, "Bad Request");
        // InputStream.readAllBytes() only exists from Android 13, so copy by hand.
        try (InputStream in = ctx.getAssets().open("www/" + name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
            HttpResponse response = new HttpResponse();
            response.body = out.toByteArray();
            response.headers.put("Content-Type", contentType(name));
            response.headers.put("Cache-Control", "no-cache");
            return response;
        } catch (IOException e) {
            return HttpResponse.text(404, "Not found");
        }
    }

    private static String contentType(String name) {
        if (name.endsWith(".html")) return "text/html; charset=utf-8";
        if (name.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        if (name.endsWith(".png")) return "image/png";
        return "application/octet-stream";
    }
}
