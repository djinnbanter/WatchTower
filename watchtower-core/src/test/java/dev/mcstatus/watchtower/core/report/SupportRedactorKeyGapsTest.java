package dev.mcstatus.watchtower.core.report;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** R52 T3: the static SupportRedactor entry points close the key-name gaps too (they delegate to the shared rules). */
class SupportRedactorKeyGapsTest {

    @Test
    void keyNameGapsClosedInSupportRedactor() {
        String v = "V4lue1234xyz";
        for (String key : new String[] {"secret_key=", "private_key=", "license-key:", "signing_key=", "credentials=",
                "passphrase=", "pwd=", "cookie=", "session_id=", "authorization:", "jwt=", "password_hash="}) {
            String out = SupportRedactor.redactLine(key + " " + v);
            assertFalse(out.contains(v), key + " -> " + out);
        }
        assertFalse(SupportRedactor.redactLine("hdr Authorization: Bearer " + v + " x").contains(v));
    }
}
