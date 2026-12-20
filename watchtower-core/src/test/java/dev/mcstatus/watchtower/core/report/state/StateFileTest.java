package dev.mcstatus.watchtower.core.report.state;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R53 T4d: a broken state file is kept, never silently replaced; partial state keeps what is good. */
class StateFileTest {

    private static final Path PARTIAL = Path.of("..", "samples", "collect", "partial-state", "state.json");

    @TempDir
    Path dir;

    @BeforeEach
    void clear() {
        CollectionWarnings.drainInto(new JsonObject());
    }

    private List<String> brokenCopies() throws Exception {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.matches("state\\.broken-.+\\.json")).toList();
        }
    }

    @Test
    void brokenStateKeptBeside() throws Exception {
        Path state = dir.resolve("state.json");
        Files.writeString(state, "{\"acknowledged_crashes\": {\"a\": ", StandardCharsets.UTF_8);
        JsonObject loaded = StateFile.load(state);
        assertEquals(0, loaded.size(), "a new empty list is started");
        assertFalse(Files.exists(state), "the broken file is moved, not overwritten");
        List<String> kept = brokenCopies();
        assertEquals(1, kept.size(), kept.toString());
        assertEquals("{\"acknowledged_crashes\": {\"a\": ", Files.readString(dir.resolve(kept.get(0))),
                "the kept copy is the original bytes");
        JsonObject staging = new JsonObject();
        CollectionWarnings.drainInto(staging);
        assertEquals(1, staging.getAsJsonArray("collection_warnings").size(), staging.toString());
        assertTrue(staging.getAsJsonArray("collection_warnings").get(0).getAsString().contains("state.json"));
    }

    @Test
    void goodStateIsNotQuarantined() throws Exception {
        Path state = dir.resolve("state.json");
        Files.writeString(state, "{\"a\":1}", StandardCharsets.UTF_8);
        assertEquals(1, StateFile.load(state).get("a").getAsInt());
        assertTrue(Files.exists(state));
        assertEquals(0, brokenCopies().size());
    }

    @Test
    void blankStateIsEmptyNotBroken() throws Exception {
        Path state = dir.resolve("state.json");
        Files.writeString(state, "  \n", StandardCharsets.UTF_8);
        assertEquals(0, StateFile.load(state).size());
        assertEquals(0, brokenCopies().size());
    }

    @Test
    void readOnlyLoadLeavesTheFileAlone() throws Exception {
        Path state = dir.resolve("state.json");
        Files.writeString(state, "not json", StandardCharsets.UTF_8);
        assertEquals(0, StateFile.loadReadOnly(state).size());
        assertTrue(Files.exists(state));
        assertEquals(0, brokenCopies().size());
    }

    /** R53 T4 fix 1 (M1): when the damaged file cannot be moved, the warning says so and the file is never overwritten. */
    @Test
    void unmovableDamagedFileIsNotClaimedKeptNorOverwritten() throws Exception {
        Path state = dir.resolve("state.json");
        String bad = "{\"acknowledged_crashes\": {\"a\": ";
        Files.writeString(state, bad, StandardCharsets.UTF_8);
        StateFile.Mover real = StateFile.mover;
        StateFile.mover = (from, to) -> {
            throw new java.io.IOException("locked");
        };
        try {
            assertEquals(0, StateFile.load(state).size());
        } finally {
            StateFile.mover = real;
        }
        JsonObject staging = new JsonObject();
        CollectionWarnings.drainInto(staging);
        String warning = staging.getAsJsonArray("collection_warnings").get(0).getAsString();
        assertFalse(warning.contains("was kept next to it"), "must not claim a kept copy: " + warning);
        assertTrue(warning.contains("could not be moved"), warning);
        assertEquals(bad, Files.readString(state), "the damaged file is still there, untouched");

        JsonObject fresh = new JsonObject();
        fresh.addProperty("a", 1);
        assertThrows(java.io.IOException.class, () -> StateFile.write(state, fresh), "refuse to save over it");
        assertEquals(bad, Files.readString(state));

        Files.writeString(state, "{\"b\":2}", StandardCharsets.UTF_8);
        StateFile.write(state, fresh);
        assertEquals(1, StateFile.load(state).get("a").getAsInt(), "once the file is fixed, saving works again");
    }

    /** R53 T4 fix 1 (M2): a read waits for a writer, so it cannot move aside a good file written a moment later. */
    @Test
    void loadWaitsForTheStateLock() throws Exception {
        Path state = dir.resolve("state.json");
        Files.writeString(state, "not json", StandardCharsets.UTF_8);
        JsonObject[] result = new JsonObject[1];
        Thread reader;
        synchronized (dev.mcstatus.watchtower.core.util.WatchtowerPathLocks.lockFor(state)) {
            reader = new Thread(() -> {
                try {
                    result[0] = StateFile.load(state);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            reader.start();
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (reader.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(Thread.State.BLOCKED, reader.getState(), "the reader waits for the writer");
            Files.writeString(state, "{\"a\":7}", StandardCharsets.UTF_8);
        }
        reader.join(5000);
        assertEquals(7, result[0].get("a").getAsInt(), "the reader saw the good file");
        assertEquals(0, brokenCopies().size());
        assertTrue(Files.exists(state));
    }

    @Test
    void oneStateSchema() {
        ZonedDateTime at = ZonedDateTime.of(2026, 11, 16, 10, 0, 0, 0, ZoneOffset.ofHours(1));
        JsonObject e = StateFile.tpsSample(at, 21.4, "watchtower");
        assertEquals(Set.of("time", "mspt", "source"), e.keySet());
        assertEquals("2026-11-16T10:00:00+01:00", e.get("time").getAsString());
        assertEquals(21.4, e.get("mspt").getAsDouble());
        assertEquals("watchtower", e.get("source").getAsString());
        assertNull(StateFile.tpsSample(at, null, "watchtower"), "no value, no entry");
        assertNull(StateFile.tpsSample(at, Double.NaN, "watchtower"));
    }

    @Test
    void partialStateKeepsGood() throws Exception {
        String text = Files.readString(PARTIAL);
        String t1 = Instant.now().minusSeconds(600).toString();
        String t2 = ZonedDateTime.now().minusMinutes(5).format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        JsonObject state = com.google.gson.JsonParser.parseString(text.replace("@T1@", t1).replace("@T2@", t2))
                .getAsJsonObject();
        JsonArray tps = StateFile.pruneSamples(StateFile.samples(state, "tps_samples"),
                Instant.now().getEpochSecond() - 3600, 288);
        assertEquals(2, tps.size(), "the two good samples stay, in either time format: " + tps);
        assertEquals(0, StateFile.samples(state, "cpu_samples").size(), "a damaged section is an empty list");
        assertTrue(state.has("acknowledged_crashes"));
    }
}
