package dev.mcstatus.watchtower.core.auth;


import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R37 tasks 4 and 5 in the store: sign-in code limits and the two-step 2FA setup, on an injected clock. */
class DashboardAuthStoreTotpTest {

    private static final long T0 = 1_700_000_010L;

    @TempDir
    Path tempDir;
    private final AtomicLong clock = new AtomicLong(T0);
    private final DefaultCodeGenerator gen = new DefaultCodeGenerator(HashingAlgorithm.SHA1);
    private DashboardAuthStore store;
    private String ownerId;

    @BeforeEach
    void setUp() throws Exception {
        store = new DashboardAuthStore(tempDir.resolve("dashboard-auth.json"),
                new AuthKeyStore(tempDir.resolve(".auth-key")));
        store.setClockForTest(clock::get);
        store.ensureDefaultAccount();
        ownerId = store.ownerAccount().id;
    }

    private String code(String secret, long atSeconds) throws Exception {
        return gen.generate(secret, atSeconds / 30);
    }

    /** Turns 2FA on at T0 and returns the secret and the recovery codes. */
    private record Enabled(String secret, RecoveryCodeService.GeneratedCodes recovery) {
    }

    private Enabled enable() throws Exception {
        String secret = store.beginTotpSetup(ownerId);
        RecoveryCodeService.GeneratedCodes recovery = store.confirmTotpSetup(ownerId, code(secret, T0));
        clock.addAndGet(120);
        return new Enabled(secret, recovery);
    }

    @Test
    void signInRefusesAReplayedCode() throws Exception {
        Enabled on = enable();
        String c = code(on.secret(), clock.get());
        assertEquals(DashboardAuthStore.TotpSignIn.OK, store.signInWithCode("s1", ownerId, c, false));
        assertEquals(DashboardAuthStore.TotpSignIn.INVALID, store.signInWithCode("s2", ownerId, c, false));
    }

    @Test
    void fiveFailuresOnASessionRevokeIt() throws Exception {
        Enabled on = enable();
        for (int i = 0; i < 4; i++) {
            assertEquals(DashboardAuthStore.TotpSignIn.INVALID, store.signInWithCode("s1", ownerId, "000000", false));
        }
        assertEquals(DashboardAuthStore.TotpSignIn.SESSION_REVOKED,
                store.signInWithCode("s1", ownerId, "000000", false));
    }

    @Test
    void tenFailuresAcrossSessionsLockTheAccountThenItLifts() throws Exception {
        Enabled on = enable();
        for (int i = 0; i < 10; i++) {
            store.signInWithCode("s" + i, ownerId, "000000", false);
        }
        String good = code(on.secret(), clock.get());
        assertEquals(DashboardAuthStore.TotpSignIn.ACCOUNT_LOCKED, store.signInWithCode("sx", ownerId, good, false));
        clock.addAndGet(15 * 60 + 1);
        assertEquals(DashboardAuthStore.TotpSignIn.OK,
                store.signInWithCode("sy", ownerId, code(on.secret(), clock.get()), false));
    }

    @Test
    void recoveryCodesCount() throws Exception {
        Enabled on = enable();
        String recovery = on.recovery().plainCodes().get(0);
        for (int i = 0; i < 4; i++) {
            assertEquals(DashboardAuthStore.TotpSignIn.INVALID, store.signInWithCode("s1", ownerId, "WRONG-CODE", true));
        }
        assertEquals(DashboardAuthStore.TotpSignIn.SESSION_REVOKED,
                store.signInWithCode("s1", ownerId, "WRONG-CODE", true));
        // a failed recovery attempt and a failed code share one counter
        assertEquals(DashboardAuthStore.TotpSignIn.INVALID, store.signInWithCode("s2", ownerId, "000000", false));
        assertEquals(DashboardAuthStore.TotpSignIn.OK, store.signInWithCode("s2", ownerId, recovery, true));
    }

    @Test
    void beginSetupTouchesOnlyThePendingFields() throws Exception {
        Enabled on = enable();
        DashboardAuthRecord before = store.findById(ownerId);
        String oldEnc = before.totp_secret_enc;
        String newSecret = store.beginTotpSetup(ownerId);
        DashboardAuthRecord after = store.findById(ownerId);
        assertTrue(after.totp_enabled);
        assertEquals(oldEnc, after.totp_secret_enc);
        assertNotNull(after.totp_pending_secret_enc);
        assertNotNull(after.totp_pending_at);
        assertFalse(newSecret.equals(on.secret()));
        // the old secret still signs in
        assertEquals(DashboardAuthStore.TotpSignIn.OK,
                store.signInWithCode("s1", ownerId, code(on.secret(), clock.get()), false));
    }

    @Test
    void confirmMovesThePendingSecretIntoPlace() throws Exception {
        Enabled on = enable();
        String newSecret = store.beginTotpSetup(ownerId);
        clock.addAndGet(30);
        store.confirmTotpSetup(ownerId, code(newSecret, clock.get()));
        DashboardAuthRecord after = store.findById(ownerId);
        assertNull(after.totp_pending_secret_enc);
        assertNull(after.totp_pending_at);
        clock.addAndGet(30);
        assertEquals(DashboardAuthStore.TotpSignIn.INVALID,
                store.signInWithCode("s1", ownerId, code(on.secret(), clock.get()), false));
        assertEquals(DashboardAuthStore.TotpSignIn.OK,
                store.signInWithCode("s1", ownerId, code(newSecret, clock.get()), false));
    }

    @Test
    void pendingSetupExpiresAfterTenMinutes() throws Exception {
        String secret = store.beginTotpSetup(ownerId);
        clock.addAndGet(11 * 60);
        assertThrows(IllegalArgumentException.class, () -> store.confirmTotpSetup(ownerId, code(secret, clock.get())));
        assertFalse(store.totpEnabled(ownerId));
    }

    @Test
    void pendingSetupStillGoodAtNineMinutes() throws Exception {
        String secret = store.beginTotpSetup(ownerId);
        clock.addAndGet(9 * 60);
        store.confirmTotpSetup(ownerId, code(secret, clock.get()));
        assertTrue(store.totpEnabled(ownerId));
    }

    @Test
    void confirmWithNothingPendingIsRefused() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> store.confirmTotpSetup(ownerId, "123456"));
    }

    @Test
    void oldFileWithoutPendingFieldsLoadsAndSavesWithSchemaOne() throws Exception {
        Enabled on = enable();
        Path auth = tempDir.resolve("dashboard-auth.json");
        String json = Files.readString(auth);
        assertFalse(json.contains("totp_pending"), "unset pending fields are not written");
        DashboardAuthStore reloaded = new DashboardAuthStore(auth, new AuthKeyStore(tempDir.resolve(".auth-key")));
        assertTrue(reloaded.totpEnabled(ownerId));
        reloaded.beginTotpSetup(ownerId);
        assertTrue(Files.readString(auth).contains("totp_pending_secret_enc"));
        assertEquals(1, reloaded.findById(ownerId).schema);
    }

    private static final char[] PW = "correct horse battery 9".toCharArray();

    private Enabled enableWithPassword() throws Exception {
        store.setPassword(ownerId, PW);
        return enable();
    }

    @Test
    void wrongPasswordCountsAndIsReportedAsSuch() throws Exception {
        Enabled on = enableWithPassword();
        assertEquals(DashboardAuthStore.TotpSignIn.BAD_PASSWORD,
                store.checkCode("s1", ownerId, "nope".toCharArray(), code(on.secret(), clock.get()), false));
        for (int i = 0; i < 3; i++) {
            store.checkCode("s1", ownerId, "nope".toCharArray(), "000000", false);
        }
        assertEquals(DashboardAuthStore.TotpSignIn.SESSION_REVOKED,
                store.checkCode("s1", ownerId, "nope".toCharArray(), "000000", false));
    }

    @Test
    void reusedCodeIsNamedAndStillCounts() throws Exception {
        Enabled on = enableWithPassword();
        String c = code(on.secret(), clock.get());
        assertEquals(DashboardAuthStore.TotpSignIn.OK, store.checkCode("s1", ownerId, PW, c, false));
        assertEquals(DashboardAuthStore.TotpSignIn.CODE_REUSED, store.checkCode("s1", ownerId, PW, c, false));
    }

    @Test
    void disableRegenerateAndSignInShareOneCounter() throws Exception {
        Enabled on = enableWithPassword();
        // 3 wrong sign-in codes + 3 wrong disables + 4 wrong regenerates from different sessions = 10 on the account
        for (int i = 0; i < 3; i++) {
            store.signInWithCode("a" + i, ownerId, "000000", false);
        }
        for (int i = 0; i < 3; i++) {
            assertThrows(DashboardAuthStore.CodeRefused.class,
                    () -> store.disableTotp("b", ownerId, PW, "000000"));
        }
        for (int i = 0; i < 4; i++) {
            assertThrows(DashboardAuthStore.CodeRefused.class,
                    () -> store.regenerateRecoveryCodes("c" + System.nanoTime(), ownerId, PW, "000000"));
        }
        // locked: even a right code and password is refused on every route
        String c = code(on.secret(), clock.get());
        assertEquals(DashboardAuthStore.TotpSignIn.ACCOUNT_LOCKED, store.signInWithCode("z", ownerId, c, false));
        DashboardAuthStore.CodeRefused refused = assertThrows(DashboardAuthStore.CodeRefused.class,
                () -> store.disableTotp("z", ownerId, PW, c));
        assertEquals(DashboardAuthStore.TotpSignIn.ACCOUNT_LOCKED, refused.outcome());
        assertThrows(DashboardAuthStore.CodeRefused.class,
                () -> store.regenerateRecoveryCodes("z", ownerId, PW, c));
        assertTrue(store.totpEnabled(ownerId));
        clock.addAndGet(TotpAttempts.WINDOW_SECONDS);
        assertEquals(DashboardAuthStore.TotpSignIn.OK,
                store.signInWithCode("z", ownerId, code(on.secret(), clock.get()), false));
    }

    @Test
    void wrongPasswordOnDisableCountsTowardsTheLock() throws Exception {
        Enabled on = enableWithPassword();
        for (int i = 0; i < 10; i++) {
            final int n = i;
            assertThrows(DashboardAuthStore.CodeRefused.class,
                    () -> store.disableTotp("s" + n, ownerId, "bad".toCharArray(), code(on.secret(), clock.get())));
        }
        assertTrue(store.totpLocked(ownerId));
    }

    @Test
    void checkCodeWithTwoFaOffChecksOnlyThePassword() throws Exception {
        store.setPassword(ownerId, PW);
        assertEquals(DashboardAuthStore.TotpSignIn.OK, store.checkCode("s", ownerId, PW, "", false));
        assertEquals(DashboardAuthStore.TotpSignIn.BAD_PASSWORD,
                store.checkCode("s", ownerId, "bad".toCharArray(), "", false));
    }

    @Test
    void codeUsedToConfirmSetupCannotBeUsedAgainAtSignIn() throws Exception {
        String secret = store.beginTotpSetup(ownerId);
        String c = code(secret, T0);
        store.confirmTotpSetup(ownerId, c);
        assertEquals(DashboardAuthStore.TotpSignIn.INVALID, store.signInWithCode("s1", ownerId, c, false));
    }

    @Test
    void codeUsedToConfirmSetupIsReusedAtSetupAgainDisableAndRegenerate() throws Exception {
        store.setPassword(ownerId, PW);
        String secret = store.beginTotpSetup(ownerId);
        String c = code(secret, T0);
        store.confirmTotpSetup(ownerId, c);
        assertEquals(DashboardAuthStore.TotpSignIn.CODE_REUSED, store.checkCode("s1", ownerId, PW, c, false));
        DashboardAuthStore.CodeRefused d = assertThrows(DashboardAuthStore.CodeRefused.class,
                () -> store.disableTotp("s2", ownerId, PW, c));
        assertEquals(DashboardAuthStore.TotpSignIn.CODE_REUSED, d.outcome());
        DashboardAuthStore.CodeRefused g = assertThrows(DashboardAuthStore.CodeRefused.class,
                () -> store.regenerateRecoveryCodes("s3", ownerId, PW, c));
        assertEquals(DashboardAuthStore.TotpSignIn.CODE_REUSED, g.outcome());
        assertTrue(store.totpEnabled(ownerId));
    }

    @Test
    void disableAndRegenerateRecordTheCodeTheyAccept() throws Exception {
        store.setPassword(ownerId, PW);
        Enabled on = enable();
        String c = code(on.secret(), clock.get());
        store.regenerateRecoveryCodes("s1", ownerId, PW, c);
        assertEquals(DashboardAuthStore.TotpSignIn.CODE_REUSED, store.checkCode("s2", ownerId, PW, c, false));
        clock.addAndGet(30);
        String d = code(on.secret(), clock.get());
        store.disableTotp("s3", ownerId, PW, d);
        assertFalse(store.totpEnabled(ownerId));
    }
}
