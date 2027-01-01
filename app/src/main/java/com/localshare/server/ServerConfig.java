package com.localshare.server;

public final class ServerConfig {
    public static final String BIND_HOST = "0.0.0.0";
    public static final int BUFFER_SIZE = 32768;
    /** Tried in order when the port chosen in settings is taken. */
    public static final int[] FALLBACK_PORTS = {8080, 8081, 8082, 9090};
    public static final long MAX_BODY_BYTES = 2147483648L;
    public static final long MAX_HEADER_BYTES = 16384;
    public static final int MAX_LINE_BYTES = 8192;
    public static final int MAX_QUEUE = 64;
    public static final int MAX_THREADS = 16;
    public static final long SESSION_SLIDING_WINDOW_MS = 300000;
    public static final long SESSION_TTL_MS = 86400000;
    public static final int SOCKET_TIMEOUT_MS = 30000;

    private ServerConfig() {}
}
