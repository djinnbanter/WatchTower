package dev.mcstatus.watchtower.core.ops.issues;

import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyDef.Match;
import dev.mcstatus.watchtower.core.rulebook.RulebookSchema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The table of every issue key the code raises: for each key, the window that owns it, its family and how it
 * closes. {@link IssueLifecycle} reads it to adopt windowless rows and to decide hold-down, supersede and
 * clean-boot closes. The window names here are the ones every pass and the rule sink write on their rows.
 */
public final class IssueKeys {

    public static final String LIVE = "live";
    public static final String REPORT = "report";
    public static final String RULE = "rule";
    public static final String NOTICE = "notice";
    public static final String ADMIN = "admin";
    /** Label of the pattern def that covers rule rows (a row with a rule id). */
    public static final String RULE_ROW_KEY = "RULE_ROW";
    /** The {@code rule_source} word of a rule the program ships. Only these rows use the per-id defs below. */
    public static final String BUILTIN_SOURCE = "builtin";
    /** Label of the pattern def that covers report rows of local and official {@code window: report} rules. */
    public static final String REPORT_RULE_ROW_KEY = "REPORT_RULE_ROW";

    /**
     * R15b call 3: the report-window def whose rows close on the first report that does not raise them (the
     * local report-row def; D53 gave the four report-only ids back their live hold-down). Only the report raises
     * them, so no live or rule pass counts them down; until a clean report, they wait as {@link Resolve#ON_REVIEW}
     * rows do. Filled by {@link #build}, so it is declared before {@link #ALL}.
     */
    private static final Set<IssueKeyDef> CLOSE_ON_CLEAN_REPORT = Collections.newSetFromMap(new IdentityHashMap<>());

    public static final List<IssueKeyDef> ALL = List.copyOf(build());

    private IssueKeys() {
    }

    private static List<IssueKeyDef> build() {
        List<IssueKeyDef> d = new ArrayList<>();
        Resolve hold = Resolve.AFTER_HOLD_DOWN;

        // Lag: one row at a time in the live window only. The report writes all three keys together.
        for (String k : List.of("TICK_LAG", "MSPT_HIGH", "TPS_LOW")) {
            d.add(new IssueKeyDef(k, Match.EXACT, "lag", true, Set.of(LIVE), LIVE, hold, "lag_issues", null, null));
            d.add(report(k, "lag", false));
        }
        d.add(new IssueKeyDef("LOG_STALE", Match.EXACT, null, false, Set.of(LIVE), LIVE, hold, "log_stale", null, null));
        d.add(report("LOG_STALE", null, false));
        d.add(new IssueKeyDef("DISK_FILL_PROJECTED", Match.EXACT, "disk", false, Set.of(LIVE), LIVE, hold,
                "disk_projection", null, null));
        d.add(report("DISK_FILL_PROJECTED", "disk", false));
        d.add(new IssueKeyDef("DISK_HIGH", Match.EXACT, "disk", false, Set.of(LIVE), LIVE, hold, "disk_jump", null, null));
        d.add(report("DISK_HIGH", "disk", false));

        for (String k : List.of("BACKUP_NOT_FOUND", "BACKUP_STALE", "BACKUP_VERIFY_FAILED")) {
            // A missing backup can also come from the external heartbeat, so that block counts as its input too.
            String block = "BACKUP_NOT_FOUND".equals(k) ? "backups_live|backup_external" : "backups_live";
            d.add(new IssueKeyDef(k, Match.EXACT, "backup", false, Set.of(LIVE), LIVE, hold, block,
                    "backupTracking", null));
        }
        d.add(report("BACKUP_NOT_FOUND", "backup", false));
        d.add(report("BACKUP_STALE", "backup", false));

        d.add(new IssueKeyDef("STORAGE_FALLBACK", Match.EXACT, null, false, Set.of(LIVE), LIVE, hold, null, null, null));
        d.add(new IssueKeyDef("SOFT_HANG", Match.EXACT, null, false, Set.of(LIVE), LIVE, hold, null, null, null));

        // Live prefixes. MOD-<mod> is the mod-issue key (no rank since R44).
        d.add(prefix("MOD-*", "mod_issues", null));
        d.add(prefix("MOD_JAR_DRIFT:*", "mods_inventory", null));
        // The client-only check reads mods_light, or the Modrinth scan when mods_light is missing.
        d.add(prefix("CLIENT_ON_SERVER:*", "mods_light|modrinth_scan", "clientOnServer"));
        d.add(prefix("EXTERNAL_KILL:*", "external_kill", "externalKill"));
        d.add(prefix("SILENT_FAIL:*", "silent_fails", "silentFail"));
        d.add(prefix("WORLD_PRESSURE:*", "world_pressure", "worldPressure"));
        d.add(prefix("JOIN_SYNC:*", "join_clinic", "joinClinic"));
        d.add(prefix("WORLD_RISK_DISABLED:*", "mods_light", "worldRisk"));

        // Report side of the MOD_ family. The live loop used to close these on the next pass.
        d.add(new IssueKeyDef("MOD_*", Match.PREFIX, null, false, Set.of(REPORT), REPORT, hold, null, null, null));
        // R11: MOD_RUNTIME_CREATE became this crash rule id (the Create rule replaces it). A carried history row keeps
        // the lifecycle of the MOD_* report key it was: it clears after the hold-down.
        d.add(new IssueKeyDef("crash.create.contraption-null-axis", Match.EXACT, null, false, Set.of(REPORT), REPORT,
                hold, null, null, null));
        d.add(new IssueKeyDef("MOD_LOAD_FAILED", Match.EXACT, null, false, Set.of(REPORT), REPORT,
                Resolve.ON_NEXT_CLEAN_BOOT, null, null, null));

        for (String k : List.of("SERVER_DOWN", "ABNORMAL_STOP", "MANUAL_REBOOT", "SESSION_ATTACH",
                "SESSION_ATTACH_HISTORICAL", "OOM", "OOM_NATIVE", "OOM_HEAP", "CRASH_REPORT", "MEM_LOW", "PANEL_DOWN",
                "GC_PRESSURE", "SECURITY_BACKDOOR_MOD", "BACKUP_NOT_CONFIGURED", "DH_PREGEN_STALL",
                "DH_PREGEN_THROTTLE", "CHUNKY_PREGEN_STALL", "CHUNKY_PREGEN_THROTTLE", "CHUNKY_PREGEN_DEGRADED",
                "CHUNK_GEN_DURING_PREGEN", "CORRUPTED_MOD_JAR", "CONFIG_CORRUPT", "FORENSICS_INDEX_STALE")) {
            d.add(new IssueKeyDef(k, Match.EXACT, null, false, Set.of(REPORT), REPORT, Resolve.ON_REVIEW,
                    null, null, null));
        }

        addReportWindowDefs(d);
        addBuiltinRuleDefs(d);
        // R15b M3 (D23): a row a local or official window: report rule adds. The report merge stores the rule id as
        // the key and no rule id, so no def above names it; it closes on the first report that does not raise it.
        d.add(closedByCleanReport(new IssueKeyDef(REPORT_RULE_ROW_KEY, Match.PATTERN, null, false, Set.of(REPORT),
                REPORT, Resolve.ON_REVIEW, null, null, IssueKeys::isReportRuleRow)));
        // Last: official and local rule rows, and any built-in id not declared above.
        d.add(new IssueKeyDef(RULE_ROW_KEY, Match.PATTERN, null, false, Set.of(RULE), LIVE, hold, null, null,
                r -> !r.ruleId().isBlank()));
        d.add(new IssueKeyDef("ISSUE.RULEBOOK.*", Match.PREFIX, null, false, Set.of(NOTICE), LIVE,
                Resolve.NEVER_AUTO, null, null, null));
        return d;
    }

    /**
     * R11 A19: the report window's rows under their new ids, named as rule-id literals (R15b M3; each is
     * {@link IssueIdMoves#report} of its old key). Each id keeps the lifecycle the old report key had (D53 kept it
     * for the four report-only ids too). A row of an id the live rule also raises (the log check, the disk
     * projection, the backup checks) is claimed by the live pass, see {@code IssueLifecycle#claimOtherWindowRow}.
     */
    private static void addReportWindowDefs(List<IssueKeyDef> d) {
        String[][] holdDown = {
                {"issue.log.stale", null}, {"issue.disk.fill-projected", "disk"}, {"issue.backup.not-found", "backup"},
                {"issue.backup.stale", "backup"}, {"issue.mod.update-conflict", null}};
        for (String[] r : holdDown) {
            d.add(report(r[0], r[1], false));
        }
        // R15b D53: three of the four ids only the report raises. They keep HEAD's lifecycle: a live pass that no
        // longer sees them closes them after the hold-down (the full report runs only at Initial discovery).
        for (String[] r : new String[][] {{"issue.disk.high", "disk"}, {"issue.lag.cant-keep-up", "lag"},
                {"issue.lag.mspt-now", "lag"}}) {
            d.add(report(r[0], r[1], false));
        }
        // D15: issue.lag.tps-low on its own line, out of the lag hold-down group. No live rule raises it; D53 keeps
        // the live hold-down close.
        d.add(report("issue.lag.tps-low", "lag", false));
        d.add(new IssueKeyDef("issue.mod.load-failed", Match.EXACT, null, false, Set.of(REPORT), REPORT,
                Resolve.ON_NEXT_CLEAN_BOOT, null, null, null));
        for (String k : List.of("issue.server.down", "issue.server.abnormal-stop", "issue.host.manual-reboot",
                "issue.session.attach", "issue.session.attach-historical", "issue.memory.oom",
                "issue.memory.oom-native", "issue.memory.oom-heap", "issue.memory.oom-metaspace",
                "issue.crash.report-waiting", "issue.memory.low",
                "issue.panel.down", "issue.gc.pressure", "issue.security.backdoor-mod", "issue.backup.not-configured",
                "issue.pregen.dh-stall", "issue.pregen.dh-throttle", "issue.pregen.chunky-stall",
                "issue.pregen.chunky-throttle", "issue.pregen.chunky-degraded", "issue.pregen.chunk-errors",
                "issue.mod.corrupt-jar", "issue.config.corrupt", "issue.mod.index-stale")) {
            d.add(new IssueKeyDef(k, Match.EXACT, null, false, Set.of(REPORT), REPORT, Resolve.ON_REVIEW,
                    null, null, null));
        }
        // R15b call 5: the DR command's three rows under their rule ids. DR rows are never stored in issues_live
        // (DrBundlePackager), so nothing is carried; each id keeps the lifecycle its old key had.
        for (String k : List.of("issue.server.crash-loop", "issue.crash.report-missing")) {
            d.add(new IssueKeyDef(k, Match.EXACT, null, false, Set.of(REPORT), REPORT, Resolve.ON_REVIEW,
                    null, null, null));
        }
        d.add(new IssueKeyDef("issue.mod.set-changed", Match.EXACT, null, false, Set.of(REPORT), REPORT,
                Resolve.AFTER_HOLD_DOWN, null, null, null));
    }

    /**
     * One def per built-in issue rule id, with the family, exclusive flag, resolve mode, input block and detector
     * of the old key it replaces (Appendix A and the id map). A row of such a rule keeps that key's lifecycle.
     * A row key may carry grammar segments after the id; the def is found by the row's rule id.
     */
    private static void addBuiltinRuleDefs(List<IssueKeyDef> d) {
        Resolve hold = Resolve.AFTER_HOLD_DOWN;
        for (String id : List.of("issue.lag.tick", "issue.lag.mspt-high")) {
            d.add(builtinRule(id, "lag", true, hold, "lag_issues", null));
        }
        // D15: out of the live lag loop. No live rule raises it; this def only mirrors the old TPS_LOW key for a rule
        // row, and its report row uses the report-window def above (R15b M3).
        d.add(builtinRule("issue.lag.tps-low", "lag", true, hold, "lag_issues", null));
        // The report's half of the lag split: the old TICK_LAG's input block, and it never replaces the live rows.
        d.add(builtinRule("issue.lag.cant-keep-up", "lag", false, hold, "lag_issues", null));
        d.add(builtinRule("issue.lag.mspt-now", "lag", false, hold, "lag_issues", null));
        d.add(builtinRule("issue.log.stale", null, false, hold, "log_stale", null));
        d.add(builtinRule("issue.disk.jump", "disk", false, hold, "disk_jump", null));
        d.add(builtinRule("issue.disk.high", "disk", false, hold, "disk_jump", null));
        d.add(builtinRule("issue.disk.fill-projected", "disk", false, hold, "disk_projection", null));
        for (String id : List.of("issue.backup.not-found", "issue.backup.stale", "issue.backup.verify-failed")) {
            String block = "issue.backup.not-found".equals(id) ? "backups_live|backup_external" : "backups_live";
            d.add(builtinRule(id, "backup", false, hold, block, "backupTracking"));
        }
        d.add(builtinRule("issue.server.soft-hang", null, false, hold, null, null));
        d.add(builtinRule("issue.mod.log", null, false, hold, "mod_issues", null));
        d.add(builtinRule("issue.mod.jar-drift", null, false, hold, "mods_inventory", null));
        d.add(builtinRule("issue.mod.wrong-loader", null, false, hold, "mods_inventory", null));
        d.add(builtinRule("issue.mod.wrong-loader-forge", null, false, hold, "mods_inventory", null));
        d.add(builtinRule("issue.mod.client-on-server", null, false, hold, "mods_light|modrinth_scan",
                "clientOnServer"));
        for (String id : List.of("issue.external.oom", "issue.external.panel-watchdog", "issue.external.other")) {
            d.add(builtinRule(id, null, false, hold, "external_kill", "externalKill"));
        }
        for (String id : List.of("issue.script.kubejs", "issue.script.crafttweaker", "issue.script.datapack-json",
                "issue.script.datapack-registry", "issue.script.datapack-vanilla", "issue.script.reload-failed")) {
            d.add(builtinRule(id, null, false, hold, "silent_fails", "silentFail"));
        }
        for (String id : List.of("issue.world.item-storm", "issue.world.mob-spike", "issue.world.chunk-save-backlog",
                "issue.world.pregen-outrunning-disk", "issue.world.heavy-chunk-generation",
                "issue.world.item-storm-critical", "issue.world.chunk-save-backlog-critical",
                "issue.world.pregen-outrunning-disk-critical")) {
            d.add(builtinRule(id, null, false, hold, "world_pressure", "worldPressure"));
        }
        d.add(builtinRule("issue.world.risk-disabled", null, false, hold, "mods_light", "worldRisk"));
        for (String id : List.of("issue.join.mismatched-channel", "issue.join.missing-mod", "issue.join.wrong-version",
                "issue.join.registry", "issue.join.unknown-pack", "issue.join.neoforge", "issue.join.fabric",
                "issue.join.forge", "issue.join.unknown")) {
            d.add(builtinRule(id, null, false, hold, "join_clinic", "joinClinic"));
        }
        d.add(builtinRule("issue.mod.load-failed", null, false, Resolve.ON_NEXT_CLEAN_BOOT, null, null));
        // Report-only keys: nothing in the live scan clears them, so they wait for the admin's review.
        for (String id : List.of("issue.server.down", "issue.server.abnormal-stop", "issue.host.manual-reboot",
                "issue.session.attach", "issue.session.attach-historical", "issue.memory.oom", "issue.memory.oom-heap",
                "issue.memory.oom-native", "issue.memory.low", "issue.crash.report-waiting", "issue.panel.down",
                "issue.gc.pressure", "issue.security.backdoor-mod", "issue.backup.not-configured",
                "issue.mod.update-conflict", "issue.mod.corrupt-jar", "issue.config.corrupt", "issue.mod.index-stale",
                "issue.pregen.dh-stall", "issue.pregen.dh-throttle", "issue.pregen.chunky-stall",
                "issue.pregen.chunky-degraded", "issue.pregen.chunky-throttle", "issue.pregen.chunk-errors")) {
            d.add(builtinRule(id, null, false, Resolve.ON_REVIEW, null, null));
        }
    }

    private static IssueKeyDef builtinRule(String id, String family, boolean exclusive, Resolve resolve,
            String block, String detector) {
        return new IssueKeyDef(id, Match.PATTERN, family, exclusive, Set.of(RULE), LIVE, resolve, block, detector,
                r -> BUILTIN_SOURCE.equalsIgnoreCase(r.ruleSource()) && id.equalsIgnoreCase(r.ruleId()));
    }

    private static IssueKeyDef report(String key, String family, boolean exclusive) {
        return new IssueKeyDef(key, Match.EXACT, family, exclusive, Set.of(REPORT), REPORT,
                Resolve.AFTER_HOLD_DOWN, null, null, null);
    }

    private static IssueKeyDef closedByCleanReport(IssueKeyDef def) {
        CLOSE_ON_CLEAN_REPORT.add(def);
        return def;
    }

    /**
     * A report-window row with no rule id whose key is a rule id no report def above declares: the row a local or
     * official {@code window: report} rule adds (FactsBuilder {@code addLocalRows}).
     */
    private static boolean isReportRuleRow(IssuesLiveRecord r) {
        String window = r.window() == null ? "" : r.window().trim();
        String key = r.key() == null ? "" : r.key().trim();
        return REPORT.equals(window) && r.ruleId().isBlank() && key.toLowerCase(Locale.ROOT).startsWith("issue.")
                && RulebookSchema.isValidRuleId(key) && find(key, REPORT).isEmpty();
    }

    /** True when a row of this def closes on the first report that does not raise it (R15b call 3). */
    public static boolean closesOnCleanReport(IssueKeyDef def) {
        return def != null && CLOSE_ON_CLEAN_REPORT.contains(def);
    }

    private static IssueKeyDef prefix(String key, String block, String detector) {
        return new IssueKeyDef(key, Match.PREFIX, null, false, Set.of(LIVE), LIVE, Resolve.AFTER_HOLD_DOWN,
                block, detector, null);
    }

    /** The best def for a key in one window: exact first, then the longest prefix. Window null tries live, then report. */
    public static Optional<IssueKeyDef> find(String key, String window) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        if (window == null) {
            Optional<IssueKeyDef> live = find(key, LIVE);
            return live.isPresent() ? live : find(key, REPORT);
        }
        IssueKeyDef best = null;
        for (IssueKeyDef def : ALL) {
            if (!def.window().equals(window) || !def.matches(key)) {
                continue;
            }
            if (def.match() == Match.EXACT) {
                return Optional.of(def);
            }
            if (best == null || def.prefixLength() > best.prefixLength()) {
                best = def;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * The built-in rule def declared for an id, by the id alone. A report row has no rule id, but under a moved id it
     * keeps the input block and detector the old live key had, so the live pass reads them from here.
     */
    public static Optional<IssueKeyDef> builtinDefFor(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        for (IssueKeyDef def : ALL) {
            if (def.match() == Match.PATTERN && !RULE_ROW_KEY.equals(def.key()) && def.key().equalsIgnoreCase(key)) {
                return Optional.of(def);
            }
        }
        return Optional.empty();
    }

    /** The best def in each window that declares the key. */
    public static List<IssueKeyDef> defsFor(String key) {
        List<IssueKeyDef> out = new ArrayList<>();
        find(key, LIVE).ifPresent(out::add);
        find(key, REPORT).ifPresent(out::add);
        return out;
    }

    /** A row with a rule id is a rule row; any other row is matched by key, live window. */
    public static Optional<IssueKeyDef> find(IssuesLiveRecord row) {
        if (row == null) {
            return Optional.empty();
        }
        for (IssueKeyDef def : ALL) {
            if (def.match() == Match.PATTERN && def.rowTest().test(row)) {
                return Optional.of(def);
            }
        }
        return find(row.key(), LIVE);
    }
}
