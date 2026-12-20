package dev.mcstatus.watchtower.core.collect.world;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerSessionStoreTest {

    private static final long DAY = 86_400L;
    private static final long T0 = 1_790_000_000L;

    @TempDir
    Path temp;

    private final AtomicLong clock = new AtomicLong(T0 * 1000);

    private Path state() {
        return temp.resolve(WatchtowerFiles.STATE_FILENAME);
    }

    private PlayerSessionStore store(int days) {
        return new PlayerSessionStore(state(), days, clock::get);
    }

    private JsonObject section() throws Exception {
        JsonObject doc = StateManager.loadStateObject(state());
        return doc.has(PlayerSessionStore.SECTION) ? doc.getAsJsonObject(PlayerSessionStore.SECTION) : null;
    }

    @Test
    void samePlayerAndJoinIsOneRow() {
        PlayerSessionStore s = store(90);
        s.record("Alice", T0 - 600, null, null);
        s.record("Alice", T0 - 600, null, null);
        s.record("alice", T0 - 600, null, null);
        assertEquals(1, s.rows().size());
        s.record("Alice", T0 - 100, null, null);
        assertEquals(2, s.rows().size());
    }

    @Test
    void aJoinTwoSecondsApartIsTheSameSession() {
        PlayerSessionStore s = store(90);
        s.record("Alice", T0 - 600, null, null);
        s.record("Alice", T0 - 599, null, null);
        s.record("Alice", T0 - 598, T0 - 10L, "left");
        assertEquals(1, s.rows().size());
        assertEquals(T0 - 10L, s.rows().get(0).leave());
        s.record("Alice", T0 - 590, null, null);
        assertEquals(2, s.rows().size());
    }

    @Test
    void aLaterLeaveClosesTheOpenRowAndANewJoinStaysSeparate() {
        PlayerSessionStore s = store(90);
        s.record("Alice", T0 - 600, null, null);
        s.record("Alice", T0 - 600, T0 - 60L, "left");
        List<PlayerSessionStore.Row> rows = s.rows();
        assertEquals(1, rows.size());
        assertEquals(T0 - 60L, rows.get(0).leave());
        assertEquals("left", rows.get(0).reason());
    }

    @Test
    void aClosedRowIsNotReopenedOrOverwritten() {
        PlayerSessionStore s = store(90);
        s.record("Alice", T0 - 600, T0 - 60L, "timed_out");
        s.record("Alice", T0 - 600, T0 - 30L, "left");
        s.record("Alice", T0 - 600, null, null);
        PlayerSessionStore.Row row = s.rows().get(0);
        assertEquals(T0 - 60L, row.leave());
        assertEquals("timed_out", row.reason());
    }

    @Test
    void rowsOlderThanTheRetentionAreDropped() {
        PlayerSessionStore s = store(7);
        s.record("Old", T0 - 8 * DAY, T0 - 8 * DAY + 600, "left");
        s.record("New", T0 - 6 * DAY, T0 - 6 * DAY + 600, "left");
        s.prune();
        assertEquals(List.of("New"), s.rows().stream().map(PlayerSessionStore.Row::player).toList());
    }

    @Test
    void anOpenRowOlderThanTheRetentionIsAlsoDropped() {
        PlayerSessionStore s = store(7);
        s.record("Stale", T0 - 9 * DAY, null, null);
        s.prune();
        assertTrue(s.rows().isEmpty());
    }

    @Test
    void theCapDropsTheOldestRowsFirst() {
        PlayerSessionStore s = store(365);
        int extra = 5;
        for (int i = 0; i < PlayerSessionStore.MAX_ROWS + extra; i++) {
            s.record("p" + (i % 40), T0 - 10_000_000L + i, T0 - 10_000_000L + i + 5, "left");
        }
        s.prune();
        List<PlayerSessionStore.Row> rows = s.rows();
        assertEquals(PlayerSessionStore.MAX_ROWS, rows.size());
        assertEquals(T0 - 10_000_000L + extra, rows.get(0).join());
    }

    @Test
    void writesAreBatchedToOnceEvery30Seconds() throws Exception {
        PlayerSessionStore s = store(90);
        s.record("Alice", T0 - 600, null, null);
        assertTrue(s.flushIfDue(), "the first flush is due at once");
        assertEquals(1, section().getAsJsonArray("rows").size());

        s.record("Bob", T0 - 500, null, null);
        clock.addAndGet(29_000);
        assertFalse(s.flushIfDue());
        assertEquals(1, section().getAsJsonArray("rows").size());

        clock.addAndGet(1_000);
        assertTrue(s.flushIfDue());
        assertEquals(2, section().getAsJsonArray("rows").size());

        clock.addAndGet(60_000);
        assertFalse(s.flushIfDue(), "nothing new, nothing written");
    }

    @Test
    void aSecondStoreReadsWhatTheFirstFlushed() throws Exception {
        PlayerSessionStore s = store(90);
        s.record("Alice", T0 - 600, T0 - 60L, "kicked");
        s.flush();
        PlayerSessionStore again = store(90);
        List<PlayerSessionStore.Row> rows = again.rows();
        assertEquals(1, rows.size());
        assertEquals("Alice", rows.get(0).player());
        assertEquals("kicked", rows.get(0).reason());
    }

    @Test
    void otherStateSectionsSurviveAFlush() throws Exception {
        StateManager.batch(state(), e -> e.document().addProperty("other_key", 7));
        PlayerSessionStore s = store(90);
        s.record("Alice", T0 - 600, null, null);
        s.flush();
        assertEquals(7, StateManager.loadStateObject(state()).get("other_key").getAsInt());
    }

    @Test
    void rowsAreReturnedOldestFirstAsACopy() {
        PlayerSessionStore s = store(90);
        s.record("B", T0 - 100, null, null);
        s.record("A", T0 - 500, null, null);
        List<PlayerSessionStore.Row> copy = new ArrayList<>(s.rows());
        assertEquals("A", copy.get(0).player());
        s.rows().clear();
        assertEquals(2, s.rows().size());
    }

    @Test
    void retentionDaysClampAndWarnOnce() {
        List<String> warned = new ArrayList<>();
        assertEquals(90, PlayerSessionStore.resolveDays(null, warned::add));
        assertEquals(90, PlayerSessionStore.resolveDays("", warned::add));
        assertEquals(30, PlayerSessionStore.resolveDays("30", warned::add));
        assertTrue(warned.isEmpty());
        assertEquals(7, PlayerSessionStore.resolveDays("3", warned::add));
        assertEquals(365, PlayerSessionStore.resolveDays("9000", warned::add));
        assertEquals(90, PlayerSessionStore.resolveDays("lots", warned::add));
        assertEquals(3, warned.size());
        assertTrue(warned.get(0).contains("PLAYER_HISTORY_DAYS"), warned.get(0));
        assertTrue(warned.get(0).contains("7"), warned.get(0));
    }
}
