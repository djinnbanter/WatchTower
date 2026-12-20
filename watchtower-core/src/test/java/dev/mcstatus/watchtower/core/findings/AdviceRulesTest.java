package dev.mcstatus.watchtower.core.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AdviceRulesTest {

    @TempDir
    Path temp;

    @AfterEach
    void clear() {
        AdviceRules.install(null);
        RulebookText.install(null);
    }

    private static String rule(String id, int priority, String verdict) {
        return "id: " + id + "\n"
                + "shows_on: advice\n"
                + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
                + "priority: " + priority + "\n"
                + "when: { fact: safe_restart.verdict, equals: go }\n"
                + "result: { verdict: " + verdict + ", severity: info, data: { action: act_" + verdict + " } }\n"
                + "text: { title: T, summary: S }\n";
    }

    private RulebookService book(Source source, String... idPriorityVerdict) throws IOException {
        Path root = Files.createTempDirectory(temp, "book");
        for (int i = 0; i < idPriorityVerdict.length; i += 3) {
            String id = idPriorityVerdict[i];
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, rule(id, Integer.parseInt(idPriorityVerdict[i + 1]), idPriorityVerdict[i + 2]),
                    StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, source);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    private static Facts bag() {
        return Facts.builder(FactCatalogue.builtin()).put("safe_restart.verdict", "go")
                .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
    }

    private static final AdviceFallback TODAYS_ANSWER =
            (family, facts) -> new AdviceDecision(AdviceDecision.FALLBACK_ID, "java_verdict", "java_action", Map.of());

    @Test
    void winnerIsHighestPriority() throws Exception {
        RulebookService s = book(Source.LOCAL,
                "advice.gc.low", "10", "low",
                "advice.gc.high", "90", "high",
                "advice.gc.mid", "50", "mid",
                "advice.ram.other", "99", "ram_only");
        AdviceDecision d = AdviceRules.decide(s, null, "gc", bag(), TODAYS_ANSWER, AdviceRules.REAL_PASS);
        assertEquals("advice.gc.high", d.ruleId());
        assertEquals("high", d.verdict());
        assertEquals("act_high", d.action());
        assertFalse(d.fromFallback());
        assertEquals("advice.ram.other",
                AdviceRules.decide(s, null, "ram", bag(), TODAYS_ANSWER, AdviceRules.REAL_PASS).ruleId());
    }

    @Test
    void noTwoAdviceRulesTieInAFamily() throws Exception {
        assertEquals(List.of(), AdviceRules.ties(RulebookService.builtinBook()),
                "two built-in advice rules share a family and a priority");
        RulebookService tied = book(Source.LOCAL,
                "advice.gc.a", "50", "a",
                "advice.gc.b", "50", "b",
                "advice.ram.a", "50", "a");
        List<String> ties = AdviceRules.ties(tied.current());
        assertEquals(1, ties.size(), ties.toString());
        assertTrue(ties.get(0).contains("advice.gc.a") && ties.get(0).contains("advice.gc.b"), ties.get(0));
    }

    @Test
    void brokenLocalBookFallsBackToBuiltin() throws Exception {
        RulebookService local = book(Source.LOCAL, "advice.gc.local", "90", "local");
        RulebookService builtin = book(Source.BUILTIN, "advice.gc.builtin", "10", "builtin");
        AdviceRules.Pass breaksOnLocal = (svc, facts) -> {
            if (svc == local) {
                throw new IllegalStateException("broken local book");
            }
            return AdviceRules.REAL_PASS.run(svc, facts);
        };
        AdviceDecision d = AdviceRules.decide(local, builtin, "gc", bag(), TODAYS_ANSWER, breaksOnLocal);
        assertEquals("advice.gc.builtin", d.ruleId());
        // Both books broken: today's answer, never an empty verdict.
        AdviceRules.Pass breaksOnAll = (svc, facts) -> {
            throw new IllegalStateException("broken");
        };
        AdviceDecision f = AdviceRules.decide(local, builtin, "gc", bag(), TODAYS_ANSWER, breaksOnAll);
        assertTrue(f.fromFallback());
        assertEquals("java_verdict", f.verdict());
        assertEquals("java_action", f.action());
        // A local book with no winner for the family also lets the built-in book answer.
        RulebookService otherFamily = book(Source.LOCAL, "advice.ram.local", "90", "ram_local");
        assertEquals("advice.gc.builtin",
                AdviceRules.decide(otherFamily, builtin, "gc", bag(), TODAYS_ANSWER, AdviceRules.REAL_PASS).ruleId());
    }

    @Test
    void noBookStillAnswers() throws Exception {
        // Nothing installed: the shipped built-in book answers a family it has rules for (the GC verdict),
        // with no fallback needed.
        Facts gcBag = Facts.builder(FactCatalogue.builtin()).put("jvm.heap_after_gc_pct", 95.0)
                .put("gc.sustained_heap_pressure", false).put("gc.tick_lag", false)
                .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
        AdviceDecision shipped = AdviceRules.decide("gc.verdict", gcBag, null);
        assertFalse(shipped.fromFallback());
        assertEquals("advice.gc.heap-bound", shipped.ruleId());
        // A family the shipped book has no rule for: the fallback answers.
        AdviceDecision d = AdviceRules.decide("no-such-family", bag(), TODAYS_ANSWER);
        assertTrue(d.fromFallback());
        assertEquals("java_verdict", d.verdict());
        // No fallback given either: a decision object still comes back, with no verdict, and nothing throws.
        AdviceDecision none = AdviceRules.decide("no-such-family", bag(), null);
        assertNotNull(none);
        assertTrue(none.fromFallback());
        assertEquals("", none.verdict());
        // A fallback that itself fails does not throw.
        AdviceDecision boom = AdviceRules.decide("gc", bag(), (family, facts) -> {
            throw new IllegalStateException("fallback broke");
        });
        assertNotNull(boom);
        // No facts at all.
        assertNotNull(AdviceRules.decide("gc", null, TODAYS_ANSWER));
    }

    @Test
    void installedServiceAnswersTheStaticEntry() throws Exception {
        RulebookService live = book(Source.LOCAL, "advice.disk.live", "40", "live");
        AdviceRules.install(live);
        assertEquals("advice.disk.live", AdviceRules.decide("disk", bag(), TODAYS_ANSWER).ruleId());
        AdviceRules.install(null);
        assertTrue(AdviceRules.decide("disk", bag(), TODAYS_ANSWER).fromFallback());
    }

    @Test
    void markLiveInstallsAndUnmarkLiveClears() throws Exception {
        RulebookService a = book(Source.LOCAL, "advice.disk.from-a", "40", "a");
        RulebookService b = book(Source.LOCAL, "advice.disk.from-b", "40", "b");
        a.markLive();
        assertEquals("advice.disk.from-a", AdviceRules.decide("disk", bag(), TODAYS_ANSWER).ruleId());
        a.unmarkLive();
        assertTrue(AdviceRules.decide("disk", bag(), TODAYS_ANSWER).fromFallback());
        // A newer service goes live, then the older one lets go late: the newer one stays.
        a.markLive();
        b.markLive();
        a.unmarkLive();
        assertEquals("advice.disk.from-b", AdviceRules.decide("disk", bag(), TODAYS_ANSWER).ruleId());
        b.unmarkLive();
        assertTrue(AdviceRules.decide("disk", bag(), TODAYS_ANSWER).fromFallback());
    }

    @Test
    void findingFamilyReadsTheIdGroup() {
        assertEquals("gc", AdviceRules.familyOfId("advice.gc.heap-bound"));
        assertEquals("properties", AdviceRules.familyOfId("advice.properties.missing"));
        Finding f = new Finding("advice.gc.x", "advice", 1, Map.of("verdict", "v", "data", Map.of("family", "gc.action")),
                null, Map.of(), Source.BUILTIN, "1", Map.of());
        assertEquals("gc.action", AdviceRules.familyOf(f));
    }

    // ---- decideAll (R13 D1, D4) ----

    private static String familyRule(String id, int priority, String verdict, String family, String severity) {
        return "id: " + id + "\n"
                + "shows_on: advice\n"
                + "applies_to: { minecraft: [\"1.21.x\"], loader: [\"all loaders\"] }\n"
                + "priority: " + priority + "\n"
                + "when: { fact: safe_restart.verdict, equals: go }\n"
                + "result: { verdict: " + verdict + ", severity: " + severity + ", data: { family: " + family + " } }\n"
                + "text: { title: T, summary: S }\n";
    }

    private RulebookService familyBook(Source source, String... idPriorityVerdictFamily) throws IOException {
        Path root = Files.createTempDirectory(temp, "fbook");
        for (int i = 0; i < idPriorityVerdictFamily.length; i += 4) {
            String id = idPriorityVerdictFamily[i];
            Path p = root.resolve("rules").resolve(id.replace('.', '/') + ".yaml");
            Files.createDirectories(p.getParent());
            Files.writeString(p, familyRule(id, Integer.parseInt(idPriorityVerdictFamily[i + 1]),
                    idPriorityVerdictFamily[i + 2], idPriorityVerdictFamily[i + 3], "info"), StandardCharsets.UTF_8);
        }
        LoadResult r = RulebookLoader.loadFolder(root, source);
        assertEquals(List.of(), r.diagnostics());
        return new RulebookService(new Rulebook("b", "1", r.book().rules(), Map.of(), Map.of(), Map.of(),
                r.book().factsRead()));
    }

    private static final AdviceFallback PER_FAMILY = (family, facts) ->
            new AdviceDecision(AdviceDecision.FALLBACK_ID, "java_" + family, "", Map.of());

    @Test
    void oneRuleRunPerDecideAll() throws Exception {
        RulebookService local = familyBook(Source.LOCAL,
                "advice.restart.a", "50", "va", "restart.backup",
                "advice.restart.b", "50", "vb", "restart.pregen",
                "advice.restart.c", "50", "vc", "restart.players");
        RulebookService builtin = familyBook(Source.BUILTIN, "advice.restart.d", "10", "vd", "restart.backup");
        java.util.concurrent.atomic.AtomicInteger passes = new java.util.concurrent.atomic.AtomicInteger();
        AdviceRules.Pass counting = (svc, facts) -> {
            passes.incrementAndGet();
            return AdviceRules.REAL_PASS.run(svc, facts);
        };
        Map<String, AdviceDecision> all = AdviceRules.decideAll(local, builtin,
                new java.util.LinkedHashSet<>(List.of("restart.backup", "restart.pregen", "restart.players")),
                bag(), PER_FAMILY, counting);
        assertEquals(1, passes.get(), "three families asked, local answered all: one rule pass");
        assertEquals("advice.restart.a", all.get("restart.backup").ruleId());
        assertEquals("advice.restart.b", all.get("restart.pregen").ruleId());
        assertEquals("advice.restart.c", all.get("restart.players").ruleId());
        // Nothing installed: the built-in book is the only pass, still one.
        passes.set(0);
        AdviceRules.decideAll(null, builtin, java.util.Set.of("restart.backup", "restart.pregen"), bag(),
                PER_FAMILY, counting);
        assertEquals(1, passes.get(), "local book absent: one pass over the built-in book");
        // Local misses a family: one more pass at most, never one per family.
        passes.set(0);
        AdviceRules.decideAll(local, builtin,
                java.util.Set.of("restart.backup", "restart.pregen", "restart.players", "restart.disk",
                        "restart.crash", "restart.health"), bag(), PER_FAMILY, counting);
        assertEquals(2, passes.get(), "six families asked: one local pass and one built-in pass");
    }

    @Test
    void familyWithoutWinnerGetsItsFallback() throws Exception {
        RulebookService local = familyBook(Source.LOCAL, "advice.restart.a", "50", "va", "restart.backup");
        RulebookService builtin = familyBook(Source.BUILTIN, "advice.restart.z", "10", "vz", "restart.other");
        Map<String, AdviceDecision> all = AdviceRules.decideAll(local, builtin,
                new java.util.LinkedHashSet<>(List.of("restart.backup", "restart.disk", "spark.tick.health")),
                bag(), PER_FAMILY, AdviceRules.REAL_PASS);
        assertEquals(List.of("restart.backup", "restart.disk", "spark.tick.health"), List.copyOf(all.keySet()));
        assertEquals("advice.restart.a", all.get("restart.backup").ruleId());
        for (String family : List.of("restart.disk", "spark.tick.health")) {
            AdviceDecision d = all.get(family);
            assertNotNull(d, family);
            assertTrue(d.fromFallback(), family + " has no rule, so its own fallback answers");
            assertEquals("java_" + family, d.verdict(), family);
        }
        // No fallback, no bag, no families: an answer for every family asked, never null, never a throw.
        Map<String, AdviceDecision> bare = AdviceRules.decideAll(local, builtin, java.util.Set.of("restart.disk"),
                bag(), null, AdviceRules.REAL_PASS);
        assertTrue(bare.get("restart.disk").fromFallback());
        assertEquals("", bare.get("restart.disk").verdict());
        Map<String, AdviceDecision> noBag = AdviceRules.decideAll(local, builtin,
                java.util.Set.of("restart.backup"), null, PER_FAMILY, AdviceRules.REAL_PASS);
        assertEquals("java_restart.backup", noBag.get("restart.backup").verdict());
        assertEquals(Map.of(), AdviceRules.decideAll(local, builtin, null, bag(), PER_FAMILY, AdviceRules.REAL_PASS));
    }

    @Test
    void ruleWithoutDataFamilyNeverTakesPart() throws Exception {
        RulebookService local = book(Source.LOCAL, "advice.restart.nofamily", "99", "loud");
        Map<String, AdviceDecision> all = AdviceRules.decideAll(local, local,
                java.util.Set.of("restart", "restart.backup"), bag(), PER_FAMILY, AdviceRules.REAL_PASS);
        assertTrue(all.get("restart").fromFallback(), "family restart: a rule with no data.family must not answer it");
        assertTrue(all.get("restart.backup").fromFallback(), "family restart.backup: no data.family, no answer");
    }

    @Test
    void brokenLocalBookFallsBackToBuiltinForEveryFamily() throws Exception {
        RulebookService local = familyBook(Source.LOCAL,
                "advice.restart.l1", "90", "l1", "restart.backup",
                "advice.restart.l2", "90", "l2", "restart.disk");
        RulebookService builtin = familyBook(Source.BUILTIN,
                "advice.restart.b1", "10", "b1", "restart.backup",
                "advice.restart.b2", "10", "b2", "restart.disk",
                "advice.restart.b3", "10", "b3", "restart.crash");
        AdviceRules.Pass breaksOnLocal = (svc, facts) -> {
            if (svc == local) {
                throw new IllegalStateException("broken local book");
            }
            return AdviceRules.REAL_PASS.run(svc, facts);
        };
        java.util.Set<String> families = new java.util.LinkedHashSet<>(
                List.of("restart.backup", "restart.disk", "restart.crash", "restart.health"));
        Map<String, AdviceDecision> all = AdviceRules.decideAll(local, builtin, families, bag(), PER_FAMILY,
                breaksOnLocal);
        assertEquals("advice.restart.b1", all.get("restart.backup").ruleId(), "family restart.backup");
        assertEquals("advice.restart.b2", all.get("restart.disk").ruleId(), "family restart.disk");
        assertEquals("advice.restart.b3", all.get("restart.crash").ruleId(), "family restart.crash");
        assertTrue(all.get("restart.health").fromFallback(), "family restart.health: neither book has a rule");
        // Both books broken: every family gets its own frozen answer.
        AdviceRules.Pass breaksOnAll = (svc, facts) -> {
            throw new IllegalStateException("broken");
        };
        Map<String, AdviceDecision> frozen = AdviceRules.decideAll(local, builtin, families, bag(), PER_FAMILY,
                breaksOnAll);
        for (String family : families) {
            assertTrue(frozen.get(family).fromFallback(), "family " + family);
            assertEquals("java_" + family, frozen.get(family).verdict(), "family " + family);
        }
    }

    @Test
    void warningIsWrittenAsWarn() {
        java.util.Set<String> families = new java.util.LinkedHashSet<>(
                List.of("spark.crit", "spark.warn", "spark.info", "spark.odd"));
        AdviceRules.Pass fake = (svc, facts) -> List.of(
                sparkFinding("spark.crit", "critical"),
                sparkFinding("spark.warn", "warning"),
                sparkFinding("spark.info", "info"),
                sparkFinding("spark.odd", "warn"));
        RulebookService any = new RulebookService(RulebookService.builtinBook());
        Map<String, AdviceDecision> all = AdviceRules.decideAll(any, any, families, bag(), PER_FAMILY, fake);
        assertEquals("critical", all.get("spark.crit").data().get("severity"), "family spark.crit");
        assertEquals("warn", all.get("spark.warn").data().get("severity"),
                "family spark.warn: schema warning is written warn");
        assertEquals("info", all.get("spark.info").data().get("severity"), "family spark.info");
        // A word that is not a schema severity is not trusted: the frozen answer stands.
        assertTrue(all.get("spark.odd").fromFallback(), "family spark.odd: severity 'warn' is not a schema word");
        assertEquals("java_spark.odd", all.get("spark.odd").verdict());
        assertEquals("warn", AdviceRules.adviceSeverity("warning"));
        assertEquals(null, AdviceRules.adviceSeverity("blocker"));
    }

    private static Finding rankedFinding(String id, int priority, String family, String severity) {
        return new Finding(id, "advice", priority,
                Map.of("verdict", "v_" + id, "severity", severity, "data", Map.of("family", family)), null, Map.of(),
                Source.BUILTIN, "1", Map.of());
    }

    @Test
    void badSeverityOnTheWinnerMakesTheFamilyFallBack() {
        RulebookService local = new RulebookService(RulebookService.builtinBook());
        RulebookService builtin = new RulebookService(RulebookService.builtinBook());
        AdviceRules.Pass fake = (svc, facts) -> List.of(
                rankedFinding("spark.top.bad", 90, "spark.fam", "blocker"),
                rankedFinding("spark.low.good", 10, "spark.fam", "info"));
        Map<String, AdviceDecision> all = AdviceRules.decideAll(local, builtin,
                java.util.Set.of("spark.fam"), bag(), PER_FAMILY, fake);
        assertTrue(all.get("spark.fam").fromFallback(),
                "family spark.fam: top rule has a bad severity, the lower valid rule must not win");
        assertEquals("java_spark.fam", all.get("spark.fam").verdict());
        // As decide: an installed winner is final, the built-in book does not get a second go.
        AdviceRules.Pass perBook = (svc, facts) -> svc == local
                ? List.of(rankedFinding("spark.top.bad", 90, "spark.fam", "blocker"))
                : List.of(rankedFinding("spark.low.good", 10, "spark.fam", "info"));
        RulebookService other = new RulebookService(RulebookService.builtinBook());
        Map<String, AdviceDecision> two = AdviceRules.decideAll(local, other,
                java.util.Set.of("spark.fam"), bag(), PER_FAMILY, perBook);
        assertTrue(two.get("spark.fam").fromFallback(), "family spark.fam: odd installed winner does not fall to builtin");
    }

    @Test
    void blankAndNullFamiliesGetTheirFallback() {
        RulebookService any = new RulebookService(RulebookService.builtinBook());
        java.util.Set<String> asked = new java.util.LinkedHashSet<>();
        asked.add(null);
        asked.add("");
        asked.add("   ");
        Map<String, AdviceDecision> all = AdviceRules.decideAll(any, any, asked, bag(), PER_FAMILY,
                (svc, facts) -> List.of(rankedFinding("spark.x.y", 50, "spark.fam", "info")));
        assertEquals(3, all.size());
        for (String family : asked) {
            AdviceDecision d = AdviceRules.decide(family, bag(), PER_FAMILY);
            assertNotNull(all.get(family), "family '" + family + "'");
            assertTrue(all.get(family).fromFallback(), "family '" + family + "'");
            assertEquals(d.verdict(), all.get(family).verdict(), "family '" + family + "' matches decide");
        }
    }

    @Test
    void askedFamilyIsTrimmedBeforeMatching() {
        RulebookService any = new RulebookService(RulebookService.builtinBook());
        Map<String, AdviceDecision> all = AdviceRules.decideAll(any, any, java.util.Set.of(" spark.fam "), bag(),
                PER_FAMILY, (svc, facts) -> List.of(rankedFinding("spark.x.y", 50, "spark.fam", "info")));
        assertEquals("spark.x.y", all.get(" spark.fam ").ruleId(), "family ' spark.fam ' matches the trimmed rule family");
    }

    @Test
    void installedAnswersOneFamilyAndBuiltinAnotherBothHealthy() throws Exception {
        RulebookService local = familyBook(Source.LOCAL, "advice.restart.a", "50", "va", "restart.backup");
        RulebookService builtin = familyBook(Source.BUILTIN,
                "advice.restart.b", "10", "vb", "restart.disk",
                "advice.restart.c", "10", "vc", "restart.backup");
        Map<String, AdviceDecision> all = AdviceRules.decideAll(local, builtin,
                new java.util.LinkedHashSet<>(List.of("restart.backup", "restart.disk", "restart.crash")),
                bag(), PER_FAMILY, AdviceRules.REAL_PASS);
        assertEquals("advice.restart.a", all.get("restart.backup").ruleId(), "family restart.backup: installed wins");
        assertEquals("advice.restart.b", all.get("restart.disk").ruleId(), "family restart.disk: builtin answers");
        assertTrue(all.get("restart.crash").fromFallback(), "family restart.crash: neither book");
    }

    /**
     * R14 T3: the collect shared with the insight seam must not move an advice answer. On the grids of the
     * tests above, every family's answer from {@code decideAll} equals the answer of the one-family
     * {@code decide} (rule id, verdict, action and data), except that {@code decideAll} also writes the advice
     * severity word into the data.
     */
    @Test
    void generalisedCollectGivesTheSameAdviceAnswers() throws Exception {
        RulebookService local = familyBook(Source.LOCAL,
                "advice.restart.a", "50", "va", "restart.backup",
                "advice.restart.b", "70", "vb", "restart.backup",
                "advice.restart.c", "50", "vc", "restart.pregen");
        RulebookService builtin = familyBook(Source.BUILTIN,
                "advice.restart.d", "10", "vd", "restart.disk",
                "advice.restart.e", "10", "ve", "restart.backup");
        java.util.Set<String> families = new java.util.LinkedHashSet<>(
                List.of("restart.backup", "restart.pregen", "restart.disk", "restart.crash"));
        Map<String, AdviceDecision> all = AdviceRules.decideAll(local, builtin, families, bag(), PER_FAMILY,
                AdviceRules.REAL_PASS);
        assertEquals("advice.restart.b", all.get("restart.backup").ruleId());
        assertEquals("advice.restart.c", all.get("restart.pregen").ruleId());
        assertEquals("advice.restart.d", all.get("restart.disk").ruleId());
        assertTrue(all.get("restart.crash").fromFallback());
        for (String family : families) {
            AdviceDecision one = AdviceRules.decide(local, builtin, family, bag(), PER_FAMILY, AdviceRules.REAL_PASS);
            AdviceDecision many = all.get(family);
            assertEquals(one.ruleId(), many.ruleId(), "family " + family);
            assertEquals(one.verdict(), many.verdict(), "family " + family);
            assertEquals(one.action(), many.action(), "family " + family);
            Map<String, Object> manyData = new java.util.LinkedHashMap<>(many.data());
            if (!many.fromFallback()) {
                assertEquals("info", manyData.remove("severity"), "family " + family);
            }
            assertEquals(one.data(), manyData, "family " + family);
        }
    }

    /**
     * Guard for the report seam (R15b spec 5.2): for advice, a rule that ran and did not fire still leaves its
     * family to the next book and then to the fallback. Only the report kind reads "ran" as an answer.
     */
    @Test
    void unfiredFamilyStillFallsBack() throws Exception {
        RulebookService local = familyBook(Source.LOCAL, "advice.restart.a", "50", "va", "restart.backup");
        RulebookService builtin = familyBook(Source.BUILTIN, "advice.restart.b", "10", "vb", "restart.backup");
        Facts wait = Facts.builder(FactCatalogue.builtin()).put("safe_restart.verdict", "wait")
                .scope(new ServerScope("1.21.1", "neoforge", "21.1.233", "2.0.0")).build();
        AdviceRules.PassRecord seen = AdviceRules.passWith(null).observe(local, wait);
        assertTrue(seen.ran().contains("advice.restart.a"), "the local rule ran: " + seen.ran());
        assertEquals(List.of(), seen.findings());
        Map<String, AdviceDecision> all = AdviceRules.decideAll(local, builtin, java.util.Set.of("restart.backup"),
                wait, PER_FAMILY, AdviceRules.passWith(null));
        AdviceDecision d = all.get("restart.backup");
        assertTrue(d.fromFallback(), "a rule that ran and did not fire is no answer for advice: " + d);
        assertEquals("java_restart.backup", d.verdict());
    }

    private static Finding sparkFinding(String family, String severity) {
        return new Finding("spark." + family, "advice", 50,
                Map.of("verdict", "", "severity", severity, "data", Map.of("family", family)), null, Map.of(),
                Source.BUILTIN, "1", Map.of());
    }
}
