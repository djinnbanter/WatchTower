package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Read-only: the preview lookup carries what the jar would say for a preview crash row. */
class PreviewKnowledgeTest {

    private static Path dataDir() {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path d = p.resolve("web").resolve("dashboard-archive-2026-12").resolve("data");
            if (Files.isRegularFile(d.resolve("facts.base.json"))) {
                return d;
            }
        }
        // The public export leaves web/dashboard-archive-2026-12/data out, so these tests only run where the preview data is.
        assumeTrue(false, "web/dashboard-archive-2026-12/data/facts.base.json was not found above " + Path.of("").toAbsolutePath());
        return null;
    }

    private static JsonObject read(Path p) throws IOException {
        return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Test
    void fixtureCrashGetsServerTitleAndKeepsKind() throws IOException {
        Path data = dataDir();
        JsonArray rows = read(data.resolve("facts.base.json")).getAsJsonObject("optional").getAsJsonArray("crash_summaries");
        assertTrue(rows.size() > 0);
        JsonObject row = rows.get(0).getAsJsonObject().deepCopy();
        String kind = row.get("failure_kind").getAsString();
        String expectedTitle = CrashFixWords.title(row);
        CrashFixWords.fill(row);
        assertEquals(expectedTitle, row.get("title").getAsString());
        assertEquals(kind, row.get("failure_kind").getAsString());
    }

    @Test
    void lookupHoldsTheSameWordsAsAFreshFill() throws IOException {
        Path data = dataDir();
        JsonObject lookup = read(data.resolve("preview-knowledge.json")).getAsJsonObject("crash_summaries");
        JsonArray rows = read(data.resolve("facts.base.json")).getAsJsonObject("optional").getAsJsonArray("crash_summaries");
        for (JsonElement el : rows) {
            JsonObject row = el.getAsJsonObject().deepCopy();
            for (String f : PreviewKnowledgeWriter.CRASH_FIELDS) {
                row.remove(f);
            }
            CrashFixWords.fill(row);
            JsonObject entry = lookup.getAsJsonObject(row.get("file").getAsString());
            assertNotNull(entry, "lookup misses " + row.get("file"));
            assertEquals(row.get("title"), entry.get("title"));
            assertEquals(row.get("fix_steps"), entry.get("fix_steps"));
        }
    }

    @Test
    void externalKillLookupHasTheJarsTitle() throws IOException {
        Path data = dataDir();
        JsonObject ops = read(data.resolve("ops-cache.json"));
        JsonObject lookup = read(data.resolve("preview-knowledge.json")).getAsJsonObject("external_kill");
        JsonObject ek = ops.getAsJsonObject("external_kill");
        JsonObject row = PreviewKnowledgeWriter.externalKillRow(ek);
        assertNotNull(row);
        JsonObject entry = lookup.getAsJsonObject(ek.get("subtype").getAsString());
        assertNotNull(entry, "lookup misses the preview external kill");
        assertEquals("Killed by the OS out-of-memory killer", entry.get("title").getAsString());
        for (String f : PreviewKnowledgeWriter.CRASH_FIELDS) {
            assertEquals(row.get(f), entry.get(f), f);
        }
    }
}
