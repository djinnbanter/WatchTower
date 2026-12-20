package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class RulebookSignatureTest {

    private static final byte[] BYTES = "rulebook".getBytes(StandardCharsets.UTF_8);

    private static KeyPair pair() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    private static byte[] raw(KeyPair p) {
        byte[] der = p.getPublic().getEncoded();
        return Arrays.copyOfRange(der, der.length - 32, der.length);
    }

    private static byte[] sign(KeyPair p, byte[] data) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(p.getPrivate());
        s.update(data);
        return s.sign();
    }

    @Test
    void spkiPrefixMatchesJdk() throws Exception {
        byte[] der = pair().getPublic().getEncoded();
        assertEquals(44, der.length);
        assertArrayEquals(RulebookSignature.SPKI_PREFIX, Arrays.copyOfRange(der, 0, 12));
        assertArrayEquals(HexFormat.of().parseHex("302a300506032b6570032100"), RulebookSignature.SPKI_PREFIX);
    }

    @Test
    void roundTripVerifies() throws Exception {
        KeyPair p = pair();
        assertTrue(RulebookSignature.verify(BYTES, sign(p, BYTES), List.of(raw(p))));
    }

    @Test
    void wrongKeyReturnsFalse() throws Exception {
        KeyPair p = pair();
        assertFalse(RulebookSignature.verify(BYTES, sign(p, BYTES), List.of(raw(pair()))));
    }

    @Test
    void backupKeyVerifies() throws Exception {
        KeyPair p = pair();
        assertTrue(RulebookSignature.verify(BYTES, sign(p, BYTES), List.of(raw(pair()), raw(p))));
    }

    @Test
    void shortSignatureReturnsFalse() throws Exception {
        KeyPair p = pair();
        byte[] sig = Arrays.copyOf(sign(p, BYTES), 63);
        assertFalse(RulebookSignature.verify(BYTES, sig, List.of(raw(p))));
    }

    @Test
    void wrongKeyLengthSkipped() throws Exception {
        KeyPair p = pair();
        byte[] sig = sign(p, BYTES);
        assertTrue(RulebookSignature.verify(BYTES, sig, List.of(new byte[31], raw(p))));
        assertFalse(RulebookSignature.verify(BYTES, sig, List.of(new byte[31])));
    }

    @Test
    void emptyKeysReturnFalse() throws Exception {
        assertFalse(RulebookSignature.verify(BYTES, sign(pair(), BYTES), List.of()));
    }

    @Test
    void tamperedBundleReturnsFalse() throws Exception {
        KeyPair p = pair();
        assertFalse(RulebookSignature.verify("rulebooK".getBytes(StandardCharsets.UTF_8), sign(p, BYTES), List.of(raw(p))));
    }

    @Test
    void decodeHexAccepts128() {
        String hex = "ab".repeat(64);
        assertEquals(64, RulebookSignature.decodeHex(hex).length);
        assertEquals(64, RulebookSignature.decodeHex(hex + "\n").length);
    }

    @Test
    void decodeHexRejectsUppercase() {
        assertThrows(IllegalArgumentException.class, () -> RulebookSignature.decodeHex("AB".repeat(64)));
    }

    @Test
    void decodeHexRejects127() {
        assertThrows(IllegalArgumentException.class, () -> RulebookSignature.decodeHex("a".repeat(127)));
    }
}
