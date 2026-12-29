package com.localshare.server;

import android.util.Log;

import com.localshare.server.middleware.Middleware;

import org.json.JSONException;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class LocalHttpServer {
    private static final String TAG = "LocalHttpServer";
    private final int preferredPort;
    private final Router router;
    private final List<Middleware> middlewares;
    private ThreadPoolExecutor executor;
    private ServerSocket serverSocket;
    private volatile boolean running;

    public LocalHttpServer(int preferredPort, Router router, List<Middleware> middlewares) {
        this.preferredPort = preferredPort;
        this.router = router;
        this.middlewares = middlewares;
    }

    /** Binds the preferred port, or the first free fallback, and returns the port in use. */
    public synchronized int start() throws IOException {
        if (running) return serverSocket.getLocalPort();
        serverSocket = bindFirstFree();
        executor = new ThreadPoolExecutor(ServerConfig.MAX_THREADS, ServerConfig.MAX_THREADS, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(ServerConfig.MAX_QUEUE), r -> daemon(r, "http-worker"));
        running = true;
        daemon(this::acceptLoop, "http-accept").start();
        return serverSocket.getLocalPort();
    }

    private ServerSocket bindFirstFree() throws IOException {
        Set<Integer> candidates = new LinkedHashSet<>();
        candidates.add(preferredPort);
        for (int port : ServerConfig.FALLBACK_PORTS) candidates.add(port);
        IOException failure = null;
        for (int port : candidates) {
            ServerSocket socket = new ServerSocket();
            try {
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(ServerConfig.BIND_HOST, port));
                return socket;
            } catch (IOException e) {
                socket.close();
                failure = e;
            }
        }
        throw failure;
    }

    private static Thread daemon(Runnable r, String name) {
        Thread thread = new Thread(r, name);
        thread.setDaemon(true);
        return thread;
    }

    private void acceptLoop() {
        while (running) {
            Socket socket = null;
            try {
                socket = serverSocket.accept();
                socket.setSoTimeout(ServerConfig.SOCKET_TIMEOUT_MS);
                Socket client = socket;
                executor.execute(() -> handle(client));
            } catch (IOException | RejectedExecutionException e) {
                // Overload drops this one connection; it must not end the accept loop.
                closeQuietly(socket);
                if (running) Log.w(TAG, "Connection dropped", e);
            }
        }
    }

    private void handle(Socket socket) {
        ServerRuntime runtime = ServerRuntime.getInstance();
        runtime.incActiveConnections();
        try (Socket s = socket) {
            OutputStream out = s.getOutputStream();
            HttpResponse response;
            HttpRequest request = null;
            try {
                request = readRequest(s);
                if (request == null) return;
                runtime.incTotalRequests();
                runtime.recordClientActivity(request.remoteIp);
                response = proceed(0, request);
            } catch (BadRequestException e) {
                response = HttpResponse.text(e.status, e.getMessage());
            } catch (JSONException e) {
                response = HttpResponse.text(400, "Malformed request");
            } catch (Exception e) {
                Log.e(TAG, "Request failed", e);
                response = HttpResponse.text(500, "Something went wrong on the host device.");
            }
            writeResponse(out, response);
            if (request != null && request.contentLength > 0) drain(s, request.bodyStream);
        } catch (IOException e) {
            Log.d(TAG, "Client disconnected: " + e.getMessage());
        } finally {
            runtime.decActiveConnections();
        }
    }

    /** Reads a little of a rejected upload, otherwise closing resets the connection and the client never sees the reason. */
    private static void drain(Socket socket, InputStream body) throws IOException {
        socket.setSoTimeout(2000);
        byte[] buffer = new byte[ServerConfig.BUFFER_SIZE];
        long budget = 8L * 1024 * 1024;
        for (int n; budget > 0 && (n = body.read(buffer)) != -1; ) budget -= n;
    }

    private HttpResponse proceed(int index, HttpRequest request) throws Exception {
        if (index == middlewares.size()) return router.dispatch(request);
        return middlewares.get(index).intercept(request, next -> proceed(index + 1, next));
    }

    private static final class BadRequestException extends Exception {
        final int status;

        BadRequestException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static HttpRequest readRequest(Socket socket) throws IOException, BadRequestException {
        BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
        String line = readLine(in);
        if (line == null) return null;
        String[] parts = line.split(" ");
        if (parts.length != 3) throw new BadRequestException(400, "Bad Request");

        int queryStart = parts[1].indexOf('?');
        String path = queryStart < 0 ? parts[1] : parts[1].substring(0, queryStart);
        String query = queryStart < 0 ? "" : parts[1].substring(queryStart + 1);

        Map<String, String> headers = new LinkedHashMap<>();
        long headerBytes = 0;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            headerBytes += line.length();
            if (headerBytes > ServerConfig.MAX_HEADER_BYTES) throw new BadRequestException(431, "Header Too Large");
            int colon = line.indexOf(':');
            if (colon > 0) headers.put(line.substring(0, colon).trim().toLowerCase(Locale.US), line.substring(colon + 1).trim());
        }

        long contentLength = 0;
        if (headers.containsKey("content-length")) {
            try {
                contentLength = Long.parseLong(headers.get("content-length"));
            } catch (NumberFormatException e) {
                contentLength = -1;
            }
            if (contentLength < 0) throw new BadRequestException(400, "Bad Content-Length");
        }
        InputStream body = contentLength > 0 ? new LimitedInputStream(in, contentLength) : new ByteArrayInputStream(new byte[0]);
        return new HttpRequest(parts[0].toUpperCase(Locale.US), path, headers, parseQuery(query), parseCookies(headers.get("cookie")),
                body, contentLength, socket.getInetAddress().getHostAddress());
    }

    private static String readLine(InputStream in) throws IOException, BadRequestException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1 && b != '\n') {
            if (b != '\r') line.write(b);
            if (line.size() > ServerConfig.MAX_LINE_BYTES) throw new BadRequestException(431, "Header Too Large");
        }
        return b == -1 && line.size() == 0 ? null : line.toString("UTF-8");
    }

    private static Map<String, String> parseQuery(String query) throws IOException, BadRequestException {
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            try {
                params.put(URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), "UTF-8"),
                        eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
            } catch (IllegalArgumentException e) {
                throw new BadRequestException(400, "Bad query string");
            }
        }
        return params;
    }

    private static Map<String, String> parseCookies(String header) {
        Map<String, String> cookies = new LinkedHashMap<>();
        if (header == null) return cookies;
        for (String pair : header.split(";")) {
            int eq = pair.indexOf('=');
            if (eq > 0) cookies.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
        }
        return cookies;
    }

    private static void writeResponse(OutputStream out, HttpResponse response) throws IOException {
        try (InputStream stream = response.streamBody) {
            boolean chunked = false;
            if (response.body != null) {
                response.headers.put("Content-Length", String.valueOf(response.body.length));
            } else if (stream != null && response.streamLength >= 0) {
                response.headers.put("Content-Length", String.valueOf(response.streamLength));
            } else if (stream != null) {
                response.headers.put("Transfer-Encoding", "chunked");
                chunked = true;
            }
            response.headers.put("Connection", "close");

            StringBuilder head = new StringBuilder("HTTP/1.1 " + response.status + " " + statusText(response.status) + "\r\n");
            for (Map.Entry<String, String> header : response.headers.entrySet()) {
                // File names reach headers, so strip line breaks that could inject extra ones.
                head.append(header.getKey()).append(": ").append(header.getValue().replaceAll("[\\r\\n]", " ")).append("\r\n");
            }
            out.write(head.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));

            ServerRuntime runtime = ServerRuntime.getInstance();
            if (response.body != null) {
                out.write(response.body);
                runtime.addBytesServed(response.body.length);
            } else if (stream != null) {
                byte[] buffer = new byte[ServerConfig.BUFFER_SIZE];
                for (int n; (n = stream.read(buffer)) != -1; ) {
                    if (chunked) out.write((Integer.toHexString(n) + "\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.write(buffer, 0, n);
                    if (chunked) out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                    runtime.addBytesServed(n);
                }
                if (chunked) out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            }
            out.flush();
        }
    }

    private static String statusText(int status) {
        switch (status) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 409: return "Conflict";
            case 413: return "Payload Too Large";
            case 429: return "Too Many Requests";
            case 431: return "Request Header Fields Too Large";
            default: return "Internal Server Error";
        }
    }

    public synchronized void stop() {
        running = false;
        closeQuietly(serverSocket);
        if (executor != null) executor.shutdownNow();
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        try {
            if (closeable != null) closeable.close();
        } catch (IOException ignore) {
        }
    }

    public static final class LimitedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        public LimitedInputStream(InputStream in, long limit) {
            this.in = in;
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = in.read();
            if (b != -1) remaining--;
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) return -1;
            int n = in.read(buffer, offset, (int) Math.min(length, remaining));
            if (n > 0) remaining -= n;
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
