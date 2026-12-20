package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IssuesLiveStoreResetTest {

    private static final String T0 = "2026-11-08T10:00:00Z";
    private static final String T1 = "2026-11-08T10:05:00Z";

    private static IssuesLiveRecord.Builder base(String status) {
        return IssuesLiveRecord.builder().id("DISK_HIGH").status(status).clearPasses(2).clearSince(T0)
                .resolvedReason("detector_off").supersededBy("MSPT_HIGH");
    }

    private static IssuesLiveRecord seen() {
        return IssuesLiveRecord.builder().id("DISK_HIGH").message("m").build();
    }

    @Test
    void detectingAnOpenRowClearsTheClearCounters() {
        IssuesLiveRecord r = IssuesLiveStore.upsert(List.of(base("open").build()), seen(), T1).get(0);
        assertEquals(0, r.clearPasses());
        assertEquals(null, r.clearSince());
    }

    @Test
    void reopeningAResolvedRowClearsReasonAndSupersededBy() {
        IssuesLiveRecord r = IssuesLiveStore.upsert(List.of(base("resolved").resolvedAt(T0).build()), seen(), T1).get(0);
        assertEquals("open", r.status());
        assertEquals(0, r.clearPasses());
        assertEquals(null, r.clearSince());
        assertEquals("", r.resolvedReason());
        assertEquals("", r.supersededBy());
    }

    @Test
    void reviewedRowKeepsStatusButClearsCounters() {
        IssuesLiveRecord r = IssuesLiveStore.upsert(List.of(base("reviewed").build()), seen(), T1).get(0);
        assertEquals("reviewed", r.status());
        assertEquals(0, r.clearPasses());
        assertEquals(null, r.clearSince());
    }

    @Test
    void suppressedRowClearsCountersAndKeepsReasonFields() {
        IssuesLiveRecord r = IssuesLiveStore.upsert(List.of(base("suppressed").build()), seen(), T1).get(0);
        assertEquals("suppressed", r.status());
        assertEquals(0, r.clearPasses());
        assertEquals(null, r.clearSince());
        assertEquals("detector_off", r.resolvedReason());
        assertEquals("MSPT_HIGH", r.supersededBy());
    }

    @Test
    void enrichOnlyTouchesItsOwnWindowSlot() {
        IssuesLiveRecord live = IssuesLiveRecord.builder().id("DISK_HIGH").window("live").message("a").build();
        IssuesLiveRecord report = IssuesLiveRecord.builder().id("DISK_HIGH").window("report").message("b").build();
        List<IssuesLiveRecord> rows = IssuesLiveStore.upsert(IssuesLiveStore.upsert(List.of(), live, T0), report, T0);
        rows = IssuesLiveStore.enrich(rows, report.toBuilder().message("b2").build(), T1);
        assertEquals(2, rows.size());
        assertEquals("a", rows.stream().filter(r -> "live".equals(r.window())).findFirst().orElseThrow().message());
        assertEquals("b2", rows.stream().filter(r -> "report".equals(r.window())).findFirst().orElseThrow().message());
    }

    @Test
    void applyPassSeenKeysMatchKeyAndWindow() {
        IssuesLiveRecord live = IssuesLiveRecord.builder().id("DISK_HIGH").window("live").build();
        IssuesLiveRecord report = IssuesLiveRecord.builder().id("DISK_HIGH").window("report").build();
        List<IssuesLiveRecord> rows = IssuesLiveStore.upsert(IssuesLiveStore.upsert(List.of(), live, T0), report, T0);
        List<IssuesLiveRecord> after = IssuesLiveStore.applyPass(rows, List.of(), Set.of("DISK_HIGH|live"), true, T1);
        assertEquals("open", after.stream().filter(r -> "live".equals(r.window())).findFirst().orElseThrow().status());
        assertEquals("resolved", after.stream().filter(r -> "report".equals(r.window())).findFirst().orElseThrow().status());
    }

    @Test
    void applyPassBareKeyStillCoversWindowlessRows() {
        List<IssuesLiveRecord> rows = IssuesLiveStore.upsert(List.of(), IssuesLiveRecord.builder().id("LOG_STALE").build(), T0);
        List<IssuesLiveRecord> after = IssuesLiveStore.applyPass(rows, List.of(), Set.of("LOG_STALE"), true, T1);
        assertEquals("open", after.get(0).status());
    }

    @Test
    void unReviewClearsStaleReasonFields(@TempDir Path dir) throws Exception {
        Path ops = dir.resolve("ops-cache.json");
        Path state = dir.resolve("state.json");
        JsonObject row = JsonParser.parseString(base("resolved").resolvedAt(T0).build().toJson().toString()).getAsJsonObject();
        JsonObject doc = new JsonObject();
        com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
        arr.add(row);
        doc.add("issues_live", arr);
        Files.writeString(ops, doc.toString());
        Files.writeString(state, "{}");
        OpsCacheWriter.applyIssueReview(new JsonOpsStore(ops, state), "DISK_HIGH", false);
        IssuesLiveRecord r = IssuesLiveStore.readAll(new JsonOpsStore(ops, state).readDocument()).get(0);
        assertEquals("open", r.status());
        assertEquals("", r.resolvedReason());
        assertEquals("", r.supersededBy());
    }
}
