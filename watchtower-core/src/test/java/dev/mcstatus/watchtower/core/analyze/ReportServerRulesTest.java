package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportBackupFrozen;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportHostFrozen;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportModFrozen;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportPregenFrozen;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportServerFrozen;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueFallback;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.LiveRuleSupport;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookGoldenRecorder;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.GoldenNormaliser;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15b task 6: the report's server, log, session and crash rows come from rules ({@code window: report}, or
 * {@code both} for abnormal-stop and log.stale). On a grid around each limit, each flag both ways and each fact
 * absent, the built-in rules give the same row or no row, and the same severity, as today's Java
 * ({@link ReportServerFrozen}), and never through the fallback. {@code FactsBuilder} still gives the stored rows.
 */
class ReportServerRulesTest {

    private static final RulebookService BUILTIN = RulebookService.builtin();
    private static final LimitResolver LIMITS = LimitResolver.bookOnly(BUILTIN.current());
    private static final double STALE = LIMITS.value("limit.log.stale_minutes");
    private static final Object ABSENT = new Object();

    @TempDir
    Path temp;

    // ------------------------------------------------------------------ the grid

    private static List<Object> flags() {
        return List.of(true, false, ABSENT);
    }

    private static List<Object> counts() {
        return List.of(ABSENT, -0.01, 0, 0.01, 1, 3);
    }

    private static List<Object> gaps() {
        return List.of(ABSENT, 0, STALE - 0.01, STALE, STALE + 0.01, 29.99, 30, 30.01, 45);
    }

    /** The facts each rule reads, with the values the grid tries for each. */
    private static Map<String, Map<String, List<Object>>> dims() {
        Map<String, Map<String, List<Object>>> d = new LinkedHashMap<>();
        d.put(ReportServerFrozen.SERVER_DOWN, Map.of(
                ReportServerFrozen.JAVA_DOWN, flags(), ReportServerFrozen.LOG_ACTIVITY, flags()));
        d.put(ReportServerFrozen.ABNORMAL_STOP, Map.of(
                ReportServerFrozen.JAVA_DOWN, flags(), ReportServerFrozen.LOG_ACTIVITY, flags(),
                ReportServerFrozen.CLEAN_STOP, flags(), ReportServerFrozen.LOG_GAP, gaps()));
        d.put(ReportServerFrozen.LOG_STALE, Map.of(
                ReportServerFrozen.LOG_GAP, gaps(), ReportServerFrozen.JAVA_RUNNING, flags(),
                ReportServerFrozen.PLAYERS, List.of(ABSENT, -1, 0, 2)));
        d.put(ReportServerFrozen.SESSION_ATTACH, Map.of(
                ReportServerFrozen.SESSION_CLOSES, counts(), ReportServerFrozen.LAST_LOG_TIME, flags(),
                ReportServerFrozen.JAVA_DOWN, flags()));
        d.put(ReportServerFrozen.SESSION_ATTACH_HISTORICAL, Map.of(
                ReportServerFrozen.SU_CRAFTY_CLOSES, counts(), ReportServerFrozen.JAVA_RUNNING, flags()));
        d.put(ReportServerFrozen.OOM, Map.of(
                ReportServerFrozen.OOM_IN_LOG, flags(), ReportServerFrozen.KERNEL_OOM, counts()));
        d.put(ReportServerFrozen.CRASH_REPORT, Map.of(ReportServerFrozen.UNREVIEWED_CRASHES, counts()));
        return d;
    }

    private static List<Map<String, Object>> product(Map<String, List<Object>> dims) {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(new LinkedHashMap<>());
        for (Map.Entry<String, List<Object>> e : new java.util.TreeMap<>(dims).entrySet()) {
            List<Map<String, Object>> next = new ArrayList<>();
            for (Map<String, Object> partial : out) {
                for (Object v : e.getValue()) {
                    Map<String, Object> m = new LinkedHashMap<>(partial);
                    m.put(e.getKey(), v);
                    next.add(m);
                }
            }
            out = next;
        }
        return out;
    }

    private static Facts bag(Map<String, Object> point) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        point.forEach((k, v) -> {
            if (v != ABSENT) {
                b.put(k, v);
            }
        });
        // Every real bag carries the memory steps; a hand-built grid point needs them too, or the rules that read them skip.
        if (!point.containsKey("report.host.memory_steps")) {
            b.put("report.host.memory_steps", "Raise the memory limit.");
        }
        return b.scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
    }

    private static final class Asked implements ReportIssueFallback {
        final List<String> asked = new ArrayList<>();

        @Override
        public AdviceDecision answer(String ruleId, Facts bag) {
            asked.add(ruleId);
            return ReportServerFrozen.answer(ruleId, bag, STALE);
        }
    }

    @Test
    void matchesFrozenOnGrid() {
        int points = 0;
        int rows = 0;
        for (Map.Entry<String, Map<String, List<Object>>> rule : dims().entrySet()) {
            String id = rule.getKey();
            for (Map<String, Object> point : product(rule.getValue())) {
                Facts bag = bag(point);
                AdviceDecision got = ReportIssueRules.decideAll(BUILTIN, bag, Set.of(id), new Asked(), LIMITS).get(id);
                AdviceDecision want = ReportServerFrozen.answer(id, bag, STALE);
                assertFalse(got.fromFallback(), id + " at " + point + " came from the fallback: " + got);
                assertEquals(want.severity(), got.severity(), id + " at " + point);
                points++;
                if (!want.severity().isEmpty()) {
                    rows++;
                }
            }
        }
        assertTrue(points > 300, "grid points " + points);
        assertTrue(rows > 20 && rows < points, "the grid has rows and no-row points: " + rows + "/" + points);
    }

    @Test
    void logStaleIsQuietWithNobodyOnline() {
        for (int[] c : new int[][] {{0, 0}, {2, 1}, {-1, 1}}) {
            Facts bag = bag(Map.of(ReportServerFrozen.LOG_GAP, 20, ReportServerFrozen.JAVA_RUNNING, true,
                    ReportServerFrozen.PLAYERS, c[0]));
            AdviceDecision got = ReportIssueRules.decideAll(BUILTIN, bag, Set.of(ReportServerFrozen.LOG_STALE),
                    new Asked(), LIMITS).get(ReportServerFrozen.LOG_STALE);
            assertEquals(c[1] == 1 ? "warning" : "", got.severity(), "players " + c[0]);
        }
    }

    @Test
    void notFromFallback() {
        Asked asked = new Asked();
        for (Map.Entry<String, Map<String, List<Object>>> rule : dims().entrySet()) {
            for (Map<String, Object> point : product(rule.getValue())) {
                Map<String, AdviceDecision> all = ReportIssueRules.decideAll(BUILTIN, bag(point),
                        ReportServerFrozen.IDS, asked, LIMITS);
                for (String id : ReportServerFrozen.IDS) {
                    assertFalse(all.get(id).fromFallback(), id + " at " + point + ": " + all.get(id));
                }
            }
        }
        assertEquals(List.of(), asked.asked, "the frozen answer is never asked while the built-in book decides");
    }

    // ------------------------------------------------------------------ FactsBuilder rows

    private static List<RulebookGoldenRecorder.GoldenCase> stagingCases() throws IOException {
        return RulebookGoldenRecorder.loadManifest(RulebookGoldenRecorder.fixturesRoot()).stream()
                .filter(c -> c.kind().equals("staging")).toList();
    }

    private static JsonObject read(Path p) throws IOException {
        return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static JsonObject stagingInput(RulebookGoldenRecorder.GoldenCase c) throws IOException {
        return read(RulebookGoldenRecorder.fixturesRoot().resolve(c.inputs().get(0)));
    }

    @Test
    void rowsEqualHead() throws Exception {
        java.util.TimeZone zone = java.util.TimeZone.getDefault();
        java.util.Locale locale = java.util.Locale.getDefault();
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
        java.util.Locale.setDefault(java.util.Locale.US);
        try {
            List<RulebookGoldenRecorder.GoldenCase> cases = stagingCases();
            assertEquals(31, cases.size());
            for (RulebookGoldenRecorder.GoldenCase c : cases) {
                JsonObject facts = FactsBuilder.buildFacts(stagingInput(c), Instant.parse(c.now()), LIMITS);
                JsonObject stored = read(RulebookGoldenRecorder.expectedDir().resolve(c.id() + ".json"));
                JsonArray want = stored.getAsJsonObject("answer").getAsJsonObject("facts").getAsJsonArray("issues");
                JsonObject a = new JsonObject();
                a.add("issues", facts.getAsJsonArray("issues"));
                JsonObject e = new JsonObject();
                e.add("issues", want);
                assertEquals(GoldenNormaliser.normalise(e, c.masks()), GoldenNormaliser.normalise(a, c.masks()),
                        c.id());
            }
            // The stored abnormal-stop report triggers the id twice (log activity and a 45-minute gap): first wins.
            RulebookGoldenRecorder.GoldenCase stop = cases.stream()
                    .filter(c -> c.id().equals("staging-abnormal-stop")).findFirst().orElseThrow();
            JsonArray twice = FactsBuilder.buildFacts(stagingInput(stop), Instant.parse(stop.now()), LIMITS)
                    .getAsJsonArray("issues");
            assertEquals(1, count(twice, ReportServerFrozen.ABNORMAL_STOP));
            assertEquals("Logs stopped without a clean shutdown message.",
                    row(twice, ReportServerFrozen.ABNORMAL_STOP).get("message").getAsString());
            // Only the gap branch: the row comes from the second raiser, with its own sentence.
            JsonObject gapOnly = stagingInput(stop);
            gapOnly.getAsJsonObject("minecraft").addProperty("log_had_activity_in_window", false);
            JsonArray issues = FactsBuilder.buildFacts(gapOnly, Instant.parse(stop.now()), LIMITS)
                    .getAsJsonArray("issues");
            assertEquals(List.of(ReportServerFrozen.ABNORMAL_STOP), ids(issues));
            assertEquals("Logging stopped ~45 minutes ago with no clean shutdown.",
                    row(issues, ReportServerFrozen.ABNORMAL_STOP).get("message").getAsString());
            assertEquals("critical", row(issues, ReportServerFrozen.ABNORMAL_STOP).get("severity").getAsString());
            // D7: a clean stop with Java down is a warning, not a critical.
            RulebookGoldenRecorder.GoldenCase down = cases.stream()
                    .filter(c -> c.id().equals("staging-server-down")).findFirst().orElseThrow();
            JsonArray downRows = FactsBuilder.buildFacts(stagingInput(down), Instant.parse(down.now()), LIMITS)
                    .getAsJsonArray("issues");
            assertEquals("warning", row(downRows, ReportServerFrozen.SERVER_DOWN).get("severity").getAsString());
        } finally {
            java.util.TimeZone.setDefault(zone);
            java.util.Locale.setDefault(locale);
        }
    }

    private static List<String> ids(JsonArray issues) {
        List<String> out = new ArrayList<>();
        issues.forEach(i -> out.add(i.getAsJsonObject().get("id").getAsString()));
        return out;
    }

    private static int count(JsonArray issues, String id) {
        return (int) ids(issues).stream().filter(id::equals).count();
    }

    private static JsonObject row(JsonArray issues, String id) {
        for (JsonElement i : issues) {
            if (id.equals(i.getAsJsonObject().get("id").getAsString())) {
                return i.getAsJsonObject();
            }
        }
        throw new AssertionError("no row " + id + " in " + issues);
    }

    /**
     * {@link FactsBuilder#REPORT_FACT_NAMES} is the union of the report families' fact lists; every {@code report.*}
     * name the server family's bag puts on a stored staging input is listed and equals that family's list; and every
     * {@code report.*} fact the server family's rules read is one the bag puts (ruling D34).
     */
    @Test
    void reportFactNamesAreTheBag() throws Exception {
        Set<String> put = new TreeSet<>();
        for (RulebookGoldenRecorder.GoldenCase c : stagingCases()) {
            for (String name : FactsBuilder.serverReportBag(stagingInput(c)).own()) {
                if (name.startsWith("report.")) {
                    assertTrue(FactsBuilder.REPORT_FACT_NAMES.contains(name), name + " is put but not listed");
                    put.add(name);
                }
            }
        }
        // The report lists every family's facts; each family's test shows its own list is what its bags put.
        Set<String> families = new TreeSet<>(ReportServerFrozen.FACTS);
        families.addAll(ReportHostFrozen.FACTS);
        families.addAll(ReportBackupFrozen.FACTS);
        families.addAll(ReportPregenFrozen.FACTS);
        families.addAll(ReportModFrozen.FACTS);
        assertEquals(families, new TreeSet<>(FactsBuilder.REPORT_FACT_NAMES), "the report lists the families' facts");
        assertEquals(new TreeSet<>(ReportServerFrozen.FACTS), put);
        Set<String> read = new TreeSet<>();
        for (Rule r : BUILTIN.current().rules()) {
            if (ReportServerFrozen.IDS.contains(r.id())) {
                r.factsRead().stream().filter(f -> f.startsWith("report.")).forEach(read::add);
            }
        }
        assertFalse(read.isEmpty(), "the family's rules read report facts");
        assertTrue(put.containsAll(read), "rules read " + read + ", the bag holds " + put);
    }

    /** Spec 5.2 call 2: an admin's report rule with a new id adds one row with its own summary. */
    @Test
    void localReportRuleAddsItsOwnRow() throws Exception {
        String yaml = """
                id: issue.test.local-report
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.server.java_running, equals: true }
                result: { severity: critical, window: report }
                text: { title: Local report row, summary: A row from the admin's own rule. }
                """;
        Path root = temp.resolve("local");
        Path p = root.resolve("rules/issue/test/local-report.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        RulebookService service = new RulebookService(dev.mcstatus.watchtower.core.rulebook.RulebookSources.merge(
                BUILTIN.current(), local.book(), dev.mcstatus.watchtower.core.rulebook.Switches.none()));
        RulebookGoldenRecorder.GoldenCase healthy = stagingCases().stream()
                .filter(c -> c.id().equals("staging-healthy-basic")).findFirst().orElseThrow();
        GatheredInputs in = FactsGather.gather(stagingInput(healthy), Instant.parse(healthy.now()), LIMITS, service);
        JsonArray issues = FactsBuilder.build(in).getAsJsonArray("issues");
        assertEquals(1, count(issues, "issue.test.local-report"), issues.toString());
        JsonObject added = row(issues, "issue.test.local-report");
        assertEquals("A row from the admin's own rule.", added.get("message").getAsString());
        assertEquals("warning", added.get("severity").getAsString(), "a local critical is capped at warning");
        // The built-in book alone adds nothing.
        GatheredInputs plain = FactsGather.gather(stagingInput(healthy), Instant.parse(healthy.now()), LIMITS, BUILTIN);
        assertEquals(0, count(FactsBuilder.build(plain).getAsJsonArray("issues"), "issue.test.local-report"));
    }

    /**
     * A local report rule whose summary is blank fires through the real {@code decideAll} with {@code summary: ""};
     * a blank sentence is no sentence, so no row is added (as {@code DrCrashLoopAnalyzer} and {@code Rulebook.md}).
     */
    @Test
    void localReportRuleWithBlankSummaryAddsNoRow() throws Exception {
        String yaml = """
                id: issue.test.blank-report
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.server.java_running, equals: true }
                result: { severity: warning, window: report }
                text: { title: Blank report row, summary: "" }
                """;
        Path root = temp.resolve("blank");
        Path p = root.resolve("rules/issue/test/blank-report.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        RulebookService service = new RulebookService(dev.mcstatus.watchtower.core.rulebook.RulebookSources.merge(
                BUILTIN.current(), local.book(), dev.mcstatus.watchtower.core.rulebook.Switches.none()));
        RulebookGoldenRecorder.GoldenCase healthy = stagingCases().stream()
                .filter(c -> c.id().equals("staging-healthy-basic")).findFirst().orElseThrow();
        GatheredInputs in = FactsGather.gather(stagingInput(healthy), Instant.parse(healthy.now()), LIMITS, service);
        // The rule did fire: its decision carries a severity and the blank summary.
        Map<String, AdviceDecision> decided = ReportIssueRules.decideAll(service,
                FactsBuilder.serverReportBag(stagingInput(healthy)), Set.of("issue.test.blank-report"), null, LIMITS);
        assertEquals("warning", decided.get("issue.test.blank-report").severity(), decided.toString());
        assertEquals("", decided.get("issue.test.blank-report").data().get("summary"), decided.toString());
        JsonArray issues = FactsBuilder.build(in).getAsJsonArray("issues");
        assertEquals(0, count(issues, "issue.test.blank-report"), issues.toString());
    }

    /** A local row with no summary has no sentence, so it is dropped, as {@code ModForensicsCollector} drops it. */
    @Test
    void localRowWithoutSummaryIsDropped() {
        Map<String, AdviceDecision> decided = new LinkedHashMap<>();
        decided.put(ReportServerFrozen.SERVER_DOWN, AdviceDecision.noRow(ReportServerFrozen.SERVER_DOWN));
        decided.put("issue.test.no-summary", new AdviceDecision("issue.test.no-summary", "", "",
                Map.of("severity", "warning")));
        decided.put("issue.test.with-summary", new AdviceDecision("issue.test.with-summary", "", "",
                Map.of("severity", "info", "summary", "Said by the rule.")));
        assertEquals(Map.of("issue.test.with-summary", List.of("Said by the rule.", "info")),
                FactsBuilder.localRows(decided));
    }

    // ------------------------------------------------------------------ the two "both" files, live side

    /** The live half of the two rules as they were before this task. */
    private static final String HEAD_ABNORMAL_STOP = """
            id: issue.server.abnormal-stop
            shows_on: issues
            priority: 100
            applies_to:
              minecraft: [all versions]
              loader: [all loaders]
            when:
              all:
                - fact: abnormal_stop.active
                  equals: true
                - fact: abnormal_stop.summary
                  present: true
            result:
              severity: critical
            text:
              title: Server stopped without a clean shutdown
              summary: "{abnormal_stop.summary}"
              fix_steps:
                - "Server stopped without a clean 'Stopping server' message — likely crash, hang, or process kill."
                - "Avoid running the server attached to an SSH terminal; use systemd, screen, or tmux."
                - "Check panel/service logs and kernel OOM entries in the full report."
            """;

    private static final String HEAD_LOG_STALE = """
            id: issue.log.stale
            shows_on: issues
            priority: 100
            applies_to:
              minecraft: [all versions]
              loader: [all loaders]
            when:
              all:
                - fact: log.stale
                  equals: true
                - fact: log.stale_summary
                  present: true
            result:
              severity: warning
            text:
              title: Server log looks stale
              summary: "{log.stale_summary}"
            """;

    private RulebookService headBook() throws IOException {
        Path root = temp.resolve("head");
        Map<String, Rule> head = new LinkedHashMap<>();
        for (String yaml : List.of(HEAD_ABNORMAL_STOP, HEAD_LOG_STALE)) {
            String id = yaml.substring(4, yaml.indexOf('\n'));
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, yaml, StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, Source.BUILTIN);
        assertEquals(List.of(), r.diagnostics());
        r.book().rules().forEach(rule -> head.put(rule.id(), rule));
        assertEquals(2, head.size());
        Rulebook b = BUILTIN.current();
        List<Rule> rules = new ArrayList<>();
        for (Rule rule : b.rules()) {
            rules.add(head.getOrDefault(rule.id(), rule));
        }
        return new RulebookService(new Rulebook(b.id(), b.version(), rules, b.limits(), b.lists(), b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower(), b.limitDefs(), b.limitSources(),
                b.listSources(), b.textSources(), b.textArgs(), b.declaredFacts()));
    }

    private static List<String> liveRows(JsonObject cache, RulebookService service) {
        List<String> out = new ArrayList<>();
        for (IssuesLiveRecord r : LiveRuleSupport.raise(cache.deepCopy(), List.of(), service)) {
            if (r.ruleId().equals(ReportServerFrozen.ABNORMAL_STOP) || r.ruleId().equals(ReportServerFrozen.LOG_STALE)) {
                out.add(r.toJson().toString());
            }
        }
        // The two rows come from two rules, so their order follows the book's run order, not the answer.
        java.util.Collections.sort(out);
        return out;
    }

    /**
     * R15b task 16 (L462, ruling D52): HEAD's {@code issue.log.stale} row had no fix step; the rule now has one,
     * the report's own sentence. Only that one field of that one row changes; every other field and row compares
     * exactly.
     */
    private static List<String> withLogStaleFixStep(List<String> headRows) {
        String step = BUILTIN.current().text().get("text.brief.facts.action.log_stale_1");
        List<String> out = new ArrayList<>();
        for (String row : headRows) {
            JsonObject o = JsonParser.parseString(row).getAsJsonObject();
            if (ReportServerFrozen.LOG_STALE.equals(o.get("rule_id").getAsString())) {
                assertEquals(new JsonArray(), o.get("fix_steps"), "HEAD's stale-log row had no fix step");
                JsonArray steps = new JsonArray();
                steps.add(step);
                o.add("fix_steps", steps);
            }
            out.add(o.toString());
        }
        java.util.Collections.sort(out);
        return out;
    }

    @Test
    void liveBranchUnchanged() throws Exception {
        RulebookService head = headBook();
        Path root = RulebookGoldenRecorder.fixturesRoot().getParent().getParent();
        List<JsonObject> caches = new ArrayList<>();
        try (var files = Files.list(root.resolve("samples/fixtures/issues-live"))) {
            for (Path p : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                caches.add(read(p));
            }
        }
        assertEquals(8, caches.size());
        // And two caches that fire both live branches, so the check is not empty.
        caches.add(JsonParser.parseString("{\"log_stale\":{\"active\":true,\"message\":\"Log quiet 40 min.\"},"
                + "\"abnormal_stop\":{\"active\":true,\"message\":\"Stopped hard.\"}}").getAsJsonObject());
        caches.add(JsonParser.parseString("{\"log_stale\":{\"stale\":true},\"abnormal_stop\":{\"active\":true}}")
                .getAsJsonObject());
        int fired = 0;
        for (JsonObject cache : caches) {
            List<String> want = withLogStaleFixStep(liveRows(cache, head));
            assertEquals(want, liveRows(cache, BUILTIN), cache.toString());
            fired += want.size();
        }
        assertEquals(4, fired, "the two extra caches raise both rows");
    }
}
