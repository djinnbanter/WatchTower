package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.rulebook.LoadedSources;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/**
 * R15 T9 (ruling D13, the T8 carry and ruling D17): the rule id migration is one shared method in
 * {@link WatchtowerStorage}, it counts official renames only while official rules are on, and a boot first puts
 * back the rulebook folders a crash left half moved.
 */
class MigrationOnReloadTest {

    private static final String FILE = "crash-2026-10-20_12.00.00-server.txt";
    private static final String OLD = "create-contraption-npe";
    private static final String NEW = "crash.create.contraption-null-axis";

    /** D31: a day before the built-in book's aliases expire (2026.11.25 + 180 days = 2027-05-24). */
    private static final java.time.Clock CLOCK =
            java.time.Clock.fixed(java.time.Instant.parse("2026-11-12T12:00:00Z"), java.time.ZoneOffset.UTC);

    @TempDir
    Path server;

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
    }

    private void writeState(String json) throws Exception {
        Path p = WatchtowerFiles.state(server);
        Files.createDirectories(p.getParent());
        StateFile.write(p, JsonParser.parseString(json).getAsJsonObject());
    }

    private String ackedRuleId() throws Exception {
        return StateFile.load(WatchtowerFiles.state(server)).getAsJsonObject("acknowledged_crashes")
                .getAsJsonObject(FILE).get("rule_id").getAsString();
    }

    private void writeAck(String ruleId) throws Exception {
        writeState("{\"acknowledged_crashes\":{\"" + FILE
                + "\":{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\",\"rule_id\":\"" + ruleId + "\"}}}");
    }

    private LoadedSources builtinSources() throws Exception {
        try (InputStream in = RulebookService.builtinResourceStream()) {
            return RulebookSources.load(server, in, null);
        }
    }

    @Test
    void runsOnce() throws Exception {
        writeAck(OLD);
        WatchtowerStorage.migrateRuleIds(server, builtinSources(), LoggerFactory.getLogger("test"), CLOCK);
        assertEquals(NEW, ackedRuleId(), "the shared method renames the old id");
        String afterFirst = Files.readString(WatchtowerFiles.state(server));
        WatchtowerStorage.migrateRuleIds(server, builtinSources(), LoggerFactory.getLogger("test"), CLOCK);
        assertEquals(afterFirst, Files.readString(WatchtowerFiles.state(server)),
                "a second run finds the pair marked done and writes nothing");
    }

    /** D14, D31: on the day the built-in book's aliases expire, its old ids stay as they are in saved history. */
    @Test
    void aliasPastExpiryIsNotApplied() throws Exception {
        writeAck(OLD);
        // The first day the aliases are gone: the book's version date plus its alias_keep_days. Read from the
        // book, so a new book version moves the day with it.
        var book = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook();
        java.time.LocalDate version = java.time.LocalDate.parse(book.version().strip().replace('.', '-'));
        long keep = ((Number) book.limits().get(dev.mcstatus.watchtower.core.rulebook.RuleIdMigration.ALIAS_KEEP_DAYS))
                .longValue();
        java.time.Clock expired = java.time.Clock.fixed(
                version.plusDays(keep).atStartOfDay(java.time.ZoneOffset.UTC).toInstant(), java.time.ZoneOffset.UTC);
        WatchtowerStorage.migrateRuleIds(server, builtinSources(), LoggerFactory.getLogger("test"), expired);
        assertEquals(OLD, ackedRuleId(), "an expired alias does not rename");
        assertFalse(StateFile.load(WatchtowerFiles.state(server)).has("rulebook_migrations"),
                "no pair is marked done");
    }

    private static final String OFFICIAL_OLD = "test.t9.old-name";
    private static final String OFFICIAL_NEW = "issue.lag.t9-new-name";

    /** An official copy whose one rule renames {@link #OFFICIAL_OLD}, in the bundle shape the loader reads. */
    private void writeOfficialCopy() throws Exception {
        JsonObject rule = JsonParser.parseString("""
                {"id":"%s","shows_on":"issues",
                 "applies_to":{"minecraft":["all versions"],"loader":["all loaders"]},
                 "priority":50,"when":{"fact":"mc.tps.overworld.mspt","above":50},
                 "result":{"severity":"warning"},"text":{"summary":"Tick lag detected"},"replaces":"%s"}
                """.formatted(OFFICIAL_NEW, OFFICIAL_OLD)).getAsJsonObject();
        JsonObject entry = new JsonObject();
        entry.addProperty("file", "rules/issue/lag/t9-new-name.yaml");
        entry.add("rule", rule);
        JsonArray rules = new JsonArray();
        rules.add(entry);
        JsonObject root = new JsonObject();
        root.addProperty("id", "test");
        root.addProperty("version", "1");
        root.addProperty("format", 1);
        root.add("limits", new JsonObject());
        root.add("lists", new JsonObject());
        root.add("text", new JsonObject());
        root.add("facts", new JsonArray());
        root.add("rules", rules);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(root.toString().getBytes(StandardCharsets.UTF_8));
        }
        Path p = WatchtowerFiles.rulebookCurrent(server).resolve("rulebook.json.gz");
        Files.createDirectories(p.getParent());
        Files.write(p, out.toByteArray());
    }

    /** T8 carry: with official rules off (no RULEBOOK_SOURCE), an official rename never touches saved history. */
    @Test
    void officialOffDoesNotRenameAtBoot() throws Exception {
        writeOfficialCopy();
        writeAck(OFFICIAL_OLD);
        WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"), CLOCK);
        assertEquals(OFFICIAL_OLD, ackedRuleId());
    }

    private static void pair(Path dir, String tag) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("rulebook.json.gz"), "gz-" + tag);
        Files.writeString(dir.resolve("rulebook.json.gz.sig"), "sig-" + tag);
    }

    /** D17: an install that stopped after current/ went to previous/ is put back before the rulebook loads. */
    @Test
    void halfMovedInstallIsRecoveredAtBoot() throws Exception {
        Path root = WatchtowerFiles.rulebookDir(server);
        // The install moved previous/ aside, then current/ to previous/, and stopped before incoming/ moved in.
        pair(WatchtowerFiles.rulebookPrevious(server), "was-current");
        pair(root.resolve("previous.old"), "was-previous");
        pair(WatchtowerFiles.rulebookIncoming(server), "new");
        WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"), CLOCK);
        Path cur = WatchtowerFiles.rulebookCurrent(server);
        assertTrue(Files.isRegularFile(cur.resolve("rulebook.json.gz")), "current/ is back");
        assertArrayEquals("gz-was-current".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(cur.resolve("rulebook.json.gz")));
        assertEquals("gz-was-previous",
                Files.readString(WatchtowerFiles.rulebookPrevious(server).resolve("rulebook.json.gz")));
        assertFalse(Files.exists(root.resolve("previous.old")), "the aside folder is cleared");
    }

    // ------------------------------------------------------------------ reload (ruling D13, D21)

    private static final String RELOAD_OLD = "test.t9.reload-old";
    private static final String RELOAD_NEW = "issue.lag.t9-reload-new";

    private static byte[] builtinBytes() throws Exception {
        try (InputStream in = RulebookService.builtinResourceStream()) {
            return in.readAllBytes();
        }
    }

    /** The built-in bundle plus one rule that renames {@link #RELOAD_OLD}: a book that changed under a reload. */
    private static byte[] builtinWithRename() throws Exception {
        JsonObject root;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(builtinBytes()))) {
            root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
        JsonObject rule = JsonParser.parseString("""
                {"id":"%s","shows_on":"issues",
                 "applies_to":{"minecraft":["all versions"],"loader":["all loaders"]},
                 "priority":50,"when":{"fact":"mc.tps.overworld.mspt","above":50},
                 "result":{"severity":"warning"},"text":{"summary":"Tick lag detected"},"replaces":"%s"}
                """.formatted(RELOAD_NEW, RELOAD_OLD)).getAsJsonObject();
        JsonObject entry = new JsonObject();
        entry.addProperty("file", "rules/issue/lag/t9-reload-new.yaml");
        entry.add("rule", rule);
        root.getAsJsonArray("rules").add(entry);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(root.toString().getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    private RulebookService bootWith(AtomicReference<byte[]> bundle) {
        return WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"),
                () -> new ByteArrayInputStream(bundle.get()), CLOCK);
    }

    private void reload(RulebookService s, AtomicReference<byte[]> bundle) {
        dev.mcstatus.watchtower.core.update.RulebookUpdate.reload(
                new dev.mcstatus.watchtower.core.update.RulebookUpdate.Handles(server, s,
                        new dev.mcstatus.watchtower.core.report.InMemoryStateStore(),
                        new dev.mcstatus.watchtower.core.ops.InMemoryOpsStore(),
                        () -> new ByteArrayInputStream(bundle.get()), List.of(), "test"));
    }

    /** D13: a reload that brings a new rename moves saved history at once, not at the next start. */
    @Test
    void migrationRunsOnReload() throws Exception {
        AtomicReference<byte[]> bundle = new AtomicReference<>(builtinBytes());
        RulebookService s = bootWith(bundle);
        writeAck(RELOAD_OLD);
        bundle.set(builtinWithRename());
        reload(s, bundle);
        RulebookRuntime.awaitMigrationsForTest();
        assertTrue(s.current().rules().stream().anyMatch(r -> r.id().equals(RELOAD_NEW)), "the new book is live");
        assertEquals(RELOAD_NEW, ackedRuleId(), "the reload renamed the old id in saved history");
        String afterFirst = Files.readString(WatchtowerFiles.state(server));
        reload(s, bundle);
        RulebookRuntime.awaitMigrationsForTest();
        assertEquals(afterFirst, Files.readString(WatchtowerFiles.state(server)),
                "a second reload finds the pair marked done and writes nothing");
    }

    /** D21: a conf-only change keeps the book, so the migration does not run and nothing is read or written. */
    @Test
    void confOnlyChangeDoesNotMigrate() throws Exception {
        AtomicReference<byte[]> bundle = new AtomicReference<>(builtinBytes());
        RulebookService s = bootWith(bundle);
        writeAck(RELOAD_OLD);
        bundle.set(builtinWithRename());
        s.useConf(dev.mcstatus.watchtower.core.config.WatchtowerConf.empty());
        RulebookRuntime.awaitMigrationsForTest();
        assertEquals(RELOAD_OLD, ackedRuleId(), "no book change, no migration");
    }

    /** D21: the conf link's crossed-band warning still fires once the runtime owns the service's listener. */
    @Test
    void crossedBandWarningStillFiresAfterInstall() throws Exception {
        RulebookService service = RulebookService.builtin();
        RulebookRuntime.install(service, List.of(), b -> List.of());
        List<String> warns = new ArrayList<>();
        org.slf4j.Logger log = (org.slf4j.Logger) java.lang.reflect.Proxy.newProxyInstance(
                org.slf4j.Logger.class.getClassLoader(), new Class<?>[] {org.slf4j.Logger.class}, (p, m, a) -> {
                    if (m.getName().equals("warn") && a != null && a.length == 1 && a[0] instanceof String w) {
                        warns.add(w);
                    }
                    return null;
                });
        RulebookConfLink.wire(service, new WatchtowerConfStore(server.resolve("watchtower.conf"),
                java.time.Clock.systemUTC()), log);
        var cur = service.current();
        var limits = new java.util.LinkedHashMap<>(cur.limits());
        limits.put("limit.band.disk_pct.warn", 90L);
        var defs = new java.util.LinkedHashMap<>(cur.limitDefs());
        defs.put("limit.band.disk_pct.warn", dev.mcstatus.watchtower.core.rulebook.LimitDef.plain(90));
        service.swap(new dev.mcstatus.watchtower.core.rulebook.Rulebook(cur.id(), cur.version(), cur.rules(), limits,
                cur.lists(), cur.text(), cur.factsRead(), "", "", defs, null, null, null));
        assertEquals(1, warns.size(), "the crossed-band warning fires once");
    }

    /**
     * D24: the rule switch route swaps while it holds the state lock. A sequenced ops save in flight holds the ops
     * lock and waits for the state lock. The reload migration must not run inline there (state, then ops), or the
     * two wait on each other for ever.
     */
    @Test
    @org.junit.jupiter.api.Timeout(30)
    void switchUnderStateLockDuringOpsSaveDoesNotDeadlock() throws Exception {
        AtomicReference<byte[]> bundle = new AtomicReference<>(builtinBytes());
        RulebookService s = bootWith(bundle);
        writeAck(RELOAD_OLD);
        bundle.set(builtinWithRename());
        Path statePath = WatchtowerFiles.state(server);
        java.util.concurrent.CountDownLatch opsInFlight = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch switchHoldsState = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Throwable> failed = new AtomicReference<>();

        Thread opsSave = new Thread(() -> {
            try {
                dev.mcstatus.watchtower.core.ops.OpsStores.forServer(server).save(save -> {
                    opsInFlight.countDown();
                    try {
                        switchHoldsState.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    save.bumpSeq();
                });
            } catch (Throwable e) {
                failed.set(e);
            }
        }, "t9-ops-save");
        Thread ruleSwitch = new Thread(() -> {
            try {
                synchronized (dev.mcstatus.watchtower.core.util.WatchtowerPathLocks.lockFor(statePath)) {
                    switchHoldsState.countDown();
                    opsInFlight.await();
                    LoadedSources loaded;
                    try (InputStream in = new ByteArrayInputStream(bundle.get())) {
                        loaded = RulebookSources.load(server, in, null);
                    }
                    s.swap(RulebookSources.mergeWith(loaded, null,
                            dev.mcstatus.watchtower.core.report.StateStores.at(statePath), null));
                }
            } catch (Throwable e) {
                failed.set(e);
            }
        }, "t9-rule-switch");
        opsSave.setDaemon(true);
        ruleSwitch.setDaemon(true);
        opsSave.start();
        ruleSwitch.start();
        opsSave.join(10_000);
        ruleSwitch.join(10_000);
        assertFalse(opsSave.isAlive() || ruleSwitch.isAlive(), "the switch and the ops save deadlocked");
        assertEquals(null, failed.get());
        RulebookRuntime.awaitMigrationsForTest();
        assertEquals(RELOAD_NEW, ackedRuleId(), "the migration still ran, after the switch let go of the lock");
    }

    // ------------------------------------------------------------------ close (round 5)

    private static Path nativeDir() {
        return Path.of(System.getProperty("watchtower.test.nativeDir"));
    }

    private static dev.mcstatus.watchtower.core.storage.SqliteDriverLoader.ResourceSource realSource() throws Exception {
        byte[] jar = SqliteJarBytes.get();
        StringBuilder hex = new StringBuilder();
        for (byte b : java.security.MessageDigest.getInstance("SHA-256").digest(jar)) {
            hex.append(String.format("%02x", b));
        }
        byte[] props = ("version=3.46.1.3\nsha256=" + hex + "\n").getBytes(StandardCharsets.UTF_8);
        return name -> {
            if (dev.mcstatus.watchtower.core.storage.SqliteDriverLoader.BIN_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(jar);
            }
            if (dev.mcstatus.watchtower.core.storage.SqliteDriverLoader.PROPERTIES_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(props);
            }
            return null;
        };
    }

    private void swapToRenamingBook(RulebookService s, AtomicReference<byte[]> bundle) throws Exception {
        bundle.set(builtinWithRename());
        LoadedSources loaded;
        try (InputStream in = new ByteArrayInputStream(bundle.get())) {
            loaded = RulebookSources.load(server, in, null);
        }
        s.swap(RulebookSources.mergeWith(loaded, null,
                dev.mcstatus.watchtower.core.report.StateStores.at(WatchtowerFiles.state(server)), null));
    }

    /**
     * Holds the migration thread, queues a reload migration behind the hold, starts the close and lets the hold
     * go once the close has begun. Returns when the close is done.
     */
    private void closeWithAQueuedMigration(RulebookService s, AtomicReference<byte[]> bundle) throws Exception {
        java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
        RulebookRuntime.queueForTest(() -> {
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        swapToRenamingBook(s, bundle);
        Thread closer = new Thread(WatchtowerStorage::close, "t9-close");
        closer.setDaemon(true);
        closer.start();
        long until = System.nanoTime() + 5_000_000_000L;
        while (closer.isAlive() && !RulebookRuntime.closingForTest() && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        gate.countDown();
        closer.join(15_000);
        assertFalse(closer.isAlive(), "close finished");
        RulebookRuntime.awaitMigrationsForTest();
    }

    /** Round 5: a migration still queued when the storage closes is skipped (JSON engine). */
    @Test
    @org.junit.jupiter.api.Timeout(60)
    void queuedMigrationAfterCloseWritesNothing() throws Exception {
        AtomicReference<byte[]> bundle = new AtomicReference<>(builtinBytes());
        RulebookService s = bootWith(bundle);
        writeAck(RELOAD_OLD);
        closeWithAQueuedMigration(s, bundle);
        assertEquals(RELOAD_OLD, ackedRuleId(), "the late migration did not write");
    }

    /** Round 5: the same on SQLite, and no state or ops JSON file appears beside the database. */
    @Test
    @org.junit.jupiter.api.Timeout(60)
    void queuedMigrationAfterCloseWritesNothingOnSqlite() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "STORAGE_ENGINE=sqlite\n");
        Path statePath = WatchtowerFiles.state(server);
        try {
            WatchtowerStorage.open(server, nativeDir(), realSource(), LoggerFactory.getLogger("test"));
            assertTrue(dev.mcstatus.watchtower.core.report.StateStores.at(statePath)
                    instanceof dev.mcstatus.watchtower.core.report.SqliteStateStore);
            AtomicReference<byte[]> bundle = new AtomicReference<>(builtinBytes());
            RulebookService s = bootWith(bundle);
            dev.mcstatus.watchtower.core.report.StateStores.at(statePath).write(JsonParser.parseString(
                    "{\"acknowledged_crashes\":{\"" + FILE + "\":{\"ackedAt\":\"2026-10-20T13:00:00+00:00\","
                            + "\"by\":\"wtadmin\",\"rule_id\":\"" + RELOAD_OLD + "\"}}}").getAsJsonObject());
            closeWithAQueuedMigration(s, bundle);
            assertEquals(RELOAD_OLD, dev.mcstatus.watchtower.core.report.StateStores.at(statePath).read()
                    .getAsJsonObject("acknowledged_crashes").getAsJsonObject(FILE).get("rule_id").getAsString());
            assertFalse(Files.exists(statePath), "no state JSON beside the database");
            assertFalse(Files.exists(WatchtowerFiles.opsCache(server)), "no ops JSON beside the database");
        } finally {
            WatchtowerStorage.close();
            WatchtowerStorage.forgetBindingsForTest();
            dev.mcstatus.watchtower.core.ops.OpsStores.unbindServer(server);
            dev.mcstatus.watchtower.core.report.StateStores.unbind(statePath);
            WatchtowerStorage.resetHealthForTest();
        }
    }

    /** Round 5: close waits for a migration only a few seconds, then goes on. */
    @Test
    @org.junit.jupiter.api.Timeout(60)
    void closeDoesNotHangOnASlowMigration() throws Exception {
        AtomicReference<byte[]> bundle = new AtomicReference<>(builtinBytes());
        bootWith(bundle);
        java.util.concurrent.CountDownLatch never = new java.util.concurrent.CountDownLatch(1);
        RulebookRuntime.queueForTest(() -> {
            try {
                never.await(40, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        long start = System.nanoTime();
        Thread closer = new Thread(WatchtowerStorage::close, "t9-close-slow");
        closer.setDaemon(true);
        closer.start();
        closer.join(20_000);
        long ms = (System.nanoTime() - start) / 1_000_000;
        never.countDown();
        assertFalse(closer.isAlive(), "close returned");
        assertTrue(ms < 15_000, "close took " + ms + " ms");
    }
}
