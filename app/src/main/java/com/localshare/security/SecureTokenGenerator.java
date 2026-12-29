package com.localshare.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

public final class SecureTokenGenerator {
    private static final int TOKEN_BYTES = 32;
    private static final int OPAQUE_ID_BYTES = 16;
    private static final SecureRandom RND = new SecureRandom();

    private SecureTokenGenerator() {}

    public static String generateToken() {
        return randomUrlSafe(TOKEN_BYTES);
    }

    public static String generateOpaqueId() {
        return randomUrlSafe(OPAQUE_ID_BYTES);
    }

    public static String hashToken(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String randomUrlSafe(int length) {
        byte[] bytes = new byte[length];
        RND.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
