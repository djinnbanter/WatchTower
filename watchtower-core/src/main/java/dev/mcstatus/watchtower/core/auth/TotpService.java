package dev.mcstatus.watchtower.core.auth;

import dev.samstevens.totp.code.CodeGenerator;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import dev.samstevens.totp.exceptions.CodeGenerationException;
import dev.samstevens.totp.exceptions.QrGenerationException;
import dev.samstevens.totp.qr.QrData;
import dev.samstevens.totp.qr.QrGenerator;
import dev.samstevens.totp.qr.ZxingPngQrGenerator;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import dev.samstevens.totp.secret.SecretGenerator;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/** RFC 6238 TOTP setup and verification. */
public final class TotpService {
    private static final SecretGenerator SECRET_GENERATOR = new DefaultSecretGenerator();
    private static final CodeGenerator CODE_GENERATOR = new DefaultCodeGenerator(HashingAlgorithm.SHA1);
    private static final int PERIOD_SECONDS = 30;
    private static final int REPLAY_STEPS = 3;
    private static final long NO_MATCH = Long.MIN_VALUE;

    private final SecretCipher cipher;

    public TotpService(AuthKeyStore keyStore) {
        this.cipher = new SecretCipher(keyStore.totpAesKey());
    }

    public String generateSecret() {
        return SECRET_GENERATOR.generate();
    }

    public String encryptSecret(String secret) {
        return cipher.encrypt(secret);
    }

    public String decryptSecret(String encrypted) {
        return cipher.decrypt(encrypted);
    }

    public String buildOtpAuthUri(String issuer, String username, String secret) {
        return buildQrData(issuer, username, secret).getUri();
    }

    public QrData buildQrData(String issuer, String username, String secret) {
        return new QrData.Builder()
                .label(username)
                .secret(secret)
                .issuer(issuer)
                .algorithm(HashingAlgorithm.SHA1)
                .digits(6)
                .period(30)
                .build();
    }

    public String qrPngDataUrl(QrData data) throws QrGenerationException {
        QrGenerator generator = new ZxingPngQrGenerator();
        byte[] png = generator.generate(data);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
    }

    /** Newest step this service accepted for each account; the last {@link #REPLAY_STEPS} are kept. */
    private final Map<String, Deque<Long>> acceptedSteps = new HashMap<>();

    /**
     * Setup confirmation only: checks the code against the clock and remembers nothing. Sign-in uses
     * {@link #verifyCode(String, String, String, long)}.
     */
    public boolean verifyCode(String secret, String code) {
        return verifyCodeAt(secret, code, System.currentTimeMillis() / 1000);
    }

    /** Same check as the two-argument form, at a given time, with nothing remembered. */
    public boolean verifyCodeAt(String secret, String code, long epochSecond) {
        return matchedStep(secret, code, epochSecond, Long.MIN_VALUE) != NO_MATCH;
    }

    /**
     * Sign-in check. A code is accepted once per account: it is refused if its step is not newer than the newest
     * step already accepted for that account. The record is in memory, so a restart clears it.
     */
    public boolean verifyCode(String accountId, String secret, String code, long epochSecond) {
        if (accountId == null) {
            return false;
        }
        synchronized (acceptedSteps) {
            Deque<Long> steps = acceptedSteps.computeIfAbsent(accountId, k -> new ArrayDeque<>());
            long newest = steps.isEmpty() ? Long.MIN_VALUE : steps.peekFirst();
            long step = matchedStep(secret, code, epochSecond, newest);
            if (step == NO_MATCH) {
                return false;
            }
            steps.addFirst(step);
            while (steps.size() > REPLAY_STEPS) {
                steps.pollLast();
            }
            return true;
        }
    }

    int replayStepsKept(String accountId) {
        synchronized (acceptedSteps) {
            Deque<Long> steps = acceptedSteps.get(accountId);
            return steps == null ? 0 : steps.size();
        }
    }

    /** The newest step above {@code floor} whose code matches, or {@link #NO_MATCH}. */
    private static long matchedStep(String secret, String code, long epochSecond, long floor) {
        if (secret == null || code == null) {
            return NO_MATCH;
        }
        String digits = code.replaceAll("\\s+", "");
        if (!digits.matches("\\d{6}")) {
            return NO_MATCH;
        }
        long current = Math.floorDiv(epochSecond, (long) PERIOD_SECONDS);
        for (long step = current + 1; step >= current - 1; step--) {
            if (step <= floor) {
                continue;
            }
            try {
                String expected = CODE_GENERATOR.generate(secret, step);
                if (MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        digits.getBytes(StandardCharsets.UTF_8))) {
                    return step;
                }
            } catch (CodeGenerationException e) {
                return NO_MATCH;
            }
        }
        return NO_MATCH;
    }
}
