package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportPregenFrozen;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueFallback;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.GoldenNormaliser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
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
 * R15b task 9: the report's pregen rows (Distant Horizons stall and high load; Chunky stall, slow rate, high load
 * and chunk errors) come from {@code window: report} rules. On a grid around each limit, each flag both ways and
 * each fact absent, the built-in rules give the same row or no row, and the same severity, as today's Java
 * ({@link ReportPregenFrozen}), and never through the fallback. {@code FactsBuilder} still gives the stored rows,
 * one row per id when two branches of the same id could fire (first wins, ruling D27).
 */
class ReportPregenRulesTest {

    private static final RulebookService BUILTIN = RulebookService.builtin();
    private static final LimitResolver LIMITS = LimitResolver.bookOnly(BUILTIN.current());
    private static final double STALL = LIMITS.value("limit.pregen.chunky_stall_minutes");
    private static final double CPS = LIMITS.value("limit.pregen.chunky_degraded_cps");
    private static final double FAILS = LIMITS.value("limit.pregen.chunk_gen_fail_count");
    private static final double CPU = LIMITS.value("limit.cpu.throttle_pct");
    private static final double LAG = LIMITS.value("limit.tick.lag_throttle_ms");
    private static final ReportPregenFrozen.Limits FROZEN_LIMITS = new ReportPregenFrozen.Limits(
            STALL, CPS, (int) FAILS, CPU, LAG);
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

    private static List<Object> around(double limit, Object... more) {
        List<Object> out = of(limit - 0.01, limit, limit + 0.01);
        out.addAll(List.of(more));
        return out;
    }

    /** One grid: the rule id, and the facts it varies with the values tried for each. */
    private record Grid(String id, Map<String, List<Object>> dims) {
    }

    private static List<Grid> grids() {
        List<Grid> g = new ArrayList<>();
        g.add(new Grid(ReportPregenFrozen.DH_STALL, Map.of(
                ReportPregenFrozen.DH_ACTIVE, flags(),
                ReportPregenFrozen.POST_RESTART_PAUSE, flags(),
                ReportPregenFrozen.DH_PAUSED, flags(),
                ReportPregenFrozen.DH_HOURS_SINCE, around(1.0, 0.0))));
        g.add(new Grid(ReportPregenFrozen.DH_THROTTLE, Map.of(
                ReportPregenFrozen.DH_ACTIVE, flags(),
                ReportPregenFrozen.CPU_PCT, around(CPU),
                ReportPregenFrozen.WORST_LAG, around(LAG, 0.0))));
        g.add(new Grid(ReportPregenFrozen.CHUNKY_STALL, Map.of(
                ReportPregenFrozen.CHUNKY_ACTIVE, flags(),
                ReportPregenFrozen.CHUNKY_HAS_LAST, flags(),
                ReportPregenFrozen.CHUNKY_PAUSED, flags(),
                ReportPregenFrozen.CHUNKY_MINUTES_SINCE, around(STALL, 0.0))));
        g.add(new Grid(ReportPregenFrozen.CHUNKY_DEGRADED, Map.of(
                ReportPregenFrozen.CHUNKY_ACTIVE, flags(),
                ReportPregenFrozen.CHUNKY_HAS_LAST, flags(),
                ReportPregenFrozen.CHUNKY_MINUTES_SINCE, around(STALL),
                ReportPregenFrozen.CHUNKY_RATE, around(CPS, 40.0),
                ReportPregenFrozen.CHUNKY_AVG_RATE, of(0.0, 30.0, -1.0),
                ReportPregenFrozen.CHUNKY_RATE_TO_AVG, around(0.5))));
        g.add(new Grid(ReportPregenFrozen.CHUNKY_THROTTLE, Map.of(
                ReportPregenFrozen.CHUNKY_ACTIVE, flags(),
                ReportPregenFrozen.CHUNKY_HAS_LAST, flags(),
                ReportPregenFrozen.CHUNKY_MINUTES_SINCE, of(STALL, STALL + 0.01),
                ReportPregenFrozen.CPU_PCT, around(CPU),
                ReportPregenFrozen.WORST_LAG, around(LAG),
                // D12: nobody online (0) raises nothing; 1, 2 and unknown (-1) keep today's row.
                ReportPregenFrozen.PLAYERS_ONLINE, of(-1.0, 0.0, 1.0, 2.0))));
        g.add(new Grid(ReportPregenFrozen.CHUNK_ERRORS, Map.of(
                ReportPregenFrozen.CHUNKY_ACTIVE, flags(),
                ReportPregenFrozen.CHUNK_FAIL_COUNT, around(FAILS, 0, 2, 3, 4))));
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
            return ReportPregenFrozen.answer(ruleId, bag, FROZEN_LIMITS);
        }
    }

    @Test
    void matchesFrozenOnGrid() {
        int points = 0;
        Map<String, Integer> rows = new TreeMap<>();
        Map<String, Set<String>> severities = new TreeMap<>();
        for (Grid grid : grids()) {
            String id = grid.id();
            for (Map<String, Object> point : product(grid.dims())) {
                Facts bag = bag(point);
                AdviceDecision got = ReportIssueRules.decideAll(BUILTIN, bag, Set.of(id), new Asked(), LIMITS).get(id);
                AdviceDecision want = ReportPregenFrozen.answer(id, bag, FROZEN_LIMITS);
                assertFalse(got.fromFallback(), id + " at " + point + " came from the fallback: " + got);
                assertEquals(want.severity(), got.severity(), id + " at " + point);
                points++;
                if (!want.severity().isEmpty()) {
                    rows.merge(id, 1, Integer::sum);
                    severities.computeIfAbsent(id, k -> new TreeSet<>()).add(want.severity());
                }
            }
        }
        assertTrue(points > 2500, "grid points " + points);
        assertEquals(ReportPregenFrozen.IDS, rows.keySet(), "every id has rows on the grid: " + rows);
        assertTrue(rows.values().stream().mapToInt(Integer::intValue).sum() < points, "the grid has no-row points");
        // B12: the chunk-error row is a warning now, like every other pregen row.
        for (String id : ReportPregenFrozen.IDS) {
            assertEquals(Set.of("warning"), severities.get(id), id);
        }
    }

    /** Each branch gives a row on its own somewhere on the grid. */
    @Test
    void everyBranchReachedOnGrid() {
        Set<String> reached = new TreeSet<>();
        for (Grid grid : grids()) {
            for (Map<String, Object> point : product(grid.dims())) {
                Facts bag = bag(point);
                if (ReportPregenFrozen.chunkyStallActive(bag, FROZEN_LIMITS)) {
                    reached.add("stall-active");
                }
                if (ReportPregenFrozen.chunkyStallPaused(bag, FROZEN_LIMITS)) {
                    reached.add("stall-paused");
                }
                if (ReportPregenFrozen.chunkyDegradedFloor(bag, FROZEN_LIMITS)) {
                    reached.add("degraded-floor");
                }
                if (ReportPregenFrozen.chunkyDegradedAvg(bag, FROZEN_LIMITS)
                        && !ReportPregenFrozen.chunkyDegradedFloor(bag, FROZEN_LIMITS)) {
                    reached.add("degraded-avg-only");
                }
            }
        }
        assertEquals(Set.of("stall-active", "stall-paused", "degraded-floor", "degraded-avg-only"), reached);
    }

    @Test
    void notFromFallback() {
        Asked asked = new Asked();
        for (Grid grid : grids()) {
            for (Map<String, Object> point : product(grid.dims())) {
                Map<String, AdviceDecision> all = ReportIssueRules.decideAll(BUILTIN, bag(point),
                        ReportPregenFrozen.IDS, asked, LIMITS);
                for (String id : ReportPregenFrozen.IDS) {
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
     * A pregen variant of {@code staging-chunky-pregen-stall}: the DH and Chunky blocks given as JSON (null leaves
     * the block out), the CPU now and the worst tick lag (null leaves the number out).
     */
    private static JsonObject variant(String dh, String chunky, Double cpu, Double lag) throws IOException {
        JsonObject in = stagingInput(stagingCase("staging-chunky-pregen-stall"));
        JsonObject optional = in.getAsJsonObject("optional");
        optional.remove("dh_pregen");
        optional.remove("chunky_pregen");
        if (dh != null) {
            optional.add("dh_pregen", JsonParser.parseString(dh));
        }
        if (chunky != null) {
            optional.add("chunky_pregen", JsonParser.parseString(chunky));
        }
        JsonObject system = in.getAsJsonObject("system");
        system.remove("host_cpu_pct_now");
        if (cpu != null) {
            system.addProperty("host_cpu_pct_now", cpu);
        }
        JsonObject mc = in.getAsJsonObject("minecraft");
        mc.remove("worst_tick_lag_ms");
        if (lag != null) {
            mc.addProperty("worst_tick_lag_ms", lag);
        }
        return in;
    }

    /** The pregen rows the report gives, in order: id, message, severity, historical and evidence. */
    private static List<List<String>> pregenRows(JsonObject staging) throws IOException {
        RulebookGoldenRecorder.GoldenCase c = stagingCase("staging-chunky-pregen-stall");
        JsonArray issues = FactsBuilder.buildFacts(staging, Instant.parse(c.now()), LIMITS).getAsJsonArray("issues");
        List<List<String>> out = new ArrayList<>();
        for (JsonElement el : issues) {
            JsonObject i = el.getAsJsonObject();
            if (i.get("id").getAsString().startsWith("issue.pregen.")) {
                out.add(List.of(i.get("id").getAsString(), i.get("message").getAsString(),
                        i.get("severity").getAsString(), i.get("historical").getAsString(),
                        i.has("evidence") ? i.get("evidence").toString() : "-"));
            }
        }
        return out;
    }

    private static final String LAST = "{\"time\":\"2026-07-28T14:00:00Z\",\"file\":\"logs/latest.log\",\"line\":120,"
            + "\"quote\":\"pregen progress\"";
    private static final String EV = "[{\"file\":\"logs/latest.log\",\"line\":120,\"quote\":\"pregen progress\","
            + "\"time\":\"2026-07-28T14:00:00Z\"}]";

    private static List<String> row(String id, String message, String severity, String evidence) {
        return List.of(id, message, severity, "false", evidence);
    }

    private static List<String> warn(String id, String message, String evidence) {
        return row(id, message, "warning", evidence);
    }

    private static String chunky(String fields, String last) {
        return "{" + fields + (last != null ? ",\"last\":" + last : "") + "}";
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
            assertTrue(seen.containsAll(ReportPregenFrozen.IDS), seen.toString());

            String dhStall = ReportPregenFrozen.DH_STALL;
            String dhThrottle = ReportPregenFrozen.DH_THROTTLE;
            String stall = ReportPregenFrozen.CHUNKY_STALL;
            String degraded = ReportPregenFrozen.CHUNKY_DEGRADED;
            String throttle = ReportPregenFrozen.CHUNKY_THROTTLE;
            String errors = ReportPregenFrozen.CHUNK_ERRORS;

            // Distant Horizons. Quiet for over an hour, with the quote as evidence; without a quote, no evidence.
            assertEquals(List.of(warn(dhStall, "DH pregen last logged 3.5h ago — may be paused or stalled.", EV)),
                    pregenRows(variant("{\"hours_since_last\":3.5,\"pregen_active\":false,\"last\":" + LAST + "}}",
                            null, null, null)));
            assertEquals(List.of(warn(dhStall, "DH pregen last logged 1.0h ago — may be paused or stalled.", "-")),
                    pregenRows(variant("{\"hours_since_last\":1.01,\"last\":{\"time\":\"2026-07-28T14:00:00Z\"}}",
                            null, null, null)));
            // Exactly one hour is not a stall.
            assertEquals(List.of(),
                    pregenRows(variant("{\"hours_since_last\":1.0}", null, null, null)));
            // Paused with no last line: no restart to blame, so a stall at 0.0h.
            assertEquals(List.of(warn(dhStall, "DH pregen last logged 0.0h ago — may be paused or stalled.", "-")),
                    pregenRows(variant("{\"pregen_paused\":true}", null, null, null)));
            // Paused with a last line and a known start: a pause after the restart, no row.
            assertEquals(List.of(),
                    pregenRows(variant("{\"hours_since_last\":3.5,\"pregen_paused\":true,\"last\":" + LAST + "}}",
                            null, null, null)));
            // Running and quiet: no stall row.
            assertEquals(List.of(),
                    pregenRows(variant("{\"hours_since_last\":3.5,\"pregen_active\":true}", null, 10.0, 0.0)));
            // Running under high load: CPU, tick lag, or both, in that order.
            assertEquals(List.of(warn(dhThrottle,
                            "DH pregen active during high load (CPU 98%) — consider throttling.", "-")),
                    pregenRows(variant("{\"pregen_active\":true}", null, 98.0, null)));
            assertEquals(List.of(warn(dhThrottle,
                            "DH pregen active during high load (tick lag 9000ms) — consider throttling.", "-")),
                    pregenRows(variant("{\"pregen_active\":true}", null, null, 9000.0)));
            assertEquals(List.of(warn(dhThrottle,
                            "DH pregen active during high load (CPU 98%, tick lag 9000ms) — consider throttling.", "-")),
                    pregenRows(variant("{\"pregen_active\":true}", null, 98.0, 9000.0)));
            // At the limits exactly: no high load.
            assertEquals(List.of(),
                    pregenRows(variant("{\"pregen_active\":true}", null, CPU, LAG)));

            // Chunky stall, running: quiet past the stall limit. Its slow rate is not checked (the gate).
            assertEquals(List.of(warn(stall, "Chunky pregen has not logged progress for 30 minutes.", EV)),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"hours_since_last\":0.5,\"cps_avg\":30",
                            LAST + ",\"rate\":1}"), 98.0, null)));
            // Chunky stall, stopped and paused: the other sentence. First wins: one row for the id.
            assertEquals(List.of(warn(stall, "Chunky pregen last logged 0.5h ago — may be paused or stalled.", EV)),
                    pregenRows(variant(null, chunky("\"pregen_paused\":true,\"hours_since_last\":0.5",
                            LAST + "}"), null, null)));
            assertEquals(List.of(warn(stall, "Chunky pregen last logged 0.0h ago — may be paused or stalled.", EV)),
                    pregenRows(variant(null, chunky("\"pregen_paused\":true,\"hours_since_last\":0.0",
                            LAST + "}"), null, null)));
            // Stopped with no last line: no stall row.
            assertEquals(List.of(),
                    pregenRows(variant(null, chunky("\"pregen_paused\":true,\"hours_since_last\":2", null),
                            null, null)));
            // Inside the stall limit: not a stall, so the rate is checked instead.
            assertEquals(List.of(warn(degraded, "Chunky rate 1.0 cps is below 5.0 cps floor.", EV)),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"hours_since_last\":0.15",
                            LAST + ",\"rate\":1}"), null, null)));
            // Under the floor and under half the average: the floor sentence (first wins).
            assertEquals(List.of(warn(degraded, "Chunky rate 3.2 cps is below 5.0 cps floor.", EV)),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"hours_since_last\":0.02,\"cps_avg\":30",
                            LAST + ",\"rate\":3.2}"), null, null)));
            // The rate from cps when the line has no rate.
            assertEquals(List.of(warn(degraded, "Chunky rate 3.0 cps is below 5.0 cps floor.", EV)),
                    pregenRows(variant(null, chunky("\"pregen_active\":true", LAST + ",\"cps\":3}"), null, null)));
            // Under half the average only.
            assertEquals(List.of(warn(degraded, "Chunky rate 10.0 cps is below 50% of recent average (30.0 cps).",
                            EV)),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"cps_avg\":30", LAST + ",\"rate\":10}"),
                            null, null)));
            // Half the average exactly, a zero average, the floor exactly, no rate: no slow row.
            assertEquals(List.of(),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"cps_avg\":20", LAST + ",\"rate\":10}"),
                            null, null)));
            assertEquals(List.of(),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"cps_avg\":0", LAST + ",\"rate\":6}"),
                            null, null)));
            assertEquals(List.of(),
                    pregenRows(variant(null, chunky("\"pregen_active\":true", LAST + ",\"rate\":" + CPS + "}"),
                            null, null)));
            assertEquals(List.of(),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"cps_avg\":30", LAST + "}"),
                            null, null)));
            // Slow and under high load: both rows, slow first.
            assertEquals(List.of(warn(degraded, "Chunky rate 2.0 cps is below 5.0 cps floor.", EV),
                            warn(throttle, "Chunky pregen active during high load (CPU 98%, tick lag 9000ms) — consider "
                                    + "pausing.", "-")),
                    pregenRows(variant(null, chunky("\"pregen_active\":true", LAST + ",\"rate\":2}"), 98.0, 9000.0)));
            // Under high load with no last line: no high-load row (the gate).
            assertEquals(List.of(),
                    pregenRows(variant(null, chunky("\"pregen_active\":true", null), 98.0, 9000.0)));
            // Chunk errors: at the limit, warning, after the stall row; under it or stopped, none.
            assertEquals(List.of(warn(stall, "Chunky pregen has not logged progress for 30 minutes.", EV),
                            row(errors, "3 chunk generation failures logged during Chunky pregen.", "warning", "-")),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"hours_since_last\":0.5,"
                            + "\"chunk_gen_failures\":3", LAST + ",\"rate\":40}"), null, null)));
            assertEquals(List.of(),
                    pregenRows(variant(null, chunky("\"pregen_active\":true,\"chunk_gen_failures\":2",
                            LAST + ",\"rate\":40}"), null, null)));
            assertEquals(List.of(),
                    pregenRows(variant(null, chunky("\"chunk_gen_failures\":5", null), null, null)));
            // Both pregens under high load: Distant Horizons first.
            assertEquals(List.of(warn(dhThrottle,
                            "DH pregen active during high load (CPU 98%) — consider throttling.", "-"),
                            warn(throttle, "Chunky pregen active during high load (CPU 98%) — consider pausing.", "-")),
                    pregenRows(variant("{\"pregen_active\":true}",
                            chunky("\"pregen_active\":true", LAST + ",\"rate\":40}"), 98.0, null)));
            // The game is not running: no pregen row at all.
            JsonObject down = variant("{\"hours_since_last\":3.5}",
                    chunky("\"pregen_active\":true,\"hours_since_last\":0.5,\"chunk_gen_failures\":9",
                            LAST + ",\"rate\":1}"), 98.0, 9000.0);
            down.getAsJsonObject("flags").addProperty("java_running", false);
            assertEquals(List.of(), pregenRows(down));
        } finally {
            java.util.TimeZone.setDefault(zone);
            java.util.Locale.setDefault(locale);
        }
    }

    // ------------------------------------------------------------------ the fact list (D34)

    /**
     * Every name in this family's {@link ReportPregenFrozen#FACTS} is put in its bag, every {@code report.*} name
     * the bag holds is listed there and in {@link FactsBuilder#REPORT_FACT_NAMES}, and the family's rules read
     * exactly those facts (ruling D34).
     */
    @Test
    void reportFactNamesAreTheBag() throws Exception {
        List<Facts> bags = new ArrayList<>();
        for (RulebookGoldenRecorder.GoldenCase c : stagingCases()) {
            bags.add(FactsBuilder.pregenReportBag(stagingInput(c)));
        }
        bags.add(FactsBuilder.pregenReportBag(variant("{\"pregen_paused\":true}",
                chunky("\"pregen_active\":true,\"cps_avg\":30", LAST + ",\"rate\":10}"), 98.0, 9000.0)));
        Set<String> put = new TreeSet<>();
        for (Facts bag : bags) {
            for (String name : bag.own()) {
                if (name.startsWith("report.")) {
                    assertTrue(ReportPregenFrozen.FACTS.contains(name), name + " is put but not listed");
                    put.add(name);
                }
            }
        }
        assertEquals(new TreeSet<>(ReportPregenFrozen.FACTS), put, "every listed name is really put");
        assertTrue(FactsBuilder.REPORT_FACT_NAMES.containsAll(put), "the report's fact list names the family's");
        Set<String> read = new TreeSet<>();
        for (Rule r : BUILTIN.current().rules()) {
            if (ReportPregenFrozen.IDS.contains(r.id())) {
                r.factsRead().stream().filter(f -> f.startsWith("report.")).forEach(read::add);
            }
        }
        assertEquals(put, read, "the family's rules read exactly the facts its bag holds");
    }

    /** The bag's numbers are the ones the raisers read: the rate fallback, the minutes and the ratio. */
    @Test
    void bagHoldsTheRaisersNumbers() throws Exception {
        Facts bag = FactsBuilder.pregenReportBag(variant("{\"hours_since_last\":2.5,\"pregen_paused\":true}",
                chunky("\"pregen_active\":true,\"hours_since_last\":0.25,\"cps_avg\":8,\"chunk_gen_failures\":4",
                        LAST + ",\"cps\":2}"), 97.5, null));
        assertEquals(2.5, ((Number) bag.get(ReportPregenFrozen.DH_HOURS_SINCE).orElseThrow()).doubleValue());
        assertEquals(Boolean.TRUE, bag.get(ReportPregenFrozen.DH_PAUSED).orElseThrow());
        assertEquals(Boolean.FALSE, bag.get(ReportPregenFrozen.DH_ACTIVE).orElseThrow());
        assertEquals(Boolean.FALSE, bag.get(ReportPregenFrozen.POST_RESTART_PAUSE).orElseThrow());
        assertEquals(15.0, ((Number) bag.get(ReportPregenFrozen.CHUNKY_MINUTES_SINCE).orElseThrow()).doubleValue());
        assertEquals(2.0, ((Number) bag.get(ReportPregenFrozen.CHUNKY_RATE).orElseThrow()).doubleValue());
        assertEquals(0.25, ((Number) bag.get(ReportPregenFrozen.CHUNKY_RATE_TO_AVG).orElseThrow()).doubleValue());
        assertEquals(4, ((Number) bag.get(ReportPregenFrozen.CHUNK_FAIL_COUNT).orElseThrow()).intValue());
        assertEquals(97.5, ((Number) bag.get(ReportPregenFrozen.CPU_PCT).orElseThrow()).doubleValue());
        assertEquals(0.0, ((Number) bag.get(ReportPregenFrozen.WORST_LAG).orElseThrow()).doubleValue());
        // With a known start and a last line, a pause counts as the restart's.
        Facts restart = FactsBuilder.pregenReportBag(variant("{\"pregen_paused\":true,\"last\":" + LAST + "}}",
                null, null, null));
        assertEquals(Boolean.TRUE, restart.get(ReportPregenFrozen.POST_RESTART_PAUSE).orElseThrow());
        // The game is down: no pregen fact.
        JsonObject down = variant("{\"pregen_active\":true}", chunky("\"pregen_active\":true", null), 50.0, 1.0);
        down.getAsJsonObject("flags").addProperty("java_running", false);
        Facts none = FactsBuilder.pregenReportBag(down);
        for (String f : ReportPregenFrozen.FACTS) {
            if (f.startsWith("report.pregen.")) {
                assertTrue(none.get(f).isEmpty(), f);
            }
        }
    }

    // ------------------------------------------------------------------ local rows

    /** Spec 5.2 call 2: an admin's report rule reading a pregen fact adds one row with its own summary. */
    @Test
    void localPregenRuleAddsItsOwnRow() throws Exception {
        String yaml = """
                id: issue.test.local-pregen
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.pregen.chunky_active, equals: true }
                result: { severity: warning, window: report }
                text: { title: Local pregen row, summary: A pregen row from the admin's own rule. }
                """;
        Path root = temp.resolve("local");
        Path p = root.resolve("rules/issue/test/local-pregen.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        RulebookService service = new RulebookService(RulebookSources.merge(
                BUILTIN.current(), local.book(), Switches.none()));
        RulebookGoldenRecorder.GoldenCase c = stagingCase("staging-chunky-pregen-stall");
        GatheredInputs in = FactsGather.gather(stagingInput(c), Instant.parse(c.now()), LIMITS, service);
        JsonArray issues = FactsBuilder.build(in).getAsJsonArray("issues");
        List<String> ids = new ArrayList<>();
        issues.forEach(i -> ids.add(i.getAsJsonObject().get("id").getAsString()));
        assertEquals(1, ids.stream().filter("issue.test.local-pregen"::equals).count(), issues.toString());
        assertTrue(ids.contains(ReportPregenFrozen.CHUNKY_STALL), issues.toString());
        for (JsonElement i : issues) {
            if (i.getAsJsonObject().get("id").getAsString().equals("issue.test.local-pregen")) {
                assertEquals("A pregen row from the admin's own rule.",
                        i.getAsJsonObject().get("message").getAsString());
            }
        }
    }

    /** A switched-off built-in pregen rule removes its row. */
    @Test
    void switchedOffRuleRemovesItsRow() throws Exception {
        RulebookService off = new RulebookService(RulebookSources.merge(BUILTIN.current(), null,
                new Switches(Map.of(ReportPregenFrozen.CHUNK_ERRORS, false))));
        RulebookGoldenRecorder.GoldenCase c = stagingCase("staging-chunk-gen-during-pregen");
        List<String> on = ids(FactsBuilder.build(FactsGather.gather(stagingInput(c), Instant.parse(c.now()),
                LIMITS, BUILTIN)));
        List<String> without = ids(FactsBuilder.build(FactsGather.gather(stagingInput(c), Instant.parse(c.now()),
                LIMITS, off)));
        assertTrue(on.contains(ReportPregenFrozen.CHUNK_ERRORS), on.toString());
        List<String> expected = new ArrayList<>(on);
        expected.remove(ReportPregenFrozen.CHUNK_ERRORS);
        assertEquals(expected, without);
    }

    private static List<String> ids(JsonObject facts) {
        List<String> out = new ArrayList<>();
        facts.getAsJsonArray("issues").forEach(i -> out.add(i.getAsJsonObject().get("id").getAsString()));
        return out;
    }
}
