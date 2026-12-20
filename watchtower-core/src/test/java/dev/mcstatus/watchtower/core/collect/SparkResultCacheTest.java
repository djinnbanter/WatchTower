package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.LiveLimitsReachEveryPathTest;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T14: Overview builds the Spark profile once per (profile file, limits, book) and reads the cached
 * result on every later poll. Builds are counted through the cache's own seam, not timed.
 */
class SparkResultCacheTest {

    private static final Path FIXTURE = Path.of("..", "samples/fixtures/spark/CXrvhrNd1R.sparkprofile");
    private static final Path OTHER = Path.of("..", "samples/fixtures/spark/H5BVV4Annz.sparkprofile");

    private static Path serverWith(Path temp, Path fixture) throws Exception {
        Path server = temp.resolve("server");
        Path upload = server.resolve("watchtower/spark-upload");
        Files.createDirectories(upload);
        Files.copy(fixture, upload.resolve("caller.sparkprofile"));
        return server;
    }

    private static ReportConfig config(Path server) {
        return ReportConfig.builder().serverDir(server.toString()).sparkEnabled(true).sparkFreshHours(100000)
                .build();
    }

    /**
     * The cache holds profiles softly, so a GC between two polls could drop one and add a build the test did
     * not cause. Every profile a poll builds is also held here, so only a real key change rebuilds.
     */
    private static final List<JsonObject> PINNED = new ArrayList<>();

    @AfterEach
    void unpin() {
        PINNED.clear();
    }

    private static JsonObject metaFor(ReportConfig config, LimitResolver limits) {
        JsonObject held = SparkResultCache.shared().profile(config.serverDir(), config, limits);
        if (held != null) {
            PINNED.add(held);
        }
        JsonObject meta = new JsonObject();
        OverviewMetaBuilder.applyOpsMeta(meta, new JsonObject(), new JsonObject(), null, null, config,
                8, false, false, false, null, limits);
        return meta;
    }

    private static int builds() {
        return SparkResultCache.shared().builds();
    }

    @Test
    void overviewDoesNotReparse(@TempDir Path temp) throws Exception {
        Path server = serverWith(temp, FIXTURE);
        ReportConfig config = config(server);
        LimitResolver limits = LiveLimitsReachEveryPathTest.shipped();
        int before = builds();

        JsonObject first = metaFor(config, limits);
        JsonObject second = metaFor(config, limits);
        JsonObject third = metaFor(config, limits);

        assertEquals(before + 1, builds(), "three Overview polls on one file build the profile once");
        assertTrue(first.has("spark_tldr"));
        assertEquals(first.get("spark_tldr"), second.get("spark_tldr"));
        assertEquals(first.get("spark_tldr"), third.get("spark_tldr"));
    }

    @Test
    void theTeaserIsTheUncachedOne(@TempDir Path temp) throws Exception {
        Path server = serverWith(temp, FIXTURE);
        ReportConfig config = config(server);
        LimitResolver limits = LiveLimitsReachEveryPathTest.shipped();

        JsonObject profile = SparkProfileBuilder.build(
                SparkCollector.collect(server.toString(), config).orElseThrow(), server.toString(), config, limits);
        JsonObject tldr = metaFor(config, limits).getAsJsonObject("spark_tldr");

        JsonObject verdict = profile.getAsJsonObject("verdict");
        assertEquals(verdict.get("headline").getAsString(), tldr.get("label").getAsString());
        assertEquals(verdict.get("grade").getAsString(), tldr.get("grade").getAsString());
        assertEquals(profile.get("captured_at").getAsString(), tldr.get("captured_at").getAsString());
        assertEquals(profile.get("source_path").getAsString(), tldr.get("source_path").getAsString());
        assertTrue(tldr.get("fresh").getAsBoolean());
    }

    @Test
    void newBookRebuilds(@TempDir Path temp) throws Exception {
        Path server = serverWith(temp, FIXTURE);
        ReportConfig config = config(server);
        LimitResolver limits = LiveLimitsReachEveryPathTest.shipped();
        metaFor(config, limits);
        int warm = builds();
        metaFor(config, limits);
        assertEquals(warm, builds());

        Rulebook shipped = RulebookService.builtinBook();
        Rulebook copy = new Rulebook(shipped.id(), shipped.version(), shipped.rules(), shipped.limits(),
                shipped.lists(), shipped.text(), shipped.factsRead(), shipped.minWatchtower(),
                shipped.maxWatchtower());
        RulebookService service = new RulebookService(copy);
        try {
            RulebookText.install(copy);
            metaFor(config, limits);
            assertEquals(warm + 1, builds(), "a newly installed text book rebuilds");
            metaFor(config, limits);
            assertEquals(warm + 1, builds());

            AdviceRules.install(service);
            metaFor(config, limits);
            assertEquals(warm + 2, builds(), "a newly installed advice service rebuilds");
            metaFor(config, limits);
            assertEquals(warm + 2, builds());

            service.swap(new Rulebook(copy.id(), copy.version(), copy.rules(), copy.limits(), copy.lists(),
                    copy.text(), copy.factsRead(), copy.minWatchtower(), copy.maxWatchtower()));
            metaFor(config, limits);
            assertEquals(warm + 3, builds(), "a swapped live book rebuilds");
        } finally {
            AdviceRules.uninstall(service);
            RulebookText.install(null);
        }
    }

    @Test
    void changedLimitsRebuildAndSameLimitsDoNot(@TempDir Path temp) throws Exception {
        Path server = serverWith(temp, FIXTURE);
        ReportConfig config = config(server);
        metaFor(config, LiveLimitsReachEveryPathTest.shipped());
        int warm = builds();

        metaFor(config, LiveLimitsReachEveryPathTest.shipped());
        assertEquals(warm, builds(), "a new resolver with the same numbers is a hit");

        metaFor(config, LiveLimitsReachEveryPathTest.moved("limit.spark.tick_hitch_critical_ms", 1.0e9));
        assertEquals(warm + 1, builds(), "a changed limit rebuilds");
    }

    @Test
    void aChangedProfileFileRebuilds(@TempDir Path temp) throws Exception {
        Path server = serverWith(temp, FIXTURE);
        ReportConfig config = config(server);
        LimitResolver limits = LiveLimitsReachEveryPathTest.shipped();
        metaFor(config, limits);
        int warm = builds();

        Path file = server.resolve("watchtower/spark-upload/caller.sparkprofile");
        Files.copy(OTHER, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minusSeconds(7)));
        metaFor(config, limits);
        assertEquals(warm + 1, builds(), "same path, new bytes, rebuilds");
        metaFor(config, limits);
        assertEquals(warm + 1, builds());
    }

    @Test
    void theCacheStaysBounded() {
        SparkResultCache cache = new SparkResultCache(3);
        for (int i = 0; i < 20; i++) {
            cache.get("k" + i, () -> new JsonObject());
        }
        assertEquals(3, cache.size());
        assertEquals(20, cache.builds());
        cache.get("k19", () -> {
            throw new AssertionError("the newest key must still be cached");
        });
    }

    @Test
    void aMissIsNotCached() {
        SparkResultCache cache = new SparkResultCache(3);
        AtomicInteger calls = new AtomicInteger();
        assertEquals(null, cache.get("k", () -> {
            calls.incrementAndGet();
            return null;
        }));
        cache.get("k", () -> {
            calls.incrementAndGet();
            return null;
        });
        assertEquals(2, calls.get());
        assertEquals(0, cache.size());
    }

    @Test
    void concurrentPollsBuildOnce() throws Exception {
        SparkResultCache cache = new SparkResultCache(3);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<JsonObject>> out = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                out.add(pool.submit(() -> {
                    go.await();
                    return cache.get("same", () -> {
                        calls.incrementAndGet();
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return new JsonObject();
                    });
                }));
            }
            go.countDown();
            JsonObject first = out.get(0).get(10, TimeUnit.SECONDS);
            assertNotNull(first);
            for (Future<JsonObject> f : out) {
                assertSame(first, f.get(10, TimeUnit.SECONDS));
            }
            assertEquals(1, calls.get());
        } finally {
            pool.shutdownNow();
        }
    }
}
