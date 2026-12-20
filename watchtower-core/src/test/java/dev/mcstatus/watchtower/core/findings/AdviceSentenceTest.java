package dev.mcstatus.watchtower.core.findings;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.DiskProjectionAnalyzer;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rule;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R15b task 20 (R12 D2, spec 5.8): the disk projection says the sentence its winning rule names with
 * {@code text_id}, else today's sentence. The values stay Java's. Only disk moves (ruling D20): gc, ram, launch and
 * properties pick their sentence by number, not by verdict, and stay on Java.
 */
class AdviceSentenceTest {

    private static final Instant NOW = Instant.parse("2026-07-28T15:00:00Z");

    private static final String STABLE = "Disk free space is stable / not filling at current growth.";
    private static final String FULL = "The disk has no free space left.";

    @AfterEach
    void reset() {
        RulebookText.install(null);
        AdviceRules.install(null);
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    /** One row per hour, {@code hours} back from NOW, free space falling by {@code perHour} each hour. */
    private static List<JsonObject> rows(int hours, double startFree, double perHour) {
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

    private static JsonObject analyze(List<JsonObject> rows, Double free, LimitResolver limits) {
        return DiskProjectionAnalyzer.analyze(rows, free, 50.0, 24, 6, 5.0, null, NOW, limits);
    }

    /** The same bag the analyzer builds for a flat disk with 24 hourly points. */
    private static Facts flatBag() {
        return Facts.builder(FactCatalogue.builtin())
                .put("disk_projection.kept_hours", 25.0)
                .put("disk_projection.min_span_hours", 6.0)
                .put("disk_projection.span_hours", 24.0)
                .put("disk_projection.span_short", false)
                .put("disk_projection.fill_rate_gb_per_day", 0.0)
                .put("disk_projection.free_now_gb", 40.0)
                .build();
    }

    /** Installs one local disk rule above every built-in one (priority 950). */
    private static void installLocal(Path dir, String body) throws Exception {
        Path f = dir.resolve("rules/advice/disk/local.yaml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "id: advice.disk.local\nshows_on: advice\npriority: 950\n"
                + "applies_to: { minecraft: [all versions], loader: [all loaders] }\n" + body, StandardCharsets.UTF_8);
        LoadResult r = RulebookLoader.loadFolder(dir, Source.LOCAL);
        assertEquals(List.of(), r.diagnostics());
        AdviceRules.install(new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(),
                Map.of(), r.book().factsRead())));
    }

    private static String stableRule(String textId) {
        return "when: { fact: disk_projection.fill_rate_gb_per_day, at_most: 0.01 }\n"
                + "result: { verdict: stable, severity: info, data: { family: disk } }\n"
                + "text_id: " + textId + "\n"
                + "text: { title: T, summary: S }\n";
    }

    @Test
    void ruleTextIdPicksSentence(@TempDir Path dir) throws Exception {
        installLocal(dir, stableRule("text.advice.disk.full"));
        AdviceDecision d = AdviceRules.decide("disk", flatBag(), (family, bag) -> AdviceDecision.none(), limits());
        assertEquals("advice.disk.local", d.ruleId(), d.toString());
        assertEquals("text.advice.disk.full", d.textId(), d.toString());

        JsonObject out = analyze(rows(24, 40.0, 0.0), 40.0, limits());
        assertEquals("stable", out.get("verdict").getAsString(), out.toString());
        assertEquals(FULL, out.get("message").getAsString(), out.toString());
    }

    /** Each built-in disk rule names, one per rule, the id the Java says today, so every sentence keeps its bytes. */
    @Test
    void builtinSentencesUnchanged() {
        Map<String, String> want = new LinkedHashMap<>();
        want.put("advice.disk.not-enough-history", "text.advice.disk.not_enough_history");
        want.put("advice.disk.need-span", "text.advice.disk.need_span");
        want.put("advice.disk.full", "text.advice.disk.full");
        want.put("advice.disk.stable", "text.advice.disk.stable");
        want.put("advice.disk.days-until-full", "text.advice.disk.days_until_full");
        Map<String, String> got = new LinkedHashMap<>();
        for (Rule r : RulebookService.builtinBook().rules()) {
            if (r.id().startsWith("advice.disk.")) {
                got.put(r.id(), r.textId());
            }
        }
        assertEquals(new java.util.TreeMap<>(want), new java.util.TreeMap<>(got));

        // The five branches, through the rules, say today's bytes.
        Object[][] cases = {
            {List.of(), 30.0, "Not enough disk history to project fill rate.", "advice.disk.not-enough-history"},
            {rows(3, 36.0, 0.5), 30.0, "Need at least 6h of disk history (have 3.0h).", "advice.disk.need-span"},
            {rows(24, 36.0, 0.5), 0.0, FULL, "advice.disk.full"},
            {rows(24, 40.0, 0.0), 40.0, STABLE, "advice.disk.stable"},
            {rows(24, 36.0, 0.5), 24.0, "≈2 days until full at current growth", "advice.disk.days-until-full"},
        };
        for (Object[] c : cases) {
            @SuppressWarnings("unchecked")
            List<JsonObject> rows = (List<JsonObject>) c[0];
            JsonObject out = analyze(rows, (Double) c[1], limits());
            assertEquals(c[2], out.get("message").getAsString(), String.valueOf(c[3]));
        }
        Facts bag = flatBag();
        AdviceDecision d = AdviceRules.decide("disk", bag, (family, b) -> AdviceDecision.none(), limits());
        assertEquals("advice.disk.stable", d.ruleId(), d.toString());
        assertEquals("text.advice.disk.stable", d.textId(), d.toString());
    }

    @Test
    void unknownTextIdKeepsJavaSentence(@TempDir Path dir) throws Exception {
        installLocal(dir, stableRule("text.advice.disk.no_such_sentence"));
        JsonObject out = analyze(rows(24, 40.0, 0.0), 40.0, limits());
        assertEquals("stable", out.get("verdict").getAsString(), out.toString());
        assertEquals(STABLE, out.get("message").getAsString(), out.toString());
    }

    @Test
    void fallbackHasNoTextId() {
        AdviceFallback named = (family, bag) -> new AdviceDecision(AdviceDecision.FALLBACK_ID, "stable", "", Map.of(),
                "text.advice.disk.full");
        AdviceDecision d = AdviceRules.decide("no-such-family", flatBag(), named, limits());
        assertTrue(d.fromFallback(), d.toString());
        assertEquals("", d.textId(), d.toString());

        AdviceFallback other = (family, bag) -> new AdviceDecision("x", "stable", "", Map.of(), "text.advice.disk.full");
        assertEquals("", AdviceRules.decide("no-such-family", flatBag(), other, limits()).textId());
        assertEquals("", AdviceRules.decideAll(flatBag(), Set.of("no-such-family"), named, limits())
                .get("no-such-family").textId());
        assertEquals("", AdviceDecision.none().textId());
        assertEquals("", AdviceDecision.noRow("issue.x").textId());
    }

    /**
     * D21: the frozen tail, used when no rule gives a usable answer, reads the same limits as the rule path
     * ({@code limit.disk.projection_ok_hours}, {@code limit.disk.stable_fill_gb_day}), not its own numbers.
     */
    @Test
    void frozenTailReadsTheDiskLimits(@TempDir Path dir) throws Exception {
        // A blank verdict is unusable, so the frozen tail answers.
        installLocal(dir, "when: { fact: disk_projection.kept_hours, present: true }\n"
                + "result: { severity: info, verdict: \"\", data: { family: disk } }\n"
                + "text: { title: T, summary: S }\n");
        List<JsonObject> filling = rows(24, 36.0, 0.5);
        assertEquals("ok", analyze(filling, 24.0, limits()).get("confidence").getAsString());
        assertEquals("filling", analyze(filling, 24.0, limits()).get("verdict").getAsString());

        Map<String, Object> lim = new LinkedHashMap<>();
        lim.put("limit.disk.projection_ok_hours", 48.0);
        lim.put("limit.disk.stable_fill_gb_day", 20.0);
        LimitResolver moved = LimitResolver.bookOnly(new Rulebook("t", "1", List.of(), lim, Map.of(), Map.of(),
                Set.of()));
        JsonObject out = analyze(filling, 24.0, moved);
        assertEquals("low", out.get("confidence").getAsString(), out.toString());
        assertEquals("stable", out.get("verdict").getAsString(), out.toString());
        assertEquals(STABLE, out.get("message").getAsString(), out.toString());
    }
}
