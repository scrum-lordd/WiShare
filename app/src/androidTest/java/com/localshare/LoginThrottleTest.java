package com.localshare;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.localshare.security.LoginThrottle;

import org.junit.Test;
import org.junit.runner.RunWith;

/** The limits themselves, on a clock the test controls. */
@RunWith(AndroidJUnit4.class)
public class LoginThrottleTest {
    private static final long MINUTE = 60_000;
    private long now = 1_000_000;
    private final LoginThrottle throttle = new LoginThrottle(5, 20, 15 * MINUTE, () -> now);

    private boolean attempt(String client, String account, boolean success) {
        if (throttle.tryAcquire(client, account) > 0) return false;
        throttle.finish(client, account, success);
        return true;
    }

    private int failUntilLocked(String client, String account) {
        int checked = 0;
        while (attempt(client, account, false)) checked++;
        return checked;
    }

    @Test
    public void locksGrowToAMaximumAndAlwaysEnd() {
        for (long minutes : new long[]{1, 2, 4, 8, 15, 15}) {
            assertEquals(5, failUntilLocked("a", "anna"));
            assertEquals(minutes * MINUTE, throttle.tryAcquire("a", "anna"));
            now += minutes * MINUTE - 1;
            assertEquals("asking again while locked does not extend it", 1, throttle.tryAcquire("a", "anna"));
            now++;
        }
        assertTrue(attempt("a", "anna", true));
    }

    @Test
    public void successClearsNothing() {
        for (int i = 0; i < 4; i++) assertTrue(attempt("a", "anna", false));
        assertTrue(attempt("a", "mallory", true));
        assertTrue(attempt("a", "anna", false));
        assertTrue(throttle.tryAcquire("a", "anna") > 0);
        assertTrue("other devices are not affected", attempt("b", "anna", true));
    }

    @Test
    public void manyDevicesShareTheAccountLimitButTheOwnersDeviceStillGetsIn() {
        assertTrue(attempt("owner", "anna", true));
        for (int device = 0; device < 4; device++) assertEquals(5, failUntilLocked("bot" + device, "Anna"));
        assertEquals(MINUTE, throttle.tryAcquire("bot9", "anna"));
        assertTrue(attempt("owner", "anna", true));
        assertTrue("other accounts are not affected", attempt("bot9", "bob", true));
        now += MINUTE;
        assertTrue("the account lock ends by itself", attempt("bot9", "anna", false));
    }

    @Test
    public void attemptsInProgressCount() {
        for (int i = 0; i < 5; i++) assertEquals(0, throttle.tryAcquire("a", "anna"));
        assertTrue(throttle.tryAcquire("a", "anna") > 0);
        throttle.finish("a", "anna", true);
        assertEquals(0, throttle.tryAcquire("a", "anna"));
    }

    @Test
    public void failuresAreForgottenAfterAQuietQuarterHour() {
        for (int i = 0; i < 4; i++) attempt("a", "anna", false);
        now += 15 * MINUTE + 1;
        assertEquals(5, failUntilLocked("a", "anna"));
        assertEquals("the first lock is short again", MINUTE, throttle.tryAcquire("a", "anna"));
    }
}
