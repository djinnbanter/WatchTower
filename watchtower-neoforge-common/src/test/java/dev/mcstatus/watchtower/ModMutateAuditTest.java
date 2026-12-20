package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.InMemoryAuditStore;
import dev.mcstatus.watchtower.core.auth.AccountRole;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.collect.mods.ModMutateBackupStore;
import dev.mcstatus.watchtower.core.collect.ModMutateJob;
import dev.mcstatus.watchtower.core.collect.ModrinthFileFetcher;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every mod change writes a start row and a result row, and both carry the job id. */
class ModMutateAuditTest {

    @TempDir
    Path temp;

    private InMemoryAuditStore audit;
    private static final SessionManager.SessionState OWNER = new SessionManager.SessionState(
            "s1", "acc_1", "owner", AccountRole.OWNER, 0, 0, false, false, false);

    @BeforeEach
    void bindAudit() {
        audit = new InMemoryAuditStore();
        dev.mcstatus.watchtower.core.storage.StorageHandles.of(temp)
                .install(dev.mcstatus.watchtower.core.storage.SwappableStores.Kind.AUDIT, audit);
        DashboardAuthServices.setAuditPathForTest(dev.mcstatus.watchtower.core.WatchtowerFiles.auditLog(temp));
    }

    @AfterEach
    void unbindAudit() throws Exception {
        DashboardAuthServices.setAuditPathForTest(null);
        dev.mcstatus.watchtower.core.storage.StorageHandles.find(temp)
                .ifPresent(dev.mcstatus.watchtower.core.storage.StorageHandle::close);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (ModJarMetadataCacheScheduler.isRunning() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        ModJarMetadataCacheScheduler.stop();
    }

    private static String sha512Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(bytes));
    }

    private static String versionJson(String sha, String filename) {
        return "{\"project_id\": \"proj\", \"loaders\": [\"neoforge\"], \"game_versions\": [\"1.21.1\"], \"version_number\": \"2.0\", \"files\": [{\"primary\": true, "
                + "\"url\": \"https://cdn.modrinth.com/data/proj/versions/v/" + filename + "\", "
                + "\"filename\": \"" + filename + "\", \"hashes\": {\"sha512\": \"" + sha + "\"}}]}";
    }

    private Path server(String name) throws Exception {
        Path serverDir = temp.resolve(name);
        Files.createDirectories(serverDir.resolve("mods"));
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        ModMutateRunnerTest.writeSnapshot(serverDir, "1.21.1");
        return serverDir;
    }

    private void run(Path serverDir, ModMutateJob job, ModrinthFileFetcher fetcher, String metadata) throws Exception {
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        assertTrue(state.tryBeginMutate(job));
        ModMutateHttp.auditStart("mod_start_test", OWNER, job, "127.0.0.1");
        ModMutateRunner.continueAfterBegin(new ModMutateRunnerTest.FakeServer(serverDir), state, job,
                fetcher, url -> metadata).get(30, TimeUnit.SECONDS);
    }

    private List<AuditEvent> rows(String event) {
        return audit.recent(500).stream().filter(e -> event.equals(e.event())).toList();
    }

    private AuditEvent resultRow(ModMutateJob job, String event) {
        var found = rows(event).stream().filter(e -> job.id.equals(e.target())).toList();
        assertEquals(1, found.size(), "one " + event + " row for " + job.id + " in " + audit.recent(500));
        return found.get(0);
    }

    private void assertDone(ModMutateJob job) {
        assertEquals(ModMutateJob.STATE_DONE, job.state, job.error);
        AuditEvent row = resultRow(job, "mod_change_done");
        assertEquals(AuditEvent.OK, row.result());
        assertEquals("owner", row.actor());
        assertTrue(rows("mod_change_failed").stream().noneMatch(e -> job.id.equals(e.target())),
                "no failure row after a success");
    }

    private AuditEvent assertFailed(ModMutateJob job, String code) {
        assertEquals(ModMutateJob.STATE_FAILED, job.state);
        AuditEvent row = resultRow(job, "mod_change_failed");
        assertEquals(AuditEvent.FAILED, row.result());
        assertTrue(row.detail().contains(code), row.detail());
        assertTrue(rows("mod_change_done").stream().noneMatch(e -> job.id.equals(e.target())),
                "no success row after a failure");
        return row;
    }

    @Test
    void eachOutcomeAudited() throws Exception {
        byte[] bytes = ModMutateRunnerTest.modJar("foo");
        String sha = sha512Hex(bytes);
        String wrongSha = sha512Hex("other".getBytes(StandardCharsets.UTF_8));
        var fetcher = new ModrinthFileFetcher(url -> bytes);

        // download (install): success, then failure
        Path s1 = server("install-ok");
        ModMutateJob install = ModMutateJob.newInstall("acc_1", "owner", "newmod", "proj", "v", sha, "fp");
        run(s1, install, fetcher, versionJson(sha, "newmod-2.0.jar"));
        assertDone(install);
        assertTrue(Files.exists(s1.resolve("mods").resolve("newmod-2.0.jar")));

        Path s2 = server("install-bad");
        ModMutateJob installBad = ModMutateJob.newInstall("acc_1", "owner", "newmod", "proj", "v", wrongSha, "fp");
        run(s2, installBad, fetcher, versionJson(sha, "newmod-2.0.jar"));
        assertFailed(installBad, "hash_mismatch");
        assertFalse(Files.exists(s2.resolve("mods").resolve("newmod-2.0.jar")));

        // swap: success, then failure
        Path s3 = server("swap-ok");
        Files.writeString(s3.resolve("mods").resolve("foo-1.0.jar"), "old");
        ModMutateJob swap = ModMutateJob.newSwap("acc_1", "owner", "foo", "foo-1.0.jar", "proj", "v", sha, "fp");
        run(s3, swap, fetcher, versionJson(sha, "foo-2.0.jar"));
        assertDone(swap);

        Path s4 = server("swap-bad");
        Files.writeString(s4.resolve("mods").resolve("foo-1.0.jar"), "old");
        ModMutateJob swapBad = ModMutateJob.newSwap("acc_1", "owner", "foo", "foo-1.0.jar", "proj", "v", wrongSha, "fp");
        run(s4, swapBad, fetcher, versionJson(sha, "foo-2.0.jar"));
        assertFailed(swapBad, "hash_mismatch");
        assertEquals("old", Files.readString(s4.resolve("mods").resolve("foo-1.0.jar")));

        // disable: success, then failure (no such jar), then the same for enable
        Path s5 = server("disable");
        Files.writeString(s5.resolve("mods").resolve("foo-1.0.jar"), "x");
        Path mods = s5.resolve("mods");
        assertTrue(ModMutateHttp.changeJar(mods, "foo-1.0.jar", true, OWNER, "127.0.0.1").ok());
        var disabled = rows("mod_disabled");
        assertEquals(1, disabled.size());
        assertEquals(AuditEvent.OK, disabled.get(0).result());
        assertFalse(ModMutateHttp.changeJar(mods, "missing-1.0.jar", true, OWNER, "127.0.0.1").ok());
        var disableFailed = rows("mod_disable_failed");
        assertEquals(1, disableFailed.size());
        assertEquals(AuditEvent.FAILED, disableFailed.get(0).result());
        assertEquals("missing-1.0.jar", disableFailed.get(0).target());
        assertEquals("Jar not found: missing-1.0.jar", disableFailed.get(0).detail());
        assertTrue(ModMutateHttp.changeJar(mods, "foo-1.0.jar.disabled", false, OWNER, "127.0.0.1").ok());
        assertEquals(1, rows("mod_enabled").size());
        assertFalse(ModMutateHttp.changeJar(mods, "missing-1.0.jar.disabled", false, OWNER, "127.0.0.1").ok());
        assertEquals(1, rows("mod_enable_failed").size());

        // restore: success, then failure (saved jar tampered with)
        Path s6 = server("restore-ok");
        String backupId = makeBackup(s6);
        ModMutateJob undo = ModMutateJob.newUndo("acc_1", "owner", backupId, null);
        run(s6, undo, fetcher, "{}");
        assertDone(undo);
        assertEquals(0, rows("mod_restore").size(), "undo no longer writes a mod_restore row");

        Path s7 = server("restore-bad");
        String badBackup = makeBackup(s7);
        var store = new ModMutateBackupStore(WatchtowerPaths.modBackupsDir(s7));
        var rec = store.findById(badBackup);
        Files.writeString(store.backupsDir().resolve(rec.relative_dir).resolve(rec.jar_basename), "tampered");
        ModMutateJob undoBad = ModMutateJob.newUndo("acc_1", "owner", badBackup, null);
        run(s7, undoBad, fetcher, "{}");
        assertFailed(undoBad, "hash_mismatch");
        assertEquals(0, rows("mod_restore").size(), "a failed undo writes no mod_restore row either");
    }

    private String makeBackup(Path serverDir) throws Exception {
        Path mods = serverDir.resolve("mods");
        Files.writeString(mods.resolve("foo-1.0.jar"), "original-bytes");
        var store = new ModMutateBackupStore(WatchtowerPaths.modBackupsDir(serverDir));
        var created = store.createBackup(mods, "foo", "foo-1.0.jar", "1.0", "2.0", "j", "acc_1", "owner", "swap");
        assertTrue(created.ok(), created.message());
        Files.writeString(mods.resolve("foo-1.0.jar"), "live-bytes");
        return created.record().backup_id;
    }

    @Test
    void resultPairedWithStartByJobId() throws Exception {
        byte[] bytes = ModMutateRunnerTest.modJar("foo");
        String sha = sha512Hex(bytes);
        Path s = server("paired");
        Files.writeString(s.resolve("mods").resolve("foo-1.0.jar"), "old");
        ModMutateJob job = ModMutateJob.newSwap("acc_1", "owner", "foo", "foo-1.0.jar", "proj", "v", sha, "fp");
        run(s, job, new ModrinthFileFetcher(url -> bytes), versionJson(sha, "foo-2.0.jar"));

        var start = rows("mod_start_test");
        var done = rows("mod_change_done");
        assertEquals(1, start.size());
        assertEquals(1, done.size());
        assertEquals(job.id, start.get(0).target());
        assertEquals(start.get(0).target(), done.get(0).target());
        assertTrue(start.get(0).at().compareTo(done.get(0).at()) <= 0, "start comes before its result");
    }

    @Test
    void watchtowerJarRefusedAndAudited() throws Exception {
        Path s = server("self");
        Path self = Files.writeString(s.resolve("mods").resolve("watchtower-neoforge-1.2.0+mc1.21.jar"), "x");

        assertFalse(ModMutateHttp.changeJar(s.resolve("mods"), self.getFileName().toString(), true, OWNER, "ip").ok());
        var row = rows("mod_disable_failed").get(0);
        assertEquals(RulebookText.say("text.mods.mutation.own_jar", RulebookText.values()), row.detail());
        assertTrue(Files.exists(self), "the jar was not renamed");

        ModMutateJob quarantine = ModMutateJob.newQuarantine("acc_1", "owner", null, self.getFileName().toString());
        run(s, quarantine, new ModrinthFileFetcher(url -> new byte[0]), "{}");
        assertFailed(quarantine, "not_allowed");
        assertTrue(Files.exists(self), "the jar was not removed");
    }

    @Test
    void undoWritesNoModRestoreRow() throws Exception {
        Path s = server("undo-no-restore-row");
        String backupId = makeBackup(s);
        ModMutateJob undo = ModMutateJob.newUndo("acc_1", "owner", backupId, null);
        run(s, undo, new ModrinthFileFetcher(url -> new byte[0]), "{}");
        assertDone(undo);
        assertTrue(audit.recent(500).stream().noneMatch(e -> "mod_restore".equals(e.event())), "no mod_restore row");
    }

    @Test
    void installDestinationNamedLikeWatchtowerRefused() throws Exception {
        byte[] bytes = "evil-bytes".getBytes(StandardCharsets.UTF_8);
        String sha = sha512Hex(bytes);
        Path s = server("install-self");
        ModMutateJob install = ModMutateJob.newInstall("acc_1", "owner", "newmod", "proj", "v", sha, "fp");
        run(s, install, new ModrinthFileFetcher(url -> bytes), versionJson(sha, "watchtower-evil-2.0.jar"));
        assertFailed(install, "not_allowed");
        assertFalse(Files.exists(s.resolve("mods").resolve("watchtower-evil-2.0.jar")), "nothing was written");
    }

    @Test
    void resultRowCarriesRoleAndIpOfTheStartRow() throws Exception {
        byte[] bytes = ModMutateRunnerTest.modJar("foo");
        String sha = sha512Hex(bytes);
        Path s = server("origin");
        Files.writeString(s.resolve("mods").resolve("foo-1.0.jar"), "old");
        ModMutateJob job = ModMutateJob.newSwap("acc_1", "owner", "foo", "foo-1.0.jar", "proj", "v", sha, "fp");
        run(s, job, new ModrinthFileFetcher(url -> bytes), versionJson(sha, "foo-2.0.jar"));
        AuditEvent start = rows("mod_start_test").get(0);
        AuditEvent done = resultRow(job, "mod_change_done");
        assertEquals("127.0.0.1", start.ip());
        assertEquals(start.role(), done.role());
        assertEquals(start.ip(), done.ip());
        assertEquals(start.actorId(), done.actorId());
        assertTrue(done.role() != null && !done.role().isBlank(), "role is filled");
    }

    @Test
    void resultDetailNeverCarriesAFullPath() throws Exception {
        Path s = server("paths");
        ModMutateJob job = ModMutateJob.newSwap("acc_1", "owner", "foo", "foo-1.0.jar", "proj", "v", "sha", "fp");
        ModMutateHttp.auditStart("mod_start_test", OWNER, job, "127.0.0.1");
        job.state = ModMutateJob.STATE_FAILED;
        job.error_code = "io_error";
        job.error = "C:\\srv\\mc\\mods\\foo-1.0.jar: Access is denied; also /home/mc/srv/mods/foo-1.0.jar";
        ModMutateRunner.auditResult(job);
        String detail = resultRow(job, "mod_change_failed").detail();
        assertTrue(detail.contains("io_error"), detail);
        assertTrue(detail.contains("foo-1.0.jar"), detail);
        assertFalse(detail.contains("C:"), detail);
        assertFalse(detail.contains("srv"), detail);
        assertFalse(detail.contains("/home"), detail);
    }

    @Test
    void unfinishedResultUsesRulebookWords() throws Exception {
        ModMutateJob job = ModMutateJob.newQuarantine("acc_1", "owner", "foo", "foo-1.0.jar");
        ModMutateHttp.auditStart("mod_start_test", OWNER, job, "127.0.0.1");
        job.state = ModMutateJob.STATE_FAILED;
        ModMutateRunner.auditResult(job);
        String word = RulebookText.say("text.mods.mutation.audit_unfinished", RulebookText.values());
        assertTrue(!word.startsWith("text."), "the key exists in rulebook/text");
        assertTrue(resultRow(job, "mod_change_failed").detail().contains(word));
    }
}
