package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.config.ConfKey;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.rulebook.IssueIdMigration;
import dev.mcstatus.watchtower.core.rulebook.IssueKeyMigration;
import dev.mcstatus.watchtower.core.rulebook.LoadedSources;
import dev.mcstatus.watchtower.core.rulebook.MigrationReport;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.audit.InMemoryAuditStore;
import dev.mcstatus.watchtower.core.audit.SqliteAuditStore;
import dev.mcstatus.watchtower.core.collect.InMemorySnapshotStore;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.collect.SqliteSnapshotStore;
import dev.mcstatus.watchtower.core.incident.InMemoryIncidentStore;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.incident.SqliteIncidentStore;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
import dev.mcstatus.watchtower.core.report.InMemoryReportStore;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.SqliteReportStore;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.storage.JavaFeature;
import dev.mcstatus.watchtower.core.storage.SqliteBackup;
import dev.mcstatus.watchtower.core.storage.StorageFacts;
import dev.mcstatus.watchtower.core.storage.StoragePending;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.SqliteEngine;
import dev.mcstatus.watchtower.core.storage.SqliteNativeDir;
import dev.mcstatus.watchtower.core.storage.SqliteOpenRequest;
import dev.mcstatus.watchtower.core.storage.SqliteStartException;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageEngineKind;
import dev.mcstatus.watchtower.core.storage.ServerThreadSaves;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.storage.StorageExport;
import dev.mcstatus.watchtower.core.storage.StorageFilesystemCheck;
import dev.mcstatus.watchtower.core.storage.StorageImport;
import dev.mcstatus.watchtower.core.storage.StorageMoveException;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import dev.mcstatus.watchtower.core.storage.StorageOpenResult;
import dev.mcstatus.watchtower.core.storage.StorageOpenSentences;
import dev.mcstatus.watchtower.core.storage.StorageSources;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Holds the SQLite engine for the running server, plus the six stores bound to it. The conf is read
 * first and the default engine ({@code json}) returns before any SQLite class is touched. The
 * bootstrap is the only caller.
 */
public final class WatchtowerStorage {

    /** Name of the threads the handle's factory makes (D20); the core default names them {@code watchtower-storage-N}. */
    static final String HANDLE_THREAD_NAME = "watchtower-storage-db";

    /** The plain factory every handle made here holds (D12): daemon platform threads from {@code JobExecutorFactory.real()}. */
    private static final java.util.concurrent.ThreadFactory HANDLE_THREADS =
            body -> JobExecutorFactory.real().newThread(HANDLE_THREAD_NAME, body).thread();

    /**
     * The one place this class makes (or finds) the storage handle for a world (D20). Every path goes through it:
     * normal open, rebind to memory and the boot entry into degraded mode. The first call for a directory makes the
     * handle with {@link #HANDLE_THREADS}; later calls return that handle, so the factory cannot be lost to a call
     * that did not pass one.
     */
    private static StorageHandle openHandle(Path serverDir) {
        return StorageHandles.of(serverDir, HANDLE_THREADS);
    }

    /**
     * The storage handle for a world, made here with {@link #HANDLE_THREADS} if it does not exist yet (D20, D27).
     * {@code ServerContext.storage()} answers with this. After a close and before a new open it answers with the
     * closed handle, which refuses every call, and never makes a fresh JSON handle (D33).
     */
    public static StorageHandle handle(Path serverDir) {
        if (StorageHandles.find(serverDir).isEmpty()) {
            java.util.Optional<StorageHandle> closed = StorageHandles.closed(serverDir);
            if (closed.isPresent()) {
                return closed.get();
            }
        }
        return openHandle(serverDir);
    }

    /** Issues copy (sprint 29a). The reason is one plain sentence that ends in a full stop. */
    static final String IMPORT_FAILED_COPY = "WatchTower could not move its records into the database, so it is"
            + " still using JSON files. Nothing was lost. %s";
    static final String EXPORT_FAILED_COPY = "WatchTower could not copy its records back to JSON files, so it is"
            + " still using the database. Nothing was lost. %s";
    static final String FOREIGN_DB_COPY = "WatchTower found a database it did not make, so it used that database"
            + " and did not copy the JSON files into it. The JSON files are still in the watchtower folder.";

    static final String FALLBACK = " WatchTower is using the JSON files.";

    /** Test seam: free bytes on the watchtower disk. Null in production. */
    static volatile LongSupplier freeBytesForTest;

    /** Test seam: runs after each source is copied, so a test can stop the import part way. Null in production. */
    static volatile Consumer<StorageSources.Source> importStopForTest;

    /** Test seam: runs after each source is written by the export, so a test can fail it part way. Null in production. */
    static volatile Consumer<StorageSources.Source> exportStopForTest;

    /**
     * Test seam for "has the driver loaded yet". Null means ask the real loader. The default stays null
     * so the JSON path never names a storage class.
     */
    static volatile BooleanSupplier driverLoaded;

    /** Test seam: runs right after the ops store is bound, so a test can fail the open at that point. */
    static volatile Runnable afterOpsBind;

    /** Test seam: runs right after the five record stores are bound. */
    static volatile Runnable afterRecordBind;

    /** Test seam: runs where the backup set-up starts, after the stores are bound, so a test can fail it. */
    static volatile Runnable beforeBackupStart;

    /** Test seam: replaces {@code SqliteEngine.open} so a test can return any open outcome. Null in production. */
    static volatile Function<SqliteOpenRequest, StorageOpenResult> engineOpenForTest;

    /**
     * Test seam: runs with a store's name ("the ops data", "state", ...) just before the degraded switch copies
     * that store into memory, so a test can make one copy fail. Null in production.
     */
    static volatile java.util.function.Consumer<String> beforeCopyForTest;

    /** Test seams: when the daily backup thread first checks, and how often after. */
    static volatile long backupInitialDelayMs = SqliteBackup.INITIAL_DELAY_MS;
    static volatile long backupPeriodMs = SqliteBackup.PERIOD_MS;

    private static final String SAVES_NOTHING = " WatchTower is still watching, but nothing new is saved";
    private static final String RECOVER = " To recover, set STORAGE_RECOVERY in watchtower.conf to restore, new or json,"
            + " then restart.";

    /** The logger the last open was given, for the runtime switch line. */
    private static volatile Logger openLog;
    private static final Object SWITCH_LOCK = new Object();

    private static volatile SqliteEngine engine;
    private static volatile SqliteOpsStore ops;
    private static volatile Stores stores;
    /** The server whose paths the last successful open bound; close() leaves them bound on purpose. */
    private static volatile Path boundServerDir;
    /** The server the last open was given, even when it ended on JSON. {@link #pending()} reads its conf. */
    private static volatile Path confServerDir;

    private WatchtowerStorage() {
    }

    /**
     * Keeps an absolute path out of text a viewer can read: the watchtower folder becomes {@code watchtower/}, any
     * other path under the server folder loses the server folder, and the bare server folder reads "the server folder".
     */
    static String hidePaths(Path serverDir, String text) {
        if (text == null || serverDir == null) {
            return text;
        }
        String out = text;
        Path server = serverDir.toAbsolutePath().normalize();
        String root = WatchtowerFiles.root(server).toString();
        for (String sep : new String[] {java.io.File.separator, "/"}) {
            out = out.replace(root + sep, "watchtower/");
        }
        out = out.replace(root, "watchtower");
        for (String sep : new String[] {java.io.File.separator, "/"}) {
            out = out.replace(server + sep, "");
        }
        return out.replace(server.toString(), "the server folder");
    }

    /** One plain sentence for why the database cannot run, with server paths hidden. */
    static String reasonFor(Path serverDir, SqliteStartException.Reason why, String message) {
        return reasonFor(serverDir, why, message, -1L);
    }

    /** As above; {@code holderPid} names the process holding the database lock, or is -1 when unknown (D-70). */
    static String reasonFor(Path serverDir, SqliteStartException.Reason why, String message, long holderPid) {
        return hidePaths(serverDir, SqlitePath.reasonSentence(why, message, holderPid));
    }

    static void resetAvailabilityForTest() {
        Path dir = confServerDir;
        if (dir != null) {
            openHandle(dir).facts().clearAvailability();
        }
    }

    public static void open(Path serverDir, SqliteDriverLoader.ResourceSource source, Logger log) {
        open(serverDir, null, source, log);
    }

    static void open(Path serverDir, Path nativeDirOverride, SqliteDriverLoader.ResourceSource source, Logger log) {
        try {
            openInner(serverDir, nativeDirOverride, source, log);
        } finally {
            settleEngineKind(serverDir);
        }
    }

    /**
     * Sets the handle's engine kind from where the open ended up, on every route out of it (D29): MEMORY when the
     * world is degraded (refused, damaged, locked, newer database, failed open), SQLITE when the engine is open,
     * JSON otherwise. Set on purpose, so JSON is a choice and not only the handle's default.
     */
    private static void settleEngineKind(Path serverDir) {
        try {
            StorageHandle.Engine kind = degraded() ? StorageHandle.Engine.MEMORY
                    : engine != null ? StorageHandle.Engine.SQLITE : StorageHandle.Engine.JSON;
            openHandle(serverDir).engine(kind, engine);
        } catch (RuntimeException ignored) {
            // the kind is a label; a failure to set it must not stop a boot
        }
    }

    private static void openInner(Path serverDir, Path nativeDirOverride, SqliteDriverLoader.ResourceSource source,
            Logger log) {
        try {
            close();
            StorageNotices.clear();
            confServerDir = serverDir;
            openLog = log;
            // An earlier open bound stores that close() just shut. Unbinding only then keeps the
            // handed-out marks of callers that asked before this open, so the bind can report them.
            Path earlier = boundServerDir;
            if (earlier != null) {
                unbindAll(earlier);
            }
            // After the unbind: it closes the handle of the same world, and this open keeps the next one. A new
            // open starts with a clean health record and facts, and a way to answer "can the database run here".
            StorageHandle opening = openHandle(serverDir);
            opening.resetHealth();
            opening.facts().lastExport(null);
            opening.facts().probe(given -> SqlitePath.probe(serverDir, source, nativeDirOverride, given));
            WatchtowerConf confNow;
            Map<String, String> conf;
            try {
                WatchtowerConfStore.forServerDir(serverDir).requireDecodable();
                confNow = WatchtowerConfStore.forServerDir(serverDir).currentFresh();
                conf = confNow.present();
            } catch (IOException | RuntimeException e) {
                log.warn("Could not read watchtower.conf for the storage setting." + FALLBACK);
                return;
            }
            String raw = conf.get(ConfKeys.STORAGE_ENGINE.name());
            if (!StorageEngineKind.isRecognised(raw)) {
                log.warn("STORAGE_ENGINE={} is not recognised." + FALLBACK, raw);
                return;
            }
            if (raw == null || raw.isBlank()) {
                // no choice saved yet: old JSON records keep JSON (written once), anything else gets SQLite
                if (StorageEngineKind.forServer(raw, serverDir) == StorageEngineKind.JSON) {
                    try {
                        WatchtowerConfStore.forServerDir(serverDir)
                                .write(WatchtowerConfStore.pairs(ConfKeys.STORAGE_ENGINE, "json"));
                        log.info("WatchTower found older JSON records and kept them. Storage stays on JSON files until you move to the database in Settings.");
                    } catch (IOException | RuntimeException e) {
                        log.warn("Could not save the storage choice in watchtower.conf: {}. WatchTower keeps the JSON files for now.",
                                e.getMessage());
                    }
                    conf = new java.util.HashMap<>(conf);
                    conf.put(ConfKeys.STORAGE_ENGINE.name(), "json");
                    raw = "json";
                } else {
                    conf = new java.util.HashMap<>(conf);
                    conf.put(ConfKeys.STORAGE_ENGINE.name(), "sqlite");
                    raw = "sqlite";
                }
            }
            if (StorageEngineKind.parse(raw) != StorageEngineKind.SQLITE) {
                if (!StoragePending.isPending(conf, ConfKeys.STORAGE_EXPORT)) {
                    return;
                }
                if (SqlitePath.export(serverDir, nativeDirOverride, source, log, confNow)) {
                    return;
                }
                // the export did not go through: the conf is back on SQLite and the normal open follows
                conf = new java.util.HashMap<>(conf);
                conf.put(ConfKeys.STORAGE_ENGINE.name(), "sqlite");
                conf.put(ConfKeys.STORAGE_EXPORT.name(), "");
            }
            StorageRecovery.Outcome recovery;
            try {
                recovery = StorageRecovery.apply(serverDir, conf, log);
            } catch (IOException | RuntimeException e) {
                // a half-done recovery is not an open failure: no JSON fallback, the key stays for the next boot
                enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                        ConfKeys.STORAGE_RECOVERY.name() + "=" + String.valueOf(conf.get(ConfKeys.STORAGE_RECOVERY.name())).strip()
                                + " could not be finished (" + StorageHealth.describe(e) + ")."
                                + SAVES_NOTHING + ". Fix the problem in the server log, then restart.",
                        null);
                return;
            }
            if (recovery.action() == StorageRecovery.Action.JSON) {
                // back on the JSON files: the row goes to the JSON audit log, and no SQLite class loads
                recovery.auditText().ifPresent(text -> appendRecoveryAudit(log, serverDir, text));
                return;
            }
            Optional<StorageQuarantine.Pending> pending = StorageQuarantine.pending(serverDir);
            boolean noBackup = recovery.action() == StorageRecovery.Action.RESTORE_NO_BACKUP;
            if (noBackup && pending.isEmpty()) {
                // key stays set; the 4.10 no-backup line is the one log line
                enterDegraded(serverDir, StorageHealth.Cause.DAMAGED, Instant.now(), StorageRecovery.NO_BACKUP_LINE, null);
                return;
            }
            if (pending.isPresent()) {
                if (noBackup) {
                    log.warn(StorageRecovery.NO_BACKUP_LINE);
                }
                // a damaged file still waits for a recovery action: no new database until then
                enterDegraded(serverDir, StorageHealth.Cause.DAMAGED, pending.get().since(),
                        "A damaged WatchTower database is waiting in watchtower/" + StorageQuarantine.DIR + "/"
                                + pending.get().folder().getFileName() + "." + SAVES_NOTHING + "." + RECOVER,
                        null);
                return;
            }
            boolean allowNetworkFs = confNow.bool(ConfKeys.STORAGE_SQLITE_ALLOW_NETWORK_FS);
            int walLimitMb = confNow.integer(ConfKeys.STORAGE_SQLITE_WAL_SIZE_LIMIT_MB);
            int writerTimeoutMs = SqliteWriter.clampSubmitTimeoutMs(
                    confNow.integer(ConfKeys.STORAGE_SQLITE_WRITER_TIMEOUT_MS));
            boolean importPending = StoragePending.isPending(conf, ConfKeys.STORAGE_IMPORT);
            int preMigrateKeep = SqlitePath.preMigrateKeep(confNow, log);
            engine = SqlitePath.open(serverDir, nativeDirOverride, source, log, allowNetworkFs, walLimitMb,
                    writerTimeoutMs, importPending, preMigrateKeep);
            // first row of whichever store is now bound: the new SQLite audit store, or memory if the open degraded
            if (engine != null || degraded()) {
                // on a JSON fallback the row is skipped: the audit log must not get a DB-owned row
                recovery.auditText().ifPresent(text -> appendRecoveryAudit(log, serverDir, text));
            }
        } catch (Throwable t) {
            engine = null;
            ops = null;
            stores = null;
            logCouldNotOpen(log, t);
        }
    }

    private static void appendRecoveryAudit(Logger log, Path serverDir, String text) {
        try {
            AuditStores.at(WatchtowerFiles.auditLog(serverDir)).append(AuditEvent.of(
                    "storage_recovery", "system", null, null, null, text, null, AuditEvent.OK));
        } catch (IOException ignored) {
            // only a store handed over to memory refuses, and a fresh lookup here never returns one
        } catch (RuntimeException stopped) {
            // an empty slot in a SQLite or memory world refuses (R65 T10); the open itself stays good
            log.warn("Could not write the storage recovery line to the audit log: {}", stopped.getMessage());
        }
    }

    /** The open engine, or null when SQLite is off or did not start. */
    public static SqliteEngine engine() {
        return engine;
    }

    /** The ops store bound to the open engine, or null on JSON. */
    public static SqliteOpsStore ops() {
        return ops;
    }

    /** The handle whose health this class reads: the bound world's, else the one the last open was given. */
    private static Optional<StorageHandle> healthHandle() {
        Path dir = boundServerDir != null ? boundServerDir : confServerDir;
        return dir == null ? Optional.empty() : StorageHandles.find(dir);
    }

    /** True while storage is degraded: stores are in memory and nothing new is saved until a restart. */
    public static boolean degraded() {
        return health().isPresent();
    }

    /** Why storage is degraded, or empty when it is not. Read from the handle, which holds the one record. */
    public static Optional<StorageHealth.Snapshot> health() {
        return healthHandle().flatMap(h -> h.health().current());
    }

    /** Tests only: forgets the degraded state, as a new open does. */
    static void resetHealthForTest() {
        healthHandle().ifPresent(StorageHandle::resetHealth);
    }

    /**
     * Builds the live rulebook and installs it in {@link RulebookRuntime}. Call it once the stores are open and
     * bound and the boot import is done, so the switches and the saved history come from the store that is
     * really in use (the JSON files or the database).
     *
     * <p>Order matters: the old rule ids in saved history are renamed first, and only then is the new book
     * swapped in, so nothing reads half-renamed history next to a book that already uses the new ids. Never
     * throws: a failure is logged and the built-in rulebook alone is installed.
     */
    public static RulebookService startRulebook(Path serverDir, Logger log) {
        return startRulebook(serverDir, log, (String) null);
    }

    /** Same, checking the official copy's WatchTower range against {@code jarVersion} (R15 D9; null skips it). */
    public static RulebookService startRulebook(Path serverDir, Logger log, String jarVersion) {
        return startRulebook(serverDir, log, RulebookService::builtinResourceStream, jarVersion);
    }

    /** Same, with the built-in bundle read from {@code bundle}: a seam for a test to make the build fail. */
    static RulebookService startRulebook(Path serverDir, Logger log, RulebookService.BundleSource bundle) {
        return startRulebook(serverDir, log, bundle, (String) null);
    }

    static RulebookService startRulebook(Path serverDir, Logger log, RulebookService.BundleSource bundle,
                                         String jarVersion) {
        return startRulebook(serverDir, log, bundle, jarVersion,
                dev.mcstatus.watchtower.core.rulebook.RulebookKeys.fromClasspath());
    }

    /** Same, on {@code clock}'s date for alias expiry (ruling D31): a seam for a test to pin the day. */
    static RulebookService startRulebook(Path serverDir, Logger log, java.time.Clock clock) {
        return startRulebook(serverDir, log, RulebookService::builtinResourceStream, clock);
    }

    /** Same, with the built-in bundle read from {@code bundle}, on {@code clock}'s date (ruling D31). */
    static RulebookService startRulebook(Path serverDir, Logger log, RulebookService.BundleSource bundle,
                                         java.time.Clock clock) {
        return startRulebook(serverDir, log, bundle, null,
                dev.mcstatus.watchtower.core.rulebook.RulebookKeys.fromClasspath(), clock);
    }

    /**
     * Same, with the public keys the official copy's signature is checked against (R15 T13, D19). Production passes
     * the jar's keys through the form above; a test passes the keys it signed its copy with.
     */
    static RulebookService startRulebook(Path serverDir, Logger log, RulebookService.BundleSource bundle,
                                         String jarVersion, List<byte[]> publicKeys) {
        return startRulebook(serverDir, log, bundle, jarVersion, publicKeys, java.time.Clock.systemUTC());
    }

    /**
     * Same, with the clock whose date decides whether a book's aliases have expired (ruling D14, D31), at boot and
     * on every later book change. Production passes {@code Clock.systemUTC()}; a test pins a fixed clock.
     */
    static RulebookService startRulebook(Path serverDir, Logger log, RulebookService.BundleSource bundle,
                                         String jarVersion, List<byte[]> publicKeys, java.time.Clock clock) {
        return RulebookRuntime.start(serverDir, log,
                new RulebookRuntime.BootOptions(bundle, jarVersion, publicKeys, clock, bootSteps(serverDir)));
    }

    /** The store lookups and carries the rulebook boot uses; each looks the store up at the moment it is called. */
    static RulebookRuntime.BootSteps bootSteps(Path serverDir) {
        return new RulebookRuntime.BootSteps() {
            @Override
            public StateStore state() {
                return StateStores.at(WatchtowerFiles.state(serverDir));
            }

            @Override
            public dev.mcstatus.watchtower.core.ops.OpsStore ops() {
                return OpsStores.forServer(serverDir);
            }

            @Override
            public WatchtowerConf conf() {
                return readConfQuietly(serverDir);
            }

            @Override
            public void carryIssues(Logger log) {
                carryIssueKeys(serverDir, log);
                carryIssueIds(serverDir, log);
            }
        };
    }

    /** Test seam: the rule id migration, which lives in {@link RulebookRuntime}. */
    static List<String> migrateRuleIds(Path serverDir, LoadedSources loaded, Logger log, java.time.Clock clock)
            throws IOException {
        return RulebookRuntime.migrateRuleIds(serverDir, loaded, log, clock, bootSteps(serverDir));
    }

    /**
     * The one-time R44 issue key carry, in its own step: the live passes use the new keys whatever book is
     * installed, so a rulebook that cannot be built must not leave the saved history on the old keys.
     */
    private static void carryIssueKeys(Path serverDir, Logger log) {
        try {
            StateStore state = StateStores.at(WatchtowerFiles.state(serverDir));
            MigrationReport keyMoves = ServerThreadSaves.call("issue key carry at boot",
                    () -> IssueKeyMigration.apply(state, OpsStores.forServer(serverDir)));
            logKeyMoves(log, keyMoves);
        } catch (IOException | RuntimeException e) {
            log.warn("Saved issue history could not be moved to the new issue keys ({}). WatchTower tries again at"
                    + " the next start.", StorageHealth.describe(e));
        }
    }

    /**
     * The one-time R11 issue id carry. It runs after the R44 key carry, so a join row is already grouped and a
     * mod id already unranked when the old ids move to the rule ids. Its own step, for the same reason.
     */
    private static void carryIssueIds(Path serverDir, Logger log) {
        try {
            StateStore state = StateStores.at(WatchtowerFiles.state(serverDir));
            MigrationReport idMoves = ServerThreadSaves.call("issue id carry at boot",
                    () -> IssueIdMigration.apply(state, OpsStores.forServer(serverDir)));
            if (idMoves.failed()) {
                log.warn("Saved issue history could not be moved to the new issue ids. Nothing was lost;"
                        + " WatchTower tries again at the next start.");
            } else if (!idMoves.pairsApplied().isEmpty()) {
                log.info("Issue ids moved in saved history: {} acknowledgements, {} mutes, {} issue history rows.",
                        idMoves.issueAcks(), idMoves.stateSuppressions(), idMoves.issuesLive());
                logConfMovedIds(serverDir, log);
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Saved issue history could not be moved to the new issue ids ({}). WatchTower tries again at"
                    + " the next start.", StorageHealth.describe(e));
        }
    }

    /**
     * Names the conf entries that still hold an issue id which moved in R11. It runs only on the boot where the
     * carry moved something, and lists key names only, never their values. The regex key is named only when the
     * regex matches the old id of at least one carried row. WatchTower still honours the old ids, and it never
     * edits watchtower.conf.
     */
    static void logConfMovedIds(Path serverDir, Logger log) {
        WatchtowerConf conf = readConfQuietly(serverDir);
        List<String> keys = new java.util.ArrayList<>();
        for (String id : conf.raw(ConfKeys.ISSUE_SUPPRESSIONS.name()).orElse("").split(",")) {
            if (!id.isBlank() && IssueIdMoves.owns(id.trim())) {
                keys.add(ConfKeys.ISSUE_SUPPRESSIONS.name());
                break;
            }
        }
        String regex = conf.string(ConfKeys.ISSUE_SUPPRESSION_REGEX);
        if (regex != null && !regex.isBlank() && regexMatchesCarriedRow(serverDir, regex)) {
            keys.add(ConfKeys.ISSUE_SUPPRESSION_REGEX.name());
        }
        if (!keys.isEmpty()) {
            log.info("Some issue ids were renamed. These watchtower.conf entries still use the old ids and keep"
                    + " working: {}.", String.join(", ", keys));
        }
    }

    private static boolean regexMatchesCarriedRow(Path serverDir, String regex) {
        try {
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(regex,
                    java.util.regex.Pattern.CASE_INSENSITIVE);
            for (IssuesLiveRecord row : IssuesLiveStore.readAll(OpsStores.forServer(serverDir).readDocument())) {
                if (!row.legacyKey().isBlank() && pattern.matcher(row.legacyKey()).find()) {
                    return true;
                }
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return false;
    }

    private static WatchtowerConf readConfQuietly(Path serverDir) {
        try {
            return WatchtowerConfStore.forServerDir(serverDir).currentFresh();
        } catch (RuntimeException e) {
            return WatchtowerConf.empty();
        }
    }

    private static void logKeyMoves(Logger log, MigrationReport r) {
        if (r.failed()) {
            log.warn("Saved join-clinic and mod issue history could not be moved to the new issue keys. Nothing"
                    + " was lost; WatchTower tries again at the next start.");
        } else if (!r.pairsApplied().isEmpty()) {
            log.info("Issue keys moved in saved history: {} acknowledgements, {} mutes, {} issue history rows.",
                    r.issueAcks(), r.stateSuppressions(), r.issuesLive());
        }
    }

    /**
     * Stores stay bound after close; waits for the writer's finish, longer if a job hangs (tidy-up). While
     * degraded the in-memory stores stay bound too, so a save that outlives the stop lands in memory and never in
     * a JSON file (spec 4.11, Ruling 44). The next {@link #open} unbinds them through {@code boundServerDir}, so a
     * second start in the same JVM still begins clean (A15).
     */
    public static void close() {
        // First, before any store stops: a reload migration still queued must never write after this (round 5).
        RulebookRuntime.stopMigrations(5_000);
        SqliteEngine held;
        Stores heldStores;
        synchronized (SWITCH_LOCK) {
            held = engine;
            heldStores = stores;
            engine = null;
            ops = null;
            stores = null;
        }
        Path stoppedDir = boundServerDir;
        if (stoppedDir != null) {
            StorageHandles.find(stoppedDir).ifPresent(StorageHandle::detachSqlite);
        }
        if (held != null) {
            try {
                SqliteWriter writer = held.writer();
                boolean clean = heldStores != null ? heldStores.stop(writer) : writer == null || writer.finish(10_000);
                if (clean && heldStores != null && heldStores.backup != null && !degraded()) {
                    heldStores.backup.cleanStopBackup();
                }
                held.releaseAfterWriter(clean);
            } catch (Throwable ignored) {
                // the engine logs its own close failures
            }
        }
    }

    /** Tests only: forgets every binding, as a new process starts. Call after {@link #close()}. */
    static void forgetBindingsForTest() {
        Path earlier = boundServerDir;
        if (earlier != null) {
            unbindAll(earlier);
        }
    }

    /**
     * The one way into degraded mode (spec 4.1). The first call sets the health state, logs {@code detail} once and
     * rebinds the six record holders to memory: copies of the open stores while an engine runs, empty stores on a
     * boot entry. Later calls do nothing. The holders stay bound until the next {@link #open}.
     */
    static void enterDegraded(StorageHealth.Cause cause, String detail) {
        enterDegraded(boundServerDir, cause, Instant.now(), detail, stores);
    }

    private static void enterDegraded(Path serverDir, StorageHealth.Cause cause, Instant since, String detail,
            Stores running) {
        synchronized (SWITCH_LOCK) {
            // The handle holds the one health record (D29). No world known yet: nothing to record on, and a
            // throwaway record still lets the first call log its line.
            Path known = serverDir != null ? serverDir : confServerDir;
            StorageHealth record = known != null ? openHandle(known).health() : new StorageHealth();
            if (!record.enter(cause, detail, since)) {
                return;
            }
            Logger log = openLog;
            if (log != null) {
                try {
                    log.warn(detail);
                } catch (Throwable ignored) {
                    // logging must not stop the switch
                }
            }
            if (serverDir == null) {
                return; // no server bound yet: nothing to rebind
            }
            if (running != null) {
                rebindToMemory(serverDir, running);
            } else {
                bindEmptyMemory(serverDir);
            }
        }
    }

    /**
     * Copies each open store to memory and rebinds its holder straight after its copy. State goes first, so the
     * ops counter, which counts through the state store, keeps counting from the copied value. Each holder has its
     * own guard: a copy that fails binds an empty memory store for that holder and logs one line, and the holders
     * after it are still switched (Ruling 45).
     */
    private static void rebindToMemory(Path serverDir, Stores running) {
        StorageHandle handle = openHandle(serverDir);
        // The live charts follow through the handle's memory observer (the live metrics service sets it when it
        // binds), so this class never names the service.
        handle.rebindToMemory(copyListener());
    }

    /** What the degraded switch hooks into: the test seam before each copy, and one WARN for a copy that failed. */
    private static StorageHandle.RebindListener copyListener() {
        return new StorageHandle.RebindListener() {
            @Override
            public void beforeCopy(String name) {
                java.util.function.Consumer<String> seam = beforeCopyForTest;
                if (seam != null) {
                    seam.accept(name);
                }
            }

            @Override
            public void copyFailed(String name, Throwable cause) {
                warnCopyFailed(name, cause);
            }
        };
    }

    private static void warnCopyFailed(String name, Throwable t) {
        Logger log = openLog;
        if (log != null) {
            try {
                log.warn("WatchTower could not copy {} into memory ({}). That part starts empty until the server"
                        + " restarts.", name, StorageHealth.describe(t));
            } catch (Throwable ignored) {
                // logging must not stop the switch
            }
        }
    }

    /** A boot entry: nothing was read from the database, so every holder starts empty in memory. */
    private static void bindEmptyMemory(Path serverDir) {
        openHandle(serverDir).bindEmptyMemory(copyListener());
        boundServerDir = serverDir;
    }

    /** The writer's failure listener: switches to memory only if {@code opened} is still the open set. */
    private static void onWriterFailure(Path serverDir, Stores opened, Throwable t) {
        synchronized (SWITCH_LOCK) {
            if (stores != opened) {
                // a failure during or after close is part of the stop, not a switch
                return;
            }
            enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                    "WatchTower stopped saving to its database (" + StorageHealth.describe(t) + ")."
                            + " It is still watching. Changes from now on are lost when the server restarts."
                            + " No JSON files are written.",
                    opened);
        }
    }

    private static void unbindAll(Path serverDir) {
        OpsStores.unbindServer(serverDir);
        StateStores.unbind(WatchtowerFiles.state(serverDir));
        AuditStores.unbind(WatchtowerFiles.auditLog(serverDir));
        IncidentStores.unbind(WatchtowerFiles.incidentsDir(serverDir));
        ReportStores.unbind(WatchtowerFiles.reportDir(serverDir));
        SnapshotStores.unbind(WatchtowerFiles.root(serverDir));
        StorageHandles.find(serverDir).ifPresent(StorageHandle::close);
        if (serverDir.equals(boundServerDir)) {
            boundServerDir = null;
        }
    }

    /** The stores opened on one writer. A field stays null when its open did not run or failed. */
    private static final class Stores {
        SqliteOpsStore ops;
        SqliteStateStore state;
        SqliteAuditStore audit;
        SqliteIncidentStore incidents;
        SqliteReportStore reports;
        SqliteSnapshotStore snapshots;
        SqliteBackup backup;

        /**
         * Closes the five in reverse open order, then the ops store, then finishes the writer. The audit store
         * only queues its last drain here, so that drain runs inside the writer's finish instead of adding its own
         * wait; its close after the finish just counts what was not saved. Returns whether the writer stopped clean.
         */
        boolean stop(SqliteWriter writer) {
            if (backup != null) {
                backup.stop();
            }
            if (snapshots != null) {
                snapshots.close();
            }
            if (reports != null) {
                reports.close();
            }
            if (incidents != null) {
                incidents.close();
            }
            if (audit != null) {
                audit.beginStop();
            }
            if (state != null) {
                state.close();
            }
            if (ops != null) {
                ops.close();
            }
            boolean clean = writer == null || writer.finish(10_000);
            if (audit != null) {
                audit.close(clean);
            }
            return clean;
        }
    }

    /** The disk type as shown in a log line; "unknown" when the system gave none. */
    static String diskTypeText(String type) {
        return type == null || type.isBlank() ? "unknown" : type;
    }

    private static void logCouldNotOpen(Logger log, Throwable t) {
        try {
            log.warn(StorageOpenSentences.openFailed(String.valueOf(t.getMessage())) + FALLBACK, t);
        } catch (Throwable ignored) {
            // logging must not break boot
        }
    }

    /** The SQLite half. Only loaded when the conf asks for SQLite. */
    private static final class SqlitePath {

        private SqlitePath() {
        }

        static SqliteEngine open(Path serverDir, Path nativeDirOverride, SqliteDriverLoader.ResourceSource source,
                Logger log, boolean allowNetworkFs, int walLimitMb, int writerTimeoutMs, boolean importPending,
                int preMigrateKeep) {
            Path root = WatchtowerFiles.root(serverDir);
            boolean dbExisted = Files.exists(WatchtowerFiles.database(serverDir));
            if (importPending && !dbExisted) {
                try {
                    StorageImport.checkDisk(serverDir, freeBytes(root, serverDir));
                } catch (StorageMoveException e) {
                    failImport(serverDir, log, null, false, e);
                    return null;
                }
            }
            BooleanSupplier loadedCheck = driverLoaded != null ? driverLoaded : SqliteDriverLoader::isLoaded;
            boolean loadedBefore = loadedCheck.getAsBoolean();
            SqliteOpenRequest request = buildRequest(serverDir, nativeDirOverride, source, allowNetworkFs, walLimitMb,
                    preMigrateKeep);
            Function<SqliteOpenRequest, StorageOpenResult> opener = engineOpenForTest;
            StorageOpenResult result = opener != null ? opener.apply(request) : SqliteEngine.open(request, HANDLE_THREADS);
            boolean ownDatabase = !dbExisted;
            // the JVM only prints its warning when the native library loads, so say so only if that happened here
            int feature = JavaFeature.current();
            boolean loadedNow = !loadedBefore && loadedCheck.getAsBoolean();
            if (feature >= 24 && (loadedNow || result.reason() == SqliteStartException.Reason.LIBRARY_BAD)) {
                log.info("Java {} prints a warning when SQLite loads. "
                        + "Start the server with --enable-native-access=ALL-UNNAMED to silence it.", feature);
            }
            if (result.unknownFsType() != null) {
                log.warn("WatchTower does not recognise this disk type ({}); continuing with SQLite.",
                        diskTypeText(result.unknownFsType()));
            }
            if (result.isOpen() && importPending) {
                try {
                    StorageImport.Plan plan = StorageImport.plan(dbExisted,
                            StorageImport.readMarks(result.engine().connection()));
                    if (plan == StorageImport.Plan.RESTART) {
                        // a half-done import of this database: start it again from nothing
                        result.engine().close();
                        StorageImport.deleteDatabaseFiles(root);
                        ownDatabase = true;
                        result = opener != null ? opener.apply(request) : SqliteEngine.open(request, HANDLE_THREADS);
                        if (!result.isOpen()) {
                            throw new StorageMoveException(openFailureReason(result), result.cause());
                        }
                        plan = StorageImport.Plan.IMPORT;
                    }
                    applyPlan(plan, result.engine(), serverDir, log);
                } catch (Exception e) { // SQLException is core's to name; any failure here keeps JSON
                    failImport(serverDir, log, result.isOpen() ? result.engine() : null, ownDatabase, e);
                    return null;
                }
            // a database that is already there and a migration-backup folder mean an earlier import got as far as
            // moving files, so an open failure goes to degraded mode (Q1) and the key stays for the next boot
            } else if (!result.isOpen() && importPending
                    && !(dbExisted && Files.isDirectory(root.resolve(".migration-backup")))
                    && result.reason() != SqliteStartException.Reason.INTEGRITY_FAILED
                    && result.reason() != SqliteStartException.Reason.ORPHAN_WAL
                    && result.reason() != SqliteStartException.Reason.CHECK_COULD_NOT_RUN) {
                failImport(serverDir, log, null, ownDatabase,
                        new StorageMoveException(openFailureReason(result), result.cause()));
                return null;
            }
            if (result.isOpen()) {
                SqliteEngine engine = result.engine();
                try {
                    StorageImport.Backfill back = StorageImport.backfillChartHistory(engine.connection(), serverDir,
                            Instant.now());
                    if (back != null && (back.livePoints() > 0 || back.rollupRows() > 0)) {
                        log.info("WatchTower brought older chart history back from the files it set aside when it moved to the database.");
                    }
                } catch (Exception e) {
                    log.warn("WatchTower could not bring older chart history back ({}). It will try again at the next start.",
                            StorageHealth.describe(e));
                }
                if (engine.quickCheckTimedOut()) {
                    // D15: the database is open and takes writes; only its health is unknown
                    // log only: Settings > Storage shows the calm line (health "unknown"), never an Issues row
                    log.warn(StorageOpenSentences.healthUnknown());
                }
                try {
                    SqliteWriter writer = new SqliteWriter(engine.connection(), engine.driver(), HANDLE_THREADS);
                    writer.setSubmitTimeoutMs(writerTimeoutMs);
                    writer.start();
                    engine.attachWriter(writer);
                    Stores opened = new Stores();
                    try {
                        // the kind says SQLITE before the first bind: a reader in the window throws, never makes JSON (R65 T10)
                        openHandle(serverDir).engine(StorageHandle.Engine.SQLITE, engine);
                        opened.ops = SqliteOpsStore.open(writer, WatchtowerFiles.state(serverDir));
                        opened.ops.setSubmitTimeoutMs(writerTimeoutMs);
                        OpsStores.bindServer(serverDir, opened.ops);
                        Runnable hook = afterOpsBind;
                        if (hook != null) {
                            hook.run();
                        }
                        opened.state = SqliteStateStore.open(writer);
                        opened.audit = SqliteAuditStore.open(writer, JobsStorageJobs.live());
                        opened.incidents = SqliteIncidentStore.open(writer);
                        opened.reports = SqliteReportStore.open(writer);
                        opened.snapshots = SqliteSnapshotStore.open(writer);
                        StateStores.bind(WatchtowerFiles.state(serverDir), opened.state);
                        AuditStores.bind(WatchtowerFiles.auditLog(serverDir), opened.audit);
                        IncidentStores.bind(WatchtowerFiles.incidentsDir(serverDir), opened.incidents);
                        ReportStores.bind(WatchtowerFiles.reportDir(serverDir), opened.reports);
                        SnapshotStores.bind(WatchtowerFiles.root(serverDir), opened.snapshots);
                        boundServerDir = serverDir;
                        Runnable recordHook = afterRecordBind;
                        if (recordHook != null) {
                            recordHook.run();
                        }
                    } catch (Throwable storeFailure) {
                        // one engine at a time: a partial SQLite set must not stay bound beside JSON adapters
                        unbindAll(serverDir);
                        try {
                            opened.stop(writer);
                        } catch (Throwable ignored) {
                            // a stop that throws must not skip the memory branch below
                        }
                        if (dbExisted) {
                            // spec Q1: a world that already has a database never goes back to JSON, whichever
                            // store failed. It keeps watching from memory.
                            try {
                                engine.releaseAfterWriter(false);
                            } catch (Throwable ignored) {
                                // release logs its own failures
                            }
                            enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                                    StorageOpenSentences.openFailed(StorageHealth.describe(storeFailure))
                                            + SAVES_NOTHING + " until a restart." + RECOVER,
                                    null);
                            return null;
                        }
                        throw new IllegalStateException(storeFailure.getMessage(), storeFailure);
                    }
                    synchronized (SWITCH_LOCK) {
                        WatchtowerStorage.ops = opened.ops;
                        WatchtowerStorage.stores = opened;
                    }
                    writer.setFailureListener(t -> onWriterFailure(serverDir, opened, t));
                    // a failure before the listener was set has no one to tell: act on it now
                    writer.failure().ifPresent(t -> onWriterFailure(serverDir, opened, t));
                    try {
                        Runnable backupHook = beforeBackupStart;
                        if (backupHook != null) {
                            backupHook.run();
                        }
                        opened.backup = new SqliteBackup(engine, writer,
                                WatchtowerFiles.root(serverDir).resolve("backups"), WatchtowerStorage::degraded,
                                JobsStorageJobs.live());
                        opened.backup.start(backupInitialDelayMs, backupPeriodMs);
                    } catch (Throwable backupFailure) {
                        if (!dbExisted) {
                            throw backupFailure;
                        }
                        // spec Q1: the stores are already bound; copy them to memory, then let go. Never JSON.
                        enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                                StorageOpenSentences.openFailed(StorageHealth.describe(backupFailure))
                                        + SAVES_NOTHING + " until a restart." + RECOVER,
                                opened);
                        synchronized (SWITCH_LOCK) {
                            WatchtowerStorage.ops = null;
                            WatchtowerStorage.stores = null;
                        }
                        try {
                            opened.stop(writer);
                        } catch (Throwable ignored) {
                            // the memory copy is already bound
                        }
                        try {
                            engine.releaseAfterWriter(false);
                        } catch (Throwable ignored) {
                            // release logs its own failures
                        }
                        return null;
                    }
                } catch (Throwable startFailure) {
                    try {
                        engine.releaseAfterWriter(false);
                    } catch (Throwable ignored) {
                        // release logs its own failures
                    }
                    throw startFailure;
                }
                log.info("SQLite storage is open (schema v{}).", engine.schemaVersion());
                log.info("SQLite stores the ops data.");
                log.info("SQLite stores state, the audit log, incidents, reports and snapshots.");
                return engine;
            }
            if (result.reason() == SqliteStartException.Reason.INTEGRITY_FAILED) {
                enterDamaged(serverDir, log, result);
            } else if (result.reason() == SqliteStartException.Reason.ORPHAN_WAL) {
                // the files are left exactly as found: no fresh database, no JSON substitute
                enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                        openFailureReason(result) + SAVES_NOTHING + " until a restart.", null);
            } else if (result.reason() == SqliteStartException.Reason.CHECK_COULD_NOT_RUN) {
                // the check did not say the file is bad, so it stays where it is
                String cause = result.cause() != null ? StorageHealth.describe(result.cause())
                        : String.valueOf(result.message());
                enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                        "WatchTower could not check its database (" + cause + "). The file was left in place."
                                + SAVES_NOTHING + " until a restart.",
                        null);
            } else if (dbExisted && ownSentenceReason(result.reason())) {
                // these reasons say what is kept and what to do; STORAGE_RECOVERY would not help and could lose data
                enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                        result.reason() == SqliteStartException.Reason.NEWER_DATABASE
                                ? StorageOpenSentences.newerDatabaseDegraded() : openFailureReason(result),
                        null);
            } else if (dbExisted && result.reason() == SqliteStartException.Reason.LOCK_HELD) {
                // the file is fine; another process has it. The reason already says to stop that process.
                enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                        openFailureReason(result) + SAVES_NOTHING + " until a restart.", null);
            } else if (dbExisted) {
                // spec Q1: a server that already moved to the database never goes back to JSON on an open failure
                enterDegraded(serverDir, StorageHealth.Cause.STOPPED_SAVING, Instant.now(),
                        openFailureReason(result) + SAVES_NOTHING + " until a restart." + RECOVER, null);
            } else {
                logFailure(log, result);
            }
            return null;
        }

        private static boolean ownSentenceReason(SqliteStartException.Reason r) {
            return r == SqliteStartException.Reason.NO_SPACE_FOR_BACKUP
                    || r == SqliteStartException.Reason.BACKUP_FAILED
                    || r == SqliteStartException.Reason.MIGRATION_FAILED
                    || r == SqliteStartException.Reason.NEWER_DATABASE;
        }

        /**
         * The number of pre-migrate backups to keep, from {@code STORAGE_PRE_MIGRATE_BACKUPS_KEEP}. Blank is the
         * default. A value that is not a whole number from 1 to {@link SqliteBackup#PRE_MIGRATE_KEEP_MAX} logs a
         * warning and gives the default.
         */
        static int preMigrateKeep(WatchtowerConf conf, Logger log) {
            String raw = conf.raw(ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP.name()).orElse("");
            int keep = SqliteBackup.parsePreMigrateKeep(raw);
            if (keep == 0) {
                log.warn("{} must be a whole number from 1 to {}, not \"{}\". WatchTower keeps the newest {}.",
                        ConfKeys.STORAGE_PRE_MIGRATE_BACKUPS_KEEP.name(), SqliteBackup.PRE_MIGRATE_KEEP_MAX, raw,
                        SqliteOpenRequest.DEFAULT_PRE_MIGRATE_KEEP);
                return SqliteOpenRequest.DEFAULT_PRE_MIGRATE_KEEP;
            }
            return keep;
        }

        private static SqliteOpenRequest buildRequest(Path serverDir, Path nativeDirOverride,
                SqliteDriverLoader.ResourceSource source, boolean allowNetworkFs, int walLimitMb, int preMigrateKeep) {
            SqliteOpenRequest request = SqliteOpenRequest.defaults(WatchtowerPaths.watchtowerRoot(serverDir), source)
                    .withAllowNetworkFs(allowNetworkFs)
                    .withWalLimitMb(walLimitMb)
                    .withPreMigrateKeep(preMigrateKeep);
            return nativeDirOverride != null ? request.withNativeDir(nativeDirOverride) : request;
        }

        /**
         * Runs the pending export. True when the server now runs on JSON, false when it stays on the database
         * (the conf is then already back on SQLite and the Issues row is set).
         */
        static boolean export(Path serverDir, Path nativeDirOverride, SqliteDriverLoader.ResourceSource source,
                Logger log, WatchtowerConf conf) {
            Path root = WatchtowerFiles.root(serverDir);
            WatchtowerConfStore store = WatchtowerConfStore.forServerDir(serverDir);
            SqliteEngine open = null;
            try {
                if (!Files.exists(WatchtowerFiles.database(serverDir))) {
                    // nothing to copy: the key is cleared and the JSON files stay as they are
                    log.warn("STORAGE_EXPORT is set but there is no database, so WatchTower stays on the JSON files.");
                    store.write(Map.of(ConfKeys.STORAGE_EXPORT, ""));
                    return true;
                }
                StorageExport.discardStaging(root);
                SqliteOpenRequest request = buildRequest(serverDir, nativeDirOverride, source,
                        conf.bool(ConfKeys.STORAGE_SQLITE_ALLOW_NETWORK_FS),
                        conf.integer(ConfKeys.STORAGE_SQLITE_WAL_SIZE_LIMIT_MB), preMigrateKeep(conf, log));
                Function<SqliteOpenRequest, StorageOpenResult> opener = engineOpenForTest;
                StorageOpenResult result = opener != null ? opener.apply(request) : SqliteEngine.open(request, HANDLE_THREADS);
                if (!result.isOpen()) {
                    throw new StorageMoveException(openFailureReason(result), result.cause());
                }
                open = result.engine();
                Instant now = Instant.now();
                Consumer<StorageSources.Source> stop = src -> {
                    Consumer<StorageSources.Source> seam = exportStopForTest;
                    if (seam != null) {
                        seam.accept(src);
                    }
                };
                StorageExport.run(open, serverDir, now, () -> freeBytes(root, serverDir), stop);
                open.close();
                open = null;
                StorageExport.disableDatabase(root, now);
                store.write(Map.of(ConfKeys.STORAGE_EXPORT, ""));
                openHandle(serverDir).facts().lastExport(new StorageFacts.LastMove("export", now, true, ""));
                log.info("WatchTower copied its records back to JSON files and set the database aside as"
                        + " watchtower/watchtower.db.disabled.");
                return true;
            } catch (Exception e) { // SQLException is core's to name; any failure here keeps the database
                failExport(serverDir, log, open, e);
                return false;
            }
        }

        /** The export did not go through: drop the staging copy, close the database and stay on it. */
        private static void failExport(Path serverDir, Logger log, SqliteEngine open, Exception cause) {
            if (open != null) {
                try {
                    open.close();
                } catch (Throwable ignored) {
                    // close logs its own failures
                }
            }
            try {
                StorageExport.discardStaging(WatchtowerFiles.root(serverDir));
            } catch (IOException e) {
                log.warn("WatchTower could not remove the unfinished export copy ({}).", StorageHealth.describe(e));
            }
            String reason = sentence(hidePaths(serverDir, cause instanceof StorageMoveException move
                    ? move.getMessage()
                    : "Copying the records failed (" + StorageHealth.describe(cause) + ")."));
            try {
                WatchtowerConfStore.forServerDir(serverDir).write(
                        WatchtowerConfStore.pairs(ConfKeys.STORAGE_ENGINE, "sqlite", ConfKeys.STORAGE_EXPORT, ""));
            } catch (IOException e) {
                log.warn("WatchTower could not update watchtower.conf ({}).", StorageHealth.describe(e));
            }
            String copy = String.format(Locale.ROOT, EXPORT_FAILED_COPY, reason);
            openHandle(serverDir).facts().lastExport(new StorageFacts.LastMove("export", Instant.now(), false, reason));
            StorageNotices.set(copy);
            log.warn(copy, cause);
        }

        private static long freeBytes(Path root, Path serverDir) {
            LongSupplier seam = freeBytesForTest;
            if (seam != null) {
                return seam.getAsLong();
            }
            try {
                return Files.getFileStore(Files.exists(root) ? root : serverDir).getUsableSpace();
            } catch (IOException | RuntimeException e) {
                // the disk size cannot be read; the copy itself fails clearly if the disk really is full
                return Long.MAX_VALUE;
            }
        }

        private static void applyPlan(StorageImport.Plan plan, SqliteEngine engine, Path serverDir, Logger log)
                throws Exception {
            switch (plan) {
                case IMPORT -> {
                    Consumer<StorageSources.Source> stop = source -> {
                        Consumer<StorageSources.Source> seam = importStopForTest;
                        if (seam != null) {
                            seam.accept(source);
                        }
                    };
                    StorageImport.Result done = StorageImport.run(engine.connection(), serverDir, Instant.now(), stop);
                    if (!done.skipped().isEmpty()) {
                        StringBuilder names = new StringBuilder();
                        for (StorageImport.Skipped s : done.skipped()) {
                            names.append(names.length() == 0 ? "" : ", ").append(s.file());
                        }
                        log.warn("WatchTower could not read these files and left them in the watchtower folder: {}.",
                                names);
                    }
                    // the records are in the database now (spec 5.6): nothing below may send the server back to JSON
                    afterCommit(serverDir, done.skipped(), log);
                    return;
                }
                case FINISH_MOVES -> {
                    afterCommit(serverDir, StorageImport.readSkipped(engine.connection()), log);
                    return;
                }
                case KEEP_FOREIGN -> {
                    log.warn(FOREIGN_DB_COPY);
                    StorageNotices.set(FOREIGN_DB_COPY);
                }
                default -> throw new IllegalStateException("Unexpected import plan " + plan);
            }
            WatchtowerConfStore.forServerDir(serverDir).write(Map.of(ConfKeys.STORAGE_IMPORT, ""));
        }

        /**
         * The moves and the key reset after the commit point. A failure here is logged and the key stays pending, so
         * the next boot finishes the moves; the database is kept either way.
         */
        private static void afterCommit(Path serverDir, List<StorageImport.Skipped> skipped, Logger log) {
            try {
                finishMoves(serverDir, skipped, log);
                WatchtowerConfStore.forServerDir(serverDir).write(Map.of(ConfKeys.STORAGE_IMPORT, ""));
            } catch (IOException | RuntimeException e) {
                log.warn("WatchTower could not finish tidying up after the copy ({}). It will try again at the next"
                        + " start.", StorageHealth.describe(e));
            }
        }

        private static void finishMoves(Path serverDir, List<StorageImport.Skipped> skipped, Logger log) {
            StorageImport.MoveResult moved = StorageImport.moveToMigrationBackup(serverDir,
                    StorageImport.pathsToMove(serverDir, skipped), Instant.now());
            log.info("WatchTower moved its old JSON files into watchtower/.migration-backup/{}/.",
                    moved.folder().getFileName());
            if (!moved.failed().isEmpty()) {
                log.warn("WatchTower could not move these files and left them in place: {}.",
                        String.join(", ", moved.failed()));
            }
        }

        /**
         * The import did not go through: close what this boot opened, remove the database only if this boot made it,
         * switch the conf back to JSON in one write and leave the JSON files as they were.
         */
        private static void failImport(Path serverDir, Logger log, SqliteEngine open, boolean ownDatabase,
                Exception cause) {
            if (open != null) {
                try {
                    open.close();
                } catch (Throwable ignored) {
                    // close logs its own failures
                }
            }
            if (ownDatabase) {
                try {
                    StorageImport.deleteDatabaseFiles(WatchtowerFiles.root(serverDir));
                } catch (IOException e) {
                    log.warn("WatchTower could not remove the unfinished database ({}).", StorageHealth.describe(e));
                }
            }
            String reason = sentence(hidePaths(serverDir, cause instanceof StorageMoveException move
                    ? move.getMessage()
                    : "Copying the records failed (" + StorageHealth.describe(cause) + ")."));
            try {
                WatchtowerConfStore.forServerDir(serverDir).write(
                        WatchtowerConfStore.pairs(ConfKeys.STORAGE_ENGINE, "json", ConfKeys.STORAGE_IMPORT, ""));
            } catch (IOException e) {
                log.warn("WatchTower could not update watchtower.conf ({}).", StorageHealth.describe(e));
            }
            String copy = String.format(Locale.ROOT, IMPORT_FAILED_COPY, reason);
            StorageNotices.set(copy);
            log.warn(copy, cause);
        }


        private static String sentence(String text) {
            String t = text == null || text.isBlank() ? "The copy failed." : text.strip();
            return t.endsWith(".") ? t : t + ".";
        }

        /** One plain sentence for why an open failed. */
        private static String openFailureReason(StorageOpenResult r) {
            return reasonSentence(r.reason(), r.message(), r.holderPid());
        }

        private static String reasonSentence(SqliteStartException.Reason why, String message) {
            return reasonSentence(why, message, -1L);
        }

        private static String lockHeldSentence(long holderPid) {
            return StorageOpenSentences.lockHeld(holderPid);
        }

        private static String reasonSentence(SqliteStartException.Reason why, String message, long holderPid) {
            SqliteStartException.Reason reason = why == null ? SqliteStartException.Reason.OTHER : why;
            return switch (reason) {
                case LIBRARY_MISSING, LIBRARY_BAD -> "SQLite could not start on this system.";
                case NETWORK_FS -> "SQLite is not used on this kind of disk (" + diskTypeText(message) + ").";
                case LOCK_HELD -> lockHeldSentence(holderPid);
                case LOCK_FILE_ERROR -> RulebookText.say("text.storage.lock_file_error",
                        RulebookText.values("reason", message == null ? "" : message));
                case NEWER_DATABASE -> StorageOpenSentences.newerDatabase();
                case NO_SPACE_FOR_BACKUP -> StorageOpenSentences.backupNoSpace();
                case BACKUP_FAILED -> StorageOpenSentences.backupFailed();
                case MIGRATION_FAILED -> StorageOpenSentences.migrationFailed();
                case ORPHAN_WAL -> "Did not open a new database: a watchtower.db-wal or -shm file is here but"
                        + " watchtower.db is missing. Move those files away, then restart.";
                default -> StorageOpenSentences.openFailed(String.valueOf(message));
            };
        }

        /** The disk check and driver load of {@link SqliteEngine#open}, without a lock, a connection or a file. */
        static StorageFacts.Availability probe(Path serverDir, SqliteDriverLoader.ResourceSource source, Path nativeDirOverride,
                WatchtowerConf given) {
            if (source == null) {
                return new StorageFacts.Availability(false, "WatchTower could not check whether the database can run here.");
            }
            try {
                WatchtowerConf conf = given != null ? given : WatchtowerConfStore.forServerDir(serverDir).currentFresh();
                SqliteOpenRequest request = buildRequest(serverDir, nativeDirOverride, source,
                        conf.bool(ConfKeys.STORAGE_SQLITE_ALLOW_NETWORK_FS), SqliteOpenRequest.DEFAULT_WAL_LIMIT_MB,
                        SqliteOpenRequest.DEFAULT_PRE_MIGRATE_KEEP);
                Path dir = request.watchtowerDir();
                if (Files.isDirectory(dir)) {
                    String absolute = dir.toAbsolutePath().toString();
                    if (StorageFilesystemCheck.classify(absolute, StorageFilesystemCheck.typeOf(dir),
                            request.allowNetworkFs()) == StorageFilesystemCheck.Verdict.REFUSED_NETWORK) {
                        String what = absolute.startsWith("\\\\") ? "UNC path" : StorageFilesystemCheck.typeOf(dir);
                        return new StorageFacts.Availability(false,
                                reasonSentence(SqliteStartException.Reason.NETWORK_FS, what));
                    }
                }
                if (!SqliteDriverLoader.isLoaded()) {
                    SqliteNativeDir.prepare(request.nativeDir(), SqliteDriverLoader.libJarName(source));
                }
                SqliteDriverLoader.load(request.nativeDir(), source);
                return new StorageFacts.Availability(true, null);
            } catch (SqliteStartException e) {
                return new StorageFacts.Availability(false, reasonFor(serverDir, e.reason(), e.getMessage(), e.holderPid()));
            } catch (RuntimeException e) {
                return new StorageFacts.Availability(false, "WatchTower could not check whether the database can run here.");
            }
        }

        /** Damaged at boot: move the file aside, then watch from memory until a recovery action (4.4). */
        private static void enterDamaged(Path serverDir, Logger log, StorageOpenResult result) {
            if (result.cause() != null) {
                log.debug("SQLite open failure detail", result.cause());
            }
            Instant now = Instant.now();
            String folder;
            try {
                folder = StorageQuarantine.quarantine(serverDir, String.valueOf(result.message()), now)
                        .getFileName().toString();
            } catch (IOException | RuntimeException e) {
                // watchtower.db itself could not be moved: quarantine left no pending folder behind, so the
                // file stays in place and the next boot checks it again
                log.warn("WatchTower could not move the damaged database aside ({}).", StorageHealth.describe(e));
                // a -wal or -shm that would not move leaves the main file already in its folder
                folder = StorageQuarantine.pending(serverDir).map(p -> p.folder().getFileName().toString()).orElse(null);
            }
            String where = folder != null
                    ? "It was moved to watchtower/" + StorageQuarantine.DIR + "/" + folder + "."
                    : "It could not be moved and was left in place.";
            enterDegraded(serverDir, StorageHealth.Cause.DAMAGED, now,
                    "The WatchTower database is damaged. " + where + SAVES_NOTHING + " until a restart." + RECOVER,
                    null);
        }

        private static void logFailure(Logger log, StorageOpenResult r) {
            SqliteStartException.Reason reason = r.reason() == null ? SqliteStartException.Reason.OTHER : r.reason();
            Throwable cause = r.cause();
            switch (reason) {
                case LIBRARY_MISSING, LIBRARY_BAD -> {
                    String text = "SQLite could not start on this system." + FALLBACK;
                    if (cause != null) {
                        log.warn(text, cause);
                    } else {
                        log.warn(text);
                    }
                }
                case NETWORK_FS -> log.warn("SQLite is not used on this kind of disk ({})." + FALLBACK,
                        diskTypeText(r.message()));
                case LOCK_HELD -> log.warn(lockHeldSentence(r.holderPid()) + FALLBACK);
                case LOCK_FILE_ERROR -> log.warn(reasonSentence(reason, r.message(), -1L) + FALLBACK);
                case NEWER_DATABASE -> log.warn(StorageOpenSentences.newerDatabase() + FALLBACK);
                case NO_SPACE_FOR_BACKUP, BACKUP_FAILED, MIGRATION_FAILED -> {
                    log.warn(reasonSentence(reason, r.message(), -1L) + FALLBACK);
                    if (cause != null) {
                        log.debug("SQLite open failure detail", cause);
                    }
                }
                default -> {
                    log.warn(StorageOpenSentences.openFailed(String.valueOf(r.message())) + FALLBACK);
                    if (cause != null) {
                        log.debug("SQLite open failure detail", cause);
                    }
                }
            }
        }
    }
}
