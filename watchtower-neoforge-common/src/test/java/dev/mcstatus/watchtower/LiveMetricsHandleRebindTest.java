package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.live.LiveRawWindow;
import dev.mcstatus.watchtower.core.live.MetricsStore;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5e-2 (D30, D31): the live metrics service and the host sampler reach their store through the storage
 * handle. A rebind done by the handle must reach both; the engine kind, not an instanceof, picks the store.
 */
class LiveMetricsHandleRebindTest {

    @TempDir
    Path dir;
    @TempDir
    Path dir2;

    private LiveMetricsService service;
    private StorageHandle handle;
    private StorageHandle handle2;

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.unbindServer();
        }
        LiveHostSampler.stop();
        if (handle != null) {
            handle.close();
        }
        if (handle2 != null) {
            handle2.close();
        }
        LiveMetricsService.runningRawHours = 24;
    }

    private static JsonObject row(Instant ts) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", ts.toString());
        r.addProperty("players_max", 3);
        r.addProperty("mspt_avg", 12.0);
        return r;
    }

    private static StorageHandle.RebindListener movingRollups() {
        return new StorageHandle.RebindListener() {
            @Override
            public boolean movesRollups() {
                return true;
            }

            @Override
            public dev.mcstatus.watchtower.core.live.RollupSource rollupsToMemory(
                    dev.mcstatus.watchtower.core.live.RollupSource current) {
                InMemoryMetricsStore twin = new InMemoryMetricsStore();
                twin.copyFrom((MetricsStore) current);
                return twin;
            }
        };
    }

    @Test
    void serviceAndSamplerFollowARebindTheHandleDid() {
        service = new LiveMetricsService(new JsonMetricsStore());
        ServerContext server = LiveMetricsServiceDegradedTest.stubServer(dir);
        handle = server.storage();
        service.bindServer(server);
        MetricsStore before = service.metrics();
        assertNotNull(LiveHostSampler.metricsForTest(), "the sampler started");

        handle.rebindToMemory(movingRollups());

        MetricsStore after = service.metrics();
        assertNotSame(before, after, "the service reads the slot, it does not keep the old store");
        assertInstanceOf(InMemoryMetricsStore.class, after);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
        LiveHostSampler.metricsForTest().appendRollup(row(now));
        service.metrics().appendRollup(row(now.minus(1, ChronoUnit.MINUTES)));
        MetricsStore slot = (MetricsStore) handle.current(Kind.ROLLUPS);
        assertSame(after, slot);
        assertEquals(2, slot.rollupsForHours(24).size(),
                "the sampler's write and the service's write both reached the new slot");
    }

    @Test
    void engineKindSetsTheRawWindowClamp() throws Exception {
        Files.createDirectories(WatchtowerPaths.confPath(dir).getParent());
        Files.writeString(WatchtowerPaths.confPath(dir), "LIVE_RAW_HOURS=336\n", StandardCharsets.UTF_8);
        ServerContext server = LiveMetricsServiceDegradedTest.stubServer(dir);
        handle = server.storage();
        handle.engine(StorageHandle.Engine.SQLITE);
        service = new LiveMetricsService(new JsonMetricsStore());
        service.bindServer(server);
        assertEquals(LiveRawWindow.clampSqlite(336), LiveMetricsService.runningRawHours());
    }

    @Test
    void aJsonKindUsesTheJsonClamp() throws Exception {
        Files.createDirectories(WatchtowerPaths.confPath(dir).getParent());
        Files.writeString(WatchtowerPaths.confPath(dir), "LIVE_RAW_HOURS=336\n", StandardCharsets.UTF_8);
        ServerContext server = LiveMetricsServiceDegradedTest.stubServer(dir);
        handle = server.storage();
        service = new LiveMetricsService(new JsonMetricsStore());
        service.bindServer(server);
        assertEquals(LiveRawWindow.clampJson(336), LiveMetricsService.runningRawHours());
        assertTrue(LiveRawWindow.clampSqlite(336) != LiveRawWindow.clampJson(336), "the two clamps differ");
    }

    @Test
    void aMemoryKindGivesMemoryChartsAndTheNextJsonWorldGetsJsonAgain() {
        ServerContext first = LiveMetricsServiceDegradedTest.stubServer(dir);
        handle = first.storage();
        handle.bindEmptyMemory();
        service = new LiveMetricsService(new JsonMetricsStore());
        service.bindServer(first);
        assertInstanceOf(InMemoryMetricsStore.class, service.metrics());
        service.unbindServer();
        LiveHostSampler.stop();

        ServerContext second = LiveMetricsServiceDegradedTest.stubServer(dir2);
        handle2 = second.storage();
        service.bindServer(second);
        assertInstanceOf(JsonMetricsStore.class, service.metrics(),
                "a second world on JSON must not keep the memory store the last world left behind");
    }

    /** Fix round 1 (I1): a backfill that runs after the handle moved the slot reads the new slot, not the old store. */
    @Test
    void aBackfillAfterARebindAsksTheNewSlot() {
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        MetricsStore real = new JsonMetricsStore();
        MetricsStore spy = (MetricsStore) java.lang.reflect.Proxy.newProxyInstance(
                MetricsStore.class.getClassLoader(), new Class<?>[] {MetricsStore.class}, (p, m, a) -> {
                    if (m.getName().equals("rollupsEmpty")) {
                        asked.incrementAndGet();
                    }
                    try {
                        return m.invoke(real, a);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        service = new LiveMetricsService(spy);
        ServerContext server = LiveMetricsServiceDegradedTest.stubServer(dir);
        handle = server.storage();
        service.bindServer(server);
        handle.rebindToMemory(movingRollups());
        int before = asked.get();

        service.backfillRollupsNow();

        assertEquals(before, asked.get(), "the backfill must read the slot, not the store the slot left");
    }

    /** Fix round 1 (m3): a sampler write into a stopped world logs the plain sentence once and does not throw. */
    @Test
    void aStoppedViewLogsOnceAndDoesNotThrow() {
        ServerContext server = LiveMetricsServiceDegradedTest.stubServer(dir);
        handle = server.storage();
        handle.bindEmptyMemory();
        MetricsStore view = handle.metrics();
        handle.close();
        LiveHostSampler.resetStoppedLogForTest();

        LiveHostSampler.appendIo(view, 1L, 1.0, 1.0, null, null);
        LiveHostSampler.appendIo(view, 2L, 1.0, 1.0, null, null);

        assertEquals(1, LiveHostSampler.stoppedLogCountForTest());
    }

    /** T5e-3 part 2: only the stopped refusal is quiet; any other IllegalStateException is warned with its text. */
    @Test
    void aRefusalThatIsNotTheStoppedOneIsWarnedWithItsText() {
        java.util.List<String> warns = new java.util.ArrayList<>();
        org.slf4j.Logger log = (org.slf4j.Logger) java.lang.reflect.Proxy.newProxyInstance(
                org.slf4j.Logger.class.getClassLoader(), new Class<?>[] {org.slf4j.Logger.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("warn") && args != null && args.length > 1) {
                        warns.add(String.valueOf(args[0]) + " " + args[1]);
                    }
                    return null;
                });
        ServerContext stub = LiveMetricsServiceDegradedTest.stubServer(dir);
        ServerContext loud = (ServerContext) java.lang.reflect.Proxy.newProxyInstance(
                ServerContext.class.getClassLoader(), new Class<?>[] {ServerContext.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("logger")) {
                        return log;
                    }
                    try {
                        return method.invoke(stub, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        dev.mcstatus.watchtower.runtime.ModRuntime.set(loud, null);
        try {
            MetricsStore broken = (MetricsStore) java.lang.reflect.Proxy.newProxyInstance(
                    MetricsStore.class.getClassLoader(), new Class<?>[] {MetricsStore.class},
                    (proxy, method, args) -> {
                        throw new IllegalStateException("disk gone sideways");
                    });
            LiveHostSampler.resetStoppedLogForTest();

            LiveHostSampler.appendIo(broken, 1L, 1.0, 1.0, null, null);

            assertEquals(1, warns.size(), warns.toString());
            assertTrue(warns.get(0).contains("disk gone sideways"), warns.get(0));
            assertEquals(0, LiveHostSampler.stoppedLogCountForTest());
        } finally {
            dev.mcstatus.watchtower.runtime.ModRuntime.clear();
        }
    }
}
