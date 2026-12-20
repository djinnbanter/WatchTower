package dev.mcstatus.watchtower.core.auth;

import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R37 task 4: a code that was accepted once is not accepted again. Fixed clock, no real time. */
class TotpServiceTest {

    private static final long NOW = 1_700_000_010L;
    private static final long STEP = NOW / 30;

    @TempDir
    Path tempDir;
    private TotpService totp;
    private String secret;
    private final DefaultCodeGenerator gen = new DefaultCodeGenerator(HashingAlgorithm.SHA1);

    @BeforeEach
    void setUp() throws Exception {
        totp = new TotpService(new AuthKeyStore(tempDir.resolve(".auth-key")));
        secret = totp.generateSecret();
    }

    private String code(long step) throws Exception {
        return gen.generate(secret, step);
    }

    @Test
    void sameCodeRefusedTwice() throws Exception {
        String code = code(STEP);
        assertTrue(totp.verifyCode("acct", secret, code, NOW));
        assertFalse(totp.verifyCode("acct", secret, code, NOW));
        assertFalse(totp.verifyCode("acct", secret, code, NOW + 20));
    }

    @Test
    void sameCodeOtherAccountAccepted() throws Exception {
        String code = code(STEP);
        assertTrue(totp.verifyCode("acct", secret, code, NOW));
        assertTrue(totp.verifyCode("other", secret, code, NOW));
    }

    @Test
    void olderStepRefusedAfterNewer() throws Exception {
        assertTrue(totp.verifyCode("acct", secret, code(STEP + 1), NOW));
        assertFalse(totp.verifyCode("acct", secret, code(STEP), NOW));
        assertFalse(totp.verifyCode("acct", secret, code(STEP - 1), NOW));
    }

    @Test
    void newerStepAcceptedAfterOlder() throws Exception {
        assertTrue(totp.verifyCode("acct", secret, code(STEP), NOW));
        assertTrue(totp.verifyCode("acct", secret, code(STEP + 1), NOW));
    }

    @Test
    void wrongOrMalformedCodeIsRefusedAndNotRemembered() throws Exception {
        assertFalse(totp.verifyCode("acct", secret, "000000".equals(code(STEP)) ? "111111" : "000000", NOW));
        assertFalse(totp.verifyCode("acct", secret, "12345", NOW));
        assertFalse(totp.verifyCode("acct", secret, null, NOW));
        assertTrue(totp.verifyCode("acct", secret, code(STEP), NOW));
    }

    @Test
    void codeOutsideTheWindowIsRefused() throws Exception {
        assertFalse(totp.verifyCode("acct", secret, code(STEP + 5), NOW));
        assertFalse(totp.verifyCode("acct", secret, code(STEP - 5), NOW));
    }

    @Test
    void recordKeepsOnlyTheLastThreeSteps() throws Exception {
        for (int i = 0; i < 6; i++) {
            assertTrue(totp.verifyCode("acct", secret, code(STEP + i), NOW + i * 30L));
        }
        assertTrue(totp.replayStepsKept("acct") <= 3);
    }

    @Test
    void twoArgumentVerifyStaysForSetupConfirmation() throws Exception {
        long realNow = System.currentTimeMillis() / 1000;
        String live = gen.generate(secret, realNow / 30);
        assertTrue(totp.verifyCode(secret, live));
        assertTrue(totp.verifyCode(secret, live));
    }
}
