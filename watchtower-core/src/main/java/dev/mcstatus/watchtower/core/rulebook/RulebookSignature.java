package dev.mcstatus.watchtower.core.rulebook;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/** Checks the Ed25519 signature on a rulebook bundle against the keys shipped in the jar. */
public final class RulebookSignature {

    /** DER header that turns a raw 32-byte Ed25519 key into an X.509 public key. */
    static final byte[] SPKI_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");

    private static final int KEY_BYTES = 32;
    private static final int SIGNATURE_BYTES = 64;

    private RulebookSignature() {}

    /** True when one of the keys signed these exact bytes. Keys of the wrong length are skipped. */
    public static boolean verify(byte[] bundle, byte[] signature, List<byte[]> publicKeys) {
        if (bundle == null || signature == null || publicKeys == null || signature.length != SIGNATURE_BYTES) {
            return false;
        }
        for (byte[] raw : publicKeys) {
            if (raw == null || raw.length != KEY_BYTES) {
                continue;
            }
            try {
                Signature s = Signature.getInstance("Ed25519");
                s.initVerify(toPublicKey(raw));
                s.update(bundle);
                if (s.verify(signature)) {
                    return true;
                }
            } catch (GeneralSecurityException e) {
                // This key cannot vouch for the bundle. Try the next one.
            }
        }
        return false;
    }

    /** Reads 128 lowercase hex characters (a trailing line break is fine) as 64 bytes. */
    public static byte[] decodeHex(String hex) {
        if (hex == null) {
            throw new IllegalArgumentException("The signature file is empty.");
        }
        String t = hex.strip();
        if (t.length() != SIGNATURE_BYTES * 2) {
            throw new IllegalArgumentException("The signature must be 128 hex characters.");
        }
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                throw new IllegalArgumentException("The signature must be lower-case hex.");
            }
        }
        return HexFormat.of().parseHex(t);
    }

    static PublicKey toPublicKey(byte[] raw32) throws GeneralSecurityException {
        byte[] der = Arrays.copyOf(SPKI_PREFIX, SPKI_PREFIX.length + raw32.length);
        System.arraycopy(raw32, 0, der, SPKI_PREFIX.length, raw32.length);
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
    }
}
