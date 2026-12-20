package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadedSources;
import dev.mcstatus.watchtower.core.rulebook.MigrationReport;
import dev.mcstatus.watchtower.core.rulebook.RebuildInputs;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.RuleIdMigration;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.storage.ServerThreadSaves;
import dev.mcstatus.watchtower.core.storage.StorageHealth;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import java.io.InputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;

/**
 * The one place that holds the live rulebook for the running server. Startup installs the service once;
 * the scan code, the dashboard routes and the update scheduler read it from here. The service itself sits in
 * core's {@link RulebookHolder} (spec 9.4), so core readers see the same one.
 */
public final class RulebookRuntime {

    private static volatile List<String> confNotices = List.of();
    /** Runs when the installed service's book changes (ruling D13); returns the new conf notices, or null. */
    private static volatile Function<Rulebook, List<String>> onBookChange;
    /** Guards the migrated-book mark in {@link RulebookHolder}. */
    private static final Object BOOK_LOCK = new Object();
    /**
     * The one extra resolver listener (the conf link), and the service it was registered for. The service is a key
     * here, not a second live service; the record keeps the pair together.
     */
    private record Extra(RulebookService service, Consumer<LimitResolver> listener) {}

    private static volatile Extra extra;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(RulebookRuntime.class);
    /**
     * Reload migrations run one at a time, in order, as a Jobs job (ruling D24). A stop of the world jobs cuts
     * the one running and drops the rest; storage close ({@link #stopMigrations}) skips what is left and waits a
     * short while for the one running.
     */
    private static final String MIGRATION_JOB = "rule-id-migration";
    private static final Object QUEUE_LOCK = new Object();
    private static final java.util.ArrayDeque<Runnable> QUEUE = new java.util.ArrayDeque<>();
    private static boolean draining;
    private static dev.mcstatus.watchtower.runtime.JobHandle drainHandle;
    /** Goes up each time a drain is given up on, so the old drain knows it is no longer the one in charge. Guarded by QUEUE_LOCK. */
    private static long generation;
    /** True once the current drain has begun. Guarded by QUEUE_LOCK. */
    private static boolean drainStarted;
    /** One migration runs at a time, even when an old drain that ignored its cancel is still finishing one. */
    private static final Object RUN_LOCK = new Object();
    /** Set when storage close begins: a queued migration then skips, so it never writes after the stores stop. */
    private static volatile boolean closing;

    /** Runs {@code task} as the next migration, logging anything it throws. Skipped once close has begun. */
    private static void queue(Runnable task) {
        if (closing) {
            return;
        }
        synchronized (QUEUE_LOCK) {
            QUEUE.add(task);
            if (draining) {
                return;
            }
            draining = true;
            drainStarted = false;
            final long gen = generation;
            try {
                drainHandle = WatchtowerRuntimeState.jobsOf(dev.mcstatus.watchtower.runtime.ModRuntime.state())
                        .once(MIGRATION_JOB, dev.mcstatus.watchtower.runtime.Owner.WORLD, () -> drain(gen));
            } catch (RuntimeException stopped) {
                // Jobs have stopped (JobsStopped) or refuse the name: the task is dropped, as after close.
                QUEUE.clear();
                draining = false;
                LOG.info("A rule id migration was skipped because background jobs have stopped. It runs at the next start.");
            }
        }
    }

    private static void drain(long gen) {
        while (true) {
            synchronized (RUN_LOCK) {
                Runnable next;
                synchronized (QUEUE_LOCK) {
                    if (gen != generation) {
                        return; // given up on at close: a newer drain owns the state now
                    }
                    drainStarted = true;
                    next = closing || Thread.currentThread().isInterrupted() ? null : QUEUE.poll();
                    if (next == null) {
                        QUEUE.clear();
                        draining = false;
                        drainHandle = null;
                        QUEUE_LOCK.notifyAll();
                        return;
                    }
                }
                try {
                    next.run();
                } catch (Throwable t) {
                    LOG.warn("A queued rulebook task failed.", t);
                }
            }
        }
    }

    /**
     * Storage close calls this first, before any store stops. New and queued migrations are skipped from now on;
     * a migration already running gets {@code waitMs} to finish, and is then cancelled.
     */
    static void stopMigrations(long waitMs) {
        closing = true;
        long deadline = System.nanoTime() + waitMs * 1_000_000L;
        synchronized (QUEUE_LOCK) {
            QUEUE.clear();
            try {
                while (draining) {
                    if (!drainStarted && drainHandle != null && !drainHandle.isActive()) {
                        // The jobs stopped before the drain began: nothing is running, so there is nothing to wait for.
                        generation++;
                        draining = false;
                        drainHandle = null;
                        return;
                    }
                    long left = (deadline - System.nanoTime()) / 1_000_000L;
                    if (left <= 0) {
                        LOG.warn("A rule id migration was still running when storage closed. It was stopped; WatchTower"
                                + " tries again at the next start.");
                        if (drainHandle != null) {
                            drainHandle.cancel();
                        }
                        generation++;
                        draining = false;
                        drainHandle = null;
                        return;
                    }
                    QUEUE_LOCK.wait(Math.min(left, 50L));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** True once storage close has begun; the book-change step checks it again before it touches a store. */
    static boolean closing() {
        return closing;
    }

    private RulebookRuntime() {
    }

    public static void install(RulebookService service) {
        install(service, List.of());
    }

    /**
     * Installs the service together with the notices about watchtower.conf mutes that still name renamed
     * rule ids. The dashboard shows them (sprint R3 Task 11, sources messages); nothing else reads them.
     */
    public static void install(RulebookService service, List<String> confOldIdNotices) {
        install(service, confOldIdNotices, null);
    }

    /**
     * As {@link #install(RulebookService, List)}, and runs {@code bookChanged} each time a later swap puts a new
     * book in the service (a download or a rollback). The book live now counts as migrated already:
     * the caller ran the boot migration for it. A conf-only change keeps the book and runs nothing.
     */
    public static void install(RulebookService service, List<String> confOldIdNotices,
                               Function<Rulebook, List<String>> bookChanged) {
        if (service == null) {
            throw new IllegalArgumentException("The rulebook service cannot be null.");
        }
        confNotices = confOldIdNotices == null ? List.of() : List.copyOf(confOldIdNotices);
        RulebookService previous = RulebookHolder.installed();
        // The new service goes in first, so service() never finds the slot empty: unmarkLive below clears the
        // slot only while it still holds the previous service.
        RulebookHolder.install(service);
        if (previous != null && previous != service) {
            previous.unmarkLive();
        }
        synchronized (BOOK_LOCK) {
            onBookChange = bookChanged;
            RulebookHolder.markMigrated(service.current());
        }
        closing = false;
        service.onResolverChange(r -> fanOut(service, r));
        service.markLive();
    }

    /**
     * Registers the one other listener on {@code service}'s resolver changes. The service holds a single
     * listener, so this class owns it and passes each change on: first the migration check, then this listener.
     * A second call replaces the first.
     */
    static void onResolverChange(RulebookService service, Consumer<LimitResolver> listener) {
        extra = new Extra(service, listener);
        service.onResolverChange(r -> fanOut(service, r));
    }

    private static void fanOut(RulebookService service, LimitResolver resolver) {
        try {
            if (service == RulebookHolder.installed()) {
                // Never inline (ruling D24): a swap can come from a caller that holds the state lock (the rule
                // switch route), and the migration takes the ops lock before the state lock.
                queue(() -> migrateIfBookChanged(service));
            }
        } finally {
            Extra e = extra;
            if (e != null && e.service() == service) {
                e.listener().accept(resolver);
            }
        }
    }

    /**
     * Runs the book-change step once per new book. Same book (a conf change): no I/O. It runs only on the
     * migration thread, one task at a time, and checks the book inside the task, so two quick swaps
     * migrate the book that is live when the task runs. Boot does its own migration before {@link #install}.
     */
    private static void migrateIfBookChanged(RulebookService service) {
        if (closing) {
            LOG.info("Storage is closing, so a queued rule id migration was skipped. It runs at the next start.");
            return;
        }
        synchronized (BOOK_LOCK) {
            Rulebook now = service.current();
            Function<Rulebook, List<String>> step = onBookChange;
            if (now == RulebookHolder.lastMigrated() || step == null) {
                return;
            }
            RulebookHolder.markMigrated(now);
            List<String> notices = step.apply(now);
            if (notices != null) {
                confNotices = List.copyOf(notices);
            }
        }
    }

    /** One plain-English line per old rule id that watchtower.conf still mutes. Empty when there are none. */
    public static List<String> confOldIdNotices() {
        return confNotices;
    }

    /** @throws IllegalStateException when startup has not installed the rulebook yet */
    public static RulebookService service() {
        RulebookService s = RulebookHolder.installed();
        if (s == null) {
            throw new IllegalStateException("The rulebook has not been installed yet.");
        }
        return s;
    }

    /**
     * The live limits for the running server: the installed service's resolver, which follows
     * watchtower.conf. Before startup installs the service (unit tests, early boot) it reads the
     * built-in book alone. Nothing caches the result, so a conf change is seen on the next call.
     */
    public static LimitResolver limits() {
        RulebookService s = RulebookHolder.installed();
        return s != null ? s.limitResolver() : LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    /**
     * The crash rules the running server uses, taken from the installed service. Before startup installs it
     * (unit tests) the registry reads the built-in book and the official copy itself.
     */
    public static dev.mcstatus.watchtower.core.rules.CrashRuleRegistry crashRegistry(
            java.nio.file.Path serverDir, boolean loadBuiltin) {
        RulebookService s = RulebookHolder.installed();
        return s != null
                ? dev.mcstatus.watchtower.core.rules.CrashRuleRegistry.load(serverDir, loadBuiltin, s)
                : dev.mcstatus.watchtower.core.rules.CrashRuleRegistry.load(serverDir, loadBuiltin,
                        dev.mcstatus.watchtower.core.rulebook.RulebookKeys.fromClasspath());
    }

    /** True once startup has installed a service. */
    public static boolean isInstalled() {
        return RulebookHolder.installed() != null;
    }

    /** Tests only: waits until every migration queued so far has run (they run in order, one at a time). */
    static void awaitMigrationsForTest() {
        long deadline = System.nanoTime() + 30_000_000_000L;
        synchronized (QUEUE_LOCK) {
            try {
                while (draining) {
                    long left = (deadline - System.nanoTime()) / 1_000_000L;
                    if (left <= 0) {
                        throw new IllegalStateException("The queued rule id migration did not finish.");
                    }
                    QUEUE_LOCK.wait(left);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for the rule id migration.", e);
            }
        }
    }

    /** Tests only: runs {@code task} on the migration thread, so a test can hold the queue. */
    static void queueForTest(Runnable task) {
        queue(task);
    }

    /** Tests only: lets a second queue run after a close that timed out. */
    static void resetClosingForTest() {
        closing = false;
    }

    /** Tests only: true once storage close has begun. */
    static boolean closingForTest() {
        return closing;
    }

    static void clearForTest() {
        awaitMigrationsForTest();
        closing = false;
        RulebookService previous = RulebookHolder.installed();
        if (previous != null) {
            previous.unmarkLive();
        }
        dev.mcstatus.watchtower.core.rulebook.RulebookText.install(null);
        RulebookHolder.install(null);
        confNotices = List.of();
        synchronized (BOOK_LOCK) {
            onBookChange = null;
            RulebookHolder.markMigrated(null);
        }
        extra = null;
    }

    /** Boot options: where the built-in bundle comes from, the jar version, the keys and the clock. */
    record BootOptions(RulebookService.BundleSource bundle, String jarVersion, List<byte[]> publicKeys,
                       java.time.Clock clock, BootSteps steps) {}

    /**
     * The store lookups and the issue carries the boot needs, handed in by {@code WatchtowerStorage}, which owns the
     * stores. Each call looks the store up afresh, so a later book change sees a rebound handle.
     */
    interface BootSteps {
        StateStore state();

        OpsStore ops();

        WatchtowerConf conf();

        void carryIssues(Logger log);
    }

    /**
     * Builds the live rulebook and installs it. Order matters: the old rule ids in saved history are renamed first,
     * and only then is the new book swapped in. Never throws: a failure is logged and the built-in rulebook alone is
     * installed. {@code WatchtowerStorage.startRulebook} is the entry point the mod calls.
     */
    static RulebookService start(Path serverDir, Logger log, BootOptions opts) {
        RulebookService service = RulebookService.builtin();
        List<String> confNotices = List.of();
        // D17: put back what a crash during an install or rollback left half moved, before the official copy is read.
        try {
            RulebookUpdate.recoverAtStartup(serverDir);
        } catch (RuntimeException e) {
            log.warn("Leftover rulebook folders could not be put back ({}).", StorageHealth.describe(e));
        }
        try {
            String ignored = customRulesLine(serverDir, opts.steps().conf());
            if (ignored != null) {
                log.info(ignored);
            }
        } catch (RuntimeException e) {
            log.debug("The custom rules check was skipped ({}).", StorageHealth.describe(e));
        }
        try {
            StateStore state = opts.steps().state();
            Rulebook merged;
            LoadedSources loaded;
            try (InputStream builtin = opts.bundle().open()) {
                // R15 T13 (D19): current/ is checked against its .sig with the jar's keys on every boot.
                loaded = RulebookSources.load(serverDir, builtin, opts.jarVersion(), opts.publicKeys());
            }
            merged = RulebookSources.mergeWith(loaded, null, state,
                    new RebuildInputs(RulebookUpdate.officialEnabled(serverDir), Map.of()));
            confNotices = migrateRuleIds(serverDir, loaded, log, opts.clock(), opts.steps());
            service.swap(merged);
        } catch (IOException | RuntimeException e) {
            log.warn("WatchTower could not build the merged rulebook ({}). The built-in rulebook is used.",
                    StorageHealth.describe(e));
        }
        // The key carry runs first, then the id carry. The id carry is table-driven, so it runs
        // whatever book is installed: the built-in rules raise the new ids even when the merged
        // book cannot be built, and an old row must not sit beside the new one.
        opts.steps().carryIssues(log);
        // D13: every later book change (a download or a rollback) runs the same migration.
        install(service, confNotices, book -> migrateOnBookChange(serverDir, opts, log));
        RulebookConfLink.wire(service, WatchtowerConfStore.forServerDir(serverDir), log);
        return service;
    }

    /**
     * Custom rules were removed. A server that still has files in {@code config/watchtower/rules} or a
     * {@code CRASH_RULE_PACKS} line gets one plain line at start saying they are no longer read. Null when it has
     * neither.
     */
    static String customRulesLine(Path serverDir, WatchtowerConf conf) {
        boolean oldKey = conf != null && conf.raw("CRASH_RULE_PACKS").isPresent();
        boolean files = false;
        Path dir = serverDir == null ? null : serverDir.resolve("config/watchtower/rules");
        if (dir != null && java.nio.file.Files.isDirectory(dir)) {
            try (java.util.stream.Stream<Path> walk = java.nio.file.Files.walk(dir)) {
                files = walk.anyMatch(java.nio.file.Files::isRegularFile);
            } catch (IOException | RuntimeException e) {
                files = false;
            }
        }
        return oldKey || files
                ? RulebookText.say("text.common.custom_rules_ignored", RulebookText.values())
                : null;
    }

    /**
     * Renames old rule ids in saved history to the ids that {@code loaded} names now (ruling D13). Boot calls it,
     * and so does every change of the merged book. Official renames count only while official rules are on. It
     * is idempotent: {@code rulebook_migrations} marks each pair done, so a second run writes nothing. Returns the
     * notices about watchtower.conf entries that still name an old id. A book's renames stop once its aliases have
     * expired on {@code clock}'s date (ruling D14, D31).
     */
    static List<String> migrateRuleIds(Path serverDir, LoadedSources loaded, Logger log, java.time.Clock clock,
                                       BootSteps steps) throws IOException {
        StateStore state = steps.state();
        WatchtowerConf conf = steps.conf();
        IssueSuppressionStore mutes = IssueSuppressionStore.load(WatchtowerFiles.state(serverDir),
                conf.raw(ConfKeys.ISSUE_SUPPRESSIONS.name()).orElse(""),
                conf.string(ConfKeys.ISSUE_SUPPRESSION_REGEX));
        Map<String, String> oldToNew = RulebookSources.replacesOf(loaded, RulebookUpdate.officialEnabled(serverDir),
                clock);
        // The state lock is taken in the callback, which apply runs after the ops save (D23, D28). Taking it around
        // the whole call would reverse the lock order against a sequenced ops save.
        Path statePath = WatchtowerFiles.state(serverDir);
        MigrationReport report = ServerThreadSaves.call("rule id migration",
                () -> RuleIdMigration.apply(oldToNew, state, mutes, steps.ops(), change -> {
                    synchronized (WatchtowerPathLocks.lockFor(statePath)) {
                        JsonObject doc = state.read();
                        if (change.test(doc)) {
                            state.write(doc);
                        }
                    }
                }));
        logMigration(log, report, oldToNew);
        return confOldIdNotices(report, oldToNew);
    }

    /**
     * The book-change step {@link #install} runs after a swap brings a new book: reads the sources again and
     * runs {@link #migrateRuleIds}. Never throws; a failure is logged and the next change or start tries again.
     * Returns the new conf notices, or null to keep the old ones.
     */
    private static List<String> migrateOnBookChange(Path serverDir, BootOptions opts, Logger log) {
        try {
            LoadedSources loaded;
            try (InputStream builtin = opts.bundle().open()) {
                // Same signature check as boot (R15 T13, D25): a tampered current/ must not rename saved history.
                loaded = RulebookSources.load(serverDir, builtin, opts.jarVersion(), opts.publicKeys());
            }
            if (closing()) {
                log.info("Storage is closing, so a queued rule id migration was skipped. It runs at the next start.");
                return null;
            }
            return migrateRuleIds(serverDir, loaded, log, opts.clock(), opts.steps());
        } catch (IOException | RuntimeException e) {
            log.warn("Saved history could not be moved to the new rule ids after the rulebook changed ({})."
                    + " WatchTower tries again at the next change or start.", StorageHealth.describe(e));
            return null;
        }
    }

    private static void logMigration(Logger log, MigrationReport r, Map<String, String> oldToNew) {
        if (r.failed()) {
            log.warn("Saved history could not be moved to the new rule ids. Nothing was lost; WatchTower tries"
                    + " again at the next start.");
        } else if (!r.pairsApplied().isEmpty()) {
            log.info("Rule ids renamed in saved history: {} crash reviews, {} reviewed groups, {} issue"
                            + " acknowledgements, {} mutes, {} issue history rows.", r.crashReviews(),
                    r.crashGroups(), r.issueAcks(), r.stateSuppressions(), r.issuesLive());
        }
        for (String line : confOldIdNotices(r, oldToNew)) {
            log.warn("{} WatchTower never edits watchtower.conf.", line);
        }
    }

    /**
     * One line per old rule id that watchtower.conf still names, with the id it is called now. The line makes no
     * promise about the mute. WatchTower never edits the file.
     */
    static List<String> confOldIdNotices(MigrationReport r, Map<String, String> oldToNew) {
        List<String> out = new java.util.ArrayList<>();
        for (String old : r.confEntriesNamingOldIds()) {
            String now = oldToNew.get(old);
            out.add(now == null
                    ? "watchtower.conf names " + old + ", which has been renamed. Change the line when convenient."
                    : "watchtower.conf names " + old + ", which is now " + now + ". Change the line to " + now
                    + " when convenient.");
        }
        return out;
    }
}
