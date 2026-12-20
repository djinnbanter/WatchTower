package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class IssuesLiveRecordLifecycleFieldsTest {

    private static final String T0 = "2026-11-08T10:00:00Z";
    private static final String T1 = "2026-11-08T10:05:00Z";

    @Test
    void rowWithNoLifecycleStateIsByteIdentical() {
        String today = "{\"id\":\"DISK_HIGH\",\"key\":\"DISK_HIGH\",\"severity\":\"warning\","
                + "\"status\":\"open\",\"first_seen\":\"" + T0 + "\",\"last_seen\":\"" + T0 + "\","
                + "\"evidence_fingerprint\":\"\",\"source\":\"ops\",\"message\":\"Disk is high\","
                + "\"evidence_refs\":[],\"fix_steps\":[]}";
        JsonObject in = JsonParser.parseString(today).getAsJsonObject();
        IssuesLiveRecord r = IssuesLiveRecord.fromJson(in);
        String out = r.toJson().toString();
        assertEquals(in.toString(), out);
        for (String k : List.of("window", "clear_passes", "clear_since", "resolved_reason",
                "superseded_by", "suppressed_by")) {
            assertFalse(r.toJson().has(k), k);
        }
        assertEquals(out, IssuesLiveRecord.fromJson(r.toJson()).toBuilder().build().toJson().toString());
    }

    @Test
    void everyLifecycleFieldRoundTrips() {
        IssuesLiveRecord r = IssuesLiveRecord.builder().id("TICK_LAG").window("report")
                .clearPasses(2).clearSince(T1).resolvedReason("detector_off")
                .supersededBy("MSPT_HIGH").suppressedBy("conf").build();
        JsonObject json = r.toJson();
        assertEquals("report", json.get(IssuesLiveSchema.WINDOW).getAsString());
        assertEquals(2, json.get(IssuesLiveSchema.CLEAR_PASSES).getAsInt());
        assertEquals(T1, json.get(IssuesLiveSchema.CLEAR_SINCE).getAsString());
        assertEquals("detector_off", json.get(IssuesLiveSchema.RESOLVED_REASON).getAsString());
        assertEquals("MSPT_HIGH", json.get(IssuesLiveSchema.SUPERSEDED_BY).getAsString());
        assertEquals("conf", json.get(IssuesLiveSchema.SUPPRESSED_BY).getAsString());
        IssuesLiveRecord back = IssuesLiveRecord.fromJson(json);
        assertEquals("report", back.window());
        assertEquals(2, back.clearPasses());
        assertEquals(T1, back.clearSince());
        assertEquals("detector_off", back.resolvedReason());
        assertEquals("MSPT_HIGH", back.supersededBy());
        assertEquals("conf", back.suppressedBy());
        assertEquals(json, back.toJson());
        assertEquals(json, back.toBuilder().build().toJson());
    }

    @Test
    void twoWindowsOfOneKeyStayTwoRowsThroughUpsertAndResolve() {
        IssuesLiveRecord live = IssuesLiveRecord.builder().id("DISK_HIGH").window("live").message("live").build();
        IssuesLiveRecord report = IssuesLiveRecord.builder().id("DISK_HIGH").window("report").message("report").build();
        List<IssuesLiveRecord> rows = IssuesLiveStore.upsert(List.of(), live, T0);
        rows = IssuesLiveStore.upsert(rows, report, T0);
        assertEquals(2, rows.size());
        rows = IssuesLiveStore.upsert(rows, live.toBuilder().message("live again").build(), T1);
        assertEquals(2, rows.size());
        assertEquals("live again", find(rows, "live").message());
        assertEquals("report", find(rows, "report").message());

        rows = IssuesLiveStore.resolve(rows, "DISK_HIGH", "live", T1);
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, find(rows, "live").status());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(rows, "report").status());

        // A null window means today's rows and never touches a windowed row.
        rows = IssuesLiveStore.resolve(rows, "DISK_HIGH", T1);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(rows, "report").status());

        // Acks and mutes are keyed by bare id and reach both windows.
        List<IssuesLiveRecord> muted = IssuesLiveStore.markSuppressed(rows, "DISK_HIGH", T1);
        assertEquals(2, muted.size());
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, find(muted, "live").status());
        assertEquals(IssuesLiveSchema.STATUS_SUPPRESSED, find(muted, "report").status());
        List<IssuesLiveRecord> open = IssuesLiveStore.unsuppress(muted, "DISK_HIGH", T1);
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(open, "live").status());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, find(open, "report").status());
    }

    @Test
    void nullWindowRowsBehaveAsToday() {
        IssuesLiveRecord plain = IssuesLiveRecord.builder().id("LOG_STALE").build();
        List<IssuesLiveRecord> rows = IssuesLiveStore.upsert(List.of(), plain, T0);
        rows = IssuesLiveStore.upsert(rows, plain, T1);
        assertEquals(1, rows.size());
        rows = IssuesLiveStore.resolve(rows, "LOG_STALE", T1);
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, rows.get(0).status());
        assertEquals(1, IssuesLiveStore.applyPass(rows, List.of(), Set.of(), true, T1).size());
    }

    private static IssuesLiveRecord find(List<IssuesLiveRecord> rows, String window) {
        return rows.stream().filter(r -> window.equals(r.window())).findFirst().orElseThrow();
    }
}
