package com.localshare.server;

import com.localshare.storage.SafStorageGateway;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class HttpResponse {
    public int status = 200;
    public final Map<String, String> headers = new LinkedHashMap<>();
    public byte[] body;
    public InputStream streamBody;
    public long streamLength = -1;

    public static HttpResponse json(String json) {
        HttpResponse response = text(200, json);
        response.headers.put("Content-Type", "application/json; charset=utf-8");
        return response;
    }

    public static HttpResponse text(int status, String text) {
        HttpResponse response = new HttpResponse();
        response.status = status;
        response.headers.put("Content-Type", "text/plain; charset=utf-8");
        response.body = text.getBytes(StandardCharsets.UTF_8);
        return response;
    }

    /** Streams a file, either to be displayed by the browser or saved. */
    public static HttpResponse file(SafStorageGateway.StreamResult file, boolean inline) {
        HttpResponse response = stream(file.inputStream, file.length, file.mimeType, file.displayName, inline);
        response.status = file.isPartial ? 206 : 200;
        response.headers.put("Accept-Ranges", "bytes");
        if (file.contentRange != null) response.headers.put("Content-Range", file.contentRange);
        return response;
    }

    public static HttpResponse zip(InputStream zip, String fileName) {
        return stream(zip, -1, "application/zip", fileName, false);
    }

    private static HttpResponse stream(InputStream in, long length, String mime, String fileName, boolean inline) {
        HttpResponse response = new HttpResponse();
        response.streamBody = in;
        response.streamLength = length;
        response.headers.put("Content-Type", mime);
        response.headers.put("Content-Disposition", (inline ? "inline" : "attachment") + "; filename=\"" + fileName.replace("\"", "_") + "\"");
        if (inline && isScriptable(mime)) {
            // A shared HTML or SVG file must not run scripts with the viewer's session.
            response.headers.put("Content-Security-Policy", "sandbox; default-src 'none'; style-src 'unsafe-inline'; img-src data:");
        } else {
            // The page policy would stop the browser's own PDF viewer from starting.
            response.headers.put("Content-Security-Policy", "frame-ancestors 'self'");
        }
        return response;
    }

    private static boolean isScriptable(String mime) {
        String type = mime.toLowerCase(Locale.US);
        return type.contains("html") || type.contains("xml") || type.contains("svg");
    }
}
