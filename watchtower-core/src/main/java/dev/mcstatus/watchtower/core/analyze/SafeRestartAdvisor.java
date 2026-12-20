package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Safe-to-restart checklist (1.1.2). Pure evaluation over existing signals — informational only.
 */
public final class SafeRestartAdvisor {

    public static final String VERDICT_SAFE = "safe";
    public static final String VERDICT_CAUTION = "caution";
    public static final String VERDICT_WAIT = "wait";

    public static final String SEV_PASS = "pass";
    public static final String SEV_INFO = "info";
    public static final String SEV_CAUTION = "caution";
    public static final String SEV_BLOCKER = "blocker";

    private static final int MAX_REASONS = 5;

    private SafeRestartAdvisor() {
    }

    /** The six reason families, in the order their rows were emitted before the rules took over. */
    private static List<String> reasonFamilies() {
        return List.of("restart.backup", "restart.pregen",
            "restart.players", "restart.disk", "restart.crash", "restart.health");
    }

    /** The two families of the pass rows (answered after the verdict is folded). */
    private static List<String> clearFamilies() {
        return List.of("restart.backup_ok", "restart.pregen_clear");
    }

    /** The reason ids each family may answer. Any other word makes the family fall back to the frozen answer. */
    private static Map<String, Set<String>> allowed() {
        return Map.of(
            "restart.backup", Set.of("backup_missing", "backup_stale", "backup_aging"),
            "restart.pregen", Set.of("pregen_active", "pregen_paused"),
            "restart.players", Set.of("players_online"),
            "restart.disk", Set.of("disk_critical", "disk_warn"),
            "restart.crash", Set.of("recent_crash", "unreviewed_crashes"),
            "restart.health", Set.of("health_critical"),
            "restart.backup_ok", Set.of("backup_ok"),
            "restart.pregen_clear", Set.of("pregen_clear"));
    }

    /**
     * The facts the advice bags carry. Set here, not by a fact producer, so the fact-supply check reads this
     * list. The backup facts are only set when backup tracking is on; the age facts only when an age is known.
     */
    public static Set<String> factNames() {
        return Set.of("restart.backup_age_hours", "restart.backup_over_warn", "restart.backup_over_soft",
                "restart.backup_unconfigured", "restart.backup_missing_status", "restart.backup_setup_seen",
                "restart.pregen_active",
                "restart.pregen_paused", "restart.players_online", "restart.disk_use_pct",
                "restart.disk_over_conf_warn", "restart.disk_nudge_active", "restart.crash_age_hours",
                "restart.crash_within_lookback", "restart.crash_undated", "restart.health_critical",
                "safe_restart.fold");
    }

    /**
     * Evaluate restart safety. Input bag fields (all optional except defaults):
     * last_backup, backup_external, backups_live, chunky_pregen, dh_pregen,
     * players_online, disk_use_pct, disk_nudge, crashes {unreviewed, latest_at},
     * scorecard_grade, health_status, backup_warn_days, disk_warn_pct, lookback_hours,
     * backup_tracking_enabled, now (ISO instant for tests).
     *
     * <p>The reasons come from the {@code advice.restart.*} rules (one family each); the verdict fold, the sort,
     * the cap and the words stay here. If no rule answers a family, or a rule answers with a word the family
     * does not allow, or an input is not a finite number, the frozen answer of that family decides.
     */
    public static JsonObject evaluate(JsonObject input, LimitResolver limits) {
        return evaluate(input, limits, null);
    }

    /** Same, and every family's decision is also put in {@code sink} when it is not null. */
    static JsonObject evaluate(JsonObject input, LimitResolver limits, Map<String, AdviceDecision> sink) {
        if (input == null) {
            input = new JsonObject();
        }
        Ctx c = new Ctx(input, limits);
        Instant now = c.now;
        int warnDays = c.warnDays;
        boolean tracking = c.tracking;
        BackupAge backup = c.backup;
        int players = c.players;
        Double diskPct = c.diskPct;
        boolean pregenActive = c.pregenActive;
        String latestCrashAt = c.latestCrashAt;

        Map<String, AdviceDecision> decisions = decide(c, limits, reasonFamilies(), null);
        if (sink != null) {
            sink.putAll(decisions);
        }
        List<Reason> reasons = new ArrayList<>();
        for (String family : reasonFamilies()) {
            Reason r = reasonOf(c, family, decisions.get(family));
            if (r != null) {
                reasons.add(r);
            }
        }

        String verdict = VERDICT_SAFE;
        for (Reason r : reasons) {
            if (SEV_BLOCKER.equals(r.severity)) {
                verdict = VERDICT_WAIT;
                break;
            }
            if (SEV_CAUTION.equals(r.severity)) {
                verdict = VERDICT_CAUTION;
            }
        }

        reasons.sort(Comparator.comparingInt(SafeRestartAdvisor::severityRank));

        List<Reason> visible = new ArrayList<>();
        for (Reason r : reasons) {
            if (!SEV_PASS.equals(r.severity)) {
                visible.add(r);
            }
        }
        if (VERDICT_SAFE.equals(verdict)) {
            // Keep card useful when everything is clear.
            Map<String, AdviceDecision> clear = decide(c, limits, clearFamilies(), verdict);
            if (sink != null) {
                sink.putAll(clear);
            }
            Reason ok = reasonOf(c, "restart.backup_ok", clear.get("restart.backup_ok"));
            if (ok != null) {
                visible.add(0, ok);
            }
            Reason pc = reasonOf(c, "restart.pregen_clear", clear.get("restart.pregen_clear"));
            if (pc != null) {
                visible.add(pc);
            }
        }

        if (visible.size() > MAX_REASONS) {
            visible = new ArrayList<>(visible.subList(0, MAX_REASONS));
        }

        String headline;
        String summary;
        Reason lead = firstNonPass(reasons);
        if (VERDICT_WAIT.equals(verdict)) {
            headline = RulebookText.say("text.advice.restart.headline_wait", RulebookText.values());
            summary = lead != null
                    ? RulebookText.say("text.advice.restart.lead_summary", RulebookText.values("label", lead.label, "detail", lead.detail))
                    : RulebookText.say("text.common.restart_wait_fallback", RulebookText.values());
        } else if (VERDICT_CAUTION.equals(verdict)) {
            headline = RulebookText.say("text.advice.restart.headline_caution", RulebookText.values());
            summary = lead != null
                    ? RulebookText.say("text.advice.restart.lead_summary", RulebookText.values("label", lead.label, "detail", lead.detail))
                    : RulebookText.say("text.advice.restart.caution_fallback", RulebookText.values());
        } else {
            headline = RulebookText.say("text.advice.restart.headline_safe", RulebookText.values());
            summary = RulebookText.say("text.common.restart_safe_summary", RulebookText.values());
        }

        JsonObject out = new JsonObject();
        out.addProperty("verdict", verdict);
        out.addProperty("headline", headline);
        out.addProperty("summary", summary);

        // Preserve checked_at when the checklist is unchanged so Overview freshness
        // badges don't reset to "just now" on every meta poll.
        String checkedAt = now.toString();
        JsonObject previous = obj(input, "previous");
        if (previous != null
                && verdict.equals(Json.str(previous, "verdict", null))
                && headline.equals(Json.str(previous, "headline", null))
                && summary.equals(Json.str(previous, "summary", null))
                && reasonsFingerprint(visible).equals(reasonsFingerprint(previousReasons(previous)))) {
            String prevAt = Json.str(previous, "checked_at", null);
            if (prevAt != null && !prevAt.isBlank()) {
                checkedAt = prevAt;
            }
        }
        out.addProperty("checked_at", checkedAt);

        JsonArray arr = new JsonArray();
        for (Reason r : visible) {
            arr.add(r.toJson());
        }
        out.add("reasons", arr);

        JsonObject context = new JsonObject();
        context.addProperty("players_online", players);
        if (backup.ageHours != null) {
            context.addProperty("backup_age_hours", round1(backup.ageHours));
        }
        if (diskPct != null) {
            context.addProperty("disk_use_pct", diskPct);
        }
        context.addProperty("pregen_active", pregenActive);
        if (latestCrashAt != null) {
            context.addProperty("latest_crash_at", latestCrashAt);
        }
        out.add("context", context);
        return out;
    }

    // ---- the rule pass ----------------------------------------------------------------------------------

    /**
     * One answer per family. The rules decide, with the caller's limits; the frozen answer decides a family when
     * no rule does, and every family when an input number is not finite (a bag cannot hold it).
     */
    private static Map<String, AdviceDecision> decide(Ctx c, LimitResolver limits, List<String> families,
                                                      String fold) {
        AdviceFallback frozen = (family, facts) -> frozenAnswer(c, family);
        Map<String, AdviceDecision> out = new LinkedHashMap<>();
        if (c.nonFinite) {
            for (String family : families) {
                out.put(family, frozen.answer(family, null));
            }
            return out;
        }
        Facts bag = fold == null ? reasonBag(c) : clearBag(c, fold);
        return AdviceRules.decideAll(bag, new java.util.LinkedHashSet<>(families), frozen, limits);
    }

    /** The advice bag for the six reason families. */
    static Facts reasonBag(JsonObject input, LimitResolver limits) {
        return reasonBag(new Ctx(input == null ? new JsonObject() : input, limits));
    }

    /** The advice bag for the two pass families: the reason bag plus the folded verdict. */
    static Facts clearBag(JsonObject input, LimitResolver limits, String fold) {
        return clearBag(new Ctx(input == null ? new JsonObject() : input, limits), fold);
    }

    private static Facts clearBag(Ctx c, String fold) {
        return reasonBag(c).toBuilder(FactCatalogue.builtin()).put("safe_restart.fold", fold).build();
    }

    private static Facts reasonBag(Ctx c) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin())
                .put("restart.pregen_active", c.pregenActive)
                .put("restart.pregen_paused", c.pregenPaused)
                .put("restart.health_critical", c.healthCritical)
                .put("restart.disk_nudge_active", c.diskNudgeActive)
                .put("restart.disk_over_conf_warn", c.diskPct != null && c.diskPct >= c.diskWarnPct)
                .put("restart.crash_undated", c.unreviewed > 0 && c.latestCrashAt == null);
        AdviceBags.putFinite(b, "restart.players_online", c.players);
        if (c.diskPct != null) {
            AdviceBags.putFinite(b, "restart.disk_use_pct", c.diskPct);
        }
        if (c.tracking) {
            if (c.backup.ageHours != null) {
                double age = c.backup.ageHours;
                AdviceBags.putFinite(b, "restart.backup_age_hours", age);
                b.put("restart.backup_over_warn", age > c.warnHours);
                b.put("restart.backup_over_soft",
                        c.backup.stale || age >= c.softHours || "stale".equals(c.backup.status));
            } else {
                b.put("restart.backup_unconfigured", c.unconfiguredNoExternal);
                b.put("restart.backup_missing_status", c.missing || c.backup.status == null || c.unconfigured);
                b.put("restart.backup_setup_seen", c.backupSetupSeen());
            }
        }
        if (c.unreviewed > 0 && c.hoursAgo != null) {
            AdviceBags.putFinite(b, "restart.crash_age_hours", c.hoursAgo);
            if (c.hoursAgo >= 0 && c.hoursAgo <= c.lookbackHours) {
                b.put("restart.crash_within_lookback", true);
            } else if (c.hoursAgo > c.lookbackHours) {
                b.put("restart.crash_within_lookback", false);
            }
        }
        return b.build();
    }

    /**
     * Today's reason for each family, frozen. It is the answer of last resort for the rule pass and the reference
     * the grid test compares the rules against. It goes with the Java audit (R15).
     */
    private static AdviceDecision frozenAnswer(Ctx c, String family) {
        return switch (family) {
            case "restart.backup" -> {
                if (!c.tracking) {
                    yield AdviceDecision.none();
                }
                if (c.backup.ageHours == null) {
                    yield c.unconfiguredNoExternal || c.missing || c.backup.status == null || c.unconfigured
                            ? frozen("backup_missing", c.backupSetupSeen() ? "critical" : "warn") : AdviceDecision.none();
                }
                if (c.backup.stale || c.backup.ageHours >= c.softHours || "stale".equals(c.backup.status)) {
                    yield frozen("backup_stale", "critical");
                }
                yield c.backup.ageHours > c.warnHours ? frozen("backup_aging", "warn") : AdviceDecision.none();
            }
            case "restart.pregen" -> c.pregenActive ? frozen("pregen_active", "critical")
                    : c.pregenPaused ? frozen("pregen_paused", "warn") : AdviceDecision.none();
            case "restart.players" -> c.players > 0 ? frozen("players_online", "info") : AdviceDecision.none();
            case "restart.disk" -> {
                if (c.diskNudgeActive || (c.diskPct != null && c.diskPct >= c.diskWarnPct)) {
                    yield frozen("disk_critical", "critical");
                }
                yield c.diskPct != null && c.diskPct >= c.diskBandWarn
                        ? frozen("disk_warn", "warn") : AdviceDecision.none();
            }
            case "restart.crash" -> {
                if (c.unreviewed > 0 && c.latestCrashAt != null) {
                    if (c.hoursAgo != null) {
                        if (c.hoursAgo >= 0 && c.hoursAgo <= c.lookbackHours) {
                            yield frozen("recent_crash", "warn");
                        } else if (c.hoursAgo > c.lookbackHours) {
                            yield frozen("unreviewed_crashes", "warn");
                        }
                    }
                    yield AdviceDecision.none();
                }
                yield c.unreviewed > 0 ? frozen("unreviewed_crashes", "warn") : AdviceDecision.none();
            }
            case "restart.health" -> c.healthCritical ? frozen("health_critical", "warn") : AdviceDecision.none();
            case "restart.backup_ok" -> c.backup.ageHours != null && c.tracking
                    ? frozen("backup_ok", "info") : AdviceDecision.none();
            case "restart.pregen_clear" -> !c.pregenActive ? frozen("pregen_clear", "info") : AdviceDecision.none();
            default -> AdviceDecision.none();
        };
    }

    private static AdviceDecision frozen(String verdict, String severity) {
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, verdict, "", Map.of("severity", severity));
    }

    /** Whether the row can be written from this answer: the word is the family's and the inputs it prints exist. */
    private static boolean usable(Ctx c, String family, AdviceDecision d) {
        Set<String> allowed = allowed().get(family);
        if (allowed == null || !allowed.contains(d.verdict())) {
            return false;
        }
        if (!clearFamilies().contains(family) && sevOf(d) == null) {
            return false;
        }
        return switch (d.verdict()) {
            case "backup_missing" -> c.tracking && c.backup.ageHours == null;
            case "backup_stale", "backup_aging", "backup_ok" -> c.tracking && c.backup.ageHours != null;
            case "players_online" -> c.players > 0;
            case "disk_warn" -> c.diskPct != null;
            case "recent_crash" -> c.hoursAgo != null;
            default -> true;
        };
    }

    private static String sevOf(AdviceDecision d) {
        Object s = d.data().get("severity");
        if ("critical".equals(s)) {
            return SEV_BLOCKER;
        }
        if ("warn".equals(s)) {
            return SEV_CAUTION;
        }
        if ("info".equals(s)) {
            return SEV_INFO;
        }
        return null;
    }

    /** The row for a family's answer, or null when the family has nothing to say. */
    private static Reason reasonOf(Ctx c, String family, AdviceDecision answered) {
        AdviceDecision d = answered != null && usable(c, family, answered) ? answered : frozenAnswer(c, family);
        if (d.verdict().isEmpty()) {
            return null;
        }
        String severity = clearFamilies().contains(family) ? SEV_PASS : sevOf(d);
        return build(c, d.verdict(), severity);
    }

    /** One row, worded as before the rules took over. */
    private static Reason build(Ctx c, String id, String severity) {
        switch (id) {
            case "backup_missing":
                if (c.unconfiguredNoExternal) {
                    return reason(id, severity,
                            RulebookText.say("text.advice.restart.backup_missing_label", RulebookText.values()),
                            RulebookText.say("text.advice.restart.backup_missing_unconfigured_detail", RulebookText.values()),
                            "settings", panelBackupsParams());
                }
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.backup_missing_label", RulebookText.values()),
                        c.missing && "failed".equals(c.backup.status)
                                ? RulebookText.say("text.advice.restart.backup_missing_failed_detail", RulebookText.values())
                                : RulebookText.say("text.advice.restart.backup_missing_not_found_detail", RulebookText.values()),
                        c.unconfigured ? "settings" : "backups",
                        c.unconfigured ? panelBackupsParams() : null);
            case "backup_stale":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.backup_stale_label", RulebookText.values()),
                        formatBackupAgeDetail(c.backup.ageHours, c.warnDays), "backups", null);
            case "backup_aging":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.backup_aging_label", RulebookText.values()),
                        formatBackupAgeDetail(c.backup.ageHours, c.warnDays), "backups", null);
            case "backup_ok":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.backup_ok_label", RulebookText.values()),
                        formatBackupAgeDetail(c.backup.ageHours, c.warnDays), "backups", null);
            case "pregen_active":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.pregen_active_label", RulebookText.values()),
                        RulebookText.say("text.advice.restart.pregen_active_detail", RulebookText.values()),
                        "live", null);
            case "pregen_paused":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.pregen_paused_label", RulebookText.values()),
                        RulebookText.say("text.advice.restart.pregen_paused_detail", RulebookText.values()),
                        "live", null);
            case "pregen_clear":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.pregen_clear_label", RulebookText.values()),
                        RulebookText.say("text.advice.restart.pregen_clear_detail", RulebookText.values()),
                        "live", null);
            case "players_online":
                return reason(id, severity,
                        c.players == 1
                                ? RulebookText.say("text.advice.restart.players_one_label", RulebookText.values())
                                : RulebookText.say("text.advice.restart.players_many_label", RulebookText.values("n", String.valueOf(c.players))),
                        c.players == 1
                                ? RulebookText.say("text.advice.restart.players_one_detail", RulebookText.values())
                                : RulebookText.say("text.advice.restart.players_many_detail", RulebookText.values("n", String.valueOf(c.players))),
                        "session", null);
            case "disk_critical": {
                String detail = c.diskNudgeActive && c.diskNudge.has("message")
                        ? c.diskNudge.get("message").getAsString()
                        : RulebookText.say("text.advice.restart.disk_critical_detail", RulebookText.values(
                        "pct", String.format(Locale.US, "%.0f", c.diskPct != null ? c.diskPct : c.diskWarnPct),
                        "warn", String.format(Locale.US, "%.0f", c.diskWarnPct)));
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.disk_critical_label", RulebookText.values()),
                        detail, "insights", null);
            }
            case "disk_warn":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.disk_warn_label", RulebookText.values()),
                        RulebookText.say("text.advice.restart.disk_warn_detail",
                                RulebookText.values("pct", String.format(Locale.US, "%.0f", c.diskPct))),
                        "insights", null);
            case "recent_crash":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.recent_crash_label", RulebookText.values()),
                        RulebookText.say("text.advice.restart.recent_crash_detail", RulebookText.values(
                                "hours", String.format(Locale.US, "%.0f", (double) Math.max(0, Math.round(c.hoursAgo))))),
                        "crashes", null);
            case "unreviewed_crashes":
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.unreviewed_crashes_label", RulebookText.values()),
                        c.hoursAgo != null && c.hoursAgo > c.lookbackHours
                                ? RulebookText.say("text.advice.restart.unreviewed_crashes_old_detail", RulebookText.values())
                                : RulebookText.say("text.advice.restart.unreviewed_crashes_detail", RulebookText.values()),
                        "crashes", null);
            default:
                return reason(id, severity,
                        RulebookText.say("text.advice.restart.health_critical_label", RulebookText.values()),
                        RulebookText.say("text.advice.restart.health_critical_detail", RulebookText.values()),
                        "issues", null);
        }
    }

    /** Every input the reasons read, worked out once. */
    private static final class Ctx {
        final Instant now;
        final int warnDays;
        final double diskWarnPct;
        final double lookbackHours;
        final boolean tracking;
        final BackupAge backup;
        final double warnHours;
        final double softHours;
        final double diskBandWarn;
        final boolean unconfigured;
        final boolean missing;
        final boolean unconfiguredNoExternal;
        final boolean externalConfigured;
        final boolean pregenActive;
        final boolean pregenPaused;
        final int players;
        final Double diskPct;
        final JsonObject diskNudge;
        final boolean diskNudgeActive;
        final int unreviewed;
        final String latestCrashAt;
        final Double hoursAgo;
        final boolean healthCritical;
        final boolean nonFinite;

        /** A backup setup was found: a status that is not 'unconfigured', or an external backup that is configured. */
        boolean backupSetupSeen() {
            return (backup.status != null && !unconfigured) || externalConfigured;
        }

        Ctx(JsonObject input, LimitResolver limits) {
            now = parseNow(input);
            warnDays = (int) Json.num(input, "backup_warn_days", 7);
            // D8 (R21): the restart disk line is the book's disk danger line; the input's disk_warn_pct is still
            // written by the caller (contract) but no longer read here.
            diskWarnPct = limits.value("limit.band.disk_pct.danger");
            lookbackHours = Json.num(input, "lookback_hours", 24);
            tracking = Json.bool(input, "backup_tracking_enabled", true);
            backup = resolveBackupAge(input);
            warnHours = warnDays * 24.0;
            softHours = warnHours * limits.value("limit.restart.backup_soft_mult");
            diskBandWarn = limits.value("limit.band.disk_pct.warn");
            String status = backup.status;
            unconfigured = "unconfigured".equals(status);
            missing = "not_found".equals(status) || "missing".equals(status) || "failed".equals(status);
            JsonObject ext = obj(input, "backup_external");
            externalConfigured = ext != null && Json.bool(ext, "configured", false);
            unconfiguredNoExternal = backup.ageHours == null && unconfigured && !externalConfigured;

            boolean active = false;
            boolean paused = false;
            for (String key : new String[] {"chunky_pregen", "dh_pregen"}) {
                JsonObject p = obj(input, key);
                if (p != null) {
                    active |= Json.bool(p, "pregen_active", false);
                    paused |= Json.bool(p, "pregen_paused", false);
                }
            }
            pregenActive = active;
            pregenPaused = paused;

            players = (int) Json.num(input, "players_online", 0);
            diskPct = jsonDouble(input, "disk_use_pct");
            diskNudge = obj(input, "disk_nudge");
            diskNudgeActive = diskNudge != null && Json.bool(diskNudge, "active", false);

            JsonObject crashes = obj(input, "crashes");
            unreviewed = crashes != null ? (int) Json.num(crashes, "unreviewed", 0) : 0;
            // Do not fall back to latest_at: that may be an acknowledged crash.
            latestCrashAt = crashes != null ? Json.str(crashes, "latest_unreviewed_at", null) : null;
            Instant crashAt = unreviewed > 0 ? parseInstant(latestCrashAt) : null;
            hoursAgo = crashAt != null ? Duration.between(crashAt, now).toMinutes() / 60.0 : null;

            String grade = Json.str(input, "scorecard_grade", null);
            String health = Json.str(input, "health_status", null);
            healthCritical = "critical".equalsIgnoreCase(grade)
                    || "critical".equalsIgnoreCase(health)
                    || "F".equalsIgnoreCase(grade);

            nonFinite = !Double.isFinite(diskWarnPct) || !Double.isFinite(lookbackHours)
                    || (diskPct != null && !Double.isFinite(diskPct))
                    || (backup.ageHours != null && !Double.isFinite(backup.ageHours))
                    || !Double.isFinite(softHours) || !Double.isFinite(diskBandWarn);
        }
    }

    private static JsonObject panelBackupsParams() {
        JsonObject p = new JsonObject();
        p.addProperty("panel", "backups");
        return p;
    }

    private static String formatBackupAgeDetail(double ageHours, int warnDays) {
        if (ageHours < 48) {
            int hours = (int) Math.max(0, Math.round(ageHours));
            return RulebookText.say("text.advice.restart.backup_age_hours_detail",
                    RulebookText.values("hours", String.valueOf(hours), "days", String.valueOf(warnDays)));
        }
        return RulebookText.say("text.advice.restart.backup_age_days_detail", RulebookText.values(
                "age", String.format(Locale.US, "%.1f", ageHours / 24.0), "days", String.valueOf(warnDays)));
    }

    /**
     * Prefer the freshest usable backup across live scan, external heartbeat, and report scan.
     * A fresh external backup wins over a stale local archive (hybrid setups).
     */
    private static BackupAge resolveBackupAge(JsonObject input) {
        Double freshBest = null;
        Double anyBest = null;
        boolean anyStale = false;
        String fallbackStatus = null;

        JsonObject live = obj(input, "backups_live");
        if (live != null) {
            JsonObject lb = obj(live, "last_backup");
            Double hours = lb != null ? jsonDouble(lb, "age_hours") : null;
            if (hours != null) {
                freshBest = minHours(freshBest, hours);
                anyBest = minHours(anyBest, hours);
            }
        }

        JsonObject ext = obj(input, "backup_external");
        if (ext != null && Json.bool(ext, "configured", false)) {
            String extStatus = Json.str(ext, "status", null);
            boolean extStale = Json.bool(ext, "stale", false) || "stale".equals(extStatus);
            boolean extUsable = ("success".equals(extStatus) || "running".equals(extStatus)) && !extStale;
            Double hours = ageHoursOf(ext);
            if (extUsable && hours != null) {
                freshBest = minHours(freshBest, hours);
                anyBest = minHours(anyBest, hours);
            } else if (hours != null) {
                anyBest = minHours(anyBest, hours);
                anyStale = true;
                if (fallbackStatus == null) {
                    fallbackStatus = extStale ? "stale" : extStatus;
                }
            } else if ("missing".equals(extStatus) || "failed".equals(extStatus)) {
                if (fallbackStatus == null) {
                    fallbackStatus = extStatus;
                }
            }
        }

        JsonObject last = obj(input, "last_backup");
        if (last != null) {
            String status = Json.str(last, "status", null);
            boolean stale = Json.bool(last, "stale", false) || "stale".equals(status);
            boolean missing = "not_found".equals(status) || "missing".equals(status);
            boolean unconfigured = "unconfigured".equals(status);
            Double hours = ageHoursOf(last);
            if (hours != null && !missing && !unconfigured && !stale) {
                freshBest = minHours(freshBest, hours);
                anyBest = minHours(anyBest, hours);
            } else if (hours != null && !missing && !unconfigured) {
                anyBest = minHours(anyBest, hours);
                anyStale = true;
                if (fallbackStatus == null) {
                    fallbackStatus = "stale";
                }
            } else if (fallbackStatus == null) {
                if (unconfigured) {
                    fallbackStatus = "unconfigured";
                } else if (missing) {
                    fallbackStatus = status != null ? status : "not_found";
                } else if (stale) {
                    fallbackStatus = "stale";
                } else if (status != null) {
                    fallbackStatus = status;
                }
            }
        }

        if (freshBest != null) {
            return new BackupAge(freshBest, "success", false);
        }
        if (anyBest != null) {
            return new BackupAge(anyBest, anyStale ? "stale" : "success", anyStale);
        }
        return new BackupAge(null, fallbackStatus, false);
    }

    private static Double ageHoursOf(JsonObject o) {
        Double hours = jsonDouble(o, "age_hours");
        if (hours != null) {
            return hours;
        }
        Double days = jsonDouble(o, "age_days");
        return days != null ? days * 24.0 : null;
    }

    private static Double minHours(Double current, double candidate) {
        if (current == null || candidate < current) {
            return candidate;
        }
        return current;
    }

    private static List<Reason> previousReasons(JsonObject previous) {
        List<Reason> out = new ArrayList<>();
        if (previous == null || !previous.has("reasons") || !previous.get("reasons").isJsonArray()) {
            return out;
        }
        for (var el : previous.getAsJsonArray("reasons")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            out.add(reason(
                    Json.str(row, "id", null) != null ? Json.str(row, "id", null) : "",
                    Json.str(row, "severity", null) != null ? Json.str(row, "severity", null) : "",
                    Json.str(row, "label", null) != null ? Json.str(row, "label", null) : "",
                    Json.str(row, "detail", null) != null ? Json.str(row, "detail", null) : "",
                    Json.str(row, "tab", null),
                    null));
        }
        return out;
    }

    private static String reasonsFingerprint(List<Reason> reasons) {
        StringBuilder sb = new StringBuilder();
        for (Reason r : reasons) {
            sb.append(r.id).append('|')
                    .append(r.severity).append('|')
                    .append(r.label).append('|')
                    .append(r.detail).append(';');
        }
        return sb.toString();
    }

    private static Reason firstNonPass(List<Reason> reasons) {
        for (Reason r : reasons) {
            if (SEV_BLOCKER.equals(r.severity) || SEV_CAUTION.equals(r.severity)) {
                return r;
            }
        }
        for (Reason r : reasons) {
            if (SEV_INFO.equals(r.severity)) {
                return r;
            }
        }
        return null;
    }

    private static int severityRank(Reason r) {
        return switch (r.severity) {
            case SEV_BLOCKER -> 0;
            case SEV_CAUTION -> 1;
            case SEV_INFO -> 2;
            default -> 3;
        };
    }

    private static Reason reason(
            String id, String severity, String label, String detail, String tab, JsonObject tabParams) {
        return new Reason(id, severity, label, detail, tab, tabParams);
    }

    private static Instant parseNow(JsonObject input) {
        String raw = Json.str(input, "now", null);
        if (raw != null) {
            Instant parsed = parseInstant(raw);
            if (parsed != null) {
                return parsed;
            }
        }
        return Instant.now();
    }

    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Instant fromUtil = TimeParse.parseTime(raw);
        if (fromUtil != null) {
            return fromUtil;
        }
        try {
            return Instant.parse(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static JsonObject obj(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonObject()) {
            return null;
        }
        return o.getAsJsonObject(key);
    }

    private static Double jsonDouble(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        try {
            return o.get(key).getAsDouble();
        } catch (Exception e) {
            return null;
        }
    }

    private static final class BackupAge {
        final Double ageHours;
        final String status;
        final boolean stale;

        BackupAge(Double ageHours, String status, boolean stale) {
            this.ageHours = ageHours;
            this.status = status;
            this.stale = stale;
        }
    }

    private static final class Reason {
        final String id;
        final String severity;
        final String label;
        final String detail;
        final String tab;
        final JsonObject tabParams;

        Reason(String id, String severity, String label, String detail, String tab, JsonObject tabParams) {
            this.id = id;
            this.severity = severity;
            this.label = label;
            this.detail = detail;
            this.tab = tab;
            this.tabParams = tabParams;
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("severity", severity);
            o.addProperty("label", label);
            o.addProperty("detail", detail);
            o.addProperty("tab", tab);
            if (tabParams != null) {
                o.add("tab_params", tabParams);
            } else {
                o.add("tab_params", com.google.gson.JsonNull.INSTANCE);
            }
            return o;
        }
    }
}
