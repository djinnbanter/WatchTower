package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.findings.InsightRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiskIoLagAlignTest {

    @TempDir
    Path temp;

    @AfterEach
    void reset() {
        AdviceRules.install(null);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    @Test
    void firesWhenHighMsptAlignsWithWriteAwait() {
        Instant now = Instant.parse("2026-07-16T12:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("mspt_avg", 80.0);
            row.addProperty("disk_write_await_ms_avg", 120.0);
            row.addProperty("disk_write_mb_s_avg", 8.0);
            rows.add(row);
        }
        JsonObject insight = DiskIoLagAlign.evaluate(rows, 50.0, 50.0, limits());
        assertNotNull(insight);
        assertEquals(DiskIoLagAlign.INSIGHT_ID, insight.get("id").getAsString());
    }

    @Test
    void noFireWhenMsptHighButDiskQuiet() {
        Instant now = Instant.parse("2026-07-16T12:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("mspt_avg", 80.0);
            row.addProperty("disk_write_await_ms_avg", 2.0);
            row.addProperty("disk_write_mb_s_avg", 0.1);
            rows.add(row);
        }
        assertNull(DiskIoLagAlign.evaluate(rows, 50.0, 50.0, limits()));
    }

    /** Q3: the card needs a sentence (detail), an Insights link (tab) and its severity place. */
    @Test
    void cardHasDetailTabAndSortedPlace() {
        Instant t0 = Instant.parse("2026-11-09T10:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 125; i++) {
            boolean busy = i < 5;
            boolean slow = i < 25;
            JsonObject row = new JsonObject();
            row.addProperty("ts", t0.plus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", busy ? 3 : 0);
            row.addProperty("mspt_avg", busy ? 60.0 : (slow ? 65.0 : 5.0));
            if (slow) {
                row.addProperty("disk_write_await_ms_avg", 80.0);
            }
            rows.add(row);
        }
        LimitResolver limits = LimitResolver.bookOnly(RulebookService.builtin().current());
        JsonObject out = PerformanceDashboardBuilder.build(
                rows, "7d", 50, 19.5, null, Instant.parse("2026-11-10T12:00:00Z"), limits);
        JsonArray insights = out.getAsJsonArray("insights");
        int diskAt = -1;
        int firstInfoAt = -1;
        for (int i = 0; i < insights.size(); i++) {
            JsonObject card = insights.get(i).getAsJsonObject();
            if (DiskIoLagAlign.INSIGHT_ID.equals(card.get("id").getAsString())) {
                diskAt = i;
            } else if (firstInfoAt < 0 && "info".equals(card.get("severity").getAsString())) {
                firstInfoAt = i;
            }
        }
        assertTrue(diskAt >= 0, "disk card present");
        JsonObject disk = insights.get(diskAt).getAsJsonObject();
        assertTrue(disk.has("detail") && !disk.get("detail").getAsString().isBlank(), "has detail");
        assertTrue(disk.has("tab") && !disk.get("tab").getAsString().isBlank(), "has tab");
        assertTrue(firstInfoAt >= 0, "an info card exists to compare against");
        assertTrue(diskAt < firstInfoAt, "warning card sits before info cards, not appended last");
    }

    // ------------------------------------------------------------------ R14 T11: the rule decides the card

    /** {@code highRows} slow minutes; the first {@code co} of them also show slow disk writes. */
    private static List<JsonObject> rowsWith(int highRows, int co, boolean await, boolean write) {
        Instant t0 = Instant.parse("2026-11-09T10:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < highRows; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", t0.plus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("mspt_avg", 80.0);
            boolean hot = i < co;
            if (await) {
                row.addProperty("disk_write_await_ms_avg", hot ? 120.0 : 2.0);
            }
            if (write) {
                row.addProperty("disk_write_mb_s_avg", hot ? 8.0 : 0.1);
            }
            rows.add(row);
        }
        return rows;
    }

    private RulebookService localBook(String when, String severity) throws IOException {
        Path root = Files.createTempDirectory(temp, "lbook");
        Path p = root.resolve("rules/insight/lag/disk-io.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: insight.lag.disk-io\n"
                + "shows_on: insights\n"
                + "applies_to: { minecraft: [\"all versions\"], loader: [\"all loaders\"] }\n"
                + "priority: 900\n"
                + "when: " + when + "\n"
                + "result: { severity: " + severity + " }\n"
                + "text: { title: T, summary: S }\n", StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("l", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    @Test
    void writeSpeedAloneGivesNoCard() {
        for (int[] g : new int[][] {{12, 12}, {30, 29}}) {
            List<JsonObject> rows = rowsWith(g[0], g[1], false, true);
            assertNull(DiskIoLagAlign.evaluate(rows, 50.0, 50.0, limits()));
        }
    }

    @Test
    void gridOfShippedRuleAgainstFrozen() {
        int[][] grid = {{0, 0}, {4, 4}, {5, 5}, {6, 5}, {12, 5}, {12, 12}, {30, 29}, {3, 3}};
        // B6: write speed alone no longer makes a slow minute, so a write-only history has no card at all.
        boolean[][] kinds = {{true, true}, {true, false}};
        for (boolean[] kind : kinds) {
            for (int[] g : grid) {
                List<JsonObject> rows = rowsWith(g[0], g[1], kind[0], kind[1]);
                DiskIoLagAlign.Counts counts = DiskIoLagAlign.count(rows, 50.0, 50.0);
                AdviceDecision frozen = DiskIoLagAlign.frozen(counts);
                AdviceDecision got = DiskIoLagAlign.decide(counts, limits());
                String label = g[0] + "/" + g[1] + " await=" + kind[0] + " write=" + kind[1];
                JsonObject card = DiskIoLagAlign.evaluate(rows, 50.0, 50.0, limits());
                if (g[1] >= 5) {
                    assertFalse(got.fromFallback(), label + " answered by the fallback, not the rule");
                    assertEquals(frozen.data().get("severity"), got.data().get("severity"), label);
                    assertNotNull(card, label);
                    assertEquals("warning", card.get("severity").getAsString(), label);
                } else {
                    assertTrue(frozen.verdict().isBlank() && frozen.data().isEmpty(), label);
                    assertNull(card, label);
                }
            }
        }
    }

    @Test
    void awaitCutKeepsTodaysConfigRead() {
        List<JsonObject> rows = rowsWith(12, 12, true, false);
        // await readings are 120 ms on hot minutes: a 100 ms cut fires, a 200 ms cut does not.
        assertNotNull(DiskIoLagAlign.evaluate(rows, 50.0, 100.0, limits()));
        assertNull(DiskIoLagAlign.evaluate(rows, 50.0, 200.0, limits()));
        // zero or negative falls back to 50, as before; no clamp.
        assertNotNull(DiskIoLagAlign.evaluate(rows, 50.0, 0.0, limits()));
        assertNotNull(DiskIoLagAlign.evaluate(rows, 50.0, -5.0, limits()));
        List<JsonObject> mild = rowsWith(12, 12, true, false);
        mild.forEach(r -> r.addProperty("disk_write_await_ms_avg", 60.0));
        assertNotNull(DiskIoLagAlign.evaluate(mild, 50.0, 0.0, limits()), "60 ms is over the 50 ms default");
        assertNull(DiskIoLagAlign.evaluate(mild, 50.0, 70.0, limits()));
    }

    @Test
    void diskCardAndRowShareOneDecision() throws Exception {
        List<JsonObject> rows = rowsWith(12, 12, true, true);
        for (String word : List.of("warning", "info", "critical")) {
            AdviceRules.install(localBook("{ fact: insights.disk_io.co_occur_minutes, at_least: 5 }", word));
            JsonObject card = DiskIoLagAlign.evaluate(rows, 50.0, 50.0, limits());
            JsonObject row = DiskIoLagAlign.toCorrelation(card);
            assertEquals(word, card.get("severity").getAsString());
            assertEquals(word, row.get("severity").getAsString());
            assertEquals(card.get("id"), row.get("id"));
        }
        // through the whole dashboard: the card and the row carry the same severity.
        AdviceRules.install(localBook("{ fact: insights.disk_io.co_occur_minutes, at_least: 5 }", "info"));
        JsonObject out = PerformanceDashboardBuilder.build(
                rowsAtNow(), "7d", 50, 19.5, null, Instant.parse("2026-11-10T12:00:00Z"), limits());
        assertEquals("info", findById(out.getAsJsonArray("insights")).get("severity").getAsString());
        assertEquals("info", findById(out.getAsJsonArray("correlations")).get("severity").getAsString());
    }

    private static List<JsonObject> rowsAtNow() {
        Instant t0 = Instant.parse("2026-11-09T10:00:00Z");
        List<JsonObject> rows = new ArrayList<>();
        for (int i = 0; i < 125; i++) {
            boolean slow = i < 25;
            JsonObject row = new JsonObject();
            row.addProperty("ts", t0.plus(i, ChronoUnit.MINUTES).toString());
            row.addProperty("players_max", i < 5 ? 3 : 0);
            row.addProperty("mspt_avg", slow ? 65.0 : 5.0);
            if (slow) {
                row.addProperty("disk_write_await_ms_avg", 80.0);
            }
            rows.add(row);
        }
        return rows;
    }

    private static JsonObject findById(JsonArray arr) {
        for (int i = 0; i < arr.size(); i++) {
            JsonObject o = arr.get(i).getAsJsonObject();
            if (DiskIoLagAlign.INSIGHT_ID.equals(o.get("id").getAsString())) {
                return o;
            }
        }
        throw new AssertionError("no disk card");
    }

    private Map<String, AdviceDecision> withSeverityWord(DiskIoLagAlign.Counts counts, String word) throws IOException {
        AdviceRules.install(localBook("{ fact: insights.disk_io.co_occur_minutes, at_least: 5 }",
                "{ from: insights.generated_at, fallback: info }"));
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        DiskIoLagAlign.putFacts(b, counts);
        b.put("insights.generated_at", word);
        return InsightRules.decideAll(b.build(), java.util.Set.of(DiskIoLagAlign.INSIGHT_ID),
                (id, f) -> DiskIoLagAlign.frozen(counts), limits());
    }

    @Test
    void oddBlankAndBadSeverityOnFiringInput() throws Exception {
        DiskIoLagAlign.Counts counts = DiskIoLagAlign.count(rowsWith(12, 12, true, true), 50.0, 50.0);
        // a word that is not a severity takes the rule's own fallback word, from the rule.
        for (String word : new String[] {"warn", "", " ", "bogus", "none", "7"}) {
            AdviceDecision got = withSeverityWord(counts, word).get(DiskIoLagAlign.INSIGHT_ID);
            assertFalse(got.fromFallback(), "word '" + word + "'");
            assertEquals("info", DiskIoLagAlign.card(counts, got).get("severity").getAsString(), "word '" + word + "'");
        }
        // a schema word in the wrong case keeps the frozen answer.
        for (String word : new String[] {"Critical", "WARNING"}) {
            AdviceDecision got = withSeverityWord(counts, word).get(DiskIoLagAlign.INSIGHT_ID);
            assertTrue(got.fromFallback(), "word '" + word + "'");
            assertEquals("warning", DiskIoLagAlign.card(counts, got).get("severity").getAsString(), "word '" + word + "'");
        }
        // a good word reaches the card.
        AdviceDecision crit = withSeverityWord(counts, "critical").get(DiskIoLagAlign.INSIGHT_ID);
        assertFalse(crit.fromFallback());
        assertEquals("critical", DiskIoLagAlign.card(counts, crit).get("severity").getAsString());
    }

    @Test
    void factNamesAreTheKeysOfTheBag() {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        DiskIoLagAlign.putFacts(b, DiskIoLagAlign.count(rowsWith(12, 7, true, true), 50.0, 50.0));
        assertEquals(DiskIoLagAlign.factNames(), b.build().own());
        for (String name : DiskIoLagAlign.factNames()) {
            assertTrue(FactCatalogue.builtin().get(name).isPresent(), name);
            assertFalse(FactCatalogue.builtin().get(name).orElseThrow().planned(), name);
        }
    }
}
