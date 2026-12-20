package dev.mcstatus.watchtower.core.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R37 task 4: wrong-code counting per session and per account, on a fixed clock. */
class TotpAttemptsTest {

    private static final long T0 = 1_000_000L;
    private static final long WINDOW = 15 * 60;

    @Test
    void fiveFailuresExhaustSession() {
        TotpAttempts attempts = new TotpAttempts();
        for (int i = 0; i < 4; i++) {
            attempts.recordFailure("s1", "a" + i, T0 + i);
        }
        assertFalse(attempts.sessionExhausted("s1", T0 + 5));
        attempts.recordFailure("s1", "a4", T0 + 5);
        assertTrue(attempts.sessionExhausted("s1", T0 + 6));
        assertFalse(attempts.sessionExhausted("s2", T0 + 6));
    }

    @Test
    void sessionFailuresAgeOut() {
        TotpAttempts attempts = new TotpAttempts();
        for (int i = 0; i < 5; i++) {
            attempts.recordFailure("s1", "a", T0);
        }
        assertTrue(attempts.sessionExhausted("s1", T0 + WINDOW - 1));
        assertFalse(attempts.sessionExhausted("s1", T0 + WINDOW));
    }

    @Test
    void tenFailuresLockAccount() {
        TotpAttempts attempts = new TotpAttempts();
        for (int i = 0; i < 9; i++) {
            attempts.recordFailure("s" + i, "acct", T0 + i);
        }
        assertFalse(attempts.accountLocked("acct", T0 + 10));
        attempts.recordFailure("s9", "acct", T0 + 10);
        assertTrue(attempts.accountLocked("acct", T0 + 11));
        assertFalse(attempts.accountLocked("other", T0 + 11));
    }

    @Test
    void lockLiftsAfterWindow() {
        TotpAttempts attempts = new TotpAttempts();
        for (int i = 0; i < 10; i++) {
            attempts.recordFailure("s" + i, "acct", T0);
        }
        assertTrue(attempts.accountLocked("acct", T0 + WINDOW - 1));
        assertFalse(attempts.accountLocked("acct", T0 + WINDOW));
    }

    @Test
    void clearForgetsOneSessionOnly() {
        TotpAttempts attempts = new TotpAttempts();
        for (int i = 0; i < 5; i++) {
            attempts.recordFailure("s1", "acct", T0);
            attempts.recordFailure("s2", "acct2", T0);
        }
        attempts.clear("s1");
        assertFalse(attempts.sessionExhausted("s1", T0 + 1));
        assertTrue(attempts.sessionExhausted("s2", T0 + 1));
    }

    @Test
    void floodOfFakeSessionIdsStaysBounded() {
        TotpAttempts attempts = new TotpAttempts();
        for (int i = 0; i < 50_000; i++) {
            attempts.recordFailure("fake-" + i, "acct-" + i, T0);
        }
        assertTrue(attempts.trackedSessions() <= TotpAttempts.MAX_TRACKED, "" + attempts.trackedSessions());
        assertTrue(attempts.trackedAccounts() <= TotpAttempts.MAX_TRACKED, "" + attempts.trackedAccounts());
    }

    @Test
    void oldEntriesArePrunedWhenNewFailuresArrive() {
        TotpAttempts attempts = new TotpAttempts();
        for (int i = 0; i < 2_000; i++) {
            attempts.recordFailure("old-" + i, "old-acct-" + i, T0);
        }
        attempts.recordFailure("fresh", "fresh-acct", T0 + WINDOW + 1);
        assertEquals(1, attempts.trackedSessions());
        assertEquals(1, attempts.trackedAccounts());
    }

    @Test
    void lockIsFixedFromTheTenthFailureNotSliding() {
        TotpAttempts attempts = new TotpAttempts();
        for (int i = 0; i < 9; i++) {
            attempts.recordFailure("s" + i, "acct", T0);
        }
        attempts.recordFailure("s9", "acct", T0 + 800);
        assertTrue(attempts.accountLocked("acct", T0 + 800 + WINDOW - 1));
        assertFalse(attempts.accountLocked("acct", T0 + 800 + WINDOW));
        // tries during the lock do not push it out
        TotpAttempts other = new TotpAttempts();
        for (int i = 0; i < 10; i++) {
            other.recordFailure("s" + i, "acct", T0);
        }
        other.recordFailure("s11", "acct", T0 + 500);
        assertFalse(other.accountLocked("acct", T0 + WINDOW));
    }
}
