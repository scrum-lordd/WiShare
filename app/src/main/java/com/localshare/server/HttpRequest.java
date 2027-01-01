package com.localshare.server;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;

public final class HttpRequest {
    public final String method;
    public final String path;
    public final Map<String, String> headers;
    public final Map<String, String> queryParams;
    public final Map<String, String> cookies;
    public final InputStream bodyStream;
    public final long contentLength;
    public final String remoteIp;
    /** Set by AuthMiddleware once the session has been validated. */
    public String authenticatedUserId;

    public HttpRequest(String method, String path, Map<String, String> headers, Map<String, String> queryParams,
                       Map<String, String> cookies, InputStream bodyStream, long contentLength, String remoteIp) {
        this.method = method;
        this.path = path;
        this.headers = headers;
        this.queryParams = queryParams;
        this.cookies = cookies;
        this.bodyStream = bodyStream;
        this.contentLength = contentLength;
        this.remoteIp = remoteIp;
    }

    public String header(String name) {
        return headers.get(name.toLowerCase(Locale.US));
    }

    public String cookie(String name) {
        return cookies.get(name);
    }

    public String queryParam(String name) {
        return queryParams.get(name);
    }

    public JSONObject readJson(int maxBytes) throws IOException, JSONException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        for (int n; (n = bodyStream.read(buffer)) != -1; ) {
            out.write(buffer, 0, n);
            if (out.size() > maxBytes) throw new JSONException("Body too large");
        }
        return new JSONObject(out.toString("UTF-8"));
    }

    /** The upload target name with path separators and control characters neutralised, or null when unusable. */
    public static String safeFileName(String name) {
        if (name == null) return null;
        String clean = name.replaceAll("[\\\\/]+", "_").replaceAll("\\p{Cntrl}", "").trim();
        return clean.isEmpty() || clean.contains("..") ? null : clean;
    }
}
