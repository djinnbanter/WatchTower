package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SequenceStateTest {

    @TempDir
    Path temp;

    @Test
    void bumpIsVisibleThroughStateManager() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        assertEquals(1, SequenceState.incrementOpsCacheSeq(statePath));
        assertEquals(1, StateManager.loadStateObject(statePath).get("ops_cache_seq").getAsInt());
        assertEquals(2, StateManager.incrementOpsCacheSeq(statePath));
    }

    private Path racePath() {
        return temp.resolve("race").resolve(WatchtowerFiles.STATE_FILENAME);
    }

    @Test
    void incrementOpsCacheSeqKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> SequenceState.incrementOpsCacheSeq(p));
        assertTrue(doc.has("other_process"));
        assertEquals(1, doc.get("ops_cache_seq").getAsInt());
    }

    @Test
    void updateScheduleStateKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(),
                p -> SequenceState.updateScheduleState(p, "slot-1", "2026-10-11T12:00:00Z"));
        assertTrue(doc.has("other_process"));
        assertEquals("slot-1", doc.get("last_scheduled_slot").getAsString());
    }

    @Test
    void setScheduledRetryKeepsAnotherProcessWrite() throws Exception {
        var doc = StateWriteRace.keepsOtherProcessWrite(racePath(), p -> SequenceState.setScheduledRetry(p, "slot-1", 2));
        assertTrue(doc.has("other_process"));
        assertEquals(2, doc.get("scheduled_retry_count").getAsInt());
    }

    @Test
    void sequenceNeverRepeatsUnderTwoThreads() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        java.util.Set<Integer> seen = java.util.concurrent.ConcurrentHashMap.newKeySet();
        Runnable take = () -> {
            try {
                for (int i = 0; i < 200; i++) {
                    seen.add(SequenceState.incrementOpsCacheSeq(statePath));
                }
            } catch (java.io.IOException e) {
                throw new RuntimeException(e);
            }
        };
        Thread a = new Thread(take);
        Thread b = new Thread(take);
        a.start();
        b.start();
        a.join(60_000);
        b.join(60_000);
        assertEquals(400, seen.size());
    }

    @Test
    void stateManagerDelegatesTheBump() throws Exception {
        Path path = Path.of("src/main/java/dev/mcstatus/watchtower/core/report/state/StateManager.java");
        if (!Files.isRegularFile(path)) {
            path = Path.of("watchtower-core").resolve(path);
        }
        String src = Files.readString(path);
        assertTrue(src.contains("return SequenceState.incrementOpsCacheSeq(statePath);"));
    }

    @Test
    void oldStateWithoutRetryCounterLoadsAsZero() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        assertEquals(0, StateManager.getScheduledRetryCount(statePath));
        assertEquals(null, StateManager.getScheduledRetrySlot(statePath));
        StateManager.updateScheduleState(statePath, "2026-10-18T06", "2026-10-18T06:00:05Z");
        assertEquals(0, StateManager.getScheduledRetryCount(statePath));
        assertEquals("2026-10-18T06", StateManager.getLastScheduledSlot(statePath));
    }

    @Test
    void retryCounterRoundTripsAndKeepsTheScheduleKeys() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        StateManager.updateScheduleState(statePath, "2026-10-18T06", "2026-10-18T06:00:05Z");
        StateManager.setScheduledRetry(statePath, "2026-10-18T12", 2);
        assertEquals("2026-10-18T12", StateManager.getScheduledRetrySlot(statePath));
        assertEquals(2, StateManager.getScheduledRetryCount(statePath));
        assertEquals("2026-10-18T06", StateManager.getLastScheduledSlot(statePath));
    }

    @Test
    void corruptRetryValuesReadAsNoSlotAndZero() throws Exception {
        Path statePath = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        com.google.gson.JsonObject doc = new com.google.gson.JsonObject();
        doc.addProperty("scheduled_retry_slot", 42);
        doc.addProperty("scheduled_retry_count", "abc");
        dev.mcstatus.watchtower.core.storage.StorageHandles.stateStore(statePath).write(doc);
        assertEquals(null, StateManager.getScheduledRetrySlot(statePath));
        assertEquals(0, StateManager.getScheduledRetryCount(statePath));

        doc = new com.google.gson.JsonObject();
        doc.add("scheduled_retry_slot", new com.google.gson.JsonObject());
        doc.addProperty("scheduled_retry_count", -5);
        dev.mcstatus.watchtower.core.storage.StorageHandles.stateStore(statePath).write(doc);
        assertEquals(null, StateManager.getScheduledRetrySlot(statePath));
        assertEquals(0, StateManager.getScheduledRetryCount(statePath));
    }
}
