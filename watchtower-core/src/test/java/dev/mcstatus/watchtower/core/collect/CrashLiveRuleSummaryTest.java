package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashFingerprintGrouper;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R66 live path (maintainer ruling 24 Nov): a running server never builds a report, so the crash scan itself must
 * put the matched rule's plain sentence ({@code rule_summary}) and the {@code ticking} object on the saved crash
 * row. Both storage engines keep the row the same, and the grouped member the Desk reads carries both.
 *
 * <p>The crash text is the head of a real Create crash, cut to the stack and the ticking section (no player lines).
 */
class CrashLiveRuleSummaryTest {

    private static final String SENTENCE =
            "The block `create:encased_fluid_pipe` at -156, 215, -1534 crashed while it was running. "
                    + "That is where it happened, which does not prove the cause.";

    @TempDir
    Path tmp;

    @AfterAll
    static void closeStores() throws Exception {
        OpsStoreTestAdapters.cleanUp();
    }

    private Path serverWithTheCrash() throws Exception {
        Path server = tmp.resolve("server");
        Path crashes = Files.createDirectories(server.resolve("crash-reports"));
        try (InputStream in = CrashLiveRuleSummaryTest.class.getResourceAsStream("/crash-live/ticking-block-create.txt")) {
            assertNotNull(in, "test resource");
            Files.write(crashes.resolve("crash-2026-04-21_21.35.01-server.txt"), in.readAllBytes());
        }
        return server;
    }

    private static JsonObject firstEntry(JsonObject doc) {
        return doc.getAsJsonObject(OpsCacheSchema.CRASHES).getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)
                .get(0).getAsJsonObject();
    }

    @Test
    void theScanItselfCarriesTheSentenceAndTheTickingBlock() throws Exception {
        Path server = serverWithTheCrash();
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), tmp.resolve("state.json"));
        CrashMtimeScanner.CrashEntry e = scan.entries().get(0);
        assertEquals("crash.mod.runtime", e.ruleId());
        assertEquals(SENTENCE, e.ruleSummary());
        assertEquals("block_entity", e.ticking().get("kind").getAsString());
        assertEquals("create:encased_fluid_pipe", e.ticking().get("type").getAsString());
        assertEquals("-156, 215, -1534", e.ticking().get("pos").getAsString());
    }

    @Test
    void everyStorageEngineSavesTheSameRowAndTheGroupedMemberCarriesIt() throws Exception {
        Path server = serverWithTheCrash();
        Path state = tmp.resolve("state.json");
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), state);
        JsonObject reference = null;
        List<OpsStoreTestAdapters.Named> adapters = OpsStoreTestAdapters.all();
        assertTrue(adapters.stream().anyMatch(a -> a.name().equals("sqlite")), "sqlite adapter present");
        assertTrue(adapters.stream().anyMatch(a -> a.name().equals("json")), "json adapter present");
        for (OpsStoreTestAdapters.Named a : adapters) {
            OpsCacheWriter.applyScanResult(a.store(), state, tmp.resolve("no-rollups.json"), scan,
                    OpsCacheSchema.SOURCE_SCAN);
            a.store().flush();
            JsonObject row = firstEntry(a.store().readDocument());
            assertEquals(SENTENCE, row.get("rule_summary").getAsString(), a.name());
            assertEquals("create:encased_fluid_pipe", row.getAsJsonObject("ticking").get("type").getAsString(), a.name());
            assertFalse(row.has("text") || row.has("raw"), "no crash text on the row: " + a.name());
            if (reference == null) {
                reference = row;
            }
            assertEquals(reference, row, a.name() + " saves the same row as the first engine");
        }
        JsonArray rows = new JsonArray();
        rows.add(reference);
        JsonObject grouped = CrashFingerprintGrouper.group(rows, new JsonObject());
        JsonObject member = grouped.getAsJsonArray("groups").get(0).getAsJsonObject()
                .getAsJsonArray("members").get(0).getAsJsonObject();
        assertEquals(SENTENCE, member.get("rule_summary").getAsString());
        assertEquals("create:encased_fluid_pipe", member.getAsJsonObject("ticking").get("type").getAsString());
    }
}
