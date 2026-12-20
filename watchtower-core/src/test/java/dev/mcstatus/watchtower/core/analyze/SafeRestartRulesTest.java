package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T6: the restart reasons come from the advice.restart.* rules. Each test names the family or the reason it
 * guards. {@link SafeRestartReference} is the verbatim pre-T6 advisor; the grid compares the whole output object.
 */
class SafeRestartRulesTest {

    private static final String NOW = "2026-07-20T12:00:00Z";

    @AfterEach
    void uninstall() {
        AdviceRules.install(null);
    }

    // ---- inputs ---------------------------------------------------------------------------------------

    private static JsonObject base() {
        JsonObject in = new JsonObject();
        in.addProperty("now", NOW);
        in.addProperty("backup_warn_days", 7);
        in.addProperty("disk_warn_pct", 85);
        in.addProperty("lookback_hours", 24);
        in.addProperty("backup_tracking_enabled", true);
        return in;
    }

    private static JsonObject live(double hours) {
        JsonObject live = new JsonObject();
        JsonObject lb = new JsonObject();
        lb.addProperty("age_hours", hours);
        live.add("last_backup", lb);
        return live;
    }

    private static JsonObject fresh() {
        JsonObject in = base();
        in.add("backups_live", live(3));
        return in;
    }

    private static JsonObject pregen(boolean active, boolean paused) {
        JsonObject o = new JsonObject();
        o.addProperty("pregen_active", active);
        o.addProperty("pregen_paused", paused);
        return o;
    }

    private static JsonObject crashes(int unreviewed, String latest) {
        JsonObject c = new JsonObject();
        c.addProperty("unreviewed", unreviewed);
        if (latest != null) {
            c.addProperty("latest_unreviewed_at", latest);
        }
        return c;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    private static JsonObject eval(JsonObject in, Map<String, AdviceDecision> sink) {
        return SafeRestartAdvisor.evaluate(in, limits(), sink);
    }

    private static JsonObject row(JsonObject out, String id) {
        JsonArray rows = out.getAsJsonArray("reasons");
        for (int i = 0; i < rows.size(); i++) {
            if (id.equals(rows.get(i).getAsJsonObject().get("id").getAsString())) {
                return rows.get(i).getAsJsonObject();
            }
        }
        return null;
    }

    /** One reason: the family's winner is the named rule, the row has the id and severity, and the output is HEAD's. */
    private static void reason(JsonObject in, String family, String ruleId, String reasonId, String severity) {
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject out = eval(in, sink);
        assertEquals(ruleId, sink.get(family).ruleId(), family);
        assertEquals(reasonId, sink.get(family).verdict(), family);
        JsonObject r = row(out, reasonId);
        assertTrue(r != null, reasonId + " row in " + out);
        assertEquals(severity, r.get("severity").getAsString(), reasonId);
        assertEquals(SafeRestartReference.evaluate(in, limits()).toString(), out.toString(), reasonId);
    }

    // ---- one test per reason ----------------------------------------------------------------------------

    @Test
    void backupMissingUnconfigured() {
        JsonObject in = base();
        JsonObject last = new JsonObject();
        last.addProperty("status", "unconfigured");
        in.add("last_backup", last);
        // D8: no backup setup in sight is a caution; a setup that found nothing stays a blocker.
        reason(in, "restart.backup", "advice.restart.backup-missing", "backup_missing", "caution");
    }

    @Test
    void backupMissingNotFound() {
        JsonObject in = base();
        JsonObject last = new JsonObject();
        last.addProperty("status", "failed");
        in.add("last_backup", last);
        reason(in, "restart.backup", "advice.restart.backup-missing", "backup_missing", "blocker");
    }

    @Test
    void backupMissingSetupSeenViaExternal() {
        JsonObject in = base();
        JsonObject ext = new JsonObject();
        ext.addProperty("configured", true);
        in.add("backup_external", ext);
        reason(in, "restart.backup", "advice.restart.backup-missing", "backup_missing", "blocker");
    }

    @Test
    void backupMissingNothingSeen() {
        JsonObject in = base();
        reason(in, "restart.backup", "advice.restart.backup-missing", "backup_missing", "caution");
    }

    @Test
    void diskWarnInputIsIgnoredNowTheBandRules() {
        JsonObject in = fresh();
        in.addProperty("disk_warn_pct", 50);
        in.addProperty("disk_use_pct", 88);
        LimitResolver conf = new LimitResolver(RulebookService.builtinBook(),
                dev.mcstatus.watchtower.core.config.WatchtowerConf.parse("DISK_WARN_PCT=90\n"));
        assertEquals(null, row(SafeRestartAdvisor.evaluate(in, conf), "disk_critical"));
        JsonObject atDefault = fresh();
        atDefault.addProperty("disk_use_pct", 85);
        assertTrue(row(SafeRestartAdvisor.evaluate(atDefault, limits()), "disk_critical") != null);
    }

    @Test
    void backupStale() {
        JsonObject in = base();
        in.add("backups_live", live(300));
        reason(in, "restart.backup", "advice.restart.backup-stale", "backup_stale", "blocker");
    }

    @Test
    void backupAging() {
        JsonObject in = base();
        in.add("backups_live", live(200));
        reason(in, "restart.backup", "advice.restart.backup-aging", "backup_aging", "caution");
    }

    @Test
    void pregenActive() {
        JsonObject in = fresh();
        in.add("chunky_pregen", pregen(true, true));
        reason(in, "restart.pregen", "advice.restart.pregen-active", "pregen_active", "blocker");
    }

    @Test
    void pregenPaused() {
        JsonObject in = fresh();
        in.add("dh_pregen", pregen(false, true));
        reason(in, "restart.pregen", "advice.restart.pregen-paused", "pregen_paused", "caution");
    }

    @Test
    void playersOnline() {
        JsonObject in = fresh();
        in.addProperty("players_online", 3);
        reason(in, "restart.players", "advice.restart.players-online", "players_online", "info");
    }

    @Test
    void diskCriticalFromThePercent() {
        JsonObject in = fresh();
        in.addProperty("disk_use_pct", 90);
        reason(in, "restart.disk", "advice.restart.disk-critical", "disk_critical", "blocker");
    }

    @Test
    void diskCriticalFromTheNudge() {
        JsonObject in = fresh();
        JsonObject nudge = new JsonObject();
        nudge.addProperty("active", true);
        nudge.addProperty("message", "Only 2 GB left.");
        in.add("disk_nudge", nudge);
        reason(in, "restart.disk", "advice.restart.disk-critical", "disk_critical", "blocker");
        assertEquals("Only 2 GB left.",
                row(eval(in, new LinkedHashMap<>()), "disk_critical").get("detail").getAsString());
    }

    @Test
    void diskWarn() {
        JsonObject in = fresh();
        in.addProperty("disk_use_pct", 80);
        reason(in, "restart.disk", "advice.restart.disk-warn", "disk_warn", "caution");
    }

    @Test
    void recentCrash() {
        JsonObject in = fresh();
        in.add("crashes", crashes(1, "2026-07-20T10:00:00Z"));
        reason(in, "restart.crash", "advice.restart.recent-crash", "recent_crash", "caution");
    }

    @Test
    void unreviewedCrashesOld() {
        JsonObject in = fresh();
        in.add("crashes", crashes(2, "2026-07-10T10:00:00Z"));
        reason(in, "restart.crash", "advice.restart.unreviewed-crashes", "unreviewed_crashes", "caution");
    }

    @Test
    void unreviewedCrashesUndated() {
        JsonObject in = fresh();
        in.add("crashes", crashes(2, null));
        reason(in, "restart.crash", "advice.restart.unreviewed-crashes", "unreviewed_crashes", "caution");
    }

    @Test
    void healthCritical() {
        JsonObject in = fresh();
        in.addProperty("scorecard_grade", "F");
        reason(in, "restart.health", "advice.restart.health-critical", "health_critical", "caution");
    }

    @Test
    void backupOk() {
        JsonObject in = fresh();
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject out = eval(in, sink);
        assertEquals("advice.restart.backup-ok", sink.get("restart.backup_ok").ruleId());
        assertEquals("pass", row(out, "backup_ok").get("severity").getAsString());
        assertEquals(SafeRestartReference.evaluate(in, limits()).toString(), out.toString());
    }

    @Test
    void pregenClear() {
        JsonObject in = fresh();
        Map<String, AdviceDecision> sink = new LinkedHashMap<>();
        JsonObject out = eval(in, sink);
        assertEquals("advice.restart.pregen-clear", sink.get("restart.pregen_clear").ruleId());
        assertEquals("pass", row(out, "pregen_clear").get("severity").getAsString());
    }

    @Test
    void pregenClearKeepsTheRedundantActiveCheck() {
        // A safe verdict already means no pregen is active; the rule still reads restart.pregen_active = false.
        JsonObject in = fresh();
        Facts clear = SafeRestartAdvisor.clearBag(in, limits(), "safe");
        assertEquals(Boolean.FALSE, clear.get("restart.pregen_active").orElse(null));
        assertEquals("safe", clear.get("safe_restart.fold").orElse(null));
        JsonObject active = fresh();
        active.add("chunky_pregen", pregen(true, false));
        JsonObject out = eval(active, new LinkedHashMap<>());
        assertEquals("wait", out.get("verdict").getAsString());
        assertEquals(null, row(out, "pregen_clear"));
    }

    // ---- grid -------------------------------------------------------------------------------------------

    private static List<JsonObject> backups() {
        List<JsonObject> out = new ArrayList<>();
        out.add(base());
        for (double h : new double[] {3, 168, 168.5, 200, 252, 300}) {
            JsonObject in = base();
            in.add("backups_live", live(h));
            out.add(in);
        }
        for (String status : new String[] {"unconfigured", "not_found", "failed", "stale", "weird"}) {
            JsonObject in = base();
            JsonObject last = new JsonObject();
            last.addProperty("status", status);
            if (status.equals("stale")) {
                last.addProperty("stale", true);
                last.addProperty("age_days", 12);
            }
            in.add("last_backup", last);
            out.add(in);
        }
        JsonObject ext = base();
        JsonObject last = new JsonObject();
        last.addProperty("status", "unconfigured");
        ext.add("last_backup", last);
        JsonObject e = new JsonObject();
        e.addProperty("configured", true);
        e.addProperty("status", "missing");
        ext.add("backup_external", e);
        out.add(ext);
        JsonObject extFresh = base();
        JsonObject e2 = new JsonObject();
        e2.addProperty("configured", true);
        e2.addProperty("status", "success");
        e2.addProperty("age_hours", 20);
        extFresh.add("backup_external", e2);
        out.add(extFresh);
        JsonObject off = base();
        off.addProperty("backup_tracking_enabled", false);
        off.add("backups_live", live(300));
        out.add(off);
        return out;
    }

    @Test
    void everyReasonInputGivesHeadsOutputByteForByte() {
        String[] pregens = {"none", "active", "paused", "both"};
        int[] players = {0, 1, 4};
        Double[] disks = {null, 50.0, 75.0, 80.0, 85.0, 90.0};
        String[] nudges = {"none", "plain", "message"};
        String[] crashSets = {"none", "recent", "old", "future", "garbage", "undated", "zero"};
        String[] healths = {"none", "gradeF", "healthCritical", "fine"};
        int cases = 0;
        for (JsonObject backup : backups()) {
            for (String p : pregens) {
                for (int n : players) {
                    for (Double d : disks) {
                        for (String nu : nudges) {
                            for (String c : crashSets) {
                                for (String h : healths) {
                                    JsonObject in = backup.deepCopy();
                                    if (!p.equals("none")) {
                                        in.add("chunky_pregen", pregen(p.equals("active") || p.equals("both"),
                                                p.equals("paused") || p.equals("both")));
                                    }
                                    in.addProperty("players_online", n);
                                    if (d != null) {
                                        in.addProperty("disk_use_pct", d);
                                    }
                                    if (!nu.equals("none")) {
                                        JsonObject nudge = new JsonObject();
                                        nudge.addProperty("active", true);
                                        if (nu.equals("message")) {
                                            nudge.addProperty("message", "Low disk.");
                                        }
                                        in.add("disk_nudge", nudge);
                                    }
                                    switch (c) {
                                        case "recent" -> in.add("crashes", crashes(1, "2026-07-20T09:00:00Z"));
                                        case "old" -> in.add("crashes", crashes(3, "2026-07-01T09:00:00Z"));
                                        case "future" -> in.add("crashes", crashes(1, "2026-07-21T09:00:00Z"));
                                        case "garbage" -> in.add("crashes", crashes(1, "not a date"));
                                        case "undated" -> in.add("crashes", crashes(2, null));
                                        case "zero" -> in.add("crashes", crashes(0, "2026-07-20T09:00:00Z"));
                                        default -> { }
                                    }
                                    switch (h) {
                                        case "gradeF" -> in.addProperty("scorecard_grade", "F");
                                        case "healthCritical" -> in.addProperty("health_status", "critical");
                                        case "fine" -> in.addProperty("scorecard_grade", "A");
                                        default -> { }
                                    }
                                    assertEquals(SafeRestartReference.evaluate(in, limits()).toString(),
                                            SafeRestartAdvisor.evaluate(in, limits()).toString(), in.toString());
                                    cases++;
                                }
                            }
                        }
                    }
                }
            }
        }
        assertTrue(cases > 10000, "grid size " + cases);
    }

    // ---- odd answers fall back, naming the family ---------------------------------------------------------

    private static final List<String> FAMILIES = List.of("restart.backup", "restart.pregen", "restart.players",
            "restart.disk", "restart.crash", "restart.health", "restart.backup_ok", "restart.pregen_clear");

    private static JsonObject busy() {
        JsonObject in = fresh();
        in.add("backups_live", live(200));
        in.addProperty("players_online", 2);
        in.addProperty("disk_use_pct", 80);
        in.add("crashes", crashes(1, "2026-07-20T10:00:00Z"));
        in.addProperty("scorecard_grade", "F");
        in.add("dh_pregen", pregen(false, true));
        return in;
    }

    /**
     * Installs one local rule that names the family and answers with the given verdict and severity. The loader
     * refuses a severity that is not critical, warning or info, so a bad word is put into the loaded rule afterwards.
     */
    private static void installOdd(Path dir, String family, String verdict, String severity) throws Exception {
        boolean bad = !List.of("critical", "warning", "info").contains(severity);
        Path f = dir.resolve("rules/advice/restart/odd.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.restart.odd\nshows_on: advice\npriority: 1000\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: restart.pregen_active, present: true }\n"
                + "result: { verdict: " + verdict + ", severity: " + (bad ? "info" : severity)
                + ", data: { family: " + family + " } }\n"
                + "text: { title: Odd, summary: Odd. }\n", StandardCharsets.UTF_8);
        var r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        if (bad) {
            for (var rule : r.book().rules()) {
                if (rule.id().equals("advice.restart.odd")) {
                    java.lang.reflect.Field spec = rule.getClass().getDeclaredField("resultSpec");
                    spec.setAccessible(true);
                    Map<String, Object> changed = new LinkedHashMap<>(rule.resultSpec());
                    changed.put("severity", severity);
                    spec.set(rule, changed);
                }
            }
        }
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    /** Per family: inputs where the family really fires at HEAD, and the reason ids it may print. */
    private static Map<String, List<JsonObject>> firingInputs() {
        Map<String, List<JsonObject>> m = new LinkedHashMap<>();
        JsonObject missing = base();
        JsonObject last = new JsonObject();
        last.addProperty("status", "unconfigured");
        missing.add("last_backup", last);
        JsonObject stale = base();
        stale.add("backups_live", live(300));
        JsonObject aging = base();
        aging.add("backups_live", live(200));
        m.put("restart.backup", List.of(missing, stale, aging));
        JsonObject active = fresh();
        active.add("chunky_pregen", pregen(true, true));
        JsonObject paused = fresh();
        paused.add("dh_pregen", pregen(false, true));
        m.put("restart.pregen", List.of(active, paused, busy()));
        JsonObject one = fresh();
        one.addProperty("players_online", 1);
        JsonObject five = fresh();
        five.addProperty("players_online", 5);
        five.addProperty("disk_use_pct", 80);
        JsonObject many = fresh();
        many.addProperty("players_online", 40);
        m.put("restart.players", List.of(one, five, many));
        JsonObject crit = fresh();
        crit.addProperty("disk_use_pct", 90);
        JsonObject warn = fresh();
        warn.addProperty("disk_use_pct", 80);
        JsonObject nudge = fresh();
        JsonObject n = new JsonObject();
        n.addProperty("active", true);
        n.addProperty("message", "Only 2 GB left.");
        nudge.add("disk_nudge", n);
        m.put("restart.disk", List.of(crit, warn, nudge, busy()));
        JsonObject recent = fresh();
        recent.add("crashes", crashes(1, "2026-07-20T10:00:00Z"));
        JsonObject old = fresh();
        old.add("crashes", crashes(2, "2026-07-10T10:00:00Z"));
        JsonObject undated = fresh();
        undated.add("crashes", crashes(2, null));
        m.put("restart.crash", List.of(recent, old, undated, busy()));
        JsonObject grade = fresh();
        grade.addProperty("scorecard_grade", "F");
        JsonObject status = fresh();
        status.addProperty("health_status", "critical");
        m.put("restart.health", List.of(grade, status, busy()));
        JsonObject withPlayers = fresh();
        withPlayers.addProperty("players_online", 2);
        JsonObject newest = base();
        newest.add("backups_live", live(1));
        m.put("restart.backup_ok", List.of(fresh(), withPlayers, newest));
        m.put("restart.pregen_clear", List.of(fresh(), withPlayers, newest));
        return m;
    }

    private static final Map<String, Set<String>> FAMILY_ROWS = Map.of(
            "restart.backup", Set.of("backup_missing", "backup_stale", "backup_aging"),
            "restart.pregen", Set.of("pregen_active", "pregen_paused"),
            "restart.players", Set.of("players_online"),
            "restart.disk", Set.of("disk_critical", "disk_warn"),
            "restart.crash", Set.of("recent_crash", "unreviewed_crashes"),
            "restart.health", Set.of("health_critical"),
            "restart.backup_ok", Set.of("backup_ok"),
            "restart.pregen_clear", Set.of("pregen_clear"));

    private static boolean prints(JsonObject out, String family) {
        for (String id : FAMILY_ROWS.get(family)) {
            if (row(out, id) != null) {
                return true;
            }
        }
        return false;
    }

    private static void oddCase(Path dir, String family, String verdict, String severity, String what,
                                boolean verdictIsOdd) throws Exception {
        if (!verdictIsOdd) {
            // control: the same rule with a good severity does win these inputs
            installOdd(dir, family, verdict, "info");
            for (JsonObject in : firingInputs().get(family)) {
                Map<String, AdviceDecision> control = new LinkedHashMap<>();
                SafeRestartAdvisor.evaluate(in, limits(), control);
                assertEquals("advice.restart.odd", control.get(family).ruleId(), family + " control wins " + in);
            }
        }
        installOdd(dir, family, verdict, severity);
        for (JsonObject in : firingInputs().get(family)) {
            JsonObject expected = SafeRestartReference.evaluate(in, limits());
            assertTrue(prints(expected, family), family + " must fire at HEAD for " + in);
            Map<String, AdviceDecision> sink = new LinkedHashMap<>();
            JsonObject out = SafeRestartAdvisor.evaluate(in, limits(), sink);
            AdviceDecision d = sink.get(family);
            if (verdictIsOdd) {
                // the local rule won the family, so the advisor itself had to refuse it
                assertEquals("advice.restart.odd", d.ruleId(), family + " " + what + ": local rule won");
            } else {
                // decideAll refuses a winner with a bad severity word and answers from the family's fallback
                assertTrue(d.fromFallback(), family + " " + what + ": decideAll fell back");
            }
            assertEquals(expected.toString(), out.toString(), family + " " + what + " for " + in);
        }
    }

    @Test
    void anOddVerdictFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String family : FAMILIES) {
            String cross = family.equals("restart.players") ? "disk_warn" : "players_online";
            String other = family.equals("restart.backup_ok") ? "pregen_clear" : "backup_ok";
            for (String verdict : new String[] {"mystery", cross, other}) {
                oddCase(dir, family, verdict, "info", "odd verdict " + verdict, true);
            }
        }
    }

    @Test
    void aBlankVerdictFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String family : FAMILIES) {
            for (String blank : new String[] {"\"\"", "\"   \""}) {
                oddCase(dir, family, blank, "info", "blank verdict " + blank, true);
            }
        }
    }

    @Test
    void aBadSeverityFallsBackInEveryFamily(@TempDir Path dir) throws Exception {
        for (String family : FAMILIES) {
            for (String sev : new String[] {"blocker", "loud", "warn"}) {
                oddCase(dir, family, "mystery", sev, "bad severity " + sev, false);
            }
        }
    }

    // ---- the bag ----------------------------------------------------------------------------------------

    @Test
    void factNamesAreTheKeysOfTheBag() {
        JsonObject known = busy();
        JsonObject missing = base();
        JsonObject last = new JsonObject();
        last.addProperty("status", "unconfigured");
        missing.add("last_backup", last);
        missing.add("crashes", crashes(1, "2026-07-20T10:00:00Z"));
        JsonObject undated = base();
        undated.add("crashes", crashes(1, null));
        Set<String> keys = new LinkedHashSet<>();
        for (JsonObject in : List.of(known, missing, undated)) {
            Facts clear = SafeRestartAdvisor.clearBag(in, limits(), "safe");
            for (String name : SafeRestartAdvisor.factNames()) {
                if (clear.get(name).isPresent()) {
                    keys.add(name);
                }
            }
            for (String name : clear.own()) {
                assertTrue(SafeRestartAdvisor.factNames().contains(name), name);
            }
        }
        assertEquals(SafeRestartAdvisor.factNames(), keys);
    }

    // ---- non-finite inputs -------------------------------------------------------------------------------

    @Test
    void nonFiniteInputsLetTheFrozenAnswerDecide() {
        double[] bad = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN};
        for (double v : bad) {
            JsonObject disk = fresh();
            disk.addProperty("disk_use_pct", v);
            JsonObject age = base();
            age.add("backups_live", live(v));
            JsonObject warn = fresh();
            warn.addProperty("disk_warn_pct", v);
            warn.addProperty("disk_use_pct", 80);
            JsonObject lookback = fresh();
            lookback.addProperty("lookback_hours", v);
            lookback.add("crashes", crashes(1, "2026-07-20T10:00:00Z"));
            for (JsonObject in : List.of(disk, age, warn, lookback)) {
                assertEquals(SafeRestartReference.evaluate(in, limits()).toString(),
                        SafeRestartAdvisor.evaluate(in, limits()).toString(), v + " " + in);
            }
        }
    }

    // ---- live limits reach every production caller -------------------------------------------------------------

    @Test
    void theAdvisorReadsTheLiveDiskWarnBand() {
        JsonObject in = fresh();
        in.addProperty("disk_use_pct", 80);
        assertTrue(row(SafeRestartAdvisor.evaluate(in, LiveLimitsReachEveryPathTest.shipped()), "disk_warn") != null);
        assertEquals(null, row(SafeRestartAdvisor.evaluate(in,
                LiveLimitsReachEveryPathTest.moved("limit.band.disk_pct.warn", 90)), "disk_warn"));
    }

    @Test
    void theAdvisorReadsTheLiveSoftBackupMultiple() {
        JsonObject in = base();
        in.add("backups_live", live(200));
        assertTrue(row(SafeRestartAdvisor.evaluate(in, LiveLimitsReachEveryPathTest.shipped()), "backup_aging") != null);
        assertTrue(row(SafeRestartAdvisor.evaluate(in,
                LiveLimitsReachEveryPathTest.moved("limit.restart.backup_soft_mult", 1.0)), "backup_stale") != null);
    }

    @Test
    void theReportsStartupCheckPassesTheLiveLimits(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("server.properties"), "view-distance=10\n", StandardCharsets.UTF_8);
        JsonObject staging = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", dir.toString());
        staging.add("meta", meta);
        staging.add("flags", new JsonObject());
        staging.add("minecraft", new JsonObject());
        JsonObject system = new JsonObject();
        system.addProperty("disk_use_pct", 80);
        staging.add("system", system);
        staging.add("optional", new JsonObject());
        java.time.Instant now = java.time.Instant.parse("2026-07-28T15:00:00Z");
        JsonObject a = FactsBuilder.buildFacts(staging.deepCopy(), now, LiveLimitsReachEveryPathTest.shipped())
                .getAsJsonObject("optional").getAsJsonObject("safe_restart");
        JsonObject b = FactsBuilder.buildFacts(staging.deepCopy(), now,
                LiveLimitsReachEveryPathTest.moved("limit.band.disk_pct.warn", 90))
                .getAsJsonObject("optional").getAsJsonObject("safe_restart");
        assertTrue(row(a, "disk_warn") != null, a.toString());
        assertEquals(null, row(b, "disk_warn"), b.toString());
    }

    @Test
    void theOverviewMetaPassesTheLiveLimits() {
        JsonObject liveLatest = new JsonObject();
        liveLatest.addProperty("disk_use_pct", 80);
        JsonObject metaA = new JsonObject();
        JsonObject metaB = new JsonObject();
        var config = dev.mcstatus.watchtower.core.report.engine.ReportConfig.fromMap(Map.of("SPARK_ENABLED", "false"));
        dev.mcstatus.watchtower.core.report.OverviewMetaBuilder.applyOpsMeta(metaA, new JsonObject(),
                new JsonObject(), null, null, config, 8, false, false, false, liveLatest,
                LiveLimitsReachEveryPathTest.shipped());
        dev.mcstatus.watchtower.core.report.OverviewMetaBuilder.applyOpsMeta(metaB, new JsonObject(),
                new JsonObject(), null, null, config, 8, false, false, false, liveLatest,
                LiveLimitsReachEveryPathTest.moved("limit.band.disk_pct.warn", 90));
        assertTrue(row(metaA.getAsJsonObject("safe_restart"), "disk_warn") != null, metaA.toString());
        assertEquals(null, row(metaB.getAsJsonObject("safe_restart"), "disk_warn"));
    }
}
