package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The ledger fed from the live tail and topped up from the 600 s window scan. */
class PlayerSessionServiceTest {

    @TempDir
    Path server;

    private final PlayerSessionService service = PlayerSessionService.get();

    @AfterEach
    void reset() {
        PlayerSessionService.restoreForTest();
    }

    private static JsonObject event(String time, String type, String detail, String reason) {
        JsonObject o = new JsonObject();
        o.addProperty("time", time);
        o.addProperty("type", type);
        o.addProperty("detail", detail);
        if (reason != null) {
            o.addProperty("end_reason", reason);
        }
        return o;
    }

    private static OpsLogTailScanner.ScanResult scan(List<JsonObject> events, List<JsonObject> rejections) {
        return new OpsLogTailScanner.ScanResult(Instant.now(), events.size(), events, new com.google.gson.JsonArray(),
                List.of(), List.of(), rejections, List.of(), new JsonObject(), new JsonObject(), true);
    }

    private PlayerSessionStore seeded() {
        FakeServerContext ctx = new FakeServerContext(server);
        return service.store(ctx);
    }

    @Test
    void joinsAndLeavesBecomeOneClosedRowWithTheReason() {
        FakeServerContext ctx = new FakeServerContext(server);
        long now = Instant.now().getEpochSecond();
        String join = Instant.ofEpochSecond(now - 600).atOffset(java.time.ZoneOffset.UTC).toString();
        String leave = Instant.ofEpochSecond(now - 60).atOffset(java.time.ZoneOffset.UTC).toString();
        service.feed(ctx, scan(List.of(
                event(join, "player_join", "Alice", null),
                event(join, "player_join", "Alice[/10.0.0.5:5555]", null),
                event(leave, "player_leave", "Alice", "timed_out")), List.of()));
        List<PlayerSessionStore.Row> rows = seeded().rows();
        assertEquals(1, rows.size(), rows.toString());
        assertEquals("timed_out", rows.get(0).reason());
        assertEquals(now - 60, rows.get(0).leave());
    }

    @Test
    void aLeaveWithNoReasonIsLeftAndOneWithNoOpenRowIsIgnored() {
        FakeServerContext ctx = new FakeServerContext(server);
        long now = Instant.now().getEpochSecond();
        String join = Instant.ofEpochSecond(now - 600).atOffset(java.time.ZoneOffset.UTC).toString();
        String leave = Instant.ofEpochSecond(now - 60).atOffset(java.time.ZoneOffset.UTC).toString();
        service.feed(ctx, scan(List.of(
                event(join, "player_join", "Bob", null),
                event(leave, "player_leave", "Bob", null),
                event(leave, "player_leave", "Ghost", null)), List.of()));
        List<PlayerSessionStore.Row> rows = seeded().rows();
        assertEquals(1, rows.size());
        assertEquals("left", rows.get(0).reason());
    }

    @Test
    void aJoinRejectionIsTurnedAwayWithZeroMinutes() {
        FakeServerContext ctx = new FakeServerContext(server);
        long now = Instant.now().getEpochSecond();
        JsonObject rej = new JsonObject();
        rej.addProperty("player", "Dave");
        rej.addProperty("time", Instant.ofEpochSecond(now - 30).atOffset(java.time.ZoneOffset.UTC).toString());
        service.feed(ctx, scan(List.of(), List.of(rej)));
        PlayerSessionStore.Row row = seeded().rows().get(0);
        assertEquals("turned_away", row.reason());
        assertEquals(row.join(), row.leave());
    }

    @Test
    void theWindowScanClosesAnOpenRowAndAddsAMissingOne() {
        FakeServerContext ctx = new FakeServerContext(server);
        long now = Instant.now().getEpochSecond();
        String join = Instant.ofEpochSecond(now - 900).atOffset(java.time.ZoneOffset.UTC).toString();
        service.feed(ctx, scan(List.of(event(join, "player_join", "Alice", null)), List.of()));
        JsonObject closes = new JsonObject();
        closes.addProperty("player", "Alice");
        closes.addProperty("join", join);
        closes.addProperty("leave", Instant.ofEpochSecond(now - 300).atOffset(java.time.ZoneOffset.UTC).toString());
        closes.addProperty("end_reason", "kicked");
        JsonObject missing = new JsonObject();
        missing.addProperty("player", "Cara");
        missing.addProperty("join", Instant.ofEpochSecond(now - 2000).atOffset(java.time.ZoneOffset.UTC).toString());
        missing.addProperty("leave", Instant.ofEpochSecond(now - 1500).atOffset(java.time.ZoneOffset.UTC).toString());
        missing.addProperty("end_reason", "left");
        service.topUp(ctx, List.of(closes, missing));
        List<PlayerSessionStore.Row> rows = seeded().rows();
        assertEquals(2, rows.size());
        assertEquals("Cara", rows.get(0).player());
        assertEquals("kicked", rows.get(1).reason());
        JsonObject open = new JsonObject();
        open.addProperty("player", "Eve");
        open.addProperty("join", join);
        service.topUp(ctx, List.of(open));
        assertNull(seeded().rows().stream().filter(r -> r.player().equals("Eve")).findFirst().orElseThrow().leave());
    }

    @Test
    void whatIsFedReachesTheStateFileOnFlush() throws Exception {
        FakeServerContext ctx = new FakeServerContext(server);
        long now = Instant.now().getEpochSecond();
        String join = Instant.ofEpochSecond(now - 600).atOffset(java.time.ZoneOffset.UTC).toString();
        service.feed(ctx, scan(List.of(event(join, "player_join", "Alice", null)), List.of()));
        service.flushNow();
        JsonObject doc = dev.mcstatus.watchtower.core.report.state.StateManager
                .loadStateObject(WatchtowerPaths.statePath(server));
        assertEquals(1, doc.getAsJsonObject(PlayerSessionStore.SECTION).getAsJsonArray("rows").size());
    }
}
