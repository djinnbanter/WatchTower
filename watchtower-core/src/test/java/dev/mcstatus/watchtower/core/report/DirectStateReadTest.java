package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.HostMetricsCollector;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Report inputs read the state document and snapshot age through the stores, not through files. */
class DirectStateReadTest {

    private static final DateTimeFormatter WINDOW_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @TempDir
    Path dir;

    private Path boundState;
    private Path boundSnapshotRoot;

    @AfterEach
    void unbind() {
        if (boundState != null) {
            StateStores.unbind(boundState);
        }
        if (boundSnapshotRoot != null) {
            SnapshotStores.unbind(boundSnapshotRoot);
        }
    }

    private Path statePath() {
        return dir.resolve("watchtower").resolve(".watchtower-state.json");
    }

    private static ReportConfig config(Path state) {
        return ReportConfig.builder().stateFile(state.toString()).lookbackHours(24).incremental(true).build();
    }

    private static JsonObject cpuState(int count) {
        JsonObject state = new JsonObject();
        JsonArray samples = new JsonArray();
        for (int i = 0; i < count; i++) {
            JsonObject s = new JsonObject();
            s.addProperty("time", Instant.now().minusSeconds(60L * (i + 1)).toString());
            s.addProperty("host_pct", 20.0 + i);
            samples.add(s);
        }
        state.add("cpu_samples", samples);
        return state;
    }

    private void bindState(Path state, JsonObject doc) throws IOException {
        InMemoryStateStore store = new InMemoryStateStore();
        store.write(doc);
        StateStores.bind(state, store);
        boundState = state;
    }

    @Test
    void loadStateFileMissingFileIsAnEmptyObject() {
        JsonObject state = HostMetricsCollector.loadStateFile(config(statePath()));
        assertEquals(new JsonObject(), state);
    }

    @Test
    void loadStateFileReadsTheFileInJsonMode() throws Exception {
        Path state = statePath();
        Files.createDirectories(state.getParent());
        Files.writeString(state, "{\"tps_samples\":[{\"mspt\":3.5}]}\n");
        JsonObject read = HostMetricsCollector.loadStateFile(config(state));
        assertEquals(1, read.getAsJsonArray("tps_samples").size());
    }

    @Test
    void loadStateFileReadsTheBoundStoreWhenNoFileExists() throws Exception {
        Path state = statePath();
        bindState(state, cpuState(2));
        JsonObject read = HostMetricsCollector.loadStateFile(config(state));
        assertEquals(2, read.getAsJsonArray("cpu_samples").size());
        assertFalse(Files.exists(state));
    }

    @Test
    void cpuAverageWithoutStateIsUnavailable() {
        JsonObject system = new JsonObject();
        HostMetricsCollector.collectCpuMetrics(system, config(statePath()), "");
        assertEquals("unavailable", system.get("host_cpu_avg_source").getAsString());
    }

    @Test
    void cpuAverageWithNoStateFileConfiguredIsUnavailable() {
        JsonObject system = new JsonObject();
        HostMetricsCollector.collectCpuMetrics(system, ReportConfig.builder().lookbackHours(24).build(), "");
        assertEquals("unavailable", system.get("host_cpu_avg_source").getAsString());
    }

    @Test
    void cpuAverageReadsTheFileInJsonMode() throws Exception {
        Path state = statePath();
        Files.createDirectories(state.getParent());
        Files.writeString(state, cpuState(3).toString());
        JsonObject system = new JsonObject();
        HostMetricsCollector.collectCpuMetrics(system, config(state), "");
        assertEquals("state_samples", system.get("host_cpu_avg_source").getAsString());
        assertEquals(3, system.get("host_cpu_sample_count").getAsInt());
    }

    @Test
    void cpuAverageReadsTheBoundStoreWhenNoFileExists() throws Exception {
        Path state = statePath();
        bindState(state, cpuState(3));
        JsonObject system = new JsonObject();
        HostMetricsCollector.collectCpuMetrics(system, config(state), "");
        assertEquals("state_samples", system.get("host_cpu_avg_source").getAsString());
        assertEquals(3, system.get("host_cpu_sample_count").getAsInt());
        assertFalse(Files.exists(state));
    }

    private static long windowStartEpoch(ReportConfig config, Path state) throws Exception {
        Method m = ReportEngine.class.getDeclaredMethod("computeWindow", ReportConfig.class, Path.class);
        m.setAccessible(true);
        Object window = m.invoke(null, config, state);
        Method accessor = window.getClass().getDeclaredMethod("windowStart");
        accessor.setAccessible(true);
        String text = (String) accessor.invoke(window);
        return LocalDateTime.parse(text, WINDOW_FMT).atZone(ZoneId.systemDefault()).toEpochSecond();
    }

    private static void assertNear(long expected, long actual) {
        assertTrue(Math.abs(actual - expected) <= 2, "expected about " + expected + " but was " + actual);
    }

    @Test
    void windowWithMissingStateIsTheFullLookback() throws Exception {
        long expected = ZonedDateTime.now(ZoneId.systemDefault()).minusHours(24).toEpochSecond();
        assertNear(expected, windowStartEpoch(config(statePath()), statePath()));
    }

    @Test
    void windowWithEmptyStateIsTheFullLookback() throws Exception {
        Path state = statePath();
        Files.createDirectories(state.getParent());
        Files.writeString(state, "{}\n");
        long expected = ZonedDateTime.now(ZoneId.systemDefault()).minusHours(24).toEpochSecond();
        assertNear(expected, windowStartEpoch(config(state), state));
    }

    @Test
    void windowStartsAtTheStoredLastRunInJsonMode() throws Exception {
        Path state = statePath();
        Files.createDirectories(state.getParent());
        Instant lastRun = Instant.now().minus(Duration.ofMinutes(30));
        Files.writeString(state, "{\"last_run\":\"" + lastRun + "\"}\n");
        assertNear(lastRun.getEpochSecond() - 300, windowStartEpoch(config(state), state));
    }

    @Test
    void windowStartsAtTheLastRunOfTheBoundStoreWhenNoFileExists() throws Exception {
        Path state = statePath();
        Instant lastRun = Instant.now().minus(Duration.ofMinutes(30));
        JsonObject doc = new JsonObject();
        doc.addProperty("last_run", lastRun.toString());
        bindState(state, doc);
        assertNear(lastRun.getEpochSecond() - 300, windowStartEpoch(config(state), state));
    }

    private Path stateWithText(String text) throws IOException {
        Path state = statePath();
        Files.createDirectories(state.getParent());
        Files.writeString(state, text);
        return state;
    }

    @Test
    void emptyAndCorruptStateFilesFallBackQuietly() throws Exception {
        for (String text : new String[] {"", "{bad"}) {
            Path state = stateWithText(text);

            assertEquals(new JsonObject(), HostMetricsCollector.loadStateFile(config(state)), "loadStateFile " + text);

            JsonObject system = new JsonObject();
            HostMetricsCollector.collectCpuMetrics(system, config(state), "");
            assertEquals("unavailable", system.get("host_cpu_avg_source").getAsString(), "cpu " + text);

            long expected = ZonedDateTime.now(ZoneId.systemDefault()).minusHours(24).toEpochSecond();
            assertNear(expected, windowStartEpoch(config(state), state));
        }
    }

    private static boolean snapshotFresh(String serverDir) throws Exception {
        Class<?> staging = Class.forName("dev.mcstatus.watchtower.core.collect.snapshot.StagingBuilder");
        Method m = staging.getDeclaredMethod("isSnapshotFresh", String.class, JsonObject.class);
        m.setAccessible(true);
        JsonObject tps = new JsonObject();
        tps.addProperty("source", "watchtower");
        return (boolean) m.invoke(null, serverDir, tps);
    }

    private static void writeSnapshotFile(Path server, long ageSeconds) throws IOException {
        Path file = server.resolve("watchtower").resolve("snapshot.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{}\n");
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minusSeconds(ageSeconds)));
    }

    @Test
    void snapshotFileOlderThanFiveMinutesIsNotFresh() throws Exception {
        writeSnapshotFile(dir, 3600);
        assertFalse(snapshotFresh(dir.toString()));
    }

    @Test
    void snapshotFileJustWrittenIsFresh() throws Exception {
        writeSnapshotFile(dir, 5);
        assertTrue(snapshotFresh(dir.toString()));
    }

    @Test
    void missingSnapshotStillCountsAsFresh() throws Exception {
        assertTrue(snapshotFresh(dir.toString()));
    }

    private record AgedSnapshotStore(long savedAtMs) implements SnapshotStore {
        @Override
        public void write(String name, String text) {
        }

        @Override
        public String read(String name) {
            return null;
        }

        @Override
        public long savedAtMs(String name) {
            return savedAtMs;
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    @Test
    void snapshotAgeComesFromTheBoundStoreSavedAt() throws Exception {
        Path root = dir.resolve("watchtower");
        boundSnapshotRoot = root;
        SnapshotStores.bind(root, new AgedSnapshotStore(System.currentTimeMillis() - 3_600_000L));
        assertFalse(snapshotFresh(dir.toString()));
        SnapshotStores.bind(root, new AgedSnapshotStore(System.currentTimeMillis() - 5_000L));
        assertTrue(snapshotFresh(dir.toString()));
        SnapshotStores.bind(root, new InMemorySnapshotStore());
        assertTrue(snapshotFresh(dir.toString()));
    }
}
