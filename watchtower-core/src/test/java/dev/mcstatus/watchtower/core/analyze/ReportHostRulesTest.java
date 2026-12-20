package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportHostFrozen;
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
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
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
 * R15b task 7: the report's host-number rows (disk, memory, lag, panel, reboot, disk fill, out-of-memory kind, GC
 * pressure) come from rules ({@code window: report}, or {@code both} for disk fill). On a grid around each limit,
 * each flag both ways and each fact absent, the built-in rules give the same row or no row, and the same severity,
 * as today's Java ({@link ReportHostFrozen}), and never through the fallback. {@code FactsBuilder} still gives the
 * stored rows.
 */
class ReportHostRulesTest {

    private static final RulebookService BUILTIN = RulebookService.builtin();
    private static final LimitResolver LIMITS = LimitResolver.bookOnly(BUILTIN.current());
    private static final double DISK = LIMITS.value("limit.band.disk_pct.danger");
    private static final double MEM = LIMITS.value("limit.memory.warn_available_gb");
    private static final double MEM_PCT = LIMITS.value("limit.memory.warn_available_pct");
    private static final double CANT = LIMITS.value("limit.tick.cant_keep_up_warn");
    private static final double MSPT = LIMITS.value("limit.band.mspt.danger");
    private static final double TPS = LIMITS.value("limit.band.tps.warn");
    private static final double FILL = LIMITS.value("limit.disk.fill_warn_days");
    private static final double FILL_WARNING = LIMITS.value("limit.disk.fill_warning_days");
    private static final ReportHostFrozen.Limits FROZEN_LIMITS = new ReportHostFrozen.Limits(
            DISK, MEM, MEM_PCT, (int) CANT, MSPT, TPS, FILL, FILL_WARNING);
    private static final Object ABSENT = new Object();

    @TempDir
    Path temp;

    // ------------------------------------------------------------------ the grid

    private static List<Object> flags() {
        return List.of(true, false, ABSENT);
    }

    private static List<Object> around(double limit, double... more) {
        List<Object> out = new ArrayList<>(List.of(ABSENT, limit - 0.01, limit, limit + 0.01));
        for (double m : more) {
            out.add(m);
        }
        return out;
    }

    /** The facts each rule reads, with the values the grid tries for each. */
    private static Map<String, Map<String, List<Object>>> dims() {
        Map<String, Map<String, List<Object>>> d = new LinkedHashMap<>();
        d.put(ReportHostFrozen.DISK_HIGH, Map.of(ReportHostFrozen.DISK_PCT, around(DISK, -0.01, 0, 0.01, 99)));
        d.put(ReportHostFrozen.MEM_LOW, Map.of(ReportHostFrozen.MEM_AVAILABLE, around(MEM, 0, 8),
                ReportHostFrozen.MEM_AVAILABLE_PCT, around(MEM_PCT, 0, 100)));
        d.put(ReportHostFrozen.CANT_KEEP_UP, Map.of(
                ReportHostFrozen.CANT_KEEP_UP_SESSION, around(CANT, 0, 12),
                ReportHostFrozen.CANT_KEEP_UP_HISTORICAL, around(CANT, 0, 12)));
        d.put(ReportHostFrozen.MSPT_NOW, Map.of(ReportHostFrozen.MSPT, around(MSPT, 0, 120)));
        d.put(ReportHostFrozen.TPS_LOW, Map.of(ReportHostFrozen.TPS, around(TPS, 0, 20)));
        d.put(ReportHostFrozen.PANEL_DOWN, Map.of(ReportHostFrozen.PANEL_HAS_DAEMON, flags(),
                ReportHostFrozen.PANEL_RUNNING, flags(), ReportHostFrozen.PANEL_SUPPRESSED, flags()));
        d.put(ReportHostFrozen.MANUAL_REBOOT, Map.of(ReportHostFrozen.REBOOTS, List.of(ABSENT, -0.01, 0, 0.01, 1, 2)));
        List<Object> days = around(FILL, -1, 0, 0.01, FILL_WARNING - 0.01, FILL_WARNING, FILL_WARNING + 0.01, 30);
        d.put(ReportHostFrozen.DISK_FILL, Map.of(
                ReportHostFrozen.FILL_VERDICT, List.of(ABSENT, "filling", "stable", "insufficient"),
                ReportHostFrozen.FILL_CONFIDENCE, List.of(ABSENT, "ok", "low", "insufficient"),
                ReportHostFrozen.FILL_DAYS, days));
        List<Object> kinds = List.of(ABSENT, "native", "heap", "metaspace", "other", "");
        d.put(ReportHostFrozen.OOM_NATIVE, Map.of(ReportHostFrozen.OOM_KIND, kinds));
        d.put(ReportHostFrozen.OOM_HEAP, Map.of(ReportHostFrozen.OOM_KIND, kinds));
        d.put(ReportHostFrozen.OOM_METASPACE, Map.of(ReportHostFrozen.OOM_KIND, kinds));
        d.put(ReportHostFrozen.GC_PRESSURE, Map.of(ReportHostFrozen.GC_FLAGGED, flags()));
        return d;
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
            return ReportHostFrozen.answer(ruleId, bag, FROZEN_LIMITS);
        }
    }

    @Test
    void matchesFrozenOnGrid() {
        int points = 0;
        int rows = 0;
        Set<String> severities = new TreeSet<>();
        for (Map.Entry<String, Map<String, List<Object>>> rule : dims().entrySet()) {
            String id = rule.getKey();
            for (Map<String, Object> point : product(rule.getValue())) {
                Facts bag = bag(point);
                AdviceDecision got = ReportIssueRules.decideAll(BUILTIN, bag, Set.of(id), new Asked(), LIMITS).get(id);
                AdviceDecision want = ReportHostFrozen.answer(id, bag, FROZEN_LIMITS);
                assertFalse(got.fromFallback(), id + " at " + point + " came from the fallback: " + got);
                assertEquals(want.severity(), got.severity(), id + " at " + point);
                points++;
                if (!want.severity().isEmpty()) {
                    rows++;
                    severities.add(want.severity());
                }
            }
        }
        assertTrue(points > 250, "grid points " + points);
        assertTrue(rows > 30 && rows < points, "the grid has rows and no-row points: " + rows + "/" + points);
        assertEquals(Set.of("critical", "info", "warning"), severities, "every severity is reached");
    }

    @Test
    void lowMemoryUsesPercentToo() {
        // D11: free RAM must be under the GB line AND under 15% of the total; no percent fact means the GB line alone.
        Object none = ABSENT;
        Object[][] cases = {
            {1.0, 12.5, true}, {1.5, 18.75, false}, {1.5, 2.3, true}, {1.5, none, true}, {2.5, 3.0, false}};
        for (Object[] c : cases) {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put(ReportHostFrozen.MEM_AVAILABLE, c[0]);
            point.put(ReportHostFrozen.MEM_AVAILABLE_PCT, c[1]);
            Facts bag = bag(point);
            AdviceDecision got = ReportIssueRules.decideAll(BUILTIN, bag, Set.of(ReportHostFrozen.MEM_LOW),
                    new Asked(), LIMITS).get(ReportHostFrozen.MEM_LOW);
            assertEquals((boolean) c[2] ? "warning" : "", got.severity(), "free " + c[0] + " pct " + c[1]);
            assertEquals(got.severity(), ReportHostFrozen.answer(ReportHostFrozen.MEM_LOW, bag, FROZEN_LIMITS).severity());
        }
    }

    @Test
    void notFromFallback() {
        Asked asked = new Asked();
        for (Map.Entry<String, Map<String, List<Object>>> rule : dims().entrySet()) {
            for (Map<String, Object> point : product(rule.getValue())) {
                Map<String, AdviceDecision> all = ReportIssueRules.decideAll(BUILTIN, bag(point),
                        ReportHostFrozen.IDS, asked, LIMITS);
                for (String id : ReportHostFrozen.IDS) {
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

    private static JsonArray issues(JsonObject staging, RulebookGoldenRecorder.GoldenCase c) {
        return FactsBuilder.buildFacts(staging, Instant.parse(c.now()), LIMITS).getAsJsonArray("issues");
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
                seen.addAll(ids(want));
            }
            // The stored cases reach 8 of the 11 ids; the other three get their own inputs below.
            assertTrue(seen.containsAll(Set.of(ReportHostFrozen.DISK_HIGH, ReportHostFrozen.MEM_LOW,
                    ReportHostFrozen.CANT_KEEP_UP, ReportHostFrozen.MSPT_NOW, ReportHostFrozen.TPS_LOW,
                    ReportHostFrozen.PANEL_DOWN, ReportHostFrozen.MANUAL_REBOOT, ReportHostFrozen.DISK_FILL)),
                    seen.toString());

            // "Can't keep up" in this session and in older logs: one row, the session one (first wins).
            RulebookGoldenRecorder.GoldenCase lag = stagingCase("staging-tick-lag");
            JsonObject both = stagingInput(lag);
            both.getAsJsonObject("minecraft").addProperty("cant_keep_up_session_count", 6);
            both.getAsJsonObject("minecraft").addProperty("cant_keep_up_historical_count", 9);
            JsonArray twice = issues(both, lag);
            assertEquals(1, count(twice, ReportHostFrozen.CANT_KEEP_UP));
            JsonObject sessionRow = row(twice, ReportHostFrozen.CANT_KEEP_UP);
            assertEquals("'Can't keep up' appeared 6 time(s) in the current session.",
                    sessionRow.get("message").getAsString());
            assertEquals("warning", sessionRow.get("severity").getAsString());
            assertFalse(sessionRow.get("historical").getAsBoolean());
            // Only older logs: the historical sentence, and the row is historical.
            JsonObject older = stagingInput(lag);
            older.getAsJsonObject("minecraft").addProperty("cant_keep_up_session_count", 2);
            older.getAsJsonObject("minecraft").addProperty("cant_keep_up_historical_count", 7);
            JsonObject olderRow = row(issues(older, lag), ReportHostFrozen.CANT_KEEP_UP);
            assertEquals("'Can't keep up' appeared 7 time(s) in logs (before current session).",
                    olderRow.get("message").getAsString());
            assertTrue(olderRow.get("historical").getAsBoolean());

            // Disk fill: within the warning edge is a warning, further off is info, past the window no row.
            RulebookGoldenRecorder.GoldenCase fill = stagingCase("staging-disk-fill-projected");
            for (double[] dayAndRow : new double[][]{{1.5, 2}, {10, 1}, {20, 0}}) {
                JsonObject in = stagingInput(fill);
                in.getAsJsonObject("optional").getAsJsonObject("disk_projection")
                        .addProperty("days_until_full", dayAndRow[0]);
                JsonArray rows = issues(in, fill);
                if (dayAndRow[1] == 0) {
                    assertEquals(0, count(rows, ReportHostFrozen.DISK_FILL), rows.toString());
                } else {
                    assertEquals(dayAndRow[1] == 2 ? "warning" : "info",
                            row(rows, ReportHostFrozen.DISK_FILL).get("severity").getAsString(), "days " + dayAndRow[0]);
                }
            }

            // Out of memory by kind, from the crash report's exception.
            RulebookGoldenRecorder.GoldenCase healthy = stagingCase("staging-healthy-basic");
            JsonObject heap = withCrash(stagingInput(healthy), "java.lang.OutOfMemoryError: Java heap space");
            JsonObject heapRow = row(issues(heap, healthy), ReportHostFrozen.OOM_HEAP);
            assertEquals("Java ran out of heap memory (the game's main memory).",
                    heapRow.get("message").getAsString());
            assertEquals("critical", heapRow.get("severity").getAsString());
            assertFalse(heapRow.get("historical").getAsBoolean());
            assertEquals(0, count(issues(heap, healthy), ReportHostFrozen.OOM_NATIVE));
            JsonObject nat = withCrash(stagingInput(healthy), "java.lang.OutOfMemoryError: Direct buffer memory");
            JsonObject natRow = row(issues(nat, healthy), ReportHostFrozen.OOM_NATIVE);
            assertEquals("Java ran out of memory outside the heap (direct buffers, threads or native memory).",
                    natRow.get("message").getAsString());
            assertEquals("critical", natRow.get("severity").getAsString());
            assertEquals(0, count(issues(nat, healthy), ReportHostFrozen.OOM_HEAP));
            assertEquals(0, count(issues(nat, healthy), ReportHostFrozen.OOM_METASPACE));
            assertEquals(0, count(issues(heap, healthy), ReportHostFrozen.OOM_METASPACE));

            // Metaspace gets its own row; it is no longer a heap or native row.
            JsonObject meta = withCrash(stagingInput(healthy), "java.lang.OutOfMemoryError: Metaspace");
            JsonObject metaRow = row(issues(meta, healthy), ReportHostFrozen.OOM_METASPACE);
            assertEquals("Java ran out of Metaspace, the memory that holds loaded classes. Raising -Xmx will not fix it.",
                    metaRow.get("message").getAsString());
            assertEquals("critical", metaRow.get("severity").getAsString());
            assertEquals(0, count(issues(meta, healthy), ReportHostFrozen.OOM_HEAP));
            assertEquals(0, count(issues(meta, healthy), ReportHostFrozen.OOM_NATIVE));

            // GC pressure: the JVM health advice is the sentence.
            JsonObject gc = withGcPressure(stagingInput(healthy));
            JsonObject gcFacts = FactsBuilder.buildFacts(gc, Instant.parse(healthy.now()), LIMITS);
            JsonObject health = gcFacts.getAsJsonObject("optional").getAsJsonObject("jvm_health");
            assertTrue(health.get("raise_gc_pressure_issue").getAsBoolean(), health.toString());
            JsonObject gcRow = row(gcFacts.getAsJsonArray("issues"), ReportHostFrozen.GC_PRESSURE);
            assertEquals(health.get("advice").getAsString(), gcRow.get("message").getAsString());
            assertEquals("warning", gcRow.get("severity").getAsString());
            assertFalse(gcRow.get("historical").getAsBoolean());
        } finally {
            java.util.TimeZone.setDefault(zone);
            java.util.Locale.setDefault(locale);
        }
    }

    private static JsonObject withCrash(JsonObject staging, String exception) {
        JsonArray crashes = new JsonArray();
        JsonObject c = new JsonObject();
        c.addProperty("file", "crash-oom.txt");
        c.addProperty("exception", exception);
        crashes.add(c);
        staging.getAsJsonObject("minecraft").add("new_crash_reports", crashes);
        return staging;
    }

    private static JsonObject withGcPressure(JsonObject staging) {
        JsonObject optional = staging.has("optional") ? staging.getAsJsonObject("optional") : new JsonObject();
        JsonObject sample = new JsonObject();
        sample.add("heap", new JsonObject());
        sample.addProperty("current_flags", "-Xms8G -Xmx8G");
        sample.addProperty("sampled_at", "2026-07-28T14:59:00Z");
        optional.add("jvm_health_sample", sample);
        JsonObject l1 = new JsonObject();
        l1.addProperty("heap_after_gc_pct_avg", 95);
        l1.addProperty("gc_pause_pct_avg", 3);
        optional.add("jvm_health_l1", l1);
        staging.add("optional", optional);
        return staging;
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
     * Every name in this family's {@link ReportHostFrozen#FACTS} is put in one of its bags, every {@code report.*}
     * name those bags hold is listed there and in {@link FactsBuilder#REPORT_FACT_NAMES}, and every
     * {@code report.*} fact the family's rules read is one of them (ruling D34).
     */
    @Test
    void reportFactNamesAreTheBag() throws Exception {
        List<Facts> bags = new ArrayList<>();
        for (RulebookGoldenRecorder.GoldenCase c : stagingCases()) {
            bags.add(FactsBuilder.hostReportBag(stagingInput(c)));
        }
        // No stored projection says how sure it is, so one more input carries a confidence.
        JsonObject sure = stagingInput(stagingCase("staging-disk-fill-projected"));
        sure.getAsJsonObject("optional").getAsJsonObject("disk_projection").addProperty("confidence", "ok");
        bags.add(FactsBuilder.hostReportBag(sure));
        // The free-memory percent is put only when the host reports its total from the same source as the free number (D11).
        JsonObject withTotal = stagingInput(stagingCase("staging-mem-low"));
        withTotal.getAsJsonObject("system").addProperty("mem_total_gb", 16.0);
        withTotal.getAsJsonObject("system").addProperty("ram_source", "proc");
        bags.add(FactsBuilder.hostReportBag(withTotal));
        JsonObject meta = new JsonObject();
        bags.add(FactsBuilder.oomReportBag("heap", meta));
        bags.add(FactsBuilder.oomReportBag(null, meta));
        JsonObject health = new JsonObject();
        health.addProperty("raise_gc_pressure_issue", true);
        bags.add(FactsBuilder.gcReportBag(health, meta));
        Set<String> put = new TreeSet<>();
        for (Facts bag : bags) {
            for (String name : bag.own()) {
                if (name.startsWith("report.")) {
                    assertTrue(ReportHostFrozen.FACTS.contains(name), name + " is put but not listed");
                    put.add(name);
                }
            }
        }
        assertEquals(new TreeSet<>(ReportHostFrozen.FACTS), put, "every listed name is really put");
        assertTrue(FactsBuilder.REPORT_FACT_NAMES.containsAll(put), "the report's fact list names the family's");
        Set<String> read = new TreeSet<>();
        for (Rule r : BUILTIN.current().rules()) {
            if (ReportHostFrozen.IDS.contains(r.id())) {
                r.factsRead().stream().filter(f -> f.startsWith("report.")).forEach(read::add);
            }
        }
        assertEquals(put, read, "the family's rules read exactly the facts its bags hold");
    }

    // ------------------------------------------------------------------ local rows

    /** Spec 5.2 call 2: an admin's report rule reading a host number adds one row with its own summary. */
    @Test
    void localHostRuleAddsItsOwnRow() throws Exception {
        String yaml = """
                id: issue.test.local-host
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.disk.use_pct, above: 1 }
                result: { severity: critical, window: report }
                text: { title: Local host row, summary: A disk row from the admin's own rule. }
                """;
        Path root = temp.resolve("local");
        Path p = root.resolve("rules/issue/test/local-host.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        RulebookService service = new RulebookService(RulebookSources.merge(
                BUILTIN.current(), local.book(), Switches.none()));
        RulebookGoldenRecorder.GoldenCase healthy = stagingCase("staging-healthy-basic");
        GatheredInputs in = FactsGather.gather(stagingInput(healthy), Instant.parse(healthy.now()), LIMITS, service);
        JsonArray issues = FactsBuilder.build(in).getAsJsonArray("issues");
        assertEquals(1, count(issues, "issue.test.local-host"), issues.toString());
        JsonObject added = row(issues, "issue.test.local-host");
        assertEquals("A disk row from the admin's own rule.", added.get("message").getAsString());
        assertEquals("warning", added.get("severity").getAsString(), "a local critical is capped at warning");
        GatheredInputs plain = FactsGather.gather(stagingInput(healthy), Instant.parse(healthy.now()), LIMITS, BUILTIN);
        assertEquals(0, count(FactsBuilder.build(plain).getAsJsonArray("issues"), "issue.test.local-host"));
    }

    /** A family's own ids are its raisers' rows; only other ids are local rows. */
    @Test
    void localRowsSkipTheFamilyIds() {
        Map<String, AdviceDecision> decided = new LinkedHashMap<>();
        decided.put(ReportHostFrozen.DISK_HIGH, new AdviceDecision(ReportHostFrozen.DISK_HIGH, "", "",
                Map.of("severity", "warning", "summary", "Built-in disk row.")));
        decided.put("issue.test.extra", new AdviceDecision("issue.test.extra", "", "",
                Map.of("severity", "info", "summary", "Said by the rule.")));
        assertEquals(Map.of("issue.test.extra", List.of("Said by the rule.", "info")),
                FactsBuilder.localRows(decided, ReportHostFrozen.IDS));
    }

    // ------------------------------------------------------------------ the panel sentence (D1, D26)

    /** The default panel-down sentence is the rulebook text {@code text.brief.panel_down}, bytes unchanged. */
    @Test
    void panelDownDefaultReadsTheTextId() throws IOException {
        Path repo = RulebookGoldenRecorder.fixturesRoot().getParent().getParent();
        String src = Files.readString(repo.resolve(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/panel/PanelLabels.java"),
                StandardCharsets.UTF_8);
        assertFalse(src.contains("\"Management panel is not running.\""), "the default sentence is still a literal");
        assertTrue(src.contains("\"text.brief.panel_down\""), "the default reads its text id");
        assertEquals("Management panel is not running.", RulebookText.say("text.brief.panel_down",
                RulebookText.values()));
        assertEquals("Management panel is not running.", PanelLabels.panelDownMessage("not-a-panel"));
        assertEquals("Crafty panel process is not running.", PanelLabels.panelDownMessage("crafty"));
    }

    // ------------------------------------------------------------------ the "both" file, live side

    /** The live disk-fill rule as it was before this task. */
    private static final String HEAD_FILL = """
            id: issue.disk.fill-projected
            shows_on: issues
            priority: 90
            applies_to:
              minecraft: [all versions]
              loader: [all loaders]
            when:
              all:
                - fact: disk_projection.verdict
                  equals: filling
                - fact: disk_projection.days_until_full
                  above: 0
                - fact: disk_projection.days_until_full
                  at_most: {limit: limit.disk.fill_warn_days}
                - any:
                    - fact: disk_projection.confidence
                      present: false
                    - fact: disk_projection.confidence
                      not_equals: insufficient
                - fact: disk_projection.summary
                  present: true
            result:
              severity:
                from: disk_projection.severity
                fallback: info
            text:
              title: Disk is filling up
              summary: "{disk_projection.summary}"
            """;

    private RulebookService headBook() throws IOException {
        Path root = temp.resolve("head");
        Path p = root.resolve("rules/issue/disk/fill-projected.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, HEAD_FILL, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.BUILTIN);
        assertEquals(List.of(), r.diagnostics());
        Rule headRule = r.book().rules().get(0);
        Rulebook b = BUILTIN.current();
        List<Rule> rules = new ArrayList<>();
        for (Rule rule : b.rules()) {
            rules.add(rule.id().equals(headRule.id()) ? headRule : rule);
        }
        return new RulebookService(new Rulebook(b.id(), b.version(), rules, b.limits(), b.lists(), b.text(),
                b.factsRead(), b.minWatchtower(), b.maxWatchtower(), b.limitDefs(), b.limitSources(),
                b.listSources(), b.textSources(), b.textArgs(), b.declaredFacts()));
    }

    private static List<String> liveRows(JsonObject cache, RulebookService service) {
        List<String> out = new ArrayList<>();
        for (IssuesLiveRecord r : LiveRuleSupport.raise(cache.deepCopy(), List.of(), service)) {
            if (r.ruleId().equals(ReportHostFrozen.DISK_FILL)) {
                out.add(r.toJson().toString());
            }
        }
        return out;
    }

    /** The live half of {@code issue/disk/fill-projected.yaml} gives the same rows as before it became {@code both}. */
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
        // The stored caches have no projection, so these fire the live branch, both severities, and its no-rows.
        for (String projection : List.of(
                "{\"verdict\":\"filling\",\"days_until_full\":2,\"message\":\"Fills in 2 days.\"}",
                "{\"verdict\":\"filling\",\"days_until_full\":10,\"confidence\":\"low\"}",
                "{\"verdict\":\"filling\",\"days_until_full\":10,\"confidence\":\"insufficient\"}",
                "{\"verdict\":\"filling\",\"days_until_full\":20}",
                "{\"verdict\":\"stable\",\"days_until_full\":2}")) {
            caches.add(JsonParser.parseString("{\"disk_projection\":" + projection + "}").getAsJsonObject());
        }
        int fired = 0;
        Set<String> severities = new TreeSet<>();
        for (JsonObject cache : caches) {
            List<String> want = liveRows(cache, head);
            assertEquals(want, liveRows(cache, BUILTIN), cache.toString());
            fired += want.size();
            for (String w : want) {
                severities.add(JsonParser.parseString(w).getAsJsonObject().get("severity").getAsString());
            }
        }
        assertEquals(2, fired, "two of the extra caches raise the row");
        assertEquals(Set.of("info", "warning"), severities);
    }
}
