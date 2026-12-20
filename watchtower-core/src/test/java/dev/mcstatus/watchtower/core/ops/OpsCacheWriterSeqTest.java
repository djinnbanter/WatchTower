package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsCacheWriterSeqTest {

    @TempDir
    Path temp;

    @Test
    void eachCrashAckSaveBumpsTheCounterOnce() throws Exception {
        Path ops = temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        Path state = temp.resolve(WatchtowerFiles.STATE_FILENAME);

        JsonObject crashes = new JsonObject();
        crashes.addProperty(OpsCacheSchema.CRASHES_UNREVIEWED, 1);
        JsonArray entries = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty(OpsCacheSchema.ENTRY_FILE, "crash-a.txt");
        row.addProperty(OpsCacheSchema.ENTRY_MTIME, 1_700_000_000L);
        row.addProperty("acknowledged", false);
        entries.add(row);
        crashes.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        JsonObject seed = new JsonObject();
        seed.add(OpsCacheSchema.CRASHES, crashes);
        OpsCacheWriter.writeAtomic(ops, seed);

        StateManager.acknowledgeCrash(state, "crash-a.txt", Instant.parse("2026-10-11T12:00:00Z"));

        OpsCacheWriter.applyCrashAcks(ops, state);
        assertEquals(1, StateManager.loadStateObject(state).get("ops_cache_seq").getAsInt());
        assertEquals(1, OpsCacheReader.load(ops).get(OpsCacheSchema.OPS_CACHE_SEQ).getAsInt());
        assertTrue(StateManager.getAcknowledgedCrashes(state).has("crash-a.txt"));

        OpsCacheWriter.applyCrashAcks(ops, state);
        assertEquals(2, StateManager.loadStateObject(state).get("ops_cache_seq").getAsInt());
        assertEquals(2, OpsCacheReader.load(ops).get(OpsCacheSchema.OPS_CACHE_SEQ).getAsInt());
        assertTrue(StateManager.getAcknowledgedCrashes(state).has("crash-a.txt"));
    }
}
