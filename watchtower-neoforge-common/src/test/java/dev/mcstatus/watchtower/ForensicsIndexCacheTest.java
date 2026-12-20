package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.DashboardAuthRecord;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.collect.ForensicsFindService;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForensicsIndexCacheTest {

    @TempDir
    Path temp;

    @BeforeEach
    void reset() {
        ForensicsIndexCache.resetForTests();
    }

    @Test
    void sameTokenDoesNotCallTheBuilderAgain() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex index = emptyIndex(temp.resolve("mods-a"));
        AtomicInteger builds = new AtomicInteger();

        JarClassIndex first = ForensicsIndexCache.get(server.toString(), "mods-v1", () -> {
            builds.incrementAndGet();
            return index;
        });
        assertSame(index, first);
        assertEquals(1, builds.get());

        String unnormalized = server.toString() + File.separator + ".." + File.separator + server.getFileName();
        JarClassIndex second = ForensicsIndexCache.get(unnormalized, "mods-v1", () -> {
            builds.incrementAndGet();
            return emptyIndex(temp.resolve("mods-a-other"));
        });
        assertSame(index, second);
        assertEquals(1, builds.get());
    }

    @Test
    void differentTokenRebuildsOnTheCallerAndReturnsTheNewIndex() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex original = emptyIndex(temp.resolve("mods-old"));
        JarClassIndex replacement = emptyIndex(temp.resolve("mods-new"));
        assertNotSame(original, replacement);
        ForensicsIndexCache.get(server.toString(), "mods-v1", () -> original);

        AtomicReference<Thread> caller = new AtomicReference<>();
        JarClassIndex got = ForensicsIndexCache.get(server.toString(), "mods-v2", () -> {
            caller.set(Thread.currentThread());
            return replacement;
        });
        assertSame(Thread.currentThread(), caller.get());
        assertSame(replacement, got);
        assertNotSame(original, got);

        AtomicInteger builds = new AtomicInteger();
        JarClassIndex again = ForensicsIndexCache.get(server.toString(), "mods-v2", () -> {
            builds.incrementAndGet();
            return original;
        });
        assertSame(replacement, again);
        assertEquals(0, builds.get());
    }

    @Test
    void secondDirectoryDoesNotShareTheSlot() throws Exception {
        Path alpha = temp.resolve("alpha");
        Path beta = temp.resolve("beta");
        JarClassIndex alphaIndex = emptyIndex(temp.resolve("mods-alpha"));
        JarClassIndex betaIndex = emptyIndex(temp.resolve("mods-beta"));
        AtomicInteger alphaBuilds = new AtomicInteger();
        AtomicInteger betaBuilds = new AtomicInteger();

        JarClassIndex alphaGot = ForensicsIndexCache.get(alpha.toString(), "same-token", () -> {
            alphaBuilds.incrementAndGet();
            return alphaIndex;
        });
        JarClassIndex betaGot = ForensicsIndexCache.get(beta.toString(), "same-token", () -> {
            betaBuilds.incrementAndGet();
            return betaIndex;
        });

        assertSame(alphaIndex, alphaGot);
        assertSame(betaIndex, betaGot);
        assertEquals(1, alphaBuilds.get());
        assertEquals(1, betaBuilds.get());

        JarClassIndex alphaAgain = ForensicsIndexCache.get(alpha.toString(), "same-token", () -> {
            alphaBuilds.incrementAndGet();
            return betaIndex;
        });
        assertSame(alphaIndex, alphaAgain);
        assertEquals(1, alphaBuilds.get());
        assertEquals(1, betaBuilds.get());
    }

    @Test
    @Timeout(20)
    void twoConcurrentMissesEnterTheBuilderOnce() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex index = emptyIndex(temp.resolve("mods-shared"));
        JarClassIndex other = emptyIndex(temp.resolve("mods-other"));
        AtomicInteger entered = new AtomicInteger();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<JarClassIndex> firstResult = new AtomicReference<>();
        AtomicReference<JarClassIndex> secondResult = new AtomicReference<>();
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        AtomicReference<Throwable> secondFailure = new AtomicReference<>();

        Thread first = new Thread(() -> {
            try {
                firstResult.set(ForensicsIndexCache.get(server.toString(), "mods-v1", () -> {
                    entered.incrementAndGet();
                    inside.countDown();
                    assertTrue(release.await(15, TimeUnit.SECONDS));
                    return index;
                }));
            } catch (Throwable error) {
                firstFailure.set(error);
            }
        }, "forensics-index-first");
        Thread second = new Thread(() -> {
            try {
                secondResult.set(ForensicsIndexCache.get(server.toString(), "mods-v1", () -> {
                    entered.incrementAndGet();
                    return other;
                }));
            } catch (Throwable error) {
                secondFailure.set(error);
            }
        }, "forensics-index-second");

        first.start();
        assertTrue(inside.await(15, TimeUnit.SECONDS));
        second.start();
        assertTrue(awaitWaiting(second));
        assertEquals(1, entered.get());
        release.countDown();
        first.join(15_000);
        second.join(15_000);

        assertNull(firstFailure.get());
        assertNull(secondFailure.get());
        assertSame(index, firstResult.get());
        assertSame(index, secondResult.get());
        assertEquals(1, entered.get());
    }

    @Test
    void coldBuilderThatThrowsLeavesNothingStored() throws Exception {
        Path server = temp.resolve("alpha");
        IOException thrown = assertThrows(IOException.class, () ->
                ForensicsIndexCache.get(server.toString(), "mods-v1", () -> {
                    throw new IOException("cold");
                }));
        assertEquals("cold", thrown.getMessage());

        JarClassIndex index = emptyIndex(temp.resolve("mods-after-cold"));
        AtomicInteger builds = new AtomicInteger();
        JarClassIndex got = ForensicsIndexCache.get(server.toString(), "mods-v1", () -> {
            builds.incrementAndGet();
            return index;
        });
        assertEquals(1, builds.get());
        assertSame(index, got);
    }

    @Test
    void laterBuilderThatThrowsKeepsTheStoredIndex() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex stored = emptyIndex(temp.resolve("mods-stored"));
        JarClassIndex replacement = emptyIndex(temp.resolve("mods-replacement"));
        assertSame(stored, ForensicsIndexCache.get(server.toString(), "mods-v1", () -> stored));

        IOException thrown = assertThrows(IOException.class, () ->
                ForensicsIndexCache.get(server.toString(), "mods-v2", () -> {
                    throw new IOException("later");
                }));
        assertEquals("later", thrown.getMessage());

        AtomicInteger builds = new AtomicInteger();
        JarClassIndex got = ForensicsIndexCache.get(server.toString(), "mods-v1", () -> {
            builds.incrementAndGet();
            return replacement;
        });
        assertEquals(0, builds.get());
        assertSame(stored, got);
        assertNotSame(replacement, got);

        JarClassIndex rebuilt = ForensicsIndexCache.get(server.toString(), "mods-v2", () -> {
            builds.incrementAndGet();
            return replacement;
        });
        assertEquals(1, builds.get());
        assertSame(replacement, rebuilt);
    }

    @Test
    void fingerprintTokenChangesWhenAJarIsAddedOrItsMtimeChanges() throws Exception {
        Path missingA = temp.resolve("missing-a");
        Path missingB = temp.resolve("missing-b");
        String missing = JarClassIndex.fingerprintToken(missingA);
        assertEquals(missing, JarClassIndex.fingerprintToken(missingA));
        assertEquals(missing, JarClassIndex.fingerprintToken(missingB));

        Path mods = temp.resolve("mods");
        Files.createDirectories(mods);
        String empty = JarClassIndex.fingerprintToken(mods);

        Path alpha = mods.resolve("alpha.jar");
        Files.write(alpha, new byte[] {1, 2, 3, 4});
        FileTime addedTime = FileTime.from(Instant.parse("2024-01-01T00:00:00Z"));
        Files.setLastModifiedTime(alpha, addedTime);
        String added = JarClassIndex.fingerprintToken(mods);
        assertNotEquals(empty, added);

        Path named = temp.resolve("named-mods");
        Files.createDirectories(named);
        Path beta = named.resolve("beta.jar");
        Files.write(beta, new byte[] {1, 2, 3, 4});
        Files.setLastModifiedTime(beta, addedTime);
        assertNotEquals(added, JarClassIndex.fingerprintToken(named));

        Files.setLastModifiedTime(alpha, FileTime.from(Instant.parse("2024-06-01T00:00:00Z")));
        String moved = JarClassIndex.fingerprintToken(mods);
        assertNotEquals(added, moved);

        Files.write(alpha, new byte[] {1, 2, 3, 4, 5, 6});
        Files.setLastModifiedTime(alpha, FileTime.from(Instant.parse("2024-06-01T00:00:00Z")));
        String resized = JarClassIndex.fingerprintToken(mods);
        assertNotEquals(moved, resized);

        Path second = mods.resolve("zeta.jar");
        Files.write(second, new byte[] {9});
        String twoJars = JarClassIndex.fingerprintToken(mods);
        assertNotEquals(resized, twoJars);

        Files.delete(second);
        Files.delete(alpha);
        assertNotEquals(twoJars, JarClassIndex.fingerprintToken(mods));
    }

    @Test
    void lookupPackageReadsTheStoredIndexWithoutWalkingMods() throws Exception {
        Path mods = temp.resolve("seed-mods");
        Files.createDirectories(mods);
        writeClassJar(mods.resolve("seeded-1.jar"), "com/seeded/only/Marker.class");
        JsonArray modsJson = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "seeded");
        mod.addProperty("jar_file", "seeded-1.jar");
        modsJson.add(mod);
        JarClassIndex index = JarClassIndex.build(mods, modsJson, null);
        Files.delete(mods.resolve("seeded-1.jar"));
        Files.delete(mods);

        JsonObject result = ForensicsFindService.lookupPackage(index, "com.seeded", null);
        assertEquals("com.seeded", result.get("package").getAsString());
        assertEquals("prefix", result.get("mode").getAsString());
        assertEquals(1, result.getAsJsonArray("matches").size());
        assertEquals("seeded", result.getAsJsonArray("matches").get(0).getAsJsonObject().get("mod_id").getAsString());
        assertEquals(index.stats().builtAt(), result.get("index_built_at").getAsString());
        assertFalse(result.get("truncated").getAsBoolean());
        assertFalse(result.has("from_cache"));
        assertFalse(result.has("refreshing"));
    }

    @Test
    void storedAbsoluteServerDirectorySatisfiesFindPackageWithoutBuilding() throws Exception {
        Path server = temp.resolve("alpha").toAbsolutePath();
        Path serverMods = server.resolve("mods");
        Files.createDirectories(serverMods);
        Path seedMods = temp.resolve("seed-mods-http");
        Files.createDirectories(seedMods);
        writeClassJar(seedMods.resolve("seeded-1.jar"), "com/seeded/only/Marker.class");
        JsonArray modsJson = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "seeded");
        mod.addProperty("jar_file", "seeded-1.jar");
        modsJson.add(mod);
        JarClassIndex seeded = JarClassIndex.build(seedMods, modsJson, null);
        Files.delete(seedMods.resolve("seeded-1.jar"));
        Files.delete(seedMods);

        String key = server.toAbsolutePath().toString();
        String token = JarClassIndex.fingerprintToken(serverMods);
        assertSame(seeded, ForensicsIndexCache.get(key, token, () -> seeded));

        FakeServerContext context = new FakeServerContext(server);
        ModRuntime.set(context, null);
        DashboardHttpServer dashboard = null;
        try {
            DashboardAuthServices.init(context);
            DashboardAuthRecord owner = DashboardAuthServices.store()
                    .findByUsername(DashboardAuthRecord.DEFAULT_USERNAME);
            assertTrue(owner != null, "default owner");
            String cookie = DashboardAuthServices.sessions().cookieValue(
                    DashboardAuthServices.sessions().createSession(
                            owner.id, owner.username, AccountRole.OWNER, false, false, false,
                            SessionManager.DEFAULT_TTL_SECONDS));
            dashboard = new DashboardHttpServer();
            dashboard.start(context, "127.0.0.1", 0);
            int port = dashboard.boundPort();
            assertTrue(port > 0, "dashboard did not bind");

            HttpResult posted = postFindPackage(port, cookie, "{\"package\":\"com.seeded\"}");
            assertEquals(200, posted.status, posted.body);
            JsonObject body = JsonParser.parseString(posted.body).getAsJsonObject();
            assertEquals("com.seeded", body.get("package").getAsString());
            assertEquals("prefix", body.get("mode").getAsString());
            assertEquals(1, body.getAsJsonArray("matches").size(), posted.body);
            assertEquals("seeded", body.getAsJsonArray("matches").get(0).getAsJsonObject().get("mod_id").getAsString());
            assertEquals(seeded.stats().builtAt(), body.get("index_built_at").getAsString());
            assertFalse(body.get("truncated").getAsBoolean());
            assertFalse(body.has("from_cache"));
            assertTrue(body.has("refreshing"));
            assertFalse(body.get("refreshing").getAsBoolean());

            AtomicInteger builds = new AtomicInteger();
            JarClassIndex again = ForensicsIndexCache.get(key, token, () -> {
                builds.incrementAndGet();
                return emptyIndex(temp.resolve("should-not-build"));
            });
            assertEquals(0, builds.get());
            assertSame(seeded, again);
        } finally {
            if (dashboard != null) {
                dashboard.stop();
            }
            DashboardAuthServices.shutdown();
            ModRuntime.clear();
        }
    }

    @Test
    @Timeout(60)
    void findClassAnswersBuildingWhileBuilding() throws Exception {
        assertColdRouteAnswersBuilding("find-class", "{\"class\":\"com.seeded.Marker\"}");
    }

    @Test
    @Timeout(60)
    void findPackageAnswersBuildingWhileBuilding() throws Exception {
        assertColdRouteAnswersBuilding("find-package", "{\"package\":\"com.seeded\"}");
    }

    /** Cold cache: the first post answers building at once and queues the build; after it runs, the next post is the real answer. */
    private void assertColdRouteAnswersBuilding(String route, String query) throws Exception {
        Path server = temp.resolve("cold-" + route).toAbsolutePath();
        Path mods = server.resolve("mods");
        Files.createDirectories(mods);
        writeClassJar(mods.resolve("seeded-1.jar"), "com/seeded/only/Marker.class");
        java.util.List<Runnable> queued = new java.util.concurrent.CopyOnWriteArrayList<>();
        ForensicsIndexCache.setBuildExecutorForTest(queued::add);
        FakeServerContext context = new FakeServerContext(server);
        ModRuntime.set(context, null);
        DashboardHttpServer dashboard = null;
        try {
            DashboardAuthServices.init(context);
            DashboardAuthRecord owner = DashboardAuthServices.store()
                    .findByUsername(DashboardAuthRecord.DEFAULT_USERNAME);
            String cookie = DashboardAuthServices.sessions().cookieValue(
                    DashboardAuthServices.sessions().createSession(
                            owner.id, owner.username, AccountRole.OWNER, false, false, false,
                            SessionManager.DEFAULT_TTL_SECONDS));
            dashboard = new DashboardHttpServer();
            dashboard.start(context, "127.0.0.1", 0);
            int port = dashboard.boundPort();

            long t0 = System.nanoTime();
            HttpResult first = postJson(port, cookie, "/api/mods/forensics/" + route, query);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertEquals(200, first.status, first.body);
            JsonObject body = JsonParser.parseString(first.body).getAsJsonObject();
            assertEquals("building", body.get("state").getAsString(), first.body);
            assertTrue(body.get("refreshing").getAsBoolean(), first.body);
            assertEquals(0, body.getAsJsonArray("matches").size(), first.body);
            assertEquals(1, queued.size(), "the build waits for the job thread, it did not run on the HTTP thread");
            assertTrue(ms < 5_000, "answered in " + ms + " ms");

            queued.get(0).run();

            HttpResult second = postJson(port, cookie, "/api/mods/forensics/" + route, query);
            assertEquals(200, second.status, second.body);
            JsonObject ready = JsonParser.parseString(second.body).getAsJsonObject();
            assertFalse(ready.get("refreshing").getAsBoolean(), second.body);
            assertFalse(ready.has("state") && "building".equals(ready.get("state").getAsString()), second.body);
            assertTrue(ready.has("index_built_at"), second.body);
            assertEquals(1, queued.size(), "a ready index starts no second build");
        } finally {
            if (dashboard != null) {
                dashboard.stop();
            }
            DashboardAuthServices.shutdown();
            ModRuntime.clear();
            ForensicsIndexCache.setBuildExecutorForTest(null);
        }
    }

    private static java.util.concurrent.ExecutorService namedThread() {
        return java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "forensics-test");
            t.setDaemon(true);
            return t;
        });
    }

    private static void drain(java.util.concurrent.ExecutorService worker) throws Exception {
        worker.shutdown();
        assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
    }

    @Test
    @Timeout(20)
    void lookupOrStartDoesNotBuildOnTheCallingThread() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex index = emptyIndex(temp.resolve("mods-async"));
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> builtOn = new AtomicReference<>();
        java.util.concurrent.ExecutorService worker = namedThread();
        try {
            long start = System.nanoTime();
            java.util.Optional<JarClassIndex> first = ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> {
                builtOn.set(Thread.currentThread().getName());
                release.await();
                return index;
            }, worker);
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(first.isEmpty());
            assertTrue(ms < 100, "lookupOrStart waited " + ms + " ms");
            release.countDown();
            drain(worker);
            assertEquals("forensics-test", builtOn.get());
            assertSame(index, ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> {
                throw new AssertionError("must not build again");
            }, worker).orElseThrow());
        } finally {
            release.countDown();
            worker.shutdownNow();
        }
    }

    @Test
    @Timeout(20)
    void twoMissesStartOneBuild() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex index = emptyIndex(temp.resolve("mods-once"));
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger builds = new AtomicInteger();
        java.util.concurrent.ExecutorService worker = namedThread();
        try {
            ForensicsIndexCache.Builder builder = () -> {
                builds.incrementAndGet();
                release.await();
                return index;
            };
            assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", builder, worker).isEmpty());
            assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", builder, worker).isEmpty());
            release.countDown();
            drain(worker);
            assertEquals(1, builds.get());
        } finally {
            release.countDown();
            worker.shutdownNow();
        }
    }

    @Test
    @Timeout(20)
    void changedTokenStartsANewBuildAndAnswersEmpty() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex oldIndex = emptyIndex(temp.resolve("mods-old2"));
        JarClassIndex newIndex = emptyIndex(temp.resolve("mods-new2"));
        ForensicsIndexCache.get(server.toString(), "v1", () -> oldIndex);
        java.util.concurrent.ExecutorService worker = namedThread();
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v2", () -> newIndex, worker).isEmpty());
        drain(worker);
        assertSame(newIndex, ForensicsIndexCache.lookupOrStart(server.toString(), "v2", () -> oldIndex, worker).orElseThrow());
    }

    @Test
    @Timeout(20)
    void throwingBuilderClearsTheFlag() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex index = emptyIndex(temp.resolve("mods-retry"));
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(0L);
        ForensicsIndexCache.setNanoClockForTest(clock::get);
        java.util.concurrent.ExecutorService first = namedThread();
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> {
            throw new IOException("jar unreadable");
        }, first).isEmpty());
        drain(first);
        // A failed build is held for a short while, so a poll does not restart it. After the hold it tries again.
        clock.set(TimeUnit.SECONDS.toNanos(120));
        java.util.concurrent.ExecutorService second = namedThread();
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, second).isEmpty());
        drain(second);
        java.util.concurrent.ExecutorService third = namedThread();
        assertSame(index, ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, third).orElseThrow());
        third.shutdownNow();
    }

    @Test
    void aBuildDroppedAtShutdownDoesNotLeaveTheNextStartStuckOnBuilding() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex index = emptyIndex(temp.resolve("mods-dropped"));
        Object firstStart = new Object();
        Object nextStart = new Object();
        ForensicsIndexCache.setBuildOwnerForTest(() -> firstStart);
        // The executor drops the queued build, as a Jobs shutdown does: the task never runs, no finally.
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, task -> { }).isEmpty());
        // Same start: still building, as it should be.
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, Runnable::run).isEmpty());

        ForensicsIndexCache.setBuildOwnerForTest(() -> nextStart);
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, Runnable::run).isEmpty());
        assertSame(index, ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, Runnable::run)
                .orElseThrow(), "the next start builds and answers instead of waiting forever");
    }

    @Test
    void aFailedBuildIsHeldAndAnswersAFailureInsteadOfBuildingForever() throws Exception {
        Path server = temp.resolve("alpha");
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(0L);
        ForensicsIndexCache.setNanoClockForTest(clock::get);
        AtomicInteger builds = new AtomicInteger();
        ForensicsIndexCache.Builder failing = () -> {
            builds.incrementAndGet();
            throw new IOException("secret-detail-from-the-disk");
        };
        // The first ask starts the build, which fails at once on this executor.
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", failing, Runnable::run).isEmpty());
        assertEquals(1, builds.get());

        for (int poll = 0; poll < 3; poll++) {
            clock.addAndGet(TimeUnit.SECONDS.toNanos(2));
            ForensicsIndexCache.IndexBuildFailed held = assertThrows(ForensicsIndexCache.IndexBuildFailed.class,
                    () -> ForensicsIndexCache.lookupOrStart(server.toString(), "v1", failing, Runnable::run));
            assertFalse(held.getMessage().contains("secret-detail"), "the disk's words stay in the log");
            assertTrue(held.getMessage().contains("Ask again"), "the text says what the admin does, not what WatchTower does");
            assertFalse(held.getMessage().isBlank());
        }
        assertEquals(1, builds.get(), "polling does not restart a failing build");

        clock.addAndGet(TimeUnit.SECONDS.toNanos(120));
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", failing, Runnable::run).isEmpty());
        assertEquals(2, builds.get(), "after the hold it tries once more");
    }

    @Test
    void aFailureForOneTokenDoesNotBlockANewToken() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex index = emptyIndex(temp.resolve("mods-newtoken"));
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> {
            throw new IOException("bad jar");
        }, Runnable::run).isEmpty());
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v2", () -> index, Runnable::run).isEmpty());
        assertSame(index, ForensicsIndexCache.lookupOrStart(server.toString(), "v2", () -> index, Runnable::run)
                .orElseThrow());
    }

    @Test
    @Timeout(60)
    void findClassAnswersAPlainFailureWhenTheBuildFailed() throws Exception {
        Path server = temp.resolve("failed-build").toAbsolutePath();
        Path mods = server.resolve("mods");
        Files.createDirectories(mods);
        writeClassJar(mods.resolve("seeded-1.jar"), "com/seeded/only/Marker.class");
        java.util.List<Runnable> queued = new java.util.concurrent.CopyOnWriteArrayList<>();
        ForensicsIndexCache.setBuildExecutorForTest(queued::add);
        FakeServerContext context = new FakeServerContext(server);
        ModRuntime.set(context, null);
        DashboardHttpServer dashboard = null;
        try {
            // The build for the token the route will ask about has already failed.
            String token = JarClassIndex.fingerprintToken(mods);
            assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), token, () -> {
                throw new IOException("secret-detail-from-the-disk");
            }, Runnable::run).isEmpty());

            DashboardAuthServices.init(context);
            DashboardAuthRecord owner = DashboardAuthServices.store()
                    .findByUsername(DashboardAuthRecord.DEFAULT_USERNAME);
            String cookie = DashboardAuthServices.sessions().cookieValue(
                    DashboardAuthServices.sessions().createSession(
                            owner.id, owner.username, AccountRole.OWNER, false, false, false,
                            SessionManager.DEFAULT_TTL_SECONDS));
            dashboard = new DashboardHttpServer();
            dashboard.start(context, "127.0.0.1", 0);
            int port = dashboard.boundPort();

            HttpResult answer = postJson(port, cookie, "/api/mods/forensics/find-class",
                    "{\"class\":\"com.seeded.Marker\"}");
            assertEquals(500, answer.status, answer.body);
            JsonObject body = JsonParser.parseString(answer.body).getAsJsonObject();
            assertFalse(body.get("error").getAsString().isBlank(), answer.body);
            assertFalse(answer.body.contains("secret-detail"), answer.body);
            assertFalse(answer.body.contains("building"), "not the building answer: " + answer.body);
            assertEquals(0, queued.size(), "no new build was queued for a held failure");
        } finally {
            if (dashboard != null) {
                dashboard.stop();
            }
            DashboardAuthServices.shutdown();
            ModRuntime.clear();
            ForensicsIndexCache.setBuildExecutorForTest(null);
        }
    }

    @Test
    void refusedExecutorAnswersEmptyAndAllowsRetry() throws Exception {
        Path server = temp.resolve("alpha");
        JarClassIndex index = emptyIndex(temp.resolve("mods-refused"));
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, task -> {
            throw new java.util.concurrent.RejectedExecutionException("stopped");
        }).isEmpty());
        assertTrue(ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, Runnable::run).isEmpty());
        assertSame(index, ForensicsIndexCache.lookupOrStart(server.toString(), "v1", () -> index, Runnable::run).orElseThrow());
    }

    private static JarClassIndex emptyIndex(Path modsDir) throws IOException {
        Files.createDirectories(modsDir);
        return JarClassIndex.build(modsDir, new JsonArray(), null);
    }

    private static boolean awaitWaiting(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Thread.State state = thread.getState();
            if (state == Thread.State.BLOCKED
                    || state == Thread.State.WAITING
                    || state == Thread.State.TIMED_WAITING) {
                return true;
            }
            if (state == Thread.State.TERMINATED) {
                return false;
            }
            Thread.onSpinWait();
        }
        return false;
    }

    private static void writeClassJar(Path jar, String classEntry) throws IOException {
        Files.createDirectories(jar.getParent());
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar))) {
            jos.putNextEntry(new ZipEntry(classEntry));
            jos.write(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
            jos.closeEntry();
        }
    }

    private static HttpResult postFindPackage(int port, String cookie, String json) throws IOException {
        return postJson(port, cookie, "/api/mods/forensics/find-package", json);
    }

    private static HttpResult postJson(int port, String cookie, String path, String json) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(
                "http://127.0.0.1:" + port + path).toURL().openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(5_000);
        conn.setReadTimeout(8_000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Sec-Fetch-Site", "same-origin");
        conn.setRequestProperty("Cookie", SessionManager.COOKIE_NAME + "=" + cookie);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        conn.getOutputStream().write(bytes);
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        return new HttpResult(status, body);
    }

    private record HttpResult(int status, String body) {
    }
}
