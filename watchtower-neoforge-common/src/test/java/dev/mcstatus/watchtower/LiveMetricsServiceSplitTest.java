package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.live.LiveCensus;
import dev.mcstatus.watchtower.live.LiveEnvironmentScans;
import dev.mcstatus.watchtower.live.LiveRollups;
import dev.mcstatus.watchtower.live.LiveSink;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Keeps the split of {@link LiveMetricsService} into the {@code live} package from growing back (R65 task 19):
 * the service stays small, the live-row key names are spelled in one place, the epoch fields the tick and the
 * jobs share are safely published, only the service writes to the metrics store, and each seam keeps the timing
 * rule its old code had.
 */
class LiveMetricsServiceSplitTest {

    private static final Path MAIN = Path.of("src/main/java/dev/mcstatus/watchtower");
    private static final Path LIVE = MAIN.resolve("live");
    private static final int SERVICE_LINE_LIMIT = 800;
    private static final int LIVE_FILE_LINE_LIMIT = 250;
    private static final long T0 = 1_700_000_000L;

    @TempDir
    Path dir;

    private static String read(Path file) throws Exception {
        assertTrue(Files.isRegularFile(file), "source present: " + file);
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static List<Path> liveFiles() throws Exception {
        try (Stream<Path> files = Files.list(LIVE)) {
            return files.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
    }

    private static int lineCount(String text) {
        return text.isEmpty() ? 0 : text.split("\n", -1).length - (text.endsWith("\n") ? 1 : 0);
    }

    // ---- size ------------------------------------------------------------------------------------

    @Test
    void liveMetricsServiceUnderLimit() throws Exception {
        int lines = lineCount(read(MAIN.resolve("LiveMetricsService.java")));
        assertTrue(lines < SERVICE_LINE_LIMIT, "LiveMetricsService.java is " + lines + " lines; keep it under "
                + SERVICE_LINE_LIMIT + " and move the new code into the live package");
    }

    @Test
    void liveFilesStaySmall() throws Exception {
        List<String> big = new ArrayList<>();
        for (Path file : liveFiles()) {
            int lines = lineCount(read(file));
            if (lines > LIVE_FILE_LINE_LIMIT) {
                big.add(file.getFileName() + " has " + lines + " lines");
            }
        }
        assertTrue(big.isEmpty(), "Each live file stays under " + LIVE_FILE_LINE_LIMIT + " lines: " + big);
    }

    // ---- key names -------------------------------------------------------------------------------

    @Test
    void keysSpelledOnce() throws Exception {
        List<Path> files = new ArrayList<>(liveFiles());
        files.add(MAIN.resolve("LiveMetricsService.java"));
        List<String> repeats = new ArrayList<>();
        for (Path file : files) {
            if (file.getFileName().toString().equals("LiveKeys.java")) {
                continue;
            }
            String text = read(file);
            for (String key : List.of("heap_mb", "pressure_pct", "jvm_gc", "pause_pct_of_wall")) {
                if (text.contains("\"" + key + "\"")) {
                    repeats.add(file.getFileName() + " spells \"" + key + "\"; use LiveKeys");
                }
            }
        }
        assertTrue(repeats.isEmpty(), String.join("\n", repeats));
        String keys = read(LIVE.resolve("LiveKeys.java"));
        for (String key : List.of("heap_mb", "pressure_pct", "jvm_gc", "pause_pct_of_wall")) {
            assertTrue(keys.contains("\"" + key + "\""), "LiveKeys names " + key);
        }
    }

    // ---- one writer ------------------------------------------------------------------------------

    @Test
    void onlyTheServiceWritesToTheMetricsStore() throws Exception {
        for (Path file : liveFiles()) {
            String text = read(file);
            assertFalse(text.contains("MetricsStore"), file.getFileName() + " must not touch the store; use LiveSink");
            assertFalse(text.contains("store()"), file.getFileName() + " must not call store(); use LiveSink");
            // R65 T19 review I1: a ServerContext reaches the store through storage(); the live files get no such call
            assertFalse(java.util.regex.Pattern.compile("\\w+\\.storage\\(\\)").matcher(text).find(),
                    file.getFileName() + " must not reach the store through storage(); use LiveSink");
            assertFalse(text.contains("Files."), file.getFileName() + " must not write files; the disk writer does");
            assertFalse(text.contains("FileChannel"), file.getFileName() + " must not write files; the disk writer does");
        }
        String service = read(MAIN.resolve("LiveMetricsService.java"));
        for (String call : List.of("store().appendLive(", "store().appendRollup(", "store().appendThermal(",
                "store().appendSystemBasics(")) {
            assertEquals(1, count(service, call), "LiveMetricsService writes with " + call + " in exactly one place");
        }
        assertEquals(1, count(service, "implements LiveSink") + count(service, "new LiveSink()"),
                "the service is the only LiveSink");
    }

    /**
     * LiveHostSampler writes IO points to the store from its own thread, a second writer next to the service. It
     * keeps exactly one write call, in appendIo (which also handles the stopped-storage refusal), and no other
     * store append.
     */
    @Test
    void hostSamplerHasOneStoreWrite() throws Exception {
        String text = read(MAIN.resolve("LiveHostSampler.java"));
        assertEquals(1, count(text, "store.appendIoMetrics("), "LiveHostSampler writes IO points in appendIo only");
        for (String other : List.of(".appendLive(", ".appendRollup(", ".appendThermal(", ".appendSystemBasics(")) {
            assertEquals(0, count(text, other), "LiveHostSampler must not call " + other);
        }
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            n++;
        }
        return n;
    }

    // ---- safe publication ------------------------------------------------------------------------

    @Test
    void epochFieldsAreSafelyPublished() throws Exception {
        assertVolatile(LiveCensus.class, "lastWorldCensusEpoch", "lastEntityScanEpoch");
        assertVolatile(LiveEnvironmentScans.class, "lastStorageScanEpoch", "lastThermalScanEpoch",
                "lastSystemBasicsScanEpoch");
        Field open = LiveRollups.class.getDeclaredField("openMinute");
        assertEquals(AtomicLong.class, open.getType(), "the open minute is read by unbind on another thread");
    }

    private static void assertVolatile(Class<?> type, String... names) throws Exception {
        for (String name : names) {
            Field field = type.getDeclaredField(name);
            assertTrue(Modifier.isVolatile(field.getModifiers()), type.getSimpleName() + "." + name + " is volatile");
        }
    }

    // ---- seams -----------------------------------------------------------------------------------

    private static final class RecordingSink implements LiveSink {
        final List<JsonObject> rollups = new ArrayList<>();

        @Override
        public void appendRollup(JsonObject row) {
            rollups.add(row);
        }

        @Override
        public void appendThermal(long epochSec, Double packageC, Double ambientC) {
        }

        @Override
        public void appendSystemBasics(long epochSec, Double a, Double u, Double t, Double d) {
        }
    }

    private static JsonObject snap() {
        JsonObject s = new JsonObject();
        s.addProperty("tps", 20.0);
        s.addProperty("mspt", 31.0);
        s.addProperty("players_online", 2);
        return s;
    }

    @Test
    void rollupSeamClosesTheMinute() {
        RecordingSink sink = new RecordingSink();
        AtomicInteger flushRequests = new AtomicInteger();
        LiveRollups rollups = new LiveRollups(sink, flushRequests::incrementAndGet);
        long minute = (T0 / 60) * 60;
        rollups.record(snap(), minute + 5, 19.5, -1, -1, -1);
        rollups.record(snap(), minute + 35, 19.5, -1, -1, -1);
        assertEquals(0, sink.rollups.size(), "a minute that is still open writes no row");
        assertEquals(minute, rollups.openMinute());
        rollups.record(snap(), minute + 65, 19.5, -1, -1, -1);
        assertEquals(1, sink.rollups.size(), "the first sample of the next minute closes the last one");
        assertEquals(minute + 60, rollups.openMinute());
        for (int i = 2; i <= 4; i++) {
            rollups.record(snap(), minute + 60L * i + 5, 19.5, -1, -1, -1);
        }
        assertEquals(4, sink.rollups.size());
        assertEquals(0, flushRequests.get(), "four closed minutes do not ask for the file write yet");
        rollups.record(snap(), minute + 60L * 5 + 5, 19.5, -1, -1, -1);
        assertEquals(5, sink.rollups.size());
        assertEquals(1, flushRequests.get(), "every fifth closed minute asks the disk writer, never writes itself");

        rollups.enabled(false);
        rollups.record(snap(), minute + 60L * 7, 19.5, -1, -1, -1);
        assertEquals(5, sink.rollups.size(), "rollups off: nothing is recorded");
        rollups.reset();
        assertEquals(-1, rollups.openMinute());
    }

    private ServerContext server(AtomicInteger censuses, AtomicInteger lights) {
        ServerContext base = LiveMetricsServiceDegradedTest.stubServer(dir);
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "collectWorldCensus":
                            censuses.incrementAndGet();
                            return new WatchtowerSample.WorldCensus(Instant.ofEpochSecond(T0), List.of(
                                    new WatchtowerSample.DimensionCensus("minecraft:overworld", 10, 2, 5, 40, 0, 0, 0, 1,
                                            List.of())));
                        case "collectSampleLight":
                            lights.incrementAndGet();
                            return new WatchtowerSample.Sample(40.0, 20.0, 1, 12L, 8L, 0, List.of(), null, null,
                                    List.of(), List.of());
                        default:
                            try {
                                return method.invoke(base, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                    }
                });
    }

    @Test
    void censusSeamHonoursItsInterval() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        try (AutoCloseable ignored = JobsTestKit.bound(JobsTestKit.jobs(exec))) {
            AtomicInteger censuses = new AtomicInteger();
            AtomicInteger lights = new AtomicInteger();
            ServerContext server = server(censuses, lights);
            LiveCensus census = new LiveCensus();
            census.refresh(server, T0);
            assertEquals(1, censuses.get(), "the first tick takes the census");
            assertEquals(40, census.chunks());
            census.refresh(server, T0 + 10);
            assertEquals(1, censuses.get(), "no second census inside the interval");
            assertEquals(0, lights.get(), "no light count inside its interval either");
            census.refresh(server, T0 + 30);
            assertEquals(1, censuses.get());
            assertEquals(1, lights.get(), "the light count fills the gap between censuses");
            census.refresh(server, T0 + 60);
            assertEquals(2, censuses.get(), "the census is due again after its interval");
            census.clear();
            assertEquals(-1, census.entities());
            census.refresh(server, T0 + 61);
            assertEquals(3, censuses.get(), "a cleared world scans at once");
        }
    }

    @Test
    void environmentScanDoesNotOverlap() {
        List<String> launched = new ArrayList<>();
        List<Runnable> work = new ArrayList<>();
        LiveEnvironmentScans scans = new LiveEnvironmentScans(new RecordingSink(), (job, run) -> {
            launched.add(job);
            work.add(run);
            return true;
        });
        ServerContext server = LiveMetricsServiceDegradedTest.stubServer(dir);
        scans.refresh(server, T0, true);
        assertEquals(List.of("live-storage", "live-thermal", "live-system"), launched,
                "storage, thermal and system start in that order");
        scans.refresh(server, T0 + 1000, true);
        assertEquals(3, launched.size(), "a scan that has not finished is never started again");
    }

    @Test
    void aRefusedScanCanStartAgain() {
        List<String> launched = new ArrayList<>();
        LiveEnvironmentScans scans = new LiveEnvironmentScans(new RecordingSink(), (job, run) -> {
            launched.add(job);
            return false;
        });
        ServerContext server = LiveMetricsServiceDegradedTest.stubServer(dir);
        scans.refresh(server, T0, true);
        scans.refresh(server, T0 + 1000, true);
        assertEquals(6, launched.size(), "a refused launch must not leave the scan marked as running");
    }
}
