package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.ReportNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FactsCacheTest {

    @TempDir
    Path reportDir;

    @BeforeEach
    void reset() {
        FactsCache.resetForTests();
    }

    @Test
    void parsesOncePerChange() throws Exception {
        writeFacts("alpha");
        JsonObject first = FactsCache.latest(reportDir).orElseThrow();
        JsonObject second = FactsCache.latest(reportDir).orElseThrow();
        assertNotSame(first, second);
        assertEquals(1, FactsCache.parseCount());
        assertEquals("alpha", hostname(first));
        assertEquals("alpha", hostname(second));
    }

    @Test
    void replacedFileSeen() throws Exception {
        Path facts = writeFacts("alpha");
        FactsCache.latest(reportDir);
        int before = FactsCache.parseCount();
        Files.writeString(facts, factsJson("beta-host"), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(facts, FileTime.fromMillis(System.currentTimeMillis() + 5_000));
        JsonObject again = FactsCache.latest(reportDir).orElseThrow();
        assertEquals(before + 1, FactsCache.parseCount());
        assertEquals("beta-host", hostname(again));
    }

    /**
     * Spec 3.4 said writing to the view throws. The design changed to a deep copy per read, so a write succeeds on
     * the caller's copy and never reaches the stored one (R42 review M7).
     */
    @Test
    void mutatingTheReturnedCopyNeverChangesTheStoredFacts() throws Exception {
        Path facts = writeFacts("alpha");
        Files.writeString(facts, "{\"meta\":{\"hostname\":\"alpha\"},\"empty\":{},\"items\":[]}\n",
                StandardCharsets.UTF_8);
        JsonObject view = FactsCache.latest(reportDir).orElseThrow();
        assertEquals("alpha", hostname(view));
        view.addProperty("extra", "no");
        view.getAsJsonObject("meta").addProperty("extra", "no");
        view.getAsJsonObject("empty").addProperty("x", "y");
        view.getAsJsonArray("items").add("z");
        view.remove("meta");
        JsonObject copy = FactsCache.deepCopy(reportDir);
        copy.addProperty("planted", true);
        JsonObject later = FactsCache.latest(reportDir).orElseThrow();
        assertNotSame(view, later);
        assertFalse(later.has("extra"));
        assertTrue(later.has("meta"));
        assertFalse(later.getAsJsonObject("meta").has("extra"));
        assertFalse(later.getAsJsonObject("empty").has("x"));
        assertEquals(0, later.getAsJsonArray("items").size());
        assertFalse(later.has("planted"));
        assertEquals("alpha", hostname(later));
        assertEquals(1, FactsCache.parseCount());
    }

    private Path writeFacts(String hostname) throws Exception {
        Files.createDirectories(reportDir);
        Path facts = reportDir.resolve(ReportNames.factsName("one"));
        Files.writeString(facts, factsJson(hostname), StandardCharsets.UTF_8);
        return facts;
    }

    private static String factsJson(String hostname) {
        return "{\"meta\":{\"hostname\":\"" + hostname + "\"}}\n";
    }

    private static String hostname(JsonObject facts) {
        return facts.getAsJsonObject("meta").get("hostname").getAsString();
    }
}
