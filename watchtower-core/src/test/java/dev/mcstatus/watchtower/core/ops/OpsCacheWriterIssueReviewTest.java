package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsCacheWriterIssueReviewTest {

    @TempDir
    Path temp;

    @Test
    void reviewBumpsOnceAndLeavesTheSiblingOpen() throws Exception {
        Path ops = temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        Path state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        seed(ops);

        OpsCacheWriter.applyIssueReview(ops, state, "WORLD_PRESSURE", true);

        JsonObject cache = OpsCacheReader.load(ops);
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, status(cache, "WORLD_PRESSURE"));
        assertEquals(IssuesLiveSchema.STATUS_OPEN, status(cache, "DISK_HIGH"));
        assertEquals(1, cache.get(OpsCacheSchema.OPS_CACHE_SEQ).getAsInt());
        assertEquals(1, StateManager.loadStateObject(state).get("ops_cache_seq").getAsInt());
        assertTrue(cache.has(OpsCacheSchema.SCORECARD));
        assertFalse(StateManager.loadStateObject(state).has("acknowledged_issues"));

        OpsCacheWriter.applyIssueReview(ops, state, "WORLD_PRESSURE", false);
        cache = OpsCacheReader.load(ops);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, status(cache, "WORLD_PRESSURE"));
        assertEquals(IssuesLiveSchema.STATUS_OPEN, status(cache, "DISK_HIGH"));
        assertEquals(2, cache.get(OpsCacheSchema.OPS_CACHE_SEQ).getAsInt());
        assertEquals(2, StateManager.loadStateObject(state).get("ops_cache_seq").getAsInt());
    }

    @Test
    void blankIdDoesNotBump() throws Exception {
        Path ops = temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        Path state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
        seed(ops);

        OpsCacheWriter.applyIssueReview(ops, state, "   ", false);

        JsonObject cache = OpsCacheReader.load(ops);
        assertFalse(cache.has(OpsCacheSchema.OPS_CACHE_SEQ));
        assertFalse(StateManager.loadStateObject(state).has("ops_cache_seq"));
        assertEquals(IssuesLiveSchema.STATUS_OPEN, status(cache, "WORLD_PRESSURE"));
    }

    private void seed(Path ops) throws Exception {
        JsonObject cache = new JsonObject();
        IssuesLiveStore.writeAll(cache, List.of(
                IssuesLiveRecord.builder().id("WORLD_PRESSURE").key("WORLD_PRESSURE")
                        .status(IssuesLiveSchema.STATUS_OPEN).build(),
                IssuesLiveRecord.builder().id("DISK_HIGH").key("DISK_HIGH")
                        .status(IssuesLiveSchema.STATUS_OPEN).build()),
                "2026-10-11T12:00:00Z");
        cache.add(OpsCacheSchema.SCORECARD, new JsonObject());
        OpsCacheWriter.writeAtomic(ops, cache);
    }

    private static String status(JsonObject cache, String id) {
        for (IssuesLiveRecord row : IssuesLiveStore.readAll(cache)) {
            if (id.equals(row.id())) {
                return row.status();
            }
        }
        return "";
    }
}
