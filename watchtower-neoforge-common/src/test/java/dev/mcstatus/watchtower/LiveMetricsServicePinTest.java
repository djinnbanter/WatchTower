package dev.mcstatus.watchtower;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Pins what {@link LiveMetricsService} puts into the live row, the minute rollup rows and the entity snapshot,
 * so the split into the {@code live} package (R65 task 19) cannot change it. The golden file was recorded from
 * the 1209-line class before the split. Set {@code WT_RECORD=1} to write a missing golden file.
 */
class LiveMetricsServicePinTest {

    private static final long T0 = 1_700_000_000L;

    /** Keys of the live row that do not depend on the host, the clock or the JVM. */
    private static final List<String> STABLE_LIVE_KEYS = List.of(
            "source", "tps", "mspt", "players_online", "max_players", "entities", "entities_age_sec", "chunks",
            "world_gb", "server_dir_gb", "by_dimension", "by_mods", "mods_gb", "storage_age_sec");

    /**
     * Not a JUnit TempDir: the live scans fork host tools, and on Windows one can still hold the folder when the
     * test ends, which made JUnit's own cleanup fail the run now and then. Clean up on a best effort instead.
     */
    Path dir;

    @BeforeEach
    void makeDir() throws Exception {
        dir = Files.createTempDirectory("wt-live-pin");
    }

    @AfterEach
    void removeDir() {
        try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (Exception ignored) {
            // A leftover temp folder is harmless; a failed delete must not fail the pin.
        }
    }

    private static ServerContext server(Path dir) {
        ServerContext base = LiveMetricsServiceDegradedTest.stubServer(dir);
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "smoothedMspt":
                            return 40.0;
                        case "playerCount":
                            return 3;
                        case "maxPlayers":
                            return 20;
                        case "collectWorldCensus":
                            return census();
                        case "collectSampleLight":
                            return light();
                        default:
                            try {
                                return method.invoke(base, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                    }
                });
    }

    private static WatchtowerSample.WorldCensus census() {
        return new WatchtowerSample.WorldCensus(Instant.parse("2023-11-14T22:13:20Z"), List.of(
                new WatchtowerSample.DimensionCensus("minecraft:overworld", 120, 30, 60, 410, 9, 4, 2, 3,
                        List.of(new WatchtowerSample.TypeCount("minecraft:zombie", 40),
                                new WatchtowerSample.TypeCount("minecraft:item", 30))),
                new WatchtowerSample.DimensionCensus("minecraft:the_nether", 45, 2, 20, 150, 0, 0, 0, 0,
                        List.of(new WatchtowerSample.TypeCount("minecraft:piglin", 25)))));
    }

    private static WatchtowerSample.Sample light() {
        return new WatchtowerSample.Sample(40.0, 20.0, 3, 77L, 33L, 0, List.of(
                new WatchtowerSample.DimensionSample("minecraft:overworld", 20.0, 40.0, 60, 20),
                new WatchtowerSample.DimensionSample("minecraft:the_nether", 20.0, 40.0, 17, 13)),
                null, null, List.of(), List.of());
    }

    private static JsonObject entity(LiveMetricsService.EntitySnapshot s) {
        JsonObject o = new JsonObject();
        o.addProperty("entities", s.entities());
        o.addProperty("chunks", s.chunks());
        o.add("census", s.census());
        JsonArray rows = new JsonArray();
        for (WatchtowerSample.DimensionSample d : s.lightDimensions()) {
            JsonObject r = new JsonObject();
            r.addProperty("id", d.id());
            r.addProperty("entities", d.entities());
            r.addProperty("chunks", d.chunks());
            rows.add(r);
        }
        o.add("light_dimensions", rows);
        return o;
    }

    private static JsonObject subset(JsonObject row) {
        JsonObject o = new JsonObject();
        for (String key : STABLE_LIVE_KEYS) {
            if (row.has(key)) {
                o.add(key, row.get(key));
            }
        }
        return o;
    }

    private static JsonObject snap(double tps, double mspt, int players, double heapUsed, double pressure,
                                   double afterGc, double gcPause) {
        JsonObject s = new JsonObject();
        s.addProperty("tps", tps);
        s.addProperty("mspt", mspt);
        s.addProperty("players_online", players);
        JsonObject heap = new JsonObject();
        heap.addProperty("used", heapUsed);
        heap.addProperty("pressure_pct", pressure);
        heap.addProperty("after_gc_pct", afterGc);
        s.add("heap_mb", heap);
        JsonObject gc = new JsonObject();
        gc.addProperty("pause_pct_of_wall", gcPause);
        s.add("jvm_gc", gc);
        s.addProperty("mem_used_gb", 7.5);
        s.addProperty("host_cpu_pct", 55.5);
        s.addProperty("disk_use_pct", 41.0);
        s.addProperty("disk_free_gb", 100.0);
        s.addProperty("disk_write_mb_s", 12.5);
        s.addProperty("disk_write_await_ms", 3.5);
        return s;
    }

    private static void record(LiveMetricsService live, JsonObject snap, long now) throws Exception {
        Method m = LiveMetricsService.class.getDeclaredMethod("recordRollupSample", JsonObject.class, long.class);
        m.setAccessible(true);
        try {
            m.invoke(live, snap, now);
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    private static JsonElement normalise(JsonElement in) {
        if (in.isJsonObject()) {
            JsonObject out = new JsonObject();
            in.getAsJsonObject().entrySet().forEach(e -> {
                if (e.getKey().equals("ts")) {
                    out.addProperty("ts", "<time>");
                } else {
                    out.add(e.getKey(), normalise(e.getValue()));
                }
            });
            return out;
        }
        if (in.isJsonArray()) {
            JsonArray out = new JsonArray();
            in.getAsJsonArray().forEach(x -> out.add(normalise(x)));
            return out;
        }
        return in;
    }

    @Test
    void liveRollupAndEntityRowsMatchGolden() throws Exception {
        TestJobExecutors exec = new TestJobExecutors();
        var jobs = JobsTestKit.jobs(exec);
        InMemoryMetricsStore memory = new InMemoryMetricsStore();
        memory.configureLive(1, 24, 30, null);
        memory.configureRollups(null, 90, true);
        LiveMetricsService live = new LiveMetricsService(memory);
        ServerContext server = server(dir);
        JsonObject out = new JsonObject();
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            live.registerWorldStop(jobs);
            live.refreshSlowMetricsForTest(server, T0);
            out.add("after_census", entity(live.entitySnapshot()));
            out.add("latest_world_census", live.latestWorldCensus());

            JsonObject storage = new JsonObject();
            storage.addProperty("world_gb", 12.5);
            storage.addProperty("server_dir_gb", 14.25);
            storage.addProperty("mods_gb", 1.5);
            JsonArray byDim = new JsonArray();
            JsonObject d = new JsonObject();
            d.addProperty("id", "minecraft:overworld");
            d.addProperty("gb", 9.5);
            byDim.add(d);
            storage.add("by_dimension", byDim);
            storage.add("by_mods", new JsonArray());
            live.publishStorageForTest(storage);

            live.refreshSlowMetricsForTest(server, T0 + 30);
            out.add("after_light", entity(live.entitySnapshot()));
            JsonObject fast = subset(fastSnapshot(live, server, T0 + 30));
            out.add("fast_snapshot", fast);
            out.add("jobs_launched", jobsLaunched(exec));

            long minute = (Instant.now().getEpochSecond() / 60) * 60 - 1200;
            record(live, snap(20.0, 31.4, 3, 2048.0, 40.0, 35.5, 1.25), minute + 5);
            record(live, snap(12.0, 80.2, 5, 3072.0, 90.0, 80.0, 4.5), minute + 35);
            record(live, snap(20.0, 30.0, 4, 2500.0, 55.0, 50.0, 0.5), minute + 65);
            record(live, snap(20.0, 29.0, 4, 2600.0, 56.0, 51.0, 0.75), minute + 125);
            live.unbindServer();
            out.add("rollup_rows", normalise(rowsArray(memory.rollupsForHours(24))));
            out.add("entity_after_unbind", entity(live.entitySnapshot()));

            live.recordTick(server);
            JsonObject latest = memory.latest();
            JsonObject tick = subset(latest.has("latest") ? latest.getAsJsonObject("latest") : latest);
            tick.remove("storage_age_sec");
            out.add("tick_row", tick);
            out.add("after_tick", entity(live.entitySnapshot()));
        }
        pin("liveMetricsService", out);
    }

    private static JsonArray jobsLaunched(TestJobExecutors exec) {
        JsonArray a = new JsonArray();
        exec.events().stream().filter(e -> e.startsWith("submit:watchtower-live-")).forEach(a::add);
        return a;
    }

    private static JsonArray rowsArray(List<JsonObject> rows) {
        JsonArray a = new JsonArray();
        rows.forEach(a::add);
        return a;
    }

    private static JsonObject fastSnapshot(LiveMetricsService live, ServerContext server, long now) throws Exception {
        Method m = LiveMetricsService.class.getDeclaredMethod("buildFastSnapshot", ServerContext.class, long.class);
        m.setAccessible(true);
        try {
            return (JsonObject) m.invoke(live, server, now);
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    private static Path goldenDir() {
        Path dir = Path.of("..", "samples", "fixtures", "live-metrics");
        if (!Files.isDirectory(dir.getParent())) {
            dir = Path.of("samples", "fixtures", "live-metrics");
        }
        return dir;
    }

    private void pin(String name, JsonObject actual) throws Exception {
        Path dir = goldenDir();
        Assumptions.assumeTrue(Files.isDirectory(dir.getParent()), "samples/ is not in this tree");
        String text = new GsonBuilder().setPrettyPrinting().create().toJson(actual) + "\n";
        Path file = dir.resolve(name + ".json");
        if (!Files.exists(file)) {
            if (System.getenv("WT_RECORD") == null) {
                fail("Golden file missing: " + file + ". Record it from an unchanged tree with WT_RECORD=1.");
            }
            Files.createDirectories(dir);
            Files.writeString(file, text, StandardCharsets.UTF_8);
            return;
        }
        assertEquals(Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n"), text, name);
    }
}
