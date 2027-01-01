package com.localshare.security;

import android.os.SystemClock;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Limits failed attempts per client address and per account name. HTTP and FTP share one instance, so neither can be used
 * to sidestep the other.
 *
 * A success never clears earlier failures; otherwise anyone could sign in to their own account between guesses at someone
 * else's. Every lock ends by itself, and the account limit skips devices that have signed in to that account before, so
 * an attacker cannot keep its owner out.
 */
public final class LoginThrottle {
    private static final long MINUTE = 60_000L;
    public static final LoginThrottle LOGIN = new LoginThrottle(5, 20, 15 * MINUTE, SystemClock::elapsedRealtime);
    public static final LoginThrottle REGISTER = new LoginThrottle(5, Integer.MAX_VALUE, MINUTE, SystemClock::elapsedRealtime);
    private static final long FORGET_AFTER = 15 * MINUTE;

    private static final class Bucket {
        int pending;
        int failures;
        int locks;
        long lockedUntil;
        long lastFailure;
    }

    private final int clientLimit;
    private final int accountLimit;
    private final long maxClientLock;
    private final LongSupplier clock;
    private final Map<String, Bucket> clients = new HashMap<>();
    private final Map<String, Bucket> accounts = new HashMap<>();
    private final Set<String> knownDevices = new HashSet<>();

    public LoginThrottle(int clientLimit, int accountLimit, long maxClientLock, LongSupplier clock) {
        this.clientLimit = clientLimit;
        this.accountLimit = accountLimit;
        this.maxClientLock = maxClientLock;
        this.clock = clock;
    }

    /**
     * Reserves an attempt before the password is checked, so parallel guesses cannot slip past the limit.
     * Returns 0 when it may go ahead, in which case {@link #finish} must follow, or the milliseconds to wait.
     */
    public synchronized long tryAcquire(String client, String account) {
        long now = clock.getAsLong();
        forgetOld(clients, now);
        forgetOld(accounts, now);
        String name = normalize(account);
        Bucket byClient = clients.computeIfAbsent(client, key -> new Bucket());
        Bucket byAccount = accounts.computeIfAbsent(name, key -> new Bucket());
        long wait = waitFor(byClient, clientLimit, now);
        if (!knownDevices.contains(client + '\n' + name)) wait = Math.max(wait, waitFor(byAccount, accountLimit, now));
        if (wait == 0) {
            byClient.pending++;
            byAccount.pending++;
        }
        return wait;
    }

    public synchronized void finish(String client, String account, boolean success) {
        long now = clock.getAsLong();
        String name = normalize(account);
        settle(clients.get(client), clientLimit, maxClientLock, success, now);
        settle(accounts.get(name), accountLimit, MINUTE, success, now);
        if (success) knownDevices.add(client + '\n' + name);
    }

    public synchronized void reset() {
        clients.clear();
        accounts.clear();
        knownDevices.clear();
    }

    private static long waitFor(Bucket bucket, int limit, long now) {
        if (now < bucket.lockedUntil) return bucket.lockedUntil - now;
        return bucket.failures + bucket.pending >= limit ? 1000 : 0;
    }

    /** The lock doubles each time it is reached again: 1, 2, 4... minutes, up to the maximum. */
    private static void settle(Bucket bucket, int limit, long maxLock, boolean success, long now) {
        if (bucket == null) return;
        bucket.pending--;
        if (success) return;
        bucket.lastFailure = now;
        if (++bucket.failures < limit) return;
        bucket.failures = 0;
        bucket.lockedUntil = now + Math.min(MINUTE << Math.min(bucket.locks++, 10), maxLock);
    }

    private static void forgetOld(Map<String, Bucket> buckets, long now) {
        buckets.values().removeIf(b -> b.pending == 0 && now >= b.lockedUntil && now - b.lastFailure > FORGET_AFTER);
    }

    /** The FTP owner name ignores case, so the counter must too. Longer names cannot exist and share a counter. */
    private static String normalize(String account) {
        if (account == null) return "";
        return account.substring(0, Math.min(account.length(), 33)).toLowerCase(Locale.ROOT);
    }
}
