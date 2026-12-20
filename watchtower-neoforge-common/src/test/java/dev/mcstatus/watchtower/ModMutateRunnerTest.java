package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.collect.ModrinthFileFetcher;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModMutateRunnerTest {

    @Test
    void aSnapshotNeverShowsTheErrorBesideTheOldState() throws Exception {
        WatchtowerRuntimeState runtime = new WatchtowerRuntimeState();
        java.util.concurrent.atomic.AtomicReference<ModMutateJob> current = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<String> seen = new java.util.concurrent.atomic.AtomicReference<>();
        Thread reader = new Thread(() -> {
            while (!stop.get()) {
                ModMutateJob live = current.get();
                if (live == null) {
                    continue;
                }
                ModMutateJob snap = live.snapshot();
                if (snap.error != null && !ModMutateJob.STATE_FAILED.equals(snap.state)) {
                    seen.compareAndSet(null, "error beside state " + snap.state);
                }
            }
        }, "snapshot-reader");
        reader.start();
        try {
            for (int i = 0; i < 20000 && seen.get() == null; i++) {
                ModMutateJob job = new ModMutateJob();
                job.transition(ModMutateJob.STATE_QUEUED);
                current.set(job);
                ModMutateRunner.failJob(runtime, job, "boom", "it broke", false);
            }
        } finally {
            stop.set(true);
            reader.join();
        }
        assertEquals(null, seen.get());
    }

    @TempDir
    Path temp;

    // A successful swap starts a background jar scan. On Windows an open jar blocks temp-folder
    // clean-up, so wait for the scan to settle (bounded), then stop the scheduler.
    @AfterEach
    void waitForBackgroundJarScan() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        long idleSince = -1;
        while (System.nanoTime() < deadline) {
            long now = System.nanoTime();
            if (ModJarMetadataCacheScheduler.isRunning()) {
                idleSince = -1;
            } else if (idleSince < 0) {
                idleSince = now;
            } else if (now - idleSince >= TimeUnit.MILLISECONDS.toNanos(100)) {
                break;
            }
            Thread.sleep(10);
        }
        ModJarMetadataCacheScheduler.stop();
    }

    @Test
    void swapWithInjectedBytesUsesNewNameAndBacksUp() throws Exception {
        Path serverDir = temp.resolve("server");
        writeSnapshot(serverDir, "1.21.1");
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");

        byte[] newBytes = modJar("foo");
        String sha512 = sha512Hex(newBytes);

        FakeServer server = new FakeServer(serverDir);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "foo", "foo-1.0.jar",
                "proj", "ver_abc", sha512, "fp1");
        assertTrue(state.tryBeginMutate(job));

        String versionJson = """
                {
                  "project_id": "proj",
                  "loaders": ["neoforge"],
                  "game_versions": ["1.21.1"],
                  "version_number": "2.0",
                  "files": [{
                    "primary": true,
                    "url": "https://cdn.modrinth.com/data/proj/versions/ver_abc/foo-2.0.jar",
                    "filename": "foo-2.0.jar",
                    "hashes": { "sha512": "%s" }
                  }]
                }
                """.formatted(sha512);

        ModMutateRunner.continueAfterBegin(
                server,
                state,
                job,
                new ModrinthFileFetcher(url -> newBytes),
                url -> versionJson).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_DONE, job.state, job.error);
        assertArrayEquals(newBytes, Files.readAllBytes(mods.resolve("foo-2.0.jar")));
        assertFalse(Files.exists(mods.resolve("foo-1.0.jar")));
        assertTrue(Files.exists(WatchtowerPaths.modBackupsDir(serverDir).resolve("index.json")));
        assertNotNull(job.backup_id);
        assertFalse(state.isMutateBusy());
        assertEquals(job.id, state.getMutateJob(job.id).id);
    }

    @Test
    void turnedOffDownloadEndsTheJobPlainly() throws Exception {
        dev.mcstatus.watchtower.core.net.Internet.reset();
        Path serverDir = temp.resolve("server-off");
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");

        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "foo", "foo-1.0.jar",
                "proj", "ver_abc", sha512Hex("x".getBytes(StandardCharsets.UTF_8)), "fp1");
        assertTrue(state.tryBeginMutate(job));

        ModMutateRunner.continueAfterBegin(new FakeServer(serverDir), state, job).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals("turned_off", job.error_code);
        assertEquals(dev.mcstatus.watchtower.core.net.OutboundRefused.OFF_COPY, job.error);
        assertFalse(job.retryable);
        assertEquals("old-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
    }

    @Test
    void midBatchTurnOffKeepsPartialResult() throws Exception {
        dev.mcstatus.watchtower.core.collect.ModJarMetadataCache.get().resetForTests();
        Path serverDir = temp.resolve("server-mid");
        writeSnapshot(serverDir, "1.21.1");
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        Files.writeString(mods.resolve("foo-1.0.jar"), "foo-old");
        Files.writeString(mods.resolve("bar-1.0.jar"), "bar-old");
        Files.writeString(mods.resolve("baz-1.0.jar"), "baz-old");

        byte[] newBytes = modJar("foo");
        String sha = sha512Hex(newBytes);
        String versionJson = "{\"project_id\": \"proj\", \"loaders\": [\"neoforge\"], \"game_versions\": [\"1.21.1\"], \"version_number\": \"2.0\", \"files\": [{"
                + "\"primary\": true, \"url\": \"https://cdn.modrinth.com/data/proj/versions/ver_abc/new-2.0.jar\", "
                + "\"filename\": \"new-2.0.jar\", \"hashes\": {\"sha512\": \"" + sha + "\"}}]}";
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ModMutateRunner.VersionMetadataFetcher metadata = url -> {
            if (calls.incrementAndGet() >= 2) {
                throw new dev.mcstatus.watchtower.core.net.OutboundRefused("mod-metadata",
                        dev.mcstatus.watchtower.core.net.OutboundRefused.Reason.OFF, "api.modrinth.com", "off");
            }
            return versionJson;
        };

        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        java.util.List<ModMutateJob.Step> steps = new java.util.ArrayList<>();
        for (String id : new String[] {"foo", "bar", "baz"}) {
            ModMutateJob.Step st = new ModMutateJob.Step();
            st.mod_id = id;
            st.jar_basename = id + "-1.0.jar";
            st.project_id = "proj";
            st.version_id = "ver_abc";
            st.expected_sha512 = sha;
            steps.add(st);
        }
        ModMutateJob job = ModMutateJob.newBatchSwap("acc_1", "owner", steps, "fp1", false);
        assertTrue(state.tryBeginMutate(job));

        ModMutateRunner.continueAfterBegin(new FakeServer(serverDir), state, job,
                new dev.mcstatus.watchtower.core.collect.ModrinthFileFetcher(url -> newBytes), metadata)
                .get(30, TimeUnit.SECONDS);

        String off = dev.mcstatus.watchtower.core.net.OutboundRefused.OFF_COPY;
        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals("turned_off", job.error_code);
        assertEquals(off, job.error);
        for (int i = 1; i < 3; i++) {
            ModMutateJob.Step st = job.steps.get(i);
            assertEquals(ModMutateJob.STATE_CANCELLED, st.state, st.mod_id);
            assertEquals("turned_off", st.error_code, st.mod_id);
            assertEquals(off, st.error, st.mod_id);
        }
        assertEquals("foo-old", Files.readString(mods.resolve("foo-1.0.jar")),
                "download-all before first swap leaves step one untouched");
        assertEquals("bar-old", Files.readString(mods.resolve("bar-1.0.jar")));
        assertEquals("baz-old", Files.readString(mods.resolve("baz-1.0.jar")));
    }

    /**
     * R62 T18: every write the runner makes to a job goes through the job's own lock, so a reader that holds that
     * lock (the HTTP snapshot does) never sees a change half made. The test holds the lock mid-batch: the runner's
     * next step write must wait for it. On the old code the runner wrote its fields directly and moved on.
     */
    @Test
    void runnerWritesWaitForTheJobLock() throws Exception {
        Path serverDir = temp.resolve("server-lock");
        writeSnapshot(serverDir, "1.21.1");
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        Files.writeString(mods.resolve("foo-1.0.jar"), "foo-old");

        byte[] newBytes = modJar("foo");
        String sha = sha512Hex(newBytes);
        String versionJson = "{\"project_id\": \"proj\", \"loaders\": [\"neoforge\"], \"game_versions\": [\"1.21.1\"], \"version_number\": \"2.0\", \"files\": [{"
                + "\"primary\": true, \"url\": \"https://cdn.modrinth.com/data/proj/versions/ver_abc/new-2.0.jar\", "
                + "\"filename\": \"new-2.0.jar\", \"hashes\": {\"sha512\": \"" + sha + "\"}}]}";
        java.util.concurrent.CountDownLatch fetching = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ModrinthFileFetcher fetcher = new ModrinthFileFetcher(url -> {
            fetching.countDown();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return newBytes;
        });

        ModMutateJob.Step st = new ModMutateJob.Step();
        st.mod_id = "foo";
        st.jar_basename = "foo-1.0.jar";
        st.project_id = "proj";
        st.version_id = "ver_abc";
        st.expected_sha512 = sha;
        ModMutateJob job = ModMutateJob.newBatchSwap("acc_1", "owner", new ArrayList<>(List.of(st)), "fp1", false);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        assertTrue(state.tryBeginMutate(job));

        var done = ModMutateRunner.continueAfterBegin(new FakeServer(serverDir), state, job, fetcher,
                url -> versionJson);
        assertTrue(fetching.await(20, TimeUnit.SECONDS), "the runner reached the download");
        String during;
        synchronized (job) {
            release.countDown();
            Thread.sleep(400);
            during = st.state;
        }
        done.get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_FETCHING, during,
                "the runner changed the step while another thread held the job's lock");
        assertEquals(ModMutateJob.STATE_DONE, st.state);
    }

    @Test
    void hashMismatchLeavesLiveJarUntouched() throws Exception {
        Path serverDir = temp.resolve("server2");
        writeSnapshot(serverDir, "1.21.1");
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");

        byte[] newBytes = modJar("foo");
        String realSha = sha512Hex(newBytes);
        String wrongSha = sha512Hex("other".getBytes(StandardCharsets.UTF_8));

        FakeServer server = new FakeServer(serverDir);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "foo", "foo-1.0.jar",
                "proj", "ver_abc", wrongSha, "fp1");
        assertTrue(state.tryBeginMutate(job));

        String versionJson = """
                {
                  "project_id": "proj",
                  "loaders": ["neoforge"],
                  "game_versions": ["1.21.1"],
                  "version_number": "2.0",
                  "files": [{
                    "primary": true,
                    "url": "https://cdn.modrinth.com/data/proj/versions/ver_abc/foo-2.0.jar",
                    "filename": "foo-2.0.jar",
                    "hashes": { "sha512": "%s" }
                  }]
                }
                """.formatted(realSha);

        ModMutateRunner.continueAfterBegin(
                server,
                state,
                job,
                new ModrinthFileFetcher(url -> newBytes),
                url -> versionJson).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals("hash_mismatch", job.error_code);
        assertEquals("old-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
    }

    private dev.mcstatus.watchtower.core.audit.InMemoryAuditStore bindAudit() {
        Path auditPath = dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(temp);
        var store = new dev.mcstatus.watchtower.core.audit.InMemoryAuditStore();
        dev.mcstatus.watchtower.core.storage.StorageHandles.of(temp)
                .install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.AUDIT, store);
        DashboardAuthServices.setAuditPathForTest(auditPath);
        return store;
    }

    @AfterEach
    void unbindAudit() {
        DashboardAuthServices.setAuditPathForTest(null);
        dev.mcstatus.watchtower.core.storage.StorageHandles.find(temp)
                .ifPresent(dev.mcstatus.watchtower.core.storage.StorageHandle::close);
    }

    private String makeBackupFor(Path serverDir) throws Exception {
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        Files.writeString(mods.resolve("foo-1.0.jar"), "original-bytes");
        var store = new dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore(
                WatchtowerPaths.modBackupsDir(serverDir));
        var created = store.createBackup(mods, "foo", "foo-1.0.jar", "1.0", "2.0", "j", "acc_1", "owner", "swap");
        assertTrue(created.ok(), created.message());
        Files.writeString(mods.resolve("foo-1.0.jar"), "live-bytes");
        return created.record().backup_id;
    }

    @Test
    void undoWritesChangeDoneRowAndNoModRestoreRow() throws Exception {
        var audit = bindAudit();
        Path serverDir = temp.resolve("server-audit-ok");
        String backupId = makeBackupFor(serverDir);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ModMutateJob job = ModMutateJob.newUndo("acc_1", "owner", backupId, null);
        assertTrue(state.tryBeginMutate(job));
        ModMutateRunner.continueAfterBegin(new FakeServer(serverDir), state, job).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_DONE, job.state, job.error);
        assertNotNull(job.snapshot().backup_id, "the done state and the backup id arrive in one step");
        assertTrue(audit.recent(20).stream().noneMatch(e -> "mod_restore".equals(e.event())), "R52 ruling: no mod_restore row");
        var row = audit.recent(20).stream().filter(e -> "mod_change_done".equals(e.event())).findFirst().orElseThrow();
        assertEquals("ok", row.result());
        assertEquals("owner", row.actor());
        assertEquals(job.id, row.target());
    }

    @Test
    void undoWritesChangeFailedRowWithReasonAndNoModRestoreRow() throws Exception {
        var audit = bindAudit();
        Path serverDir = temp.resolve("server-audit-bad");
        String backupId = makeBackupFor(serverDir);
        var store = new dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore(
                WatchtowerPaths.modBackupsDir(serverDir));
        var rec = store.findById(backupId);
        Path saved = store.backupsDir().resolve(rec.relative_dir).resolve(rec.jar_basename);
        Files.writeString(saved, "tampered");
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ModMutateJob job = ModMutateJob.newUndo("acc_1", "owner", backupId, null);
        assertTrue(state.tryBeginMutate(job));
        ModMutateRunner.continueAfterBegin(new FakeServer(serverDir), state, job).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertTrue(audit.recent(20).stream().noneMatch(e -> "mod_restore".equals(e.event())), "R52 ruling: no mod_restore row");
        var row = audit.recent(20).stream().filter(e -> "mod_change_failed".equals(e.event())).findFirst().orElseThrow();
        assertEquals("failed", row.result());
        assertEquals(job.id, row.target());
        assertTrue(row.detail().contains("hash_mismatch"), row.detail());
        assertEquals("live-bytes", Files.readString(serverDir.resolve("mods").resolve("foo-1.0.jar")));
    }

    @Test
    void tryBeginMutateRejectsWhenBusy() {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ModMutateJob first = ModMutateJob.newSwap("a", "a", "m", "j.jar", null, "v", null, "fp");
        ModMutateJob second = ModMutateJob.newSwap("b", "b", "m", "j.jar", null, "v", null, "fp");
        assertTrue(state.tryBeginMutate(first));
        assertTrue(state.isMutateBusy());
        assertFalse(state.tryBeginMutate(second));
        state.finishMutate(first.id);
        assertFalse(state.isMutateBusy());
        assertTrue(state.tryBeginMutate(second));
    }

    @Test
    void finishMutateIgnoresStaleJobId() {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ModMutateJob first = ModMutateJob.newSwap("a", "a", "m", "j.jar", null, "v", null, "fp");
        ModMutateJob second = ModMutateJob.newSwap("b", "b", "m", "j.jar", null, "v", null, "fp");
        assertTrue(state.tryBeginMutate(first));
        first.transition(ModMutateJob.STATE_DONE);
        // Still busy until finishMutate for this job
        assertTrue(state.isMutateBusy());
        assertFalse(state.tryBeginMutate(second));
        state.finishMutate(first.id);
        assertFalse(state.isMutateBusy());
        assertTrue(state.tryBeginMutate(second));
        // Stale finish from first must not clear second
        state.finishMutate(first.id);
        assertTrue(state.isMutateBusy());
        assertEquals(second.id, state.getActiveMutateJob().id);
        state.finishMutate(second.id);
        assertFalse(state.isMutateBusy());
    }

    @Test
    void resolveLiveJarBasenameIgnoresHintThatBelongsToAnotherMod() throws Exception {
        Path serverDir = temp.resolve("server-hint");
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        // Wrong hint: jei jar while targeting create — must not return jei jar
        Files.writeString(mods.resolve("jei-1.0.jar"), "jei");
        Files.writeString(mods.resolve("create-1.0.jar"), "create");

        // Without metadata, basename prefix is the ownership signal
        String resolved = ModMutateRunner.resolveLiveJarBasename(
                serverDir, "create", "jei-1.0.jar");
        assertEquals("create-1.0.jar", resolved);
        assertFalse(ModMutateRunner.jarHintBelongsToMod(serverDir, "create", "jei-1.0.jar"));
        assertTrue(ModMutateRunner.jarHintBelongsToMod(serverDir, "create", "create-1.0.jar"));
    }

    @Test
    void resolveLiveJarBasenameAcceptsMatchingHint() throws Exception {
        Path serverDir = temp.resolve("server-hint-ok");
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("create-1.2.jar"), "create");

        String resolved = ModMutateRunner.resolveLiveJarBasename(
                serverDir, "create", "create-1.2.jar");
        assertEquals("create-1.2.jar", resolved);
    }

    @Test
    void resolveLiveJarBasenameAllowsHintWhenModIdBlank() throws Exception {
        Path serverDir = temp.resolve("server-hint-blank");
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("lonely-1.0.jar"), "x");

        String resolved = ModMutateRunner.resolveLiveJarBasename(
                serverDir, null, "lonely-1.0.jar");
        assertEquals("lonely-1.0.jar", resolved);
    }

    @Test
    void jarBasenameMatchesModIdIsPrefixNotSubstring() {
        assertTrue(ModMutateRunner.jarBasenameMatchesModId("create-1.0.jar", "create"));
        assertTrue(ModMutateRunner.jarBasenameMatchesModId("create.jar", "create"));
        assertFalse(ModMutateRunner.jarBasenameMatchesModId("somecreatemod-1.0.jar", "create"));
        assertFalse(ModMutateRunner.jarBasenameMatchesModId("createaddition-1.0.jar", "create"));
    }

    @Test
    void pickPrimaryFilePrefersPrimaryFlag() {
        var version = com.google.gson.JsonParser.parseString("""
                {
                  "version_number": "1.2",
                  "files": [
                    {"primary": false, "url": "https://a", "filename": "a.jar",
                     "hashes": {"sha512": "aa"}},
                    {"primary": true, "url": "https://b", "filename": "b.jar",
                     "hashes": {"sha512": "bb"}}
                  ]
                }
                """).getAsJsonObject();
        ModMutateRunner.PrimaryFile primary = ModMutateRunner.pickPrimaryFile(version);
        assertNotNull(primary);
        assertEquals("b.jar", primary.filename());
        assertEquals("bb", primary.sha512());
    }

    private static String sha512Hex(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-512");
        return HexFormat.of().formatHex(digest.digest(bytes));
    }

    static final class FakeServer implements ServerContext {
        final Path root;
        final String neoVersion;

        FakeServer(Path root) {
            this(root, "21.1.233");
        }

        FakeServer(Path root, String neoVersion) {
            this.root = root;
            this.neoVersion = neoVersion;
        }

        @Override
        public String loaderVersion() {
            return neoVersion;
        }

        @Override
        public Path serverDirectory() {
            return root;
        }

        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) {
            return false;
        }

        @Override
        public boolean isModLoaded(String modId) {
            return false;
        }

        @Override
        public int playerCount() {
            return 0;
        }

        @Override
        public String modId() {
            return "watchtower";
        }

        @Override
        public String modVersion() {
            return "test";
        }

        @Override
        public String minecraftVersion() {
            return "1.21.1";
        }

        @Override
        public Logger logger() {
            return LoggerFactory.getLogger("ModMutateRunnerTest");
        }

        @Override
        public WatchtowerSample.Sample collectSample() {
            return null;
        }

        @Override
        public WatchtowerSample.Sample collectSampleLight() {
            return null;
        }

        @Override
        public List<OnlinePlayerView> onlinePlayers() {
            return new ArrayList<>();
        }

        @Override
        public double smoothedMspt() {
            return 0;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, java.time.Instant.EPOCH);
        }
    }

    // ---- R13 T2 (D14, Q3): the Minecraft version in the Modrinth version-list URL ----

    private String versionListUrl(Path serverDir) throws Exception {
        List<String> urls = new ArrayList<>();
        ModMutateRunner.fetchProjectVersions("proj", dev.mcstatus.watchtower.core.report.engine.ReportConfig.builder().build(),
                serverDir, url -> {
                    urls.add(url);
                    return "[]";
                });
        assertEquals(1, urls.size());
        return java.net.URLDecoder.decode(urls.get(0), StandardCharsets.UTF_8);
    }

    private void saveReportFacts(Path serverDir, String mcVersion) throws Exception {
        String facts = "{\"meta\":{\"minecraft_version\":\"" + mcVersion + "\"},\"optional\":{\"mods\":["
                + "{\"id\":\"a\",\"version\":\"1.21.1-1.3.2\",\"jar_file\":\"a-1.21.1-1.3.2.jar\"}]}}";
        dev.mcstatus.watchtower.core.report.ReportStores.at(WatchtowerPaths.reportDir(serverDir))
                .save(dev.mcstatus.watchtower.core.report.ReportKind.REPORT, "x", facts, null);
    }

    /** A jar holding only META-INF/neoforge.mods.toml for one mod id, as a real download would carry. */
    static byte[] modJar(String modId) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(("modLoader=\"javafml\"\nloaderVersion=\"[4,)\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"" + modId
                    + "\"\nversion=\"2.0\"\ndisplayName=\"" + modId + "\"\n").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    /** The Minecraft version a server runs, as the live snapshot says; a swap checks a version against it. */
    static void writeSnapshot(Path serverDir, String mcVersion) throws Exception {
        Path wt = serverDir.resolve("watchtower");
        Files.createDirectories(wt);
        Files.writeString(wt.resolve("snapshot.json"),
                "{\"source\":\"watchtower\",\"minecraft_version\":\"" + mcVersion + "\"}");
    }

    /** Guard: a live snapshot with no report facts is what the list uses today. */
    @Test
    void snapshotUsedWhenFactsHaveNoVersion() throws Exception {
        Path serverDir = Files.createDirectories(temp.resolve("srv-snap"));
        writeSnapshot(serverDir, "1.21.1");
        assertTrue(versionListUrl(serverDir).contains("game_versions=[\"1.21.1\"]"));
    }

    @Test
    void versionListUsesReportMinecraft() throws Exception {
        Path serverDir = Files.createDirectories(temp.resolve("srv-report"));
        writeSnapshot(serverDir, "1.21.4");
        assertTrue(versionListUrl(serverDir).contains("game_versions=[\"1.21.4\"]"),
                versionListUrl(serverDir));
    }

    @Test
    void releaseCandidateStaysWhole() throws Exception {
        Path serverDir = Files.createDirectories(temp.resolve("srv-rc"));
        writeSnapshot(serverDir, "1.21.1-rc1");
        assertTrue(versionListUrl(serverDir).contains("game_versions=[\"1.21.1-rc1\"]"),
                versionListUrl(serverDir));
    }

    @Test
    void snapshotWeekIsNotAJarGuess() throws Exception {
        Path serverDir = Files.createDirectories(temp.resolve("srv-week"));
        writeSnapshot(serverDir, "25w14a");
        assertTrue(versionListUrl(serverDir).contains("game_versions=[\"25w14a\"]"),
                versionListUrl(serverDir));
    }

    /** Product rule: the Mods page version list asks the metadata API only, never a jar file. */
    @Test
    void noJarDownloaded() throws Exception {
        Path serverDir = Files.createDirectories(temp.resolve("srv-nojar"));
        saveReportFacts(serverDir, "1.21.1-rc1");
        List<String> urls = new ArrayList<>();
        ModMutateRunner.fetchProjectVersions("proj", dev.mcstatus.watchtower.core.report.engine.ReportConfig.builder().build(),
                serverDir, url -> {
                    urls.add(url);
                    return "[{\"id\":\"v\",\"files\":[{\"url\":\"https://cdn.modrinth.com/data/p/a.jar\"}]}]";
                });
        assertEquals(1, urls.size());
        assertTrue(urls.get(0).startsWith("https://api.modrinth.com/v2/"), urls.get(0));
        assertFalse(urls.get(0).contains("cdn.modrinth.com") || urls.get(0).endsWith(".jar"), urls.get(0));
    }

    // ---- beta.6: a swap or install refuses a version built for another loader or Minecraft version ----

    private ModMutateJob swapTo(Path serverDir, String loadersJson, String gameVersionsJson, List<String> downloads)
            throws Exception {
        return swapTo(serverDir, loadersJson, gameVersionsJson, downloads, modJar("foo"));
    }

    private ModMutateJob swapTo(Path serverDir, String loadersJson, String gameVersionsJson, List<String> downloads,
                                byte[] newBytes) throws Exception {
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        Files.writeString(mods.resolve("foo-1.0.jar"), "old-bytes");
        String sha512 = sha512Hex(newBytes);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        ModMutateJob job = ModMutateJob.newSwap(
                "acc_1", "owner", "foo", "foo-1.0.jar", "proj", "ver_abc", sha512, "fp1");
        assertTrue(state.tryBeginMutate(job));
        String versionJson = ("{\"project_id\": \"proj\", \"loaders\": %s, \"game_versions\": %s, "
                + "\"version_number\": \"2.0\", \"files\": [{\"primary\": true, "
                + "\"url\": \"https://cdn.modrinth.com/data/proj/versions/ver_abc/foo-2.0.jar\", "
                + "\"filename\": \"foo-2.0.jar\", \"hashes\": {\"sha512\": \"%s\"}}]}")
                .formatted(loadersJson, gameVersionsJson, sha512);
        ModMutateRunner.continueAfterBegin(new FakeServer(serverDir), state, job,
                new ModrinthFileFetcher(url -> {
                    downloads.add(url.toString());
                    return newBytes;
                }),
                url -> versionJson).get(30, TimeUnit.SECONDS);
        return job;
    }

    @Test
    void aForgeVersionIsRefusedOnANeoForgeServer() throws Exception {
        Path serverDir = temp.resolve("srv-forge");
        writeSnapshot(serverDir, "1.21.1");
        List<String> downloads = new ArrayList<>();
        ModMutateJob job = swapTo(serverDir, "[\"forge\"]", "[\"1.21.1\"]", downloads);
        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals("wrong_platform", job.error_code);
        assertTrue(job.error.contains("NeoForge 1.21.1"), job.error);
        assertTrue(downloads.isEmpty(), "nothing downloaded");
        assertEquals("old-bytes", Files.readString(serverDir.resolve("mods").resolve("foo-1.0.jar")));
        assertFalse(Files.exists(serverDir.resolve("mods").resolve("foo-2.0.jar")));
    }

    @Test
    void aVersionForAnotherMinecraftIsRefused() throws Exception {
        Path serverDir = temp.resolve("srv-mc");
        writeSnapshot(serverDir, "1.21.1");
        List<String> downloads = new ArrayList<>();
        ModMutateJob job = swapTo(serverDir, "[\"neoforge\"]", "[\"1.20.1\"]", downloads);
        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals("wrong_platform", job.error_code);
        assertTrue(downloads.isEmpty(), "nothing downloaded");
        assertEquals("old-bytes", Files.readString(serverDir.resolve("mods").resolve("foo-1.0.jar")));
    }

    @Test
    void aMatchingVersionStillSwaps() throws Exception {
        Path serverDir = temp.resolve("srv-match");
        writeSnapshot(serverDir, "1.21.1");
        List<String> downloads = new ArrayList<>();
        ModMutateJob job = swapTo(serverDir, "[\"forge\",\"neoforge\"]", "[\"1.20.1\",\"1.21.1\"]", downloads);
        assertEquals(ModMutateJob.STATE_DONE, job.state, job.error);
        assertEquals(1, downloads.size());
        assertEquals(java.util.Set.of("foo"), dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader.modIdsIn(
                serverDir.resolve("mods").resolve("foo-2.0.jar")));
    }

    @Test
    void aServerWithAnUnknownMinecraftVersionRefusesEveryVersion() throws Exception {
        Path serverDir = temp.resolve("srv-unknown");
        List<String> downloads = new ArrayList<>();
        ModMutateJob job = swapTo(serverDir, "[\"neoforge\"]", "[\"1.20.1\"]", downloads);
        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals("wrong_platform", job.error_code);
        assertTrue(downloads.isEmpty(), "nothing downloaded");
        assertEquals("old-bytes", Files.readString(serverDir.resolve("mods").resolve("foo-1.0.jar")));
    }

    @Test
    void platformCheckNeedsAKnownLoaderAndMinecraftVersion() {
        com.google.gson.JsonObject version = com.google.gson.JsonParser.parseString(
                "{\"loaders\":[\"neoforge\"],\"game_versions\":[\"1.21.1\"]}").getAsJsonObject();
        assertEquals(null, ModMutateRunner.platformMismatch(version,
                new ModMutateRunner.ServerPlatform("neoforge", "1.21.1")));
        assertNotNull(ModMutateRunner.platformMismatch(version, new ModMutateRunner.ServerPlatform("neoforge", null)));
        assertNotNull(ModMutateRunner.platformMismatch(version, new ModMutateRunner.ServerPlatform(null, "1.21.1")));
        assertNotNull(ModMutateRunner.platformMismatch(version, null));
    }

    @Test
    void aJarForAnotherModIsRefusedAndNothingChanges() throws Exception {
        Path serverDir = temp.resolve("srv-other-mod");
        writeSnapshot(serverDir, "1.21.1");
        List<String> downloads = new ArrayList<>();
        ModMutateJob job = swapTo(serverDir, "[\"neoforge\"]", "[\"1.21.1\"]", downloads, modJar("bar"));
        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals("wrong_mod", job.error_code);
        assertTrue(job.error.contains("not foo") && job.error.contains("bar"), job.error);
        assertEquals(1, downloads.size(), "the jar was downloaded, then read");
        Path mods = serverDir.resolve("mods");
        assertEquals("old-bytes", Files.readString(mods.resolve("foo-1.0.jar")));
        assertFalse(Files.exists(mods.resolve("foo-2.0.jar")));
        try (var listed = Files.list(mods)) {
            assertEquals(1, listed.count(), "mods/ holds only the old jar");
        }
        assertFalse(Files.exists(WatchtowerPaths.modBackupsDir(serverDir).resolve("index.json")), "no backup made");
        Path staging = WatchtowerPaths.modStagingDir(new FakeServer(serverDir));
        if (Files.isDirectory(staging)) {
            try (var walk = Files.walk(staging)) {
                assertTrue(walk.noneMatch(p -> p.getFileName().toString().endsWith(".jar")), "the download is gone");
            }
        }
    }

    @Test
    void aJarWithNoReadableModIdIsRefused() throws Exception {
        Path serverDir = temp.resolve("srv-no-id");
        writeSnapshot(serverDir, "1.21.1");
        List<String> downloads = new ArrayList<>();
        ModMutateJob job = swapTo(serverDir, "[\"neoforge\"]", "[\"1.21.1\"]", downloads,
                "not-a-jar".getBytes(StandardCharsets.UTF_8));
        assertEquals("wrong_mod", job.error_code);
        assertEquals("old-bytes", Files.readString(serverDir.resolve("mods").resolve("foo-1.0.jar")));
    }

    // ---- beta.6 A2: every version, for the Versions table ----

    @Test
    void allVersionsAskWithNoFiltersAndComeNewestFirst() throws Exception {
        List<String> urls = new ArrayList<>();
        ModMutateRunner.AllVersions all = ModMutateRunner.fetchAllProjectVersions("proj", url -> {
            urls.add(url);
            return "[{\"id\":\"old\",\"loaders\":[\"forge\"],\"game_versions\":[\"1.20.1\"],"
                    + "\"date_published\":\"2026-03-01T10:00:00Z\"},"
                    + "{\"id\":\"new\",\"loaders\":[\"neoforge\"],\"game_versions\":[\"1.21.1\"],"
                    + "\"date_published\":\"2026-11-01T10:00:00Z\"}]";
        });
        assertEquals(List.of("https://api.modrinth.com/v2/project/proj/version"), urls);
        assertEquals(2, all.versions().size(), "every loader and Minecraft version");
        assertEquals("new", all.versions().get(0).getAsJsonObject().get("id").getAsString());
        assertFalse(all.truncated());
    }

    @Test
    void allVersionsStopAtTheCap() throws Exception {
        StringBuilder body = new StringBuilder("[");
        for (int i = 0; i < 320; i++) {
            body.append(i == 0 ? "" : ",").append("{\"id\":\"v").append(i)
                    .append("\",\"date_published\":\"2026-01-01T00:00:").append("%02d".formatted(i % 60))
                    .append(".").append("%03d".formatted(i)).append("Z\"}");
        }
        for (int i = 320; i < 620; i++) {
            body.append(",{\"id\":\"v").append(i).append("\",\"date_published\":\"2025-01-01T00:00:00Z\"}");
        }
        body.append("]");
        ModMutateRunner.AllVersions all = ModMutateRunner.fetchAllProjectVersions("proj", url -> body.toString());
        assertEquals(ModMutateRunner.ALL_VERSIONS_CAP, all.versions().size());
        assertTrue(all.truncated());
    }

    // ---- Stage 1 (1.1): Pre-swap requirements check and S2 library suggestion ----

    private static byte[] modJarWithToml(String toml) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(toml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    private static String modToml(String modId, String displayName, String version, String deps) {
        return """
                modLoader="javafml"
                loaderVersion="[4,)"
                [[mods]]
                modId="%s"
                version="%s"
                displayName="%s"
                %s
                """.formatted(modId, version, displayName, deps);
    }

    private static String depToml(String ownerId, String targetId, String type, String range, String side) {
        StringBuilder sb = new StringBuilder();
        sb.append("[[dependencies.").append(ownerId).append("]]\n");
        sb.append("modId=\"").append(targetId).append("\"\n");
        if (type != null) sb.append("type=\"").append(type).append("\"\n");
        if (range != null) sb.append("versionRange=\"").append(range).append("\"\n");
        if (side != null) sb.append("side=\"").append(side).append("\"\n");
        return sb.toString();
    }

    private static java.util.Map<String, byte[]> snapshotModsDir(Path mods) throws java.io.IOException {
        java.util.Map<String, byte[]> snap = new java.util.TreeMap<>();
        try (var stream = Files.list(mods)) {
            for (Path p : stream.toList()) {
                snap.put(p.getFileName().toString(), Files.readAllBytes(p));
            }
        }
        return snap;
    }

    private static void assertModsDirIdentical(java.util.Map<String, byte[]> before, Path mods) throws java.io.IOException {
        java.util.Map<String, byte[]> after = snapshotModsDir(mods);
        assertEquals(before.keySet(), after.keySet(), "mods/ filenames changed");
        for (var e : before.entrySet()) {
            assertArrayEquals(e.getValue(), after.get(e.getKey()), "bytes changed for " + e.getKey());
        }
    }

    private static ModMutateJob.Step makeStep(String modId, String jar, String projId, String verId, String sha) {
        ModMutateJob.Step s = new ModMutateJob.Step();
        s.mod_id = modId;
        s.jar_basename = jar;
        s.project_id = projId;
        s.version_id = verId;
        s.expected_sha512 = sha;
        return s;
    }

    private static String versionJsonFor(String projectId, String versionNumber, String filename, String sha512) {
        return """
                {
                  "project_id": "%s",
                  "loaders": ["neoforge"],
                  "game_versions": ["1.21.1"],
                  "version_number": "%s",
                  "files": [{
                    "primary": true,
                    "url": "https://cdn.modrinth.com/data/%s/versions/%s/%s",
                    "filename": "%s",
                    "hashes": { "sha512": "%s" }
                  }]
                }
                """.formatted(projectId, versionNumber, projectId, versionNumber, filename, filename, sha512);
    }

    @Test
    void ampBatchRefusedBeforeAnySwapAndSuggestsLibraries() throws Exception {
        Path serverDir = temp.resolve("amp-batch-fail");
        writeSnapshot(serverDir, "1.21.1");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));

        Files.write(mods.resolve("sophisticatedcore-1.5.31.jar"),
                modJarWithToml(modToml("sophisticatedcore", "Sophisticated Core", "1.5.31", "")));
        Files.write(mods.resolve("moonlight-1.21.1-3.8.2.jar"),
                modJarWithToml(modToml("moonlight", "Moonlight Lib", "1.21.1-3.8.2", "")));
        Files.write(mods.resolve("blueprint-8.2.0.jar"),
                modJarWithToml(modToml("blueprint", "Blueprint", "8.2.0", "")));
        Files.write(mods.resolve("sophisticatedbackpacks-3.25.0.jar"),
                modJarWithToml(modToml("sophisticatedbackpacks", "Sophisticated Backpacks", "3.25.0", "")));
        Files.write(mods.resolve("supplementaries-3.1.10.jar"),
                modJarWithToml(modToml("supplementaries", "Supplementaries", "1.21.1-3.1.10", "")));
        Files.write(mods.resolve("amendments-2.1.1.jar"),
                modJarWithToml(modToml("amendments", "Amendments", "1.21-2.1.1", "")));
        Files.write(mods.resolve("woodworks-4.0.0.jar"),
                modJarWithToml(modToml("woodworks", "Woodworks", "4.0.0", "")));

        // Seed ops-cache so ModMutateRunner can look up moonlight's Modrinth project_id for S2
        Files.writeString(dev.mcstatus.watchtower.core.WatchtowerFiles.opsCache(serverDir), """
                {
                  "modrinth_scan": {
                    "mods": [
                      {"id": "moonlight", "modrinth_project_id": "proj_ml"},
                      {"id": "sophisticatedcore", "modrinth_project_id": "proj_sc"},
                      {"id": "blueprint", "modrinth_project_id": "proj_bp"}
                    ],
                    "updates": [
                      {"mod_id": "moonlight", "impact_verdict": "caution", "impact_summary": "Other mods rely on it.", "blockers": []}
                    ]
                  }
                }
                """);

        var beforeMods = snapshotModsDir(mods);

        byte[] sbBytes = modJarWithToml(modToml("sophisticatedbackpacks", "Sophisticated Backpacks", "3.26.27",
                depToml("sophisticatedbackpacks", "sophisticatedcore", "required", "[1.5.47,)", null)));
        byte[] supBytes = modJarWithToml(modToml("supplementaries", "Supplementaries", "1.21.1-4.1.7",
                depToml("supplementaries", "moonlight", "required", "[1.21.1-3.9.0,)", null)));
        byte[] amBytes = modJarWithToml(modToml("amendments", "Amendments", "1.21-2.3.6",
                depToml("amendments", "moonlight", "required", "[1.21.1-3.8.7,)", null)));
        byte[] wwBytes = modJarWithToml(modToml("woodworks", "Woodworks", "4.1.0",
                depToml("woodworks", "blueprint", "required", "[8.2.4,8.3)", null)));

        java.util.Map<String, byte[]> filesByUrl = java.util.Map.of(
                "https://cdn.modrinth.com/data/p_sb/versions/3.26.27/sophisticatedbackpacks-3.26.27.jar", sbBytes,
                "https://cdn.modrinth.com/data/p_sup/versions/1.21.1-4.1.7/supplementaries-1.21.1-4.1.7.jar", supBytes,
                "https://cdn.modrinth.com/data/p_am/versions/1.21-2.3.6/amendments-1.21-2.3.6.jar", amBytes,
                "https://cdn.modrinth.com/data/p_ww/versions/4.1.0/woodworks-4.1.0.jar", wwBytes
        );
        java.util.Map<String, String> metaByUrl = java.util.Map.of(
                "https://api.modrinth.com/v2/version/v_sb", versionJsonFor("p_sb", "3.26.27", "sophisticatedbackpacks-3.26.27.jar", sha512Hex(sbBytes)),
                "https://api.modrinth.com/v2/version/v_sup", versionJsonFor("p_sup", "1.21.1-4.1.7", "supplementaries-1.21.1-4.1.7.jar", sha512Hex(supBytes)),
                "https://api.modrinth.com/v2/version/v_am", versionJsonFor("p_am", "1.21-2.3.6", "amendments-1.21-2.3.6.jar", sha512Hex(amBytes)),
                "https://api.modrinth.com/v2/version/v_ww", versionJsonFor("p_ww", "4.1.0", "woodworks-4.1.0.jar", sha512Hex(wwBytes))
        );

        String mlSha = sha512Hex("ml-new".getBytes(StandardCharsets.UTF_8));
        ModMutateRunner.VersionMetadataFetcher metadata = url -> {
            if (metaByUrl.containsKey(url)) {
                return metaByUrl.get(url);
            }
            if (url.contains("/project/proj_ml/version")) {
                return """
                        [
                          {
                            "id": "v_ml_390",
                            "project_id": "proj_ml",
                            "version_number": "1.21.1-3.9.0",
                            "loaders": ["neoforge"],
                            "game_versions": ["1.21.1"],
                            "files": [{"primary": true, "url": "https://cdn.modrinth.com/data/proj_ml/versions/1.21.1-3.9.0/moonlight-1.21.1-3.9.0.jar", "filename": "moonlight-1.21.1-3.9.0.jar", "hashes": {"sha512": "%s"}}]
                          }
                        ]
                        """.formatted(mlSha);
            }
            return "[]";
        };

        List<ModMutateJob.Step> steps = List.of(
                makeStep("sophisticatedbackpacks", "sophisticatedbackpacks-3.25.0.jar", "p_sb", "v_sb", sha512Hex(sbBytes)),
                makeStep("supplementaries", "supplementaries-3.1.10.jar", "p_sup", "v_sup", sha512Hex(supBytes)),
                makeStep("amendments", "amendments-2.1.1.jar", "p_am", "v_am", sha512Hex(amBytes)),
                makeStep("woodworks", "woodworks-4.0.0.jar", "p_ww", "v_ww", sha512Hex(wwBytes))
        );
        ModMutateJob job = ModMutateJob.newBatchSwap("acc_1", "owner", steps, "fp1", false);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        assertTrue(state.tryBeginMutate(job));

        ModMutateRunner.continueAfterBegin(
                new FakeServer(serverDir, "21.1.233"),
                state,
                job,
                new ModrinthFileFetcher(uri -> filesByUrl.get(uri.toString())),
                metadata).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals(ModMutateRunner.REQUIREMENTS_UNMET, job.error_code);
        assertNotNull(job.requirements_problems);
        assertEquals(4, job.requirements_problems.size(), String.valueOf(job.requirements_problems));
        assertNotNull(job.suggested_additions);
        var mlAdd = job.suggested_additions.stream().filter(a -> "moonlight".equals(a.mod_id)).findFirst().orElse(null);
        assertNotNull(mlAdd, "expected Moonlight suggestion");
        assertEquals("v_ml_390", mlAdd.version_id);
        assertEquals("1.21.1-3.9.0", mlAdd.version_number);
        assertNotNull(mlAdd.impact_fingerprint);
        assertFalse(mlAdd.impact_fingerprint.isBlank());
        // Verify S2 fingerprint passes ModMutateHttp.batchRefusal
        ModMutateJob.Step mlStep = makeStep("moonlight", mlAdd.jar_basename, mlAdd.project_id, mlAdd.version_id, null);
        com.google.gson.JsonObject retryBody = new com.google.gson.JsonObject();
        com.google.gson.JsonArray fps = new com.google.gson.JsonArray();
        com.google.gson.JsonObject fpEntry = new com.google.gson.JsonObject();
        fpEntry.addProperty("mod_id", "moonlight");
        fpEntry.addProperty("version_id", mlAdd.version_id);
        fpEntry.addProperty("fingerprint", mlAdd.impact_fingerprint);
        fps.add(fpEntry);
        retryBody.add("impact_fingerprints", fps);
        assertEquals(null, ModMutateHttp.batchRefusal(retryBody, List.of(mlStep), true,
                id -> new ModMutateHttp.ImpactSnapshot("caution", "Other mods rely on it.", "[]")));

        assertModsDirIdentical(beforeMods, mods);
        assertFalse(Files.exists(WatchtowerPaths.modBackupsDir(serverDir).resolve("index.json")));
        Path staging = WatchtowerPaths.modStagingDir(new FakeServer(serverDir));
        if (Files.isDirectory(staging)) {
            try (var walk = Files.walk(staging)) {
                assertTrue(walk.noneMatch(Files::isRegularFile), "no staged files remain");
            }
        }
    }

    @Test
    void ampBatchWithMatchingLibrariesSwapsAllSeven() throws Exception {
        Path serverDir = temp.resolve("amp-batch-pass");
        writeSnapshot(serverDir, "1.21.1");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));

        Files.write(mods.resolve("sophisticatedcore-1.5.31.jar"),
                modJarWithToml(modToml("sophisticatedcore", "Sophisticated Core", "1.5.31", "")));
        Files.write(mods.resolve("moonlight-1.21.1-3.8.2.jar"),
                modJarWithToml(modToml("moonlight", "Moonlight Lib", "1.21.1-3.8.2", "")));
        Files.write(mods.resolve("blueprint-8.2.0.jar"),
                modJarWithToml(modToml("blueprint", "Blueprint", "8.2.0", "")));
        Files.write(mods.resolve("sophisticatedbackpacks-3.25.0.jar"),
                modJarWithToml(modToml("sophisticatedbackpacks", "Sophisticated Backpacks", "3.25.0", "")));
        Files.write(mods.resolve("supplementaries-3.1.10.jar"),
                modJarWithToml(modToml("supplementaries", "Supplementaries", "1.21.1-3.1.10", "")));
        Files.write(mods.resolve("amendments-2.1.1.jar"),
                modJarWithToml(modToml("amendments", "Amendments", "1.21-2.1.1", "")));
        Files.write(mods.resolve("woodworks-4.0.0.jar"),
                modJarWithToml(modToml("woodworks", "Woodworks", "4.0.0", "")));

        byte[] sbBytes = modJarWithToml(modToml("sophisticatedbackpacks", "Sophisticated Backpacks", "3.26.27",
                depToml("sophisticatedbackpacks", "sophisticatedcore", "required", "[1.5.47,)", null)));
        byte[] supBytes = modJarWithToml(modToml("supplementaries", "Supplementaries", "1.21.1-4.1.7",
                depToml("supplementaries", "moonlight", "required", "[1.21.1-3.9.0,)", null)));
        byte[] amBytes = modJarWithToml(modToml("amendments", "Amendments", "1.21-2.3.6",
                depToml("amendments", "moonlight", "required", "[1.21.1-3.8.7,)", null)));
        byte[] wwBytes = modJarWithToml(modToml("woodworks", "Woodworks", "4.1.0",
                depToml("woodworks", "blueprint", "required", "[8.2.4,8.3)", null)));
        byte[] scBytes = modJarWithToml(modToml("sophisticatedcore", "Sophisticated Core", "1.5.47", ""));
        byte[] mlBytes = modJarWithToml(modToml("moonlight", "Moonlight Lib", "1.21.1-3.9.0", ""));
        byte[] bpBytes = modJarWithToml(modToml("blueprint", "Blueprint", "8.2.4", ""));

        java.util.Map<String, byte[]> filesByUrl = java.util.Map.of(
                "https://cdn.modrinth.com/data/p_sb/versions/3.26.27/sophisticatedbackpacks-3.26.27.jar", sbBytes,
                "https://cdn.modrinth.com/data/p_sup/versions/1.21.1-4.1.7/supplementaries-1.21.1-4.1.7.jar", supBytes,
                "https://cdn.modrinth.com/data/p_am/versions/1.21-2.3.6/amendments-1.21-2.3.6.jar", amBytes,
                "https://cdn.modrinth.com/data/p_ww/versions/4.1.0/woodworks-4.1.0.jar", wwBytes,
                "https://cdn.modrinth.com/data/p_sc/versions/1.5.47/sophisticatedcore-1.5.47.jar", scBytes,
                "https://cdn.modrinth.com/data/p_ml/versions/1.21.1-3.9.0/moonlight-1.21.1-3.9.0.jar", mlBytes,
                "https://cdn.modrinth.com/data/p_bp/versions/8.2.4/blueprint-8.2.4.jar", bpBytes
        );
        java.util.Map<String, String> metaByUrl = java.util.Map.of(
                "https://api.modrinth.com/v2/version/v_sb", versionJsonFor("p_sb", "3.26.27", "sophisticatedbackpacks-3.26.27.jar", sha512Hex(sbBytes)),
                "https://api.modrinth.com/v2/version/v_sup", versionJsonFor("p_sup", "1.21.1-4.1.7", "supplementaries-1.21.1-4.1.7.jar", sha512Hex(supBytes)),
                "https://api.modrinth.com/v2/version/v_am", versionJsonFor("p_am", "1.21-2.3.6", "amendments-1.21-2.3.6.jar", sha512Hex(amBytes)),
                "https://api.modrinth.com/v2/version/v_ww", versionJsonFor("p_ww", "4.1.0", "woodworks-4.1.0.jar", sha512Hex(wwBytes)),
                "https://api.modrinth.com/v2/version/v_sc", versionJsonFor("p_sc", "1.5.47", "sophisticatedcore-1.5.47.jar", sha512Hex(scBytes)),
                "https://api.modrinth.com/v2/version/v_ml", versionJsonFor("p_ml", "1.21.1-3.9.0", "moonlight-1.21.1-3.9.0.jar", sha512Hex(mlBytes)),
                "https://api.modrinth.com/v2/version/v_bp", versionJsonFor("p_bp", "8.2.4", "blueprint-8.2.4.jar", sha512Hex(bpBytes))
        );

        List<ModMutateJob.Step> steps = List.of(
                makeStep("sophisticatedbackpacks", "sophisticatedbackpacks-3.25.0.jar", "p_sb", "v_sb", sha512Hex(sbBytes)),
                makeStep("supplementaries", "supplementaries-3.1.10.jar", "p_sup", "v_sup", sha512Hex(supBytes)),
                makeStep("amendments", "amendments-2.1.1.jar", "p_am", "v_am", sha512Hex(amBytes)),
                makeStep("woodworks", "woodworks-4.0.0.jar", "p_ww", "v_ww", sha512Hex(wwBytes)),
                makeStep("sophisticatedcore", "sophisticatedcore-1.5.31.jar", "p_sc", "v_sc", sha512Hex(scBytes)),
                makeStep("moonlight", "moonlight-1.21.1-3.8.2.jar", "p_ml", "v_ml", sha512Hex(mlBytes)),
                makeStep("blueprint", "blueprint-8.2.0.jar", "p_bp", "v_bp", sha512Hex(bpBytes))
        );
        ModMutateJob job = ModMutateJob.newBatchSwap("acc_1", "owner", steps, "fp1", false);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        assertTrue(state.tryBeginMutate(job));

        ModMutateRunner.continueAfterBegin(
                new FakeServer(serverDir, "21.1.233"),
                state,
                job,
                new ModrinthFileFetcher(uri -> filesByUrl.get(uri.toString())),
                metaByUrl::get).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_DONE, job.state, job.error);
        assertTrue(Files.exists(mods.resolve("moonlight-1.21.1-3.9.0.jar")));
        assertFalse(Files.exists(mods.resolve("moonlight-1.21.1-3.8.2.jar")));
        assertTrue(Files.exists(mods.resolve("supplementaries-1.21.1-4.1.7.jar")));
    }

    @Test
    void thirdStepFailingRequirementsLeavesEarlierStepsUntouchedInModsDir() throws Exception {
        Path serverDir = temp.resolve("third-step-fail");
        writeSnapshot(serverDir, "1.21.1");
        Path mods = Files.createDirectories(serverDir.resolve("mods"));
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));

        Files.write(mods.resolve("a-1.0.jar"), modJarWithToml(modToml("mod_a", "Mod A", "1.0", "")));
        Files.write(mods.resolve("b-1.0.jar"), modJarWithToml(modToml("mod_b", "Mod B", "1.0", "")));
        Files.write(mods.resolve("c-1.0.jar"), modJarWithToml(modToml("mod_c", "Mod C", "1.0", "")));
        var before = snapshotModsDir(mods);

        byte[] aNew = modJarWithToml(modToml("mod_a", "Mod A", "2.0", ""));
        byte[] bNew = modJarWithToml(modToml("mod_b", "Mod B", "2.0", ""));
        byte[] cNew = modJarWithToml(modToml("mod_c", "Mod C", "2.0",
                depToml("mod_c", "missinglib", "required", "[1.0,)", null)));

        java.util.Map<String, byte[]> filesByUrl = java.util.Map.of(
                "https://cdn.modrinth.com/data/pa/versions/2.0/a-2.0.jar", aNew,
                "https://cdn.modrinth.com/data/pb/versions/2.0/b-2.0.jar", bNew,
                "https://cdn.modrinth.com/data/pc/versions/2.0/c-2.0.jar", cNew
        );
        java.util.Map<String, String> metaByUrl = java.util.Map.of(
                "https://api.modrinth.com/v2/version/va", versionJsonFor("pa", "2.0", "a-2.0.jar", sha512Hex(aNew)),
                "https://api.modrinth.com/v2/version/vb", versionJsonFor("pb", "2.0", "b-2.0.jar", sha512Hex(bNew)),
                "https://api.modrinth.com/v2/version/vc", versionJsonFor("pc", "2.0", "c-2.0.jar", sha512Hex(cNew))
        );

        List<ModMutateJob.Step> steps = List.of(
                makeStep("mod_a", "a-1.0.jar", "pa", "va", sha512Hex(aNew)),
                makeStep("mod_b", "b-1.0.jar", "pb", "vb", sha512Hex(bNew)),
                makeStep("mod_c", "c-1.0.jar", "pc", "vc", sha512Hex(cNew))
        );
        ModMutateJob job = ModMutateJob.newBatchSwap("acc_1", "owner", steps, "fp1", false);
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        assertTrue(state.tryBeginMutate(job));

        ModMutateRunner.continueAfterBegin(
                new FakeServer(serverDir, "21.1.233"),
                state,
                job,
                new ModrinthFileFetcher(uri -> filesByUrl.get(uri.toString())),
                metaByUrl::get).get(30, TimeUnit.SECONDS);

        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        assertEquals(ModMutateRunner.REQUIREMENTS_UNMET, job.error_code);
        assertModsDirIdentical(before, mods);
        assertFalse(Files.exists(WatchtowerPaths.modBackupsDir(serverDir).resolve("index.json")));
        Path staging = WatchtowerPaths.modStagingDir(new FakeServer(serverDir));
        if (Files.isDirectory(staging)) {
            try (var walk = Files.walk(staging)) {
                assertTrue(walk.noneMatch(Files::isRegularFile), "staging files deleted");
            }
        }
    }

    @Test
    void singleSwapRefusesNeoForgeMissAndIncompatibleAndAllowsOptionalClient() throws Exception {
        // 1. NeoForge miss
        Path s1 = temp.resolve("single-neo");
        writeSnapshot(s1, "1.21.1");
        byte[] neoBad = modJarWithToml(modToml("foo", "Foo", "2.0",
                depToml("foo", "neoforge", "required", "[21.1.250,)", null)));
        ModMutateJob jobNeo = swapTo(s1, "[\"neoforge\"]", "[\"1.21.1\"]", new ArrayList<>(), neoBad);
        assertEquals(ModMutateJob.STATE_FAILED, jobNeo.state);
        assertEquals(ModMutateRunner.REQUIREMENTS_UNMET, jobNeo.error_code);
        assertEquals("old-bytes", Files.readString(s1.resolve("mods").resolve("foo-1.0.jar")));

        // 2. Incompatible marker
        Path s2 = temp.resolve("single-inc");
        writeSnapshot(s2, "1.21.1");
        Files.createDirectories(s2.resolve("mods"));
        Files.write(s2.resolve("mods").resolve("badmod-1.0.jar"), modJarWithToml(modToml("badmod", "BadMod", "1.0", "")));
        byte[] incJar = modJarWithToml(modToml("foo", "Foo", "2.0",
                depToml("foo", "badmod", "incompatible", "*", null)));
        ModMutateJob jobInc = swapTo(s2, "[\"neoforge\"]", "[\"1.21.1\"]", new ArrayList<>(), incJar);
        assertEquals(ModMutateJob.STATE_FAILED, jobInc.state);
        assertEquals(ModMutateRunner.REQUIREMENTS_UNMET, jobInc.error_code);
        assertEquals("old-bytes", Files.readString(s2.resolve("mods").resolve("foo-1.0.jar")));

        // 3. Optional + client-only pass
        Path s3 = temp.resolve("single-opt-client");
        writeSnapshot(s3, "1.21.1");
        byte[] optJar = modJarWithToml(modToml("foo", "Foo", "2.0",
                depToml("foo", "optmod", "optional", "[1.0,)", null)
                        + depToml("foo", "clientmod", "required", "[1.0,)", "CLIENT")));
        ModMutateJob jobOk = swapTo(s3, "[\"neoforge\"]", "[\"1.21.1\"]", new ArrayList<>(), optJar);
        assertEquals(ModMutateJob.STATE_DONE, jobOk.state, jobOk.error);
    }
}
