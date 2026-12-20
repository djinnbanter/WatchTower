package dev.mcstatus.watchtower.neoforge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPage;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPageFiles;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPageHtml;
import dev.mcstatus.watchtower.core.report.crashpage.CrashPageWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DyingCrashPageTest {

    @TempDir
    Path server;

    @BeforeEach
    void setUp() {
        DyingCrashPage.resetForTest();
        DyingCrashPage.preCrash = (txt, dir) ->
                JsonParser.parseString("{\"tps\":{\"points\":[19.9,5.0]}}").getAsJsonObject();
    }

    @AfterEach
    void tearDown() {
        DyingCrashPage.resetForTest();
    }

    private Path txt(String name, long mtimeSec) throws IOException {
        Path d = server.resolve("crash-reports");
        Files.createDirectories(d);
        Path p = d.resolve(name);
        Files.writeString(p, "---- Minecraft Crash Report ----\nDescription: Ticking entity\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(p, FileTime.fromMillis(mtimeSec * 1000L));
        return p;
    }

    private static JsonObject row(Path txt) throws IOException {
        return CrashPageHtml.embeddedRow(Files.readString(CrashPageFiles.pagePathFor(txt))).orElseThrow();
    }

    @Test
    void onCrashWritesPage() throws IOException {
        Path t = txt("crash-a.txt", 1_700_000_000L);
        DyingCrashPage.onCrash(t, new RuntimeException("boom"));
        String html = Files.readString(CrashPageFiles.pagePathFor(t));
        assertEquals(CrashPage.Source.DYING, CrashPageHtml.mark(html).orElseThrow().source());
        assertTrue(row(t).has("pre_crash"));
    }

    @Test
    void onCrashOomSkipsSnapshot() throws IOException {
        Path t = txt("crash-a.txt", 1_700_000_000L);
        DyingCrashPage.onCrash(t, new RuntimeException("wrap", new OutOfMemoryError("heap")));
        assertTrue(CrashPageWriter.hasPage(t));
        assertFalse(row(t).has("pre_crash"));
    }

    @Test
    void onCrashNeverThrows() throws IOException {
        assertDoesNotThrow(() -> DyingCrashPage.onCrash(null, null));
        assertDoesNotThrow(() -> DyingCrashPage.onCrash(server.resolve("crash-reports/none.txt"), new Error()));
        DyingCrashPage.writer = (a, b, c, d) -> {
            throw new IllegalStateException("nope");
        };
        Path t = txt("crash-b.txt", 1_700_000_000L);
        assertDoesNotThrow(() -> DyingCrashPage.onCrash(t, new Error()));
    }

    @Test
    void onCrashReturnsWithin5s() throws IOException {
        DyingCrashPage.writer = (a, b, c, d) -> {
            try {
                Thread.sleep(30_000);
            } catch (InterruptedException ignored) {
                // test thread is a daemon
            }
        };
        Path t = txt("crash-a.txt", 1_700_000_000L);
        long start = System.nanoTime();
        DyingCrashPage.onCrash(t, new RuntimeException("x"));
        long ms = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(ms < 6000, "took " + ms + " ms");
    }

    @Test
    void onCrashDerivesServerDirFromCrashFile() throws IOException {
        Path t = txt("crash-a.txt", 1_700_000_000L);
        List<Path> dirs = new ArrayList<>();
        DyingCrashPage.writer = (a, dir, c, d) -> dirs.add(dir);
        DyingCrashPage.onCrash(t, new RuntimeException("x"));
        assertEquals(1, dirs.size());
        assertEquals(server.toAbsolutePath(), dirs.get(0).toAbsolutePath());
    }

    @Test
    void hookWritesOnlyThisBootsCrashes() throws IOException {
        Path old = txt("crash-old.txt", 1_600_000_000L);
        Path fresh = txt("crash-new.txt", 1_700_000_100L);
        Path done = txt("crash-done.txt", 1_700_000_200L);
        CrashPageWriter.writeDying(done, server, null);
        List<Thread> hooks = new ArrayList<>();
        DyingCrashPage.hookRegistrar = hooks::add;
        DyingCrashPage.installShutdownHook(server, Instant.ofEpochSecond(1_700_000_000L));
        assertEquals(1, hooks.size());
        hooks.get(0).run();
        assertFalse(CrashPageWriter.hasPage(old));
        assertTrue(CrashPageWriter.hasPage(fresh));
    }

    @Test
    void hookBodyReturnsWithin5s() throws IOException {
        txt("crash-slow.txt", 1_700_000_100L);
        DyingCrashPage.writer = (a, b, c, d) -> {
            try {
                Thread.sleep(30_000);
            } catch (InterruptedException ignored) {
                // daemon
            }
        };
        List<Thread> hooks = new ArrayList<>();
        DyingCrashPage.hookRegistrar = hooks::add;
        DyingCrashPage.installShutdownHook(server, Instant.ofEpochSecond(1_700_000_000L));
        long start = System.nanoTime();
        hooks.get(0).run();
        long ms = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(ms < 6000, "took " + ms + " ms");
    }

    @Test
    void unknownStoreIsNeverRead() throws IOException {
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        dev.mcstatus.watchtower.core.live.MetricsStore stub = (dev.mcstatus.watchtower.core.live.MetricsStore)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {dev.mcstatus.watchtower.core.live.MetricsStore.class}, (p, m, a) -> {
                            if (m.getName().equals("liveWindowBefore")) {
                                reads.incrementAndGet();
                            }
                            return null;
                        });
        DyingCrashPage.resetForTest();
        DyingCrashPage.metricsSource = () -> stub;
        Path t = txt("crash-db.txt", 1_700_000_000L);
        DyingCrashPage.onCrash(t, new RuntimeException("x"));
        assertTrue(CrashPageWriter.hasPage(t));
        assertEquals(0, reads.get());
        assertFalse(row(t).has("pre_crash"));
    }

    @Test
    void inMemoryStoreGivesPreCrash() throws IOException {
        DyingCrashPage.resetForTest();
        DyingCrashPage.metricsSource = dev.mcstatus.watchtower.core.live.InMemoryMetricsStore::new;
        Path t = txt("crash-m.txt", 1_700_000_123L);
        DyingCrashPage.onCrash(t, new RuntimeException("x"));
        assertTrue(row(t).has("pre_crash"));
        assertTrue(row(t).getAsJsonObject("pre_crash").has("window_minutes"));
    }

    @Test
    void preCrashEpochIsTheCrashFileMtime() throws IOException {
        List<Long> seen = new ArrayList<>();
        dev.mcstatus.watchtower.core.live.InMemoryMetricsStore real = new dev.mcstatus.watchtower.core.live.InMemoryMetricsStore();
        Object rec = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {dev.mcstatus.watchtower.core.live.MetricsStore.class,
                        dev.mcstatus.watchtower.core.storage.MemoryBacked.class}, (p, m, a) -> {
                    if (m.getName().equals("liveWindowBefore")) {
                        seen.add((Long) a[0]);
                    }
                    try {
                        return m.invoke(real, a);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        DyingCrashPage.resetForTest();
        DyingCrashPage.metricsSource = () -> (dev.mcstatus.watchtower.core.live.MetricsStore) rec;
        Path t = txt("crash-m.txt", 1_700_000_123L);
        DyingCrashPage.onCrash(t, new RuntimeException("x"));
        assertEquals(List.of(1_700_000_123L), seen);
    }

    @Test
    void memoryWindowStoreGivesPreCrashWithoutDatabaseRead() throws IOException {
        List<String> calls = new ArrayList<>();
        dev.mcstatus.watchtower.core.live.InMemoryMetricsStore real = new dev.mcstatus.watchtower.core.live.InMemoryMetricsStore();
        Object rec = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {dev.mcstatus.watchtower.core.live.MetricsStore.class,
                        dev.mcstatus.watchtower.core.live.MemoryWindowSource.class}, (p, m, a) -> {
                    calls.add(m.getName());
                    if (m.getName().equals("memoryWindowBefore")) {
                        return real.liveWindowBefore((Long) a[0], (Integer) a[1]);
                    }
                    return null;
                });
        DyingCrashPage.resetForTest();
        DyingCrashPage.metricsSource = () -> (dev.mcstatus.watchtower.core.live.MetricsStore) rec;
        Path t = txt("crash-w.txt", 1_700_000_123L);
        DyingCrashPage.onCrash(t, new RuntimeException("x"));
        assertTrue(row(t).has("pre_crash"));
        assertTrue(calls.contains("memoryWindowBefore"));
        assertFalse(calls.contains("liveWindowBefore"));
    }

    @Test
    void installTwiceRegistersOnce() {
        List<Thread> hooks = new ArrayList<>();
        DyingCrashPage.hookRegistrar = hooks::add;
        DyingCrashPage.installShutdownHook(server, Instant.now());
        DyingCrashPage.installShutdownHook(server, Instant.now());
        assertEquals(1, hooks.size());
    }

    @Test
    void onWatchdogWritesThisBootsPages() throws IOException {
        Path fresh = txt("crash-wd.txt", 1_700_000_100L);
        DyingCrashPage.hookRegistrar = t -> { };
        DyingCrashPage.installShutdownHook(server, Instant.ofEpochSecond(1_700_000_000L));
        DyingCrashPage.onWatchdog();
        assertTrue(CrashPageWriter.hasPage(fresh));
    }

    @Test
    void crashEntryPointsMarkTheProcessCrashed() throws IOException {
        Path t = txt("crash-a.txt", 1_700_000_000L);
        assertFalse(CrashPageWriter.processCrashed());
        DyingCrashPage.onCrash(t, new RuntimeException("boom"));
        assertTrue(CrashPageWriter.processCrashed());
        DyingCrashPage.resetForTest();
        assertFalse(CrashPageWriter.processCrashed());
        DyingCrashPage.onWatchdog();
        assertTrue(CrashPageWriter.processCrashed());
    }

    @Test
    void scanSkipsSnapshotWhenCrashTextNamesOutOfMemory() throws IOException {
        Path d = server.resolve("crash-reports");
        Files.createDirectories(d);
        Path oom = d.resolve("crash-oom.txt");
        Files.writeString(oom, "---- Minecraft Crash Report ----\njava.lang.OutOfMemoryError: Java heap space\n", StandardCharsets.UTF_8);
        Path plain = txt("crash-plain.txt", 1_700_000_000L);
        Files.setLastModifiedTime(oom, FileTime.fromMillis(1_700_000_000_000L));
        DyingCrashPage.scan(server, Instant.ofEpochSecond(1_699_999_000L));
        assertFalse(row(oom).has("pre_crash"));
        assertTrue(row(plain).has("pre_crash"));
    }
}
