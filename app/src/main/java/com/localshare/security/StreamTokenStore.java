package com.localshare.security;

import java.util.concurrent.ConcurrentHashMap;

/** Short-lived tokens that let an external media player stream one file without the session cookie. */
public final class StreamTokenStore {
    private static final StreamTokenStore INSTANCE = new StreamTokenStore();
    private static final long TTL_MS = 5 * 60 * 1000L;
    private final ConcurrentHashMap<String, Entry> tokens = new ConcurrentHashMap<>();

    public static StreamTokenStore getInstance() {
        return INSTANCE;
    }

    public static final class Entry {
        public final long expiresAt = System.currentTimeMillis() + TTL_MS;
        public final String userId;
        public final String fileId;

        Entry(String userId, String fileId) {
            this.userId = userId;
            this.fileId = fileId;
        }

        boolean isExpired() {
            return System.currentTimeMillis() > expiresAt;
        }
    }

    private StreamTokenStore() {}

    public String createToken(String userId, String fileId) {
        tokens.values().removeIf(Entry::isExpired);
        String token = SecureTokenGenerator.generateToken();
        tokens.put(token, new Entry(userId, fileId));
        return token;
    }

    public Entry resolve(String token) {
        Entry entry = token == null ? null : tokens.get(token);
        if (entry == null) return null;
        if (entry.isExpired()) {
            tokens.remove(token);
            return null;
        }
        return entry;
    }
}
