package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.LiveRuleSupport;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R12 T9: the disk verdict is decided by {@code advice.disk.*} rules on facts the analyzer publishes. The frozen
 * analyzer ({@code frozenAnalyze}) is the reference every rule answer is compared with.
 */
class DiskRulesTest {

    private static final Instant NOW = Instant.parse("2026-07-28T15:00:00Z");

    @AfterEach
    void reset() {
        RulebookText.install(null);
        AdviceRules.install(null);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static AdviceDecision decide(List<JsonObject> rows, Double free, int minSpan) {
        return DiskProjectionAnalyzer.decision(rows, free, 24, minSpan, 5.0, NOW, limits());
    }

    private static void expect(String ruleId, String verdict, AdviceDecision d) {
        assertEquals(ruleId, d.ruleId(), d.toString());
        assertEquals(verdict, d.verdict(), d.toString());
    }

    /** One row per hour, {@code hours} back from NOW, free space falling by {@code perHour} each hour. */
    static List<JsonObject> rows(int hours, double startFree, double perHour) {
        List<JsonObject> rows = new ArrayList<>();
        for (int h = hours; h >= 0; h--) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", NOW.minusSeconds(h * 3600L).toString());
            row.addProperty("disk_free_gb_avg", startFree - (hours - h) * perHour);
            row.addProperty("disk_use_pct_avg", 50.0);
            rows.add(row);
        }
        return rows;
    }

    private static JsonObject storage(double deltaMb) {
        JsonObject s = new JsonObject();
        s.addProperty("delta_mb_24h", deltaMb);
        return s;
    }

    // ---- the driver hint ------------------------------------------------------------------------

    @Test
    void driverHintFormatsLargeDelta() {
        List<JsonObject> filling = rows(24, 36.0, 0.5);
        JsonObject up = DiskProjectionAnalyzer.analyze(filling, 24.0, 50.0, 24, 6, 5.0, storage(2560), NOW);
        assertEquals("world +2.5 GB in 24h", up.get("driver_hint").getAsString());
        JsonObject down = DiskProjectionAnalyzer.analyze(filling, 24.0, 50.0, 24, 6, 5.0, storage(-2048), NOW);
        assertEquals("world -2.0 GB in 24h", down.get("driver_hint").getAsString());
        JsonObject edge = DiskProjectionAnalyzer.analyze(filling, 24.0, 50.0, 24, 6, 5.0, storage(100), NOW);
        assertEquals("world +0.1 GB in 24h", edge.get("driver_hint").getAsString());
    }

    @Test
    void smallDeltaGivesNoHintAsBefore() {
        JsonObject out = DiskProjectionAnalyzer.analyze(rows(24, 36.0, 0.5), 24.0, 50.0, 24, 6, 5.0,
                storage(99.9), NOW);
        assertFalse(out.has("driver_hint"));
    }

    // ---- one per verdict ------------------------------------------------------------------------

    @Test
    void notEnoughHistoryIsInsufficient() {
        expect("advice.disk.not-enough-history", DiskProjectionAnalyzer.VERDICT_INSUFFICIENT,
                decide(List.of(), 30.0, 6));
        // One hourly point is still not two.
        expect("advice.disk.not-enough-history", DiskProjectionAnalyzer.VERDICT_INSUFFICIENT,
                decide(rows(0, 36.0, 0.5), 30.0, 6));
    }

    @Test
    void shortSpanIsInsufficient() {
        expect("advice.disk.need-span", DiskProjectionAnalyzer.VERDICT_INSUFFICIENT,
                decide(rows(3, 36.0, 0.5), 30.0, 6));
        // Exactly the minimum span is long enough.
        expect("advice.disk.days-until-full", DiskProjectionAnalyzer.VERDICT_FILLING,
                decide(rows(6, 36.0, 0.5), 30.0, 6));
    }

    @Test
    void flatDiskIsStable() {
        expect("advice.disk.stable", DiskProjectionAnalyzer.VERDICT_STABLE, decide(rows(24, 40.0, 0.0), 40.0, 6));
    }

    @Test
    void fallingFreeSpaceIsFilling() {
        AdviceDecision d = decide(rows(24, 36.0, 0.5), 24.0, 6);
        expect("advice.disk.days-until-full", DiskProjectionAnalyzer.VERDICT_FILLING, d);
        assertEquals("days", d.data().get("reason"));
    }

    @Test
    void zeroFreeIsFillingZeroDays() {
        AdviceDecision d = decide(rows(24, 36.0, 0.5), 0.0, 6);
        expect("advice.disk.full", DiskProjectionAnalyzer.VERDICT_FILLING, d);
        JsonObject out = DiskProjectionAnalyzer.analyze(rows(24, 36.0, 0.5), 0.0, 99.0, 24, 6, 5.0, null, NOW);
        assertEquals("filling", out.get("verdict").getAsString());
        assertEquals(0.0, out.get("days_until_full").getAsDouble());
        assertEquals("The disk has no free space left.", out.get("message").getAsString());
        assertFalse(DiskProjectionAnalyzer.shouldRaiseIssue(out, 14), "zero days is the disk-high check's job");
    }

    @Test
    void aFullDiskThatIsNotFillingReadsFull() {
        // RC A6 L463 (maintainer, 12 Nov: "Say full, no new issue"). A full disk that is not shrinking reads full,
        // not stable. It was stable before, because the stable check ran first.
        List<JsonObject> flat = rows(24, 40.0, 0.0);
        expect("advice.disk.full", DiskProjectionAnalyzer.VERDICT_FILLING, decide(flat, 0.0, 6));
        JsonObject out = DiskProjectionAnalyzer.analyze(flat, 0.0, 99.0, 24, 6, 5.0, null, NOW);
        assertEquals("filling", out.get("verdict").getAsString());
        assertEquals(0.0, out.get("days_until_full").getAsDouble());
        assertEquals("The disk has no free space left.", out.get("message").getAsString());
        // The frozen reference agrees with the rules.
        assertEquals(DiskProjectionAnalyzer.frozenAnalyze(flat, 0.0, 99.0, 24, 6, 5.0, null, NOW), out);
        // No new issue: zero days is the disk-high check's job, on both paths.
        assertFalse(DiskProjectionAnalyzer.shouldRaiseIssue(out, 14));
        JsonObject cache = new JsonObject();
        cache.add("disk_projection", out);
        assertFalse(LiveRuleSupport.has(LiveRuleSupport.raise(cache), "issue.disk.fill-projected"));
        // Free space growing back on a full disk is still full.
        expect("advice.disk.full", DiskProjectionAnalyzer.VERDICT_FILLING, decide(rows(24, 0.0, -0.1), 0.0, 6));
        // A flat disk with free space left is still stable.
        expect("advice.disk.stable", DiskProjectionAnalyzer.VERDICT_STABLE, decide(flat, 40.0, 6));
    }

    @Test
    void liveFreeSpaceDecidesFullElseTheLastSample() {
        // No live free reading: the last sample (36 - 12 = 24) is used, so the disk is not full.
        expect("advice.disk.days-until-full", DiskProjectionAnalyzer.VERDICT_FILLING,
                decide(rows(24, 36.0, 0.5), null, 6));
        // Last sample at zero and no live reading: full.
        expect("advice.disk.full", DiskProjectionAnalyzer.VERDICT_FILLING, decide(rows(24, 12.0, 0.5), null, 6));
    }

    // ---- the issue paths do not move ------------------------------------------------------------

    @Test
    void fillIssueStillRaisedAfterMove() {
        JsonObject out = DiskProjectionAnalyzer.analyze(rows(24, 36.0, 0.5), 24.0, 50.0, 24, 6, 5.0, null, NOW);
        assertEquals("filling", out.get("verdict").getAsString());
        assertEquals(2.0, out.get("days_until_full").getAsDouble());
        // The report raiser.
        assertTrue(DiskProjectionAnalyzer.shouldRaiseIssue(out, 14));
        assertFalse(DiskProjectionAnalyzer.shouldRaiseIssue(out, 1));
        // The live rule, fed the projection the way the live cache holds it.
        JsonObject cache = new JsonObject();
        cache.add("disk_projection", out);
        List<IssuesLiveRecord> raised = LiveRuleSupport.raise(cache);
        assertTrue(LiveRuleSupport.has(raised, "issue.disk.fill-projected"), raised.toString());
        assertEquals("warning", LiveRuleSupport.one(raised, "issue.disk.fill-projected").severity());
        // A stable projection raises nothing, on either path.
        JsonObject stable = DiskProjectionAnalyzer.analyze(rows(24, 40.0, 0.0), 40.0, 50.0, 24, 6, 5.0, null, NOW);
        JsonObject stableCache = new JsonObject();
        stableCache.add("disk_projection", stable);
        assertFalse(DiskProjectionAnalyzer.shouldRaiseIssue(stable, 14));
        assertFalse(LiveRuleSupport.has(LiveRuleSupport.raise(stableCache), "issue.disk.fill-projected"));
    }

    private static Path repoFile(String rel) {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path root : new Path[]{cwd, cwd.resolve(".."), cwd.resolve("../..")}) {
            Path p = root.resolve(rel).normalize();
            if (Files.exists(p)) {
                return p;
            }
        }
        throw new IllegalStateException("not found: " + rel);
    }

    @Test
    void rulesDoNotCallShouldRaiseIssue() throws Exception {
        try (Stream<Path> files = Files.list(repoFile("rulebook/rules/advice/disk"))) {
            List<Path> yaml = files.filter(f -> f.toString().endsWith(".yaml")).toList();
            assertEquals(5, yaml.size());
            for (Path f : yaml) {
                String text = Files.readString(f, StandardCharsets.UTF_8);
                assertFalse(text.contains("shouldRaiseIssue") || text.contains("issue."), f.toString());
            }
        }
        String src = Files.readString(repoFile(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/analyze/DiskProjectionAnalyzer.java"),
                StandardCharsets.UTF_8);
        int calls = src.split("shouldRaiseIssue\\(", -1).length - 1;
        assertEquals(1, calls, "only the method's own declaration may name shouldRaiseIssue(");
    }

    // ---- facts ----------------------------------------------------------------------------------

    @Test
    void factNamesAreTheKeysOfTheBag() {
        // The filling path puts every fact in the bag.
        Facts bag = DiskProjectionAnalyzer.diskBag(rows(24, 36.0, 0.5), 24.0, 24, 6, 5.0, NOW);
        Set<String> keys = new TreeSet<>();
        for (String n : FactCatalogue.builtin().names()) {
            if (bag.get(n).isPresent()) {
                keys.add(n);
            }
        }
        assertEquals(new TreeSet<>(DiskProjectionAnalyzer.factNames()), keys);
    }

    @Test
    void factsAreLeftOutWhenTheyCannotBeKnown() {
        Facts empty = DiskProjectionAnalyzer.diskBag(List.of(), 30.0, 24, 6, 5.0, NOW);
        assertEquals(0.0, empty.get("disk_projection.kept_hours").orElseThrow());
        assertEquals(6.0, empty.get("disk_projection.min_span_hours").orElseThrow());
        assertFalse(empty.get("disk_projection.span_hours").isPresent());
        assertFalse(empty.get("disk_projection.fill_rate_gb_per_day").isPresent());
        assertFalse(empty.get("disk_projection.free_now_gb").isPresent());
        Facts shortSpan = DiskProjectionAnalyzer.diskBag(rows(3, 36.0, 0.5), 30.0, 24, 6, 5.0, NOW);
        assertEquals(3.0, (Double) shortSpan.get("disk_projection.span_hours").orElseThrow(), 1e-9);
        assertEquals(true, shortSpan.get("disk_projection.span_short").orElseThrow());
        // Two points give a rate even when the span is short; the span rule ranks above it.
        assertTrue(shortSpan.get("disk_projection.fill_rate_gb_per_day").isPresent());
    }

    // ---- odd answers from a winning rule fall back to the frozen answer -------------------------

    private static void installLocalRule(Path dir, String resultLine) throws Exception {
        Path f = dir.resolve("rules/advice/disk/odd.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.disk.odd\nshows_on: advice\npriority: 950\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n"
                + "when: { fact: disk_projection.kept_hours, present: true }\n"
                + "result: { severity: info" + resultLine + " }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private void oddFallsBack(Path dir, String resultLine, List<JsonObject> rows, Double free) throws Exception {
        installLocalRule(dir, resultLine);
        AdviceDecision d = decide(rows, free, 6);
        assertTrue(d.fromFallback(), d.toString());
        JsonObject now = DiskProjectionAnalyzer.analyze(rows, free, 50.0, 24, 6, 5.0, null, NOW);
        JsonObject frozen = DiskProjectionAnalyzer.frozenAnalyze(rows, free, 50.0, 24, 6, 5.0, null, NOW);
        assertEquals(frozen, now);
    }

    @Test
    void blankVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: \"\"", rows(24, 36.0, 0.5), 24.0);
    }

    @Test
    void unknownVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: bogus", rows(24, 36.0, 0.5), 24.0);
    }

    @Test
    void missingVerdictFromARuleFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, "", rows(24, 36.0, 0.5), 24.0);
    }

    @Test
    void fillingWithoutAReasonFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: filling", rows(24, 36.0, 0.5), 24.0);
    }

    @Test
    void stableWithoutAGrowthRateFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        // There are not two hourly points, so there is no rate to call stable.
        oddFallsBack(dir, ", verdict: stable", List.of(), 30.0);
    }

    @Test
    void insufficientWithAnUnknownReasonFallsBackToTheFrozenAnswer(@TempDir Path dir) throws Exception {
        oddFallsBack(dir, ", verdict: insufficient, data: { reason: nonsense }", rows(24, 36.0, 0.5), 24.0);
    }

    // ---- the rules follow the frozen analyzer ---------------------------------------------------

    @Test
    void rulesFollowTheFrozenAnalyzer() {
        LimitResolver l = limits();
        int[] spans = {0, 1, 3, 5, 6, 7, 12, 24, 30};
        double[] perHour = {-0.5, 0.0, 0.0004, 0.0005, 0.0004166, 0.01, 0.5, 5.0};
        double[] starts = {1.0, 12.0, 36.0, 200.0};
        Double[] frees = {null, 0.0, -1.0, 0.005, 5.0, 24.0, 300.0};
        int[] minSpans = {1, 6, 24};
        int n = 0;
        for (int span : spans) {
            for (double ph : perHour) {
                for (double start : starts) {
                    for (Double free : frees) {
                        for (int minSpan : minSpans) {
                            List<JsonObject> rows = rows(span, start, ph);
                            String where = "span " + span + "/perHour " + ph + "/start " + start + "/free " + free
                                    + "/minSpan " + minSpan;
                            JsonObject frozen = DiskProjectionAnalyzer.frozenAnalyze(rows, free, 50.0, 24, minSpan,
                                    5.0, null, NOW);
                            JsonObject now = DiskProjectionAnalyzer.analyze(rows, free, 50.0, 24, minSpan, 5.0, null,
                                    NOW, l);
                            assertEquals(frozen.toString(), now.toString(), where);
                            assertFalse(DiskProjectionAnalyzer.decision(rows, free, 24, minSpan, 5.0, NOW, l)
                                    .fromFallback(), where);
                            n++;
                        }
                    }
                }
            }
        }
        assertTrue(n > 5000, "grid ran " + n);
    }

    @Test
    void rulesFollowTheFrozenAnalyzerWithAnOutlierHourAndAStorageHint() {
        List<JsonObject> rows = rows(24, 36.0, 0.5);
        rows.get(12).addProperty("disk_free_gb_avg", 1.0);
        for (double mb : new double[]{0, 50, 100, 2560, -3000}) {
            JsonObject frozen = DiskProjectionAnalyzer.frozenAnalyze(rows, 24.0, 50.0, 24, 6, 5.0, storage(mb), NOW);
            JsonObject now = DiskProjectionAnalyzer.analyze(rows, 24.0, 50.0, 24, 6, 5.0, storage(mb), NOW);
            assertEquals(frozen.toString(), now.toString(), "delta " + mb);
        }
    }
}
