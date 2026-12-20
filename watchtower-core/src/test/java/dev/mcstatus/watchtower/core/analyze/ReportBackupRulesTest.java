package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportBackupFrozen;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueFallback;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.LiveRuleSupport;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.GoldenNormaliser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookGoldenRecorder;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Switches;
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
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R15b task 8: the report's backup rows (not configured, not found, stale) come from rules ({@code window: report}
 * for not configured, {@code both} for the other two). On a grid over every flag both ways, each status and each
 * fact absent, the built-in rules give the same row or no row, and the same severity, as today's Java
 * ({@link ReportBackupFrozen}), and never through the fallback. {@code FactsBuilder} still gives the stored rows,
 * and one row per id when two branches of the same id fire (first wins, ruling D27).
 */
class ReportBackupRulesTest {

    private static final RulebookService BUILTIN = RulebookService.builtin();
    private static final LimitResolver LIMITS = LimitResolver.bookOnly(BUILTIN.current());
    private static final Object ABSENT = new Object();

    @TempDir
    Path temp;

    // ------------------------------------------------------------------ the grid

    private static List<Object> flags() {
        return List.of(true, false, ABSENT);
    }

    private static List<Object> of(Object... values) {
        List<Object> out = new ArrayList<>();
        out.add(ABSENT);
        out.addAll(List.of(values));
        return out;
    }

    /** One grid: the rule id, and the facts it varies with the values tried for each. */
    private record Grid(String id, Map<String, List<Object>> dims) {
    }

    private static List<Grid> grids() {
        List<Grid> g = new ArrayList<>();
        g.add(new Grid(ReportBackupFrozen.NOT_CONFIGURED, Map.of(
                ReportBackupFrozen.TRACKING, flags(),
                ReportBackupFrozen.CONFIGURED, flags(),
                ReportBackupFrozen.MODE, of("none", "local_only", "external_only", "hybrid"))));
        g.add(new Grid(ReportBackupFrozen.NOT_FOUND, Map.of(
                ReportBackupFrozen.TRACKING, flags(),
                ReportBackupFrozen.LOCAL_STATUS, of("not_found", "success", "unconfigured"),
                ReportBackupFrozen.SUPPRESS_LOCAL_NOT_FOUND, flags(),
                ReportBackupFrozen.EXTERNAL_STATUS, of("missing", "failed", "success"),
                ReportBackupFrozen.MODE, of("none", "external_only", "hybrid"),
                ReportBackupFrozen.LOCAL_FRESH, flags())));
        // Stale, the external branch: the local facts are absent.
        g.add(new Grid(ReportBackupFrozen.STALE, Map.of(
                ReportBackupFrozen.TRACKING, flags(),
                ReportBackupFrozen.EXTERNAL_STALE, flags(),
                ReportBackupFrozen.LOCAL_FRESH, flags(),
                ReportBackupFrozen.EXTERNAL_STATUS, of("missing", "failed", "stale", "success"),
                ReportBackupFrozen.MODE, of("external_only", "hybrid"))));
        // Stale, the two local branches: the external facts are absent.
        g.add(new Grid(ReportBackupFrozen.STALE, Map.of(
                ReportBackupFrozen.TRACKING, flags(),
                ReportBackupFrozen.LOCAL_STALE, flags(),
                ReportBackupFrozen.EXTERNAL_FRESH, flags(),
                ReportBackupFrozen.LOCAL_STATUS, of("not_found", "unconfigured", "success", "stale"),
                ReportBackupFrozen.LOCAL_AGE_HOURS, of(23.99, 24.0, 24.01, 0.0, 100.0))));
        // Stale, all three branches together.
        g.add(new Grid(ReportBackupFrozen.STALE, Map.of(
                ReportBackupFrozen.TRACKING, List.of(true),
                ReportBackupFrozen.EXTERNAL_STALE, List.of(true, false),
                ReportBackupFrozen.LOCAL_FRESH, List.of(true, false),
                ReportBackupFrozen.EXTERNAL_STATUS, of("failed", "missing"),
                ReportBackupFrozen.MODE, List.of("external_only", "hybrid"),
                ReportBackupFrozen.LOCAL_STALE, List.of(true, false),
                ReportBackupFrozen.EXTERNAL_FRESH, List.of(true, false),
                ReportBackupFrozen.LOCAL_AGE_HOURS, of(24.01))));
        return g;
    }

    private static List<Map<String, Object>> product(Map<String, List<Object>> dims) {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(new LinkedHashMap<>());
        for (Map.Entry<String, List<Object>> e : new TreeMap<>(dims).entrySet()) {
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
        return b.scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
    }

    private static final class Asked implements ReportIssueFallback {
        final List<String> asked = new ArrayList<>();

        @Override
        public AdviceDecision answer(String ruleId, Facts bag) {
            asked.add(ruleId);
            return ReportBackupFrozen.answer(ruleId, bag);
        }
    }

    @Test
    void matchesFrozenOnGrid() {
        int points = 0;
        Map<String, Integer> rows = new TreeMap<>();
        for (Grid grid : grids()) {
            String id = grid.id();
            for (Map<String, Object> point : product(grid.dims())) {
                Facts bag = bag(point);
                AdviceDecision got = ReportIssueRules.decideAll(BUILTIN, bag, Set.of(id), new Asked(), LIMITS).get(id);
                AdviceDecision want = ReportBackupFrozen.answer(id, bag);
                assertFalse(got.fromFallback(), id + " at " + point + " came from the fallback: " + got);
                assertEquals(want.severity(), got.severity(), id + " at " + point);
                points++;
                if (!want.severity().isEmpty()) {
                    rows.merge(id, 1, Integer::sum);
                }
            }
        }
        assertTrue(points > 2500, "grid points " + points);
        assertEquals(ReportBackupFrozen.IDS, rows.keySet(), "every id has rows on the grid: " + rows);
        assertTrue(rows.values().stream().mapToInt(Integer::intValue).sum() < points, "the grid has no-row points");
    }

    /** Each of the six not-found and stale branches gives a row on its own somewhere on the grid. */
    @Test
    void everyBranchReachedOnGrid() {
        Map<String, Integer> reached = new TreeMap<>();
        for (Grid grid : grids()) {
            for (Map<String, Object> point : product(grid.dims())) {
                Facts bag = bag(point);
                if (!Boolean.TRUE.equals(point.get(ReportBackupFrozen.TRACKING))) {
                    continue;
                }
                if (grid.id().equals(ReportBackupFrozen.NOT_FOUND)) {
                    count(reached, "local-not-found", ReportBackupFrozen.localNotFound(bag));
                    count(reached, "external-missing", ReportBackupFrozen.externalMissing(bag));
                    count(reached, "external-failed", ReportBackupFrozen.externalFailed(bag));
                } else if (grid.id().equals(ReportBackupFrozen.STALE)) {
                    count(reached, "external-stale", ReportBackupFrozen.externalStale(bag));
                    count(reached, "local-stale", ReportBackupFrozen.localStale(bag));
                    count(reached, "local-old", ReportBackupFrozen.localOld(bag));
                }
            }
        }
        assertEquals(Set.of("local-not-found", "external-missing", "external-failed", "external-stale",
                "local-stale", "local-old"), reached.keySet(), reached.toString());
    }

    private static void count(Map<String, Integer> reached, String branch, boolean hit) {
        if (hit) {
            reached.merge(branch, 1, Integer::sum);
        }
    }

    /** A16: the report's third stale branch reads limit.backup.stale_hours, and the frozen twin reads the same value. */
    @Test
    void reportBranchFollowsTheStaleHoursLimit() {
        LimitResolver wide = new LimitResolver(BUILTIN.current(), Map.of("BACKUP_STALE_HOURS", "48"));
        String id = ReportBackupFrozen.STALE;
        for (double age : new double[] {30.0, 48.0, 49.0}) {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put(ReportBackupFrozen.TRACKING, true);
            point.put(ReportBackupFrozen.LOCAL_STALE, false);
            point.put(ReportBackupFrozen.EXTERNAL_FRESH, false);
            point.put(ReportBackupFrozen.LOCAL_STATUS, "success");
            point.put(ReportBackupFrozen.LOCAL_AGE_HOURS, age);
            Facts bag = bag(point);
            AdviceDecision got = ReportIssueRules.decideAll(BUILTIN, bag, Set.of(id), new Asked(), wide).get(id);
            AdviceDecision frozen = ReportBackupFrozen.answer(id, bag, 48.0);
            assertFalse(got.fromFallback(), "age " + age);
            assertEquals(age > 48.0, !got.severity().isEmpty(), "rulebook at age " + age + ": " + got);
            assertEquals(age > 48.0, !frozen.severity().isEmpty(), "frozen at age " + age + ": " + frozen);
            assertEquals(frozen.severity(), got.severity(), "age " + age);
        }
    }

    @Test
    void notFromFallback() {
        Asked asked = new Asked();
        for (Grid grid : grids()) {
            for (Map<String, Object> point : product(grid.dims())) {
                Map<String, AdviceDecision> all = ReportIssueRules.decideAll(BUILTIN, bag(point),
                        ReportBackupFrozen.IDS, asked, LIMITS);
                for (String id : ReportBackupFrozen.IDS) {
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

    private static RulebookGoldenRecorder.GoldenCase stagingCase(String id) throws IOException {
        return stagingCases().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    private static JsonObject read(Path p) throws IOException {
        return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static JsonObject stagingInput(RulebookGoldenRecorder.GoldenCase c) throws IOException {
        return read(RulebookGoldenRecorder.fixturesRoot().resolve(c.inputs().get(0)));
    }

    /**
     * A backup variant of {@code staging-backup-not-found}: the meta's local flag, and the local and external
     * blocks, given as JSON (null leaves the block out).
     */
    private static JsonObject variant(Boolean localConfigured, String lastBackup, String external) throws IOException {
        JsonObject in = stagingInput(stagingCase("staging-backup-not-found"));
        JsonObject meta = in.getAsJsonObject("meta");
        meta.remove("backup_local_configured");
        if (localConfigured != null) {
            meta.addProperty("backup_local_configured", localConfigured);
        }
        JsonObject optional = in.getAsJsonObject("optional");
        optional.remove("last_backup");
        optional.remove("backup_external");
        if (lastBackup != null) {
            optional.add("last_backup", JsonParser.parseString(lastBackup));
        }
        if (external != null) {
            optional.add("backup_external", JsonParser.parseString(external));
        }
        return in;
    }

    /** The backup rows the report gives, in order: id, message, severity and historical. */
    private static List<List<String>> backupRows(JsonObject staging) throws IOException {
        RulebookGoldenRecorder.GoldenCase c = stagingCase("staging-backup-not-found");
        JsonArray issues = FactsBuilder.buildFacts(staging, Instant.parse(c.now()), LIMITS).getAsJsonArray("issues");
        List<List<String>> out = new ArrayList<>();
        for (JsonElement el : issues) {
            JsonObject i = el.getAsJsonObject();
            if (i.get("id").getAsString().startsWith("issue.backup.")) {
                out.add(List.of(i.get("id").getAsString(), i.get("message").getAsString(),
                        i.get("severity").getAsString(), i.get("historical").getAsString()));
            }
        }
        return out;
    }

    private static List<String> warn(String id, String message) {
        return List.of(id, message, "warning", "false");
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
            Set<String> seen = new TreeSet<>();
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
                want.forEach(i -> seen.add(i.getAsJsonObject().get("id").getAsString()));
            }
            assertTrue(seen.containsAll(ReportBackupFrozen.IDS), seen.toString());

            String nf = ReportBackupFrozen.NOT_FOUND;
            String st = ReportBackupFrozen.STALE;
            // External only, no heartbeat yet.
            assertEquals(List.of(warn(nf, "No external backup heartbeat received yet.")),
                    backupRows(variant(null, null, "{\"configured\":true,\"status\":\"missing\"}")));
            // A missing heartbeat with a local folder too is not raised.
            assertEquals(List.of(),
                    backupRows(variant(true, "{\"status\":\"success\",\"age_hours\":2}",
                            "{\"configured\":true,\"status\":\"missing\"}")));
            // The external backup failed, with and without its own detail.
            assertEquals(List.of(warn(nf, "rsync exited 23")),
                    backupRows(variant(null, null,
                            "{\"configured\":true,\"status\":\"failed\",\"detail\":\"rsync exited 23\"}")));
            assertEquals(List.of(warn(nf, "External backup reported failure.")),
                    backupRows(variant(null, null, "{\"configured\":true,\"status\":\"failed\"}")));
            // A fresh local backup covers a failed external one.
            assertEquals(List.of(),
                    backupRows(variant(true, "{\"status\":\"success\",\"age_hours\":2}",
                            "{\"configured\":true,\"status\":\"failed\"}")));
            // No local archive and a failed external backup: one row, the local one (first wins).
            assertEquals(List.of(warn(nf, "No backup archive found.")),
                    backupRows(variant(true, "{\"status\":\"not_found\"}",
                            "{\"configured\":true,\"status\":\"failed\",\"detail\":\"rsync exited 23\"}")));
            // An old external backup and a stale local one: one row, the external one (first wins).
            assertEquals(List.of(warn(st, "External backup is 3.2 days old (warn > 7 days): restic")),
                    backupRows(variant(true,
                            "{\"status\":\"success\",\"stale\":true,\"age_days\":9.5,\"warn_days\":7,"
                                    + "\"path\":\"backups/world-old.zip\"}",
                            "{\"configured\":true,\"status\":\"success\",\"stale\":true,\"age_days\":3.24,"
                                    + "\"source\":\"restic\"}")));
            // External status stale, no flag, no source, no age.
            assertEquals(List.of(warn(st, "External backup is ? days old (warn > 7 days)")),
                    backupRows(variant(null, null, "{\"configured\":true,\"status\":\"stale\"}")));
            // A fresh external backup covers a stale local one.
            assertEquals(List.of(),
                    backupRows(variant(true, "{\"status\":\"success\",\"stale\":true,\"age_days\":9.5}",
                            "{\"configured\":true,\"status\":\"success\"}")));
            // Over 24 hours old and not flagged stale, by hours and by days; 24 hours exactly is not raised.
            assertEquals(List.of(warn(st, "No backup in the last 24 hours.")),
                    backupRows(variant(true, "{\"status\":\"success\",\"stale\":false,\"age_hours\":30}", null)));
            assertEquals(List.of(warn(st, "No backup in the last 24 hours.")),
                    backupRows(variant(true, "{\"status\":\"success\",\"age_days\":1.5}", null)));
            assertEquals(List.of(),
                    backupRows(variant(true, "{\"status\":\"success\",\"age_hours\":24}", null)));
            // An unconfigured local check is not called old.
            assertEquals(List.of(),
                    backupRows(variant(true, "{\"status\":\"unconfigured\",\"age_hours\":99}", null)));
            // No local archive and an old external one: both ids, not found first.
            assertEquals(List.of(warn(nf, "No backup archive found."),
                            warn(st, "External backup is 9.0 days old (warn > 7 days)")),
                    backupRows(variant(true, "{\"status\":\"not_found\"}",
                            "{\"configured\":true,\"status\":\"success\",\"stale\":true,\"age_days\":9}")));
            // Backup tracking off: no backup row at all.
            JsonObject off = variant(true, "{\"status\":\"not_found\"}", null);
            off.getAsJsonObject("meta").addProperty("backup_tracking_enabled", false);
            assertEquals(List.of(), backupRows(off));
        } finally {
            java.util.TimeZone.setDefault(zone);
            java.util.Locale.setDefault(locale);
        }
    }

    // ------------------------------------------------------------------ the fact list (D34)

    private static Facts bagOf(JsonObject staging) {
        JsonObject optional = staging.has("optional") && staging.get("optional").isJsonObject()
                ? staging.getAsJsonObject("optional") : new JsonObject();
        JsonObject meta = staging.has("meta") && staging.get("meta").isJsonObject()
                ? staging.getAsJsonObject("meta") : new JsonObject();
        return FactsBuilder.backupReportBag(optional, meta);
    }

    /**
     * Every name in this family's {@link ReportBackupFrozen#FACTS} is put in its bag, every {@code report.*} name
     * the bag holds is listed there and in {@link FactsBuilder#REPORT_FACT_NAMES}, and the family's rules read
     * exactly those facts (ruling D34).
     */
    @Test
    void reportFactNamesAreTheBag() throws Exception {
        List<Facts> bags = new ArrayList<>();
        for (RulebookGoldenRecorder.GoldenCase c : stagingCases()) {
            bags.add(bagOf(stagingInput(c)));
        }
        // No stored case has an external block, so one more input carries one.
        bags.add(bagOf(variant(true, "{\"status\":\"success\",\"age_hours\":2}",
                "{\"configured\":true,\"status\":\"stale\"}")));
        Set<String> put = new TreeSet<>();
        for (Facts bag : bags) {
            for (String name : bag.own()) {
                if (name.startsWith("report.")) {
                    assertTrue(ReportBackupFrozen.FACTS.contains(name), name + " is put but not listed");
                    put.add(name);
                }
            }
        }
        assertEquals(new TreeSet<>(ReportBackupFrozen.FACTS), put, "every listed name is really put");
        assertTrue(FactsBuilder.REPORT_FACT_NAMES.containsAll(put), "the report's fact list names the family's");
        Set<String> read = new TreeSet<>();
        for (Rule r : BUILTIN.current().rules()) {
            if (ReportBackupFrozen.IDS.contains(r.id())) {
                r.factsRead().stream().filter(f -> f.startsWith("report.")).forEach(read::add);
            }
        }
        assertEquals(put, read, "the family's rules read exactly the facts its bag holds");
    }

    // ------------------------------------------------------------------ local rows

    /** Spec 5.2 call 2: an admin's report rule reading a backup fact adds one row with its own summary. */
    @Test
    void localBackupRuleAddsItsOwnRow() throws Exception {
        String yaml = """
                id: issue.test.local-backup
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.backup.tracking, equals: true }
                result: { severity: warning, window: report }
                text: { title: Local backup row, summary: A backup row from the admin's own rule. }
                """;
        Path root = temp.resolve("local");
        Path p = root.resolve("rules/issue/test/local-backup.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        RulebookService service = new RulebookService(RulebookSources.merge(
                BUILTIN.current(), local.book(), Switches.none()));
        RulebookGoldenRecorder.GoldenCase healthy = stagingCase("staging-healthy-basic");
        GatheredInputs in = FactsGather.gather(stagingInput(healthy), Instant.parse(healthy.now()), LIMITS, service);
        JsonArray issues = FactsBuilder.build(in).getAsJsonArray("issues");
        List<String> ids = new ArrayList<>();
        issues.forEach(i -> ids.add(i.getAsJsonObject().get("id").getAsString()));
        assertEquals(1, ids.stream().filter("issue.test.local-backup"::equals).count(), issues.toString());
        for (JsonElement i : issues) {
            if (i.getAsJsonObject().get("id").getAsString().equals("issue.test.local-backup")) {
                assertEquals("A backup row from the admin's own rule.",
                        i.getAsJsonObject().get("message").getAsString());
            }
        }
    }

    // ------------------------------------------------------------------ the "both" files, live side

    /** The live not-found rule as it was before this task. */
    private static final String HEAD_NOT_FOUND = """
            id: issue.backup.not-found
            shows_on: issues
            priority: 100
            applies_to:
              minecraft: [all versions]
              loader: [all loaders]
            when:
              all:
                - fact: backup.status
                  in: [missing, not_found]
                - fact: backup.not_found_summary
                  present: true
            result:
              severity: warning
            text:
              title: No backup found
              summary: "{backup.not_found_summary}"
            """;

    /** The live stale rule as it was before this task. */
    private static final String HEAD_STALE = """
            id: issue.backup.stale
            shows_on: issues
            priority: 90
            applies_to:
              minecraft: [all versions]
              loader: [all loaders]
            when:
              all:
                - any:
                    - fact: backup.status
                      present: false
                    - not:
                        fact: backup.status
                        in: [missing, not_found, unconfigured]
                - any:
                    - fact: backup.age_hours
                      above: {limit: limit.backup.stale_hours}
                    - fact: backup.status
                      in: [stale]
                    - fact: backup.stale
                      equals: true
                - fact: backup.stale_summary
                  present: true
            result:
              severity: warning
            text:
              title: Backup is out of date
              summary: "{backup.stale_summary}"
            """;

    private RulebookService headBook() throws IOException {
        Path root = temp.resolve("head");
        Map<String, String> files = Map.of("rules/issue/backup/not-found.yaml", HEAD_NOT_FOUND,
                "rules/issue/backup/stale.yaml", HEAD_STALE);
        for (Map.Entry<String, String> f : files.entrySet()) {
            Path p = root.resolve(f.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, f.getValue(), StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, Source.BUILTIN);
        assertEquals(List.of(), r.diagnostics());
        Map<String, Rule> head = new LinkedHashMap<>();
        r.book().rules().forEach(rule -> head.put(rule.id(), rule));
        assertEquals(Set.of(ReportBackupFrozen.NOT_FOUND, ReportBackupFrozen.STALE), head.keySet());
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
            if (r.ruleId().equals(ReportBackupFrozen.NOT_FOUND) || r.ruleId().equals(ReportBackupFrozen.STALE)) {
                out.add(r.toJson().toString());
            }
        }
        return out;
    }

    /** The live halves of the two {@code both} backup files give the same rows as before this task. */
    @Test
    void liveBranchUnchanged() throws Exception {
        RulebookService head = headBook();
        Path root = RulebookGoldenRecorder.fixturesRoot().getParent().getParent();
        List<JsonObject> caches = new ArrayList<>();
        try (var files = Files.list(root.resolve("samples/fixtures/issues-live"))) {
            for (Path f : files.filter(x -> x.toString().endsWith(".json")).sorted().toList()) {
                caches.add(read(f));
            }
        }
        assertEquals(8, caches.size());
        for (String backups : List.of(
                "{\"last_backup\":{\"status\":\"not_found\"}}",
                "{\"last_backup\":{\"status\":\"missing\",\"message\":\"No heartbeat.\"}}",
                "{\"overall\":\"missing\"}",
                "{\"last_backup\":{\"status\":\"success\",\"age_hours\":30}}",
                "{\"last_backup\":{\"status\":\"success\",\"age_hours\":3}}",
                "{\"last_backup\":{\"status\":\"stale\"}}",
                "{\"last_backup\":{\"status\":\"success\",\"stale\":true,\"message\":\"Old backup.\"}}",
                "{\"last_backup\":{\"status\":\"unconfigured\",\"age_hours\":99}}",
                "{\"last_backup\":{\"age_days\":2}}")) {
            caches.add(JsonParser.parseString("{\"backups_live\":" + backups + "}").getAsJsonObject());
        }
        int fired = 0;
        Set<String> ids = new TreeSet<>();
        for (JsonObject cache : caches) {
            if (cache.toString().contains("\"missing\"")) {
                // Round 12 (M2): a local status of "missing" is not a not-found, as in the report. The frozen book raised it.
                assertEquals(List.of(), liveRows(cache, BUILTIN), cache.toString());
                continue;
            }
            List<String> want = liveRows(cache, head);
            assertEquals(want, liveRows(cache, BUILTIN), cache.toString());
            fired += want.size();
            for (String w : want) {
                ids.add(JsonParser.parseString(w).getAsJsonObject().get("rule_id").getAsString());
            }
        }
        assertTrue(fired >= 5, "the extra caches raise rows: " + fired);
        assertEquals(Set.of(ReportBackupFrozen.NOT_FOUND, ReportBackupFrozen.STALE), ids);
    }
}
