package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EvidencePrivacyTest {

    @Test
    void strengthsUseTheSpecSentences() {
        JsonObject raw = new JsonObject();
        EvidencePrivacy.RAW.write(raw);
        assertEquals("raw", raw.get("privacy").getAsString());
        assertEquals("raw", EvidencePrivacy.RAW.wire());
        assertEquals(
                "Privacy: these files were not scrubbed. They can contain player addresses. A support pack from the dashboard is the one to share.",
                EvidencePrivacy.RAW.readmeParagraph());

        JsonObject redacted = new JsonObject();
        EvidencePrivacy.REDACTED.write(redacted);
        assertEquals("redacted", redacted.get("privacy").getAsString());
        assertEquals("redacted", EvidencePrivacy.REDACTED.wire());
        assertEquals(
                "Privacy: text artifacts are redacted (secrets, IPs, UUIDs). Spark profiles are binary and are never included.",
                EvidencePrivacy.REDACTED.readmeParagraph());
    }
}
