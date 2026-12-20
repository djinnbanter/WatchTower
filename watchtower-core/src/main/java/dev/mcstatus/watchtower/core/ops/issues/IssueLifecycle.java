package dev.mcstatus.watchtower.core.ops.issues;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.DiskProjectionAnalyzer;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.util.Json;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The one place an issue row opens, counts down and closes. A pass lists what it detected and what it looked at;
 * everything it looked at and found clear counts toward the hold-down, and everything it did not look at is left
 * alone. Rows are told apart by (key, window). Time comes from the pass.
 */
public final class IssueLifecycle {

    public static final String REASON_CLEARED = "cleared";
    public static final String REASON_SUPERSEDED = "superseded";
    public static final String REASON_DETECTOR_OFF = "detector_off";
    public static final String REASON_CLEAN_BOOT = "clean_boot";
    private static final String MOD_LOG_RULE = "issue.mod.log";

    private static final String LAG_FAMILY = "lag";
    private static final String DISK_FILL_KEY = "DISK_FILL_PROJECTED";
    private static final String BACKUP_NOT_FOUND = "BACKUP_NOT_FOUND";
    private static final String BACKUP_PREFIX = "BACKUP_";
    private static final String BACKUP_RULE_PREFIX = "ISSUE.BACKUP.";
    private static final String BACKUP_NOT_FOUND_RULE_KEY = "ISSUE.BACKUP.NOT-FOUND";
    private static final String DISK_FILL_RULE_KEY = "ISSUE.DISK.FILL-PROJECTED";
    private static final String MOD_LOAD_PREFIX = "mod_load";

    private final LimitResolver limits;

    public IssueLifecycle(LimitResolver limits) {
        this.limits = limits;
    }

    /** True while the row is raised and nobody has looked at it. */
    public static boolean isOpen(IssuesLiveRecord r) {
        return r != null && isOpenStatus(r.status());
    }

    /** True while the condition still counts: open, or reviewed by an admin. */
    public static boolean isActive(IssuesLiveRecord r) {
        return r != null && isActiveStatus(r.status());
    }

    /** {@link #isOpen} for a status word read straight from JSON, where no record has been built. */
    public static boolean isOpenStatus(String status) {
        return IssuesLiveSchema.STATUS_OPEN.equalsIgnoreCase(status);
    }

    /** {@link #isActive} for a status word read straight from JSON. */
    public static boolean isActiveStatus(String status) {
        return isOpenStatus(status) || IssuesLiveSchema.STATUS_REVIEWED.equalsIgnoreCase(status);
    }

    public List<IssuesLiveRecord> apply(List<IssuesLiveRecord> existing, Pass pass) {
        List<IssuesLiveRecord> cur = new ArrayList<>(existing != null ? existing : List.of());
        String now = pass.nowIso();
        cur = adopt(cur);

        Set<String> detectedKeys = new HashSet<>();
        Set<String> detectedSlots = new HashSet<>();
        cur = carryWorldTwins(cur, pass);
        for (IssuesLiveRecord d : pass.detected()) {
            cur = claimOtherWindowRow(cur, d, pass);
            IssuesLiveRecord.Builder stampedBuilder = d.toBuilder().window(enrichWindow(cur, d, pass));
            if (d.textVersion().isBlank()) {
                // What the words of this pass were made with. Empty when the jar version is not known.
                stampedBuilder.textVersion(dev.mcstatus.watchtower.core.rulebook.RulebookText.versionStamp());
            }
            IssuesLiveRecord stamped = stampedBuilder.build();
            cur = pass.enrich()
                    ? IssuesLiveStore.enrich(cur, stamped, now)
                    : IssuesLiveStore.upsert(cur, stamped, now);
            detectedKeys.add(stamped.normalizedKey());
            detectedSlots.add(slot(stamped));
        }
        cur = supersede(cur, pass, detectedKeys);
        cur = supersedeLegacyJoinRows(cur, pass, detectedKeys);

        for (IssuesLiveRecord r : new ArrayList<>(cur)) {
            // A reviewed row lasts one episode: it closes like an open one when its condition clears.
            if (!isActive(r) || detectedSlots.contains(slot(r))) {
                continue;
            }
            cur = clearOne(cur, r, pass, detectedKeys);
        }
        return pass.prune() ? IssuePrune.prune(cur, pass.now(), limits) : cur;
    }

    /**
     * A warning rule and its critical twin (item storm, chunk save backlog, pregen outrunning disk) are one family:
     * before the split one key held the row, and its severity rose and fell on the same row. When a rule raises one
     * twin and the other twin of that dimension is active, the other closes as superseded on this pass and the row
     * the pass raises starts from it. It keeps the first-seen day, the words and the reviewed state, so the
     * ordinary upsert then reopens a reviewed row only when the severity rose, as the one key did. The twin of
     * another dimension is another family, and a twin the pass raises as well is left alone.
     */
    private static List<IssuesLiveRecord> carryWorldTwins(List<IssuesLiveRecord> cur, Pass pass) {
        if (pass.enrich()) {
            return cur;
        }
        Set<String> raised = new HashSet<>();
        for (IssuesLiveRecord d : pass.detected()) {
            raised.add(d.normalizedKey());
        }
        for (IssuesLiveRecord d : pass.detected()) {
            Optional<String> twin = IssueIdMoves.worldTwin(d.key());
            if (twin.isEmpty() || raised.contains(twin.get().toUpperCase(Locale.ROOT))) {
                continue;
            }
            String twinKey = twin.get().toUpperCase(Locale.ROOT);
            IssuesLiveRecord from = null;
            IssuesLiveRecord prev = null;
            for (IssuesLiveRecord r : cur) {
                if (!windowOf(r).equals(pass.window())) {
                    continue;
                }
                if (r.normalizedKey().equals(twinKey) && isActive(r)) {
                    from = r;
                } else if (r.normalizedKey().equals(d.normalizedKey())) {
                    prev = r;
                }
            }
            if (from == null) {
                continue;
            }
            IssuesLiveRecord closed = from.toBuilder().status(IssuesLiveSchema.STATUS_RESOLVED)
                    .resolvedAt(pass.nowIso()).lastSeen(pass.nowIso()).resolvedReason(REASON_SUPERSEDED)
                    .supersededBy(d.key()).clearPasses(0).clearSince(null).build();
            cur = replace(cur, from, closed);
            // An active row of the raised twin stands as it is, and a muted one stays muted.
            if (prev != null && (isActive(prev)
                    || IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(prev.status()))) {
                continue;
            }
            IssuesLiveRecord seed = from.toBuilder().id(d.id()).key(d.key()).ruleId(d.ruleId())
                    .ruleSource(d.ruleSource()).rulePriority(d.rulePriority())
                    .ruleResolveAfter(d.ruleResolveAfter()).legacyKey(d.legacyKey())
                    .evidenceFingerprint(d.evidenceFingerprint()).window(pass.window()).resolvedAt(null)
                    .resolvedReason(null).supersededBy(null).clearPasses(0).clearSince(null).build();
            if (prev != null) {
                cur = replace(cur, prev, seed);
            } else {
                cur = new ArrayList<>(cur);
                cur.add(seed);
            }
        }
        return cur;
    }

    /**
     * One row per key until R11 splits ids. When a non-enrich pass detects a key it owns and the ledger holds
     * that key only in another window (the report raised it first), that row moves into the pass's window
     * before the upsert, keeping its status, review, first_seen and evidence. An unresolved row is taken first.
     */
    private static List<IssuesLiveRecord> claimOtherWindowRow(List<IssuesLiveRecord> cur, IssuesLiveRecord d, Pass pass) {
        if (pass.enrich() || !ownsKey(d, pass.window())) {
            return cur;
        }
        IssuesLiveRecord pick = null;
        for (IssuesLiveRecord r : cur) {
            if (!r.normalizedKey().equals(d.normalizedKey())) {
                continue;
            }
            if (windowOf(r).equals(pass.window())) {
                return cur;
            }
            boolean resolved = IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(r.status());
            if (pick == null || (!resolved && IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(pick.status()))) {
                pick = r;
            }
        }
        if (pick == null) {
            return cur;
        }
        return replace(cur, pick, pick.toBuilder().window(pass.window()).build());
    }

    /**
     * True when a detected row is one the pass may claim a carried row for. A rule row counts only when a built-in
     * rule id declares it (its own def, not the catch-all rule def), so the report's row for that id is claimed
     * or closed by the live rule and no second row appears.
     */
    private static boolean ownsKey(IssuesLiveRecord d, String window) {
        if (d.ruleId().isBlank()) {
            return IssueKeys.find(d.key(), window).isPresent();
        }
        return IssueKeys.find(d).filter(def -> !IssueKeys.RULE_ROW_KEY.equals(def.key())).isPresent();
    }

    /**
     * The window a detected row lands in. An enrich pass (the report merge) adds words to the row the ledger
     * already holds for the key: its own window's row first, else the row of another window, so a key the live
     * pass already raised keeps one row and its review, as before windows. Only a key with no row gets a new
     * row in the pass's window.
     */
    private static String enrichWindow(List<IssuesLiveRecord> cur, IssuesLiveRecord d, Pass pass) {
        if (!pass.enrich()) {
            return pass.window();
        }
        String other = null;
        for (IssuesLiveRecord r : cur) {
            if (!r.normalizedKey().equals(d.normalizedKey())) {
                continue;
            }
            if (windowOf(r).equals(pass.window())) {
                return pass.window();
            }
            if (other == null) {
                other = windowOf(r);
            }
        }
        return other != null ? other : pass.window();
    }

    /**
     * An open or reviewed row written before windows existed becomes a row of the window that owns its key, on
     * whichever pass sees it first, so a report key the live pass closes still closes. Notices stay as they are:
     * their own code opens and closes them by key alone.
     */
    private List<IssuesLiveRecord> adopt(List<IssuesLiveRecord> cur) {
        Set<String> slots = new HashSet<>();
        for (IssuesLiveRecord r : cur) {
            slots.add(slot(r));
        }
        List<IssuesLiveRecord> out = new ArrayList<>(cur.size());
        for (IssuesLiveRecord r : cur) {
            if (!windowOf(r).isEmpty() || IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(r.status())) {
                out.add(r);
                continue;
            }
            String owner = ownerWindow(r);
            String target = r.normalizedKey() + "|" + owner;
            if (owner != null && !slots.contains(target)) {
                slots.add(target);
                out.add(r.toBuilder().window(owner).build());
            } else {
                out.add(r);
            }
        }
        return out;
    }

    private static String ownerWindow(IssuesLiveRecord r) {
        if (!r.ruleId().isBlank()) {
            return IssueKeys.LIVE;
        }
        Optional<IssueKeyDef> def = IssueKeys.find(r.key(), null);
        if (def.isEmpty() || def.get().resolve() == Resolve.NEVER_AUTO) {
            return null;
        }
        return def.get().window();
    }

    /**
     * One open row at a time per exclusive family: the older open row closes and names its successor. A key
     * detected on this same pass is never closed this way, so two present conditions both stay raised. The rule
     * pass (which raises the live rows) and the live pass close the report window's rows of that family the same
     * way.
     */
    private List<IssuesLiveRecord> supersede(List<IssuesLiveRecord> cur, Pass pass, Set<String> detectedKeys) {
        for (IssuesLiveRecord d : pass.detected()) {
            Optional<IssueKeyDef> def = defOf(d, pass.window());
            if (def.isEmpty() || !def.get().exclusiveInFamily() || def.get().family() == null) {
                continue;
            }
            for (IssuesLiveRecord r : new ArrayList<>(cur)) {
                // A reviewed row is still active, so it counts as the older row of its family.
                if (!isActive(r) || detectedKeys.contains(r.normalizedKey())) {
                    continue;
                }
                String rw = windowOf(r);
                // The live-window passes also read the report's rows of the family: another row replaced them, so
                // they close as superseded, not cleared. Live lag rows come from the rule pass.
                boolean liveReadsReport = (IssueKeys.LIVE.equals(pass.writer()) || IssueKeys.RULE.equals(pass.writer()))
                        && IssueKeys.REPORT.equals(rw);
                if (!rw.equals(pass.window()) && !liveReadsReport) {
                    continue;
                }
                Optional<IssueKeyDef> other = defOf(r, rw);
                if (other.isPresent() && def.get().family().equals(other.get().family())) {
                    cur = close(cur, r, pass.nowIso(), REASON_SUPERSEDED, d.key());
                }
            }
        }
        return cur;
    }

    /**
     * Before R44 a join-clinic row was one per player. When this pass detects the grouped row for a mod set, the
     * old per-player rows of that set close as superseded by it. A reviewed or muted old row is moved to the new
     * key by the one-time carry instead.
     */
    private List<IssuesLiveRecord> supersedeLegacyJoinRows(
            List<IssuesLiveRecord> cur, Pass pass, Set<String> detectedKeys) {
        if (pass.enrich()) {
            return cur;
        }
        for (IssuesLiveRecord r : new ArrayList<>(cur)) {
            if (!isOpen(r) || !windowOf(r).equals(pass.window()) || detectedKeys.contains(r.normalizedKey())) {
                continue;
            }
            // The target is the old grouped key; the row a rule raises sits on the moved key.
            Optional<String> target = IssueKeyMoves.legacyJoinTarget(r.key())
                    .flatMap(t -> IssueIdMoves.live(t).map(IssueIdMoves.Move::key));
            if (target.isPresent() && detectedKeys.contains(target.get().toUpperCase(Locale.ROOT))) {
                cur = close(cur, r, pass.nowIso(), REASON_SUPERSEDED, target.get());
            }
        }
        return cur;
    }

    private static boolean hasActiveRow(List<IssuesLiveRecord> cur, String normalizedKey) {
        for (IssuesLiveRecord r : cur) {
            if (isActive(r) && r.normalizedKey().equals(normalizedKey)) {
                return true;
            }
        }
        return false;
    }

    private List<IssuesLiveRecord> clearOne(
            List<IssuesLiveRecord> cur, IssuesLiveRecord r, Pass pass, Set<String> detectedKeys) {
        String nk = r.normalizedKey();
        if (!r.ruleId().isBlank()) {
            return clearRuleRow(cur, r, pass, nk, detectedKeys);
        }
        if (IssueKeys.RULE.equals(pass.writer())) {
            return cur;
        }
        String rw = windowOf(r);
        boolean ownWindow = rw.equals(pass.window());
        boolean liveReadsReport = IssueKeys.LIVE.equals(pass.writer()) && IssueKeys.REPORT.equals(rw);
        if (!ownWindow && !liveReadsReport) {
            return cur;
        }
        Optional<IssueKeyDef> def = IssueKeys.find(r.key(), rw);
        if (def.isEmpty() && IssueKeys.REPORT.equals(rw)) {
            // A local or official report rule's row: no def names its key, the report-row pattern def covers it.
            def = IssueKeys.find(r).filter(d -> IssueKeys.REPORT_RULE_ROW_KEY.equals(d.key()));
        }
        if (def.isEmpty()) {
            return cur;
        }
        if (IssueKeys.closesOnCleanReport(def.get())) {
            // R15b call 3: only the report raises it, so only a report that does not raise it closes it.
            return ownWindow && IssueKeys.REPORT.equals(pass.writer())
                    ? close(cur, r, pass.nowIso(), REASON_CLEARED, null) : cur;
        }
        Resolve how = def.get().resolve();
        if (how == Resolve.ON_REVIEW || how == Resolve.NEVER_AUTO) {
            return cur;
        }
        if (liveReadsReport && how == Resolve.AFTER_HOLD_DOWN && detectedKeys.contains(nk)) {
            // The live pass still sees the condition, so the report row keeps its claim.
            return resetCounters(cur, r);
        }
        if (how == Resolve.ON_NEXT_CLEAN_BOOT) {
            return cleanBoot(cur, r, pass);
        }
        // AFTER_HOLD_DOWN
        if (IssueKeys.LIVE.equals(pass.writer())) {
            IssueKeyDef reading = IssueKeys.find(r.key(), IssueKeys.LIVE)
                    .or(() -> IssueKeys.builtinDefFor(r.key())).orElse(def.get());
            if (reading.detector() != null
                    && !detectorOn(reading.detector(), pass.detectors(), pass.backupTracking())) {
                return close(cur, r, pass.nowIso(), REASON_DETECTOR_OFF, null);
            }
            if (heldOpen(nk, reading, pass, cur, detectedKeys, true)) {
                return cur;
            }
            if (staleLogFromEarlierRun(r, nk, pass)) {
                return close(cur, r, pass.nowIso(), REASON_CLEARED, null);
            }
        } else if (!pass.evaluatedKeys().contains(nk)) {
            return cur;
        }
        return holdDown(cur, r, pass, def.get());
    }

    /**
     * The holds both close paths share: the input block is missing, a missing backup ended the backup check early,
     * or the disk projection is unusable or in its hysteresis band. {@code openMissingBackupHolds} is set on the
     * live pass only. That pass also reads report-window rows (a report's ISSUE.BACKUP.* row), and the rule pass
     * raises the missing backup, so an open missing-backup row holds them. A legacy live-window row cannot reach
     * this: no def names an ISSUE.* key there.
     */
    private boolean heldOpen(String nk, IssueKeyDef def, Pass pass, List<IssuesLiveRecord> cur,
            Set<String> detectedKeys, boolean openMissingBackupHolds) {
        if (def.inputBlock() != null && !hasBlock(pass.ops(), def.inputBlock())) {
            return true;
        }
        if (nk.startsWith(BACKUP_PREFIX) && !nk.equals(BACKUP_NOT_FOUND) && detectedKeys.contains(BACKUP_NOT_FOUND)) {
            // A missing backup ends the backup check early, so the other backup keys were not looked at.
            return true;
        }
        if (nk.startsWith(BACKUP_RULE_PREFIX) && !nk.equals(BACKUP_NOT_FOUND_RULE_KEY)
                && (detectedKeys.contains(BACKUP_NOT_FOUND_RULE_KEY)
                || (openMissingBackupHolds && hasActiveRow(cur, BACKUP_NOT_FOUND_RULE_KEY)))) {
            return true;
        }
        return (nk.equals(DISK_FILL_KEY) || nk.equals(DISK_FILL_RULE_KEY)) && !diskFillClear(pass);
    }

    /**
     * A stale-log row last seen before this process started was saved by an earlier run. The log is fresh now, so
     * the first live check that looks closes it; the hold-down is for a row this run raised and may see flap.
     */
    private static boolean staleLogFromEarlierRun(IssuesLiveRecord r, String nk, Pass pass) {
        if (pass.runStart() == null || !(nk.equals("LOG_STALE") || nk.equals("ISSUE.LOG.STALE"))) {
            return false;
        }
        Instant seen = Pass.tryParse(r.lastSeen() != null && !r.lastSeen().isBlank() ? r.lastSeen() : r.firstSeen());
        return seen != null && seen.isBefore(pass.runStart());
    }

    /** The pass and minute limits every hold-down close counts against; the lag family has its own. */
    private List<IssuesLiveRecord> holdDown(List<IssuesLiveRecord> cur, IssuesLiveRecord r, Pass pass, IssueKeyDef def) {
        boolean lag = LAG_FAMILY.equals(def.family());
        int passes = (int) limits.value(lag ? "limit.issue.lag_hold_down_passes" : "limit.issue.hold_down_passes");
        long minutes = (long) limits.value(lag ? "limit.issue.lag_hold_down_minutes" : "limit.issue.hold_down_minutes");
        return countDown(cur, r, pass, passes, minutes);
    }

    /**
     * The def of a row: a rule row finds its rule id's def (the pattern def for official and local rows), any other
     * row is matched by key in {@code window}.
     */
    private static Optional<IssueKeyDef> defOf(IssuesLiveRecord row, String window) {
        return row.ruleId().isBlank() ? IssueKeys.find(row.key(), window) : IssueKeys.find(row);
    }

    private List<IssuesLiveRecord> clearRuleRow(
            List<IssuesLiveRecord> cur, IssuesLiveRecord r, Pass pass, String nk, Set<String> detectedKeys) {
        if (!IssueKeys.RULE.equals(pass.writer()) || !windowOf(r).equals(pass.window())) {
            return cur;
        }
        IssueKeyDef def = IssueKeys.find(r).orElse(null);
        boolean builtin = IssueKeys.BUILTIN_SOURCE.equalsIgnoreCase(r.ruleSource());
        if (!builtin || def == null || IssueKeys.RULE_ROW_KEY.equals(def.key())) {
            // Official and local rows, and a built-in id with no def of its own: the author's pass count, no minute floor.
            return pass.evaluatedKeys().contains(nk)
                    ? countDown(cur, r, pass, Math.max(1, r.ruleResolveAfter()), 0)
                    : cur;
        }
        return clearBuiltinRuleRow(cur, r, pass, nk, detectedKeys, def);
    }

    /** A built-in rule row closes the way the old key it replaced did. */
    private List<IssuesLiveRecord> clearBuiltinRuleRow(List<IssuesLiveRecord> cur, IssuesLiveRecord r, Pass pass,
            String nk, Set<String> detectedKeys, IssueKeyDef def) {
        Resolve how = def.resolve();
        if (how == Resolve.ON_REVIEW || how == Resolve.NEVER_AUTO) {
            return cur;
        }
        // A switched-off check closes its rows even though its rule did not run.
        if (def.detector() != null && !detectorOn(def.detector(), pass.detectors(), pass.backupTracking())) {
            return close(cur, r, pass.nowIso(), REASON_DETECTOR_OFF, null);
        }
        if (!pass.evaluatedKeys().contains(nk)) {
            return cur;
        }
        if (how == Resolve.ON_NEXT_CLEAN_BOOT) {
            return cleanBoot(cur, r, pass);
        }
        if (heldOpen(nk, def, pass, cur, detectedKeys, false)) {
            return cur;
        }
        if (staleLogFromEarlierRun(r, nk, pass)) {
            return close(cur, r, pass.nowIso(), REASON_CLEARED, null);
        }
        if (MOD_LOG_RULE.equals(r.ruleId())) {
            // A mod row closes on the first clean boot, but only when the live log scan has read that boot's log and
            // this mod's own newest error (from the full mod_log_errors block, not the capped peek) is known and
            // older than the boot. Anything else uses the hold-down below.
            Instant done = cleanBootDone(pass.startupProfile());
            Long lastError = modLastErrorEpoch(pass.ops(), r.legacyKey());
            if (scannedAfter(pass.ops(), done) && lastError != null
                    && errorBeforeBoot(pass.startupProfile(), done, lastError)) {
                return close(cur, r, pass.nowIso(), REASON_CLEAN_BOOT, null);
            }
        }
        return holdDown(cur, r, pass, def);
    }

    private List<IssuesLiveRecord> countDown(
            List<IssuesLiveRecord> cur, IssuesLiveRecord r, Pass pass, int holdPasses, long holdMinutes) {
        int passes = r.clearPasses() + 1;
        Instant since = Pass.tryParse(r.clearSince());
        String sinceIso = since != null ? r.clearSince() : pass.nowIso();
        Instant from = since != null ? since : pass.now();
        long minutes = Duration.between(from, pass.now()).toMinutes();
        if (passes >= holdPasses && minutes >= holdMinutes) {
            return close(cur, r, pass.nowIso(), REASON_CLEARED, null);
        }
        return replace(cur, r, r.toBuilder().clearPasses(passes).clearSince(sinceIso).build());
    }

    private List<IssuesLiveRecord> resetCounters(List<IssuesLiveRecord> cur, IssuesLiveRecord r) {
        if (r.clearPasses() == 0 && r.clearSince() == null) {
            return cur;
        }
        return replace(cur, r, r.toBuilder().clearPasses(0).clearSince(null).build());
    }

    /**
     * When the last boot finished, if it was a clean one: not failed and no mod-load error or warning. Null when
     * there is no finished boot or it was not clean.
     */
    public static Instant cleanBootDone(JsonObject profile) {
        if (profile == null) {
            return null;
        }
        Instant done = Pass.tryParse(Json.str(profile, "done_at", ""));
        if (done == null) {
            return null;
        }
        if ("failed".equalsIgnoreCase(Json.str(profile, "status", "")) || hasModLoadEntry(profile, "errors")
                || hasModLoadEntry(profile, "warnings")) {
            return null;
        }
        return done;
    }

    /**
     * The newest error time for the mod named by a {@code MOD-<mod>} legacy key, or by the {@code MOD_LOG:<mod>}
     * key older builds wrote for an entry with no id; null when unknown.
     */
    private static Long modLastErrorEpoch(JsonObject ops, String legacyKey) {
        String prefix = legacyKey == null ? null : legacyKey.startsWith("MOD-") ? "MOD-"
                : legacyKey.startsWith("MOD_LOG:") ? "MOD_LOG:" : null;
        if (prefix == null || legacyKey.length() == prefix.length() || ops == null
                || !ops.has(OpsCacheSchema.MOD_LOG_ERRORS) || !ops.get(OpsCacheSchema.MOD_LOG_ERRORS).isJsonObject()) {
            return null;
        }
        String mod = legacyKey.substring(prefix.length());
        JsonObject block = ops.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS);
        if (!block.has(OpsCacheSchema.MOD_LOG_ENTRIES) || !block.get(OpsCacheSchema.MOD_LOG_ENTRIES).isJsonArray()) {
            return null;
        }
        Long newest = null;
        for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES)) {
            if (!el.isJsonObject() || !mod.equals(Json.str(el.getAsJsonObject(), "mod_id", ""))
                    || !el.getAsJsonObject().has("last_seen_epoch")) {
                continue;
            }
            long epoch = el.getAsJsonObject().get("last_seen_epoch").getAsLong();
            newest = newest == null ? epoch : Math.max(newest, epoch);
        }
        return newest;
    }

    /**
     * True when an error line was logged before the clean boot began. An error written while that boot ran (a jar
     * that complains at every start, before "Done!") is this boot's own and has not been fixed. The boot began
     * {@code total_sec} before it finished; without that figure the boot counts from its end.
     */
    public static boolean errorBeforeBoot(JsonObject profile, Instant done, long errorEpoch) {
        long start = done.getEpochSecond();
        if (profile != null && profile.has("total_sec") && profile.get("total_sec").isJsonPrimitive()) {
            double sec = profile.get("total_sec").getAsDouble();
            if (sec > 0) {
                start = done.getEpochSecond() - (long) Math.ceil(sec);
            }
        }
        return errorEpoch < start;
    }

    /**
     * True when the live mod log scan last ran after the given boot finished. Until then the scan has not read the new
     * log, so a mod that errors at startup must not be closed only to be reopened. False when there is no boot.
     */
    public static boolean scannedAfter(JsonObject ops, Instant bootDone) {
        if (bootDone == null || ops == null || !ops.has(OpsCacheSchema.MOD_LOG_ERRORS)
                || !ops.get(OpsCacheSchema.MOD_LOG_ERRORS).isJsonObject()) {
            return false;
        }
        Instant scanned = Pass.tryParse(Json.str(ops.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS), OpsCacheSchema.MOD_LOG_LIVE_SCANNED_AT, ""));
        return scanned != null && scanned.isAfter(bootDone);
    }

    /** Closes on the first boot that finished after the row was last seen and logged no mod-load error. */
    private List<IssuesLiveRecord> cleanBoot(List<IssuesLiveRecord> cur, IssuesLiveRecord r, Pass pass) {
        Instant done = cleanBootDone(pass.startupProfile());
        if (done == null) {
            return cur;
        }
        Instant seen = Pass.tryParse(r.lastSeen() != null && !r.lastSeen().isBlank() ? r.lastSeen() : r.firstSeen());
        if (seen != null && !done.isAfter(seen)) {
            return cur;
        }
        return close(cur, r, pass.nowIso(), REASON_CLEAN_BOOT, null);
    }

    private static boolean hasModLoadEntry(JsonObject profile, String field) {
        if (!profile.has(field) || !profile.get(field).isJsonArray()) {
            return false;
        }
        JsonArray arr = profile.getAsJsonArray(field);
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject o = el.getAsJsonObject();
            if (Json.str(o, "kind", "").toLowerCase(Locale.ROOT).startsWith(MOD_LOAD_PREFIX)
                    || Json.str(o, "id", "").toLowerCase(Locale.ROOT).startsWith(MOD_LOAD_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    /**
     * False while the projection is unusable or sits in the band just above the warn line, so a number hovering
     * at the line does not open and close the row on every pass.
     */
    private boolean diskFillClear(Pass pass) {
        JsonObject proj = pass.ops().getAsJsonObject("disk_projection");
        if (proj == null) {
            return false;
        }
        String verdict = Json.str(proj, "verdict", "");
        if (DiskProjectionAnalyzer.VERDICT_INSUFFICIENT.equalsIgnoreCase(verdict)
                || DiskProjectionAnalyzer.CONFIDENCE_INSUFFICIENT.equalsIgnoreCase(Json.str(proj, "confidence", ""))) {
            return false;
        }
        if (DiskProjectionAnalyzer.VERDICT_FILLING.equalsIgnoreCase(verdict) && proj.has("days_until_full")
                && proj.get("days_until_full").isJsonPrimitive()
                && proj.get("days_until_full").getAsJsonPrimitive().isNumber()) {
            double days = proj.get("days_until_full").getAsDouble();
            double warn = pass.diskFillWarnDays() > 0 ? pass.diskFillWarnDays()
                    : limits.value("limit.disk.fill_warn_days");
            double margin = limits.value("limit.disk.fill_clear_margin_days");
            return !(days > warn && days <= warn + margin);
        }
        return true;
    }

    /**
     * The live-window keys and prefixes a live pass over {@code ops} looks at: detector on and input block
     * present (or no input block). The clear step reads the same defs row by row.
     */
    public static Set<String> liveEvaluatedKeys(JsonObject ops, DetectorSettings detectors, boolean backupTracking) {
        DetectorSettings d = detectors != null ? detectors : DetectorSettings.allOn();
        Set<String> out = new java.util.TreeSet<>();
        for (IssueKeyDef def : IssueKeys.ALL) {
            if (!IssueKeys.LIVE.equals(def.window()) || !def.writers().contains(IssueKeys.LIVE)) {
                continue;
            }
            if (def.detector() != null && !detectorOn(def.detector(), d, backupTracking)) {
                continue;
            }
            if (def.inputBlock() != null && !hasBlock(ops, def.inputBlock())) {
                continue;
            }
            out.add(def.key());
        }
        return out;
    }

    private static boolean detectorOn(String detector, DetectorSettings d, boolean backupTracking) {
        return switch (detector) {
            case "clientOnServer" -> d.clientOnServer();
            case "externalKill" -> d.externalKill();
            case "silentFail" -> d.silentFail();
            case "worldPressure" -> d.worldPressure();
            case "joinClinic" -> d.joinClinic();
            case "worldRisk" -> d.worldRisk();
            case "backupTracking" -> backupTracking;
            default -> true;
        };
    }

    /** {@code block} may name alternatives as {@code a|b}: any one present counts. */
    private static boolean hasBlock(JsonObject ops, String block) {
        if (ops == null) {
            return false;
        }
        for (String b : block.split("\\|")) {
            if (ops.has(b) && ops.get(b).isJsonObject()) {
                return true;
            }
        }
        return false;
    }

    private static List<IssuesLiveRecord> close(
            List<IssuesLiveRecord> cur, IssuesLiveRecord r, String nowIso, String reason, String supersededBy) {
        List<IssuesLiveRecord> next = IssuesLiveStore.resolve(cur, r.key(), r.window(), nowIso);
        List<IssuesLiveRecord> out = new ArrayList<>(next.size());
        String want = slot(r);
        for (IssuesLiveRecord x : next) {
            if (slot(x).equals(want) && IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(x.status())) {
                x = x.toBuilder().resolvedReason(reason).supersededBy(supersededBy)
                        .clearPasses(0).clearSince(null).build();
            }
            out.add(x);
        }
        return out;
    }

    private static List<IssuesLiveRecord> replace(List<IssuesLiveRecord> cur, IssuesLiveRecord old, IssuesLiveRecord next) {
        List<IssuesLiveRecord> out = new ArrayList<>(cur.size());
        String want = slot(old);
        for (IssuesLiveRecord x : cur) {
            out.add(slot(x).equals(want) ? next : x);
        }
        return out;
    }

    private static String slot(IssuesLiveRecord r) {
        return r.normalizedKey() + "|" + windowOf(r);
    }

    private static String windowOf(IssuesLiveRecord r) {
        return r.window() == null ? "" : r.window().trim();
    }

}
