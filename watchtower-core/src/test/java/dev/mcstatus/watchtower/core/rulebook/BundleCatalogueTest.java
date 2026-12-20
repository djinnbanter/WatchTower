package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

/** One catalogue: the facts a rule may read come from the loaded book, and the resource backs only the built-in book. */
class BundleCatalogueTest {

    private static final String FACT = "system.disk_use_pct";
    private static final String RULE_ID = "issue.cat.watchdog-slow";
    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), 262_144);

    private static String rule() {
        return rule(FACT);
    }

    private static String rule(String fact) {
        return """
                id: %s
                shows_on: issues
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: %s, above: 1 }
                result: { severity: warning }
                text: { title: Slow, summary: Slow }
                """.formatted(RULE_ID, fact);
    }

    private static byte[] gunzip(byte[] gz) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            return in.readAllBytes();
        }
    }

    private static byte[] gzip(String s) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bo)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
        return bo.toByteArray();
    }

    /** An official bundle whose own facts[] marks {@link #FACT} as planned, which the resource does not. */
    private static byte[] officialBundleMarkingFactPlanned() throws IOException {
        return officialBundleSettingPlanned(FACT, true);
    }

    /** An official bundle whose rule reads {@code fact} and whose own facts[] says {@code planned} for it. */
    private static byte[] officialBundleSettingPlanned(String fact, boolean planned) throws IOException {
        byte[] gz = RulebookBundleWriter.write(
                new RulebookBundleWriter.Header("test", "9", Map.of(), Map.of(), Map.of()),
                List.of(new RulebookBundleWriter.RuleFile("rules/" + RULE_ID.replace('.', '/') + ".yaml", rule(fact))));
        JsonObject root = JsonParser.parseString(new String(gunzip(gz), StandardCharsets.UTF_8)).getAsJsonObject();
        boolean found = false;
        for (JsonElement e : root.getAsJsonArray("facts")) {
            JsonObject o = e.getAsJsonObject();
            if (fact.equals(o.get("name").getAsString())) {
                o.addProperty("planned", planned);
                found = true;
            }
        }
        assertTrue(found, "the bundle did not list " + fact);
        return gzip(root.toString());
    }

    private static Rulebook loadOfficial(byte[] gz) {
        LoadResult r = RulebookLoader.loadBundle(new ByteArrayInputStream(gz), Source.OFFICIAL);
        assertEquals(List.of(), r.diagnostics());
        return r.book();
    }

    @Test
    void builtinBundleFactsEqualResourceAndCoverEveryFactItsRulesRead() throws Exception {
        byte[] gz;
        try (InputStream in = BundleCatalogueTest.class.getResourceAsStream("/rulebook/builtin.json.gz")) {
            gz = in.readAllBytes();
        }
        JsonArray facts = JsonParser.parseString(new String(gunzip(gz), StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("facts");
        assertFalse(facts.isEmpty());
        FactCatalogue resource = FactCatalogue.builtin();
        List<String> wrong = new ArrayList<>();
        for (JsonElement e : facts) {
            JsonObject o = e.getAsJsonObject();
            String name = o.get("name").getAsString();
            FactCatalogue.FactDef d = resource.get(name).orElse(null);
            if (d == null) {
                wrong.add(name + " is not in facts.json");
                continue;
            }
            boolean same = d.type().name().equals(o.get("type").getAsString())
                    && d.unit().equals(o.get("unit").getAsString())
                    && d.drComputable() == o.get("drComputable").getAsBoolean()
                    && d.planned() == (o.has("planned") && o.get("planned").getAsBoolean());
            if (!same) {
                wrong.add(name + " differs: " + o + " against " + d);
            }
        }
        assertEquals(List.of(), wrong);

        // The bundle lists the facts its own rules read (not the whole catalogue), so the other way round is:
        // every fact a bundled rule reads is in the bundle's list.
        java.util.Set<String> listed = new java.util.HashSet<>();
        facts.forEach(e -> listed.add(e.getAsJsonObject().get("name").getAsString()));
        try (InputStream in = BundleCatalogueTest.class.getResourceAsStream("/rulebook/builtin.json.gz")) {
            Rulebook book = RulebookLoader.loadBundle(in, Source.BUILTIN).book();
            java.util.Set<String> missing = new java.util.TreeSet<>(book.factsRead());
            missing.removeAll(listed);
            assertEquals(java.util.Set.of(), missing);
        }
    }

    @Test
    void aLoadedOfficialBookCarriesTheCatalogueOfItsBundle() throws Exception {
        Rulebook book = loadOfficial(officialBundleMarkingFactPlanned());

        assertTrue(book.facts().get(FACT).orElseThrow().planned());
        assertFalse(FactCatalogue.builtin().get(FACT).orElseThrow().planned());
    }

    @Test
    void theBuiltInBookFallsBackToTheResource() throws Exception {
        try (InputStream in = BundleCatalogueTest.class.getResourceAsStream("/rulebook/builtin.json.gz")) {
            LoadResult r = RulebookLoader.loadBundle(in, Source.BUILTIN);
            assertSame(FactCatalogue.builtin(), r.book().facts());
        }
    }

    @Test
    void aBookThatDeclaresNoCatalogueFallsBackToTheResource() {
        Rulebook none = new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), Set.of());
        assertSame(FactCatalogue.builtin(), none.facts());
    }

    private static final String BOOK_ONLY = "zz.bundle_only";

    /** An official bundle that renames the unit of {@link #FACT} and lists one fact the jar has never heard of. */
    private static byte[] officialBundleWithItsOwnFactEntries() throws IOException {
        byte[] gz = RulebookBundleWriter.write(
                new RulebookBundleWriter.Header("test", "9", Map.of(), Map.of(), Map.of()),
                List.of(new RulebookBundleWriter.RuleFile("rules/" + RULE_ID.replace('.', '/') + ".yaml", rule())));
        JsonObject root = JsonParser.parseString(new String(gunzip(gz), StandardCharsets.UTF_8)).getAsJsonObject();
        for (JsonElement e : root.getAsJsonArray("facts")) {
            JsonObject o = e.getAsJsonObject();
            if (FACT.equals(o.get("name").getAsString())) {
                o.addProperty("unit", "book-owned unit");
            }
        }
        JsonObject extra = new JsonObject();
        extra.addProperty("name", BOOK_ONLY);
        extra.addProperty("type", "NUMBER");
        extra.addProperty("unit", "things");
        extra.addProperty("drComputable", false);
        extra.addProperty("planned", true);
        root.getAsJsonArray("facts").add(extra);
        return gzip(root.toString());
    }

    @Test
    void theMergedBookTakesTheOfficialEntryAndKeepsTheRest() throws Exception {
        Rulebook official = loadOfficial(officialBundleWithItsOwnFactEntries());
        Rulebook builtin = new Rulebook("b", "1", List.of(), Map.of(), Map.of(), Map.of(), Set.of());

        Rulebook merged = RulebookSources.merge(builtin, official, Switches.none());

        assertEquals("book-owned unit", merged.facts().get(FACT).orElseThrow().unit());
        assertEquals("things", merged.facts().get(BOOK_ONLY).orElseThrow().unit());
        assertEquals(FactCatalogue.builtin().size() + 1, merged.facts().size());
        assertFalse(merged.facts().get("issues.open_count").orElseThrow().planned());
    }

    @Test
    void theRunnerSkipsARuleOnAFactTheBooksCatalogueDoesNotList() throws Exception {
        Rulebook book = loadOfficial(officialBundleMarkingFactPlanned());
        Rulebook narrow = new Rulebook(book.id(), book.version(), book.rules(), Map.of(), Map.of(), Map.of(),
                book.factsRead(), "", "", null, null, null, null, null, FactCatalogue.of(List.of()));
        Facts facts = Facts.builder(FactCatalogue.builtin()).put(FACT, 5).scope(new ServerScope("1.21.1", "neoforge"))
                .build();

        RunResult withTheResource = RuleRunner.run(book, facts, LIMITS, () -> 0L);
        RunResult withTheBookOnly = RuleRunner.run(narrow, facts, LIMITS, () -> 0L);

        assertEquals(1, withTheResource.findings().size());
        assertEquals(0, withTheBookOnly.findings().size());
        assertTrue(withTheBookOnly.skipped().get(0).message().startsWith(Diagnostic.UNKNOWN_FACT), withTheBookOnly.skipped().toString());
    }

    @Test
    void theRuleListingMarksARuleWaitingWhenItReadsAJarPlannedFact() throws Exception {
        java.nio.file.Path server = java.nio.file.Files.createTempDirectory("catalogue");
        java.nio.file.Path current = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        java.nio.file.Files.createDirectories(current.getParent());
        java.nio.file.Files.write(current, officialBundleSettingPlanned(JAR_PLANNED, true));

        LoadedSources sources = RulebookSources.load(server, new ByteArrayInputStream(
                RulebookBundleWriter.write(new RulebookBundleWriter.Header("b", "1", Map.of(), Map.of(), Map.of()),
                        List.of())));
        RuleListing row = RulebookSources.listing(sources, Switches.none()).stream()
                .filter(r -> r.id().equals(RULE_ID)).findFirst().orElseThrow();

        assertTrue(row.waitingForData(), row.toString());
    }

    /**
     * The loader refuses a rule on a fact the jar does not know, so a book-only planned fact is built by hand:
     * the official book lists it as planned, and its one rule reads it.
     */
    @Test
    void theRuleListingReadsTheBooksOwnCatalogue() {
        FactCatalogue ownFacts = FactCatalogue.of(List.of(
                new FactCatalogue.FactDef(BOOK_ONLY, FactType.NUMBER, "things", false, true)));
        Rule rule = new Rule(RULE_ID, Source.OFFICIAL, List.of(), false, "issues", 50, Set.of(BOOK_ONLY));
        Rulebook official = new Rulebook("test", "9", List.of(rule), Map.of(), Map.of(), Map.of(), Set.of(BOOK_ONLY),
                "", "", null, null, null, null, null, ownFacts);
        Rulebook empty = new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), Set.of());
        LoadedSources sources = new LoadedSources(new LoadResult(empty, List.of()),
                new LoadResult(official, List.of()));

        RuleListing row = RulebookSources.listing(sources, Switches.none()).stream()
                .filter(r -> r.id().equals(RULE_ID)).findFirst().orElseThrow();

        assertTrue(row.waitingForData(), row.toString());
    }

    private static final String JAR_PLANNED = "crash.watchdog_tick_ms";

    @Test
    void anInstalledBookNeverClearsPlannedOnAFactTheJarMarksPlanned() throws Exception {
        assertTrue(FactCatalogue.builtin().get(JAR_PLANNED).orElseThrow().planned());
        Rulebook official = loadOfficial(officialBundleSettingPlanned(JAR_PLANNED, false));
        Rulebook builtin = new Rulebook("b", "1", List.of(), Map.of(), Map.of(), Map.of(), Set.of());

        Rulebook merged = RulebookSources.merge(builtin, official, Switches.none());

        assertTrue(merged.facts().get(JAR_PLANNED).orElseThrow().planned());
    }

    @Test
    void aJarPlannedFactDeclaredNotPlannedStillLeavesTheRuleWaitingAndNotRunning() throws Exception {
        java.nio.file.Path server = java.nio.file.Files.createTempDirectory("catalogue2");
        java.nio.file.Path current = server.resolve("watchtower/rulebook/current/rulebook.json.gz");
        java.nio.file.Files.createDirectories(current.getParent());
        java.nio.file.Files.write(current, officialBundleSettingPlanned(JAR_PLANNED, false));
        LoadedSources sources = RulebookSources.load(server, new ByteArrayInputStream(
                RulebookBundleWriter.write(new RulebookBundleWriter.Header("b", "1", Map.of(), Map.of(), Map.of()),
                        List.of())));

        RuleListing row = RulebookSources.listing(sources, Switches.none()).stream()
                .filter(r -> r.id().equals(RULE_ID)).findFirst().orElseThrow();
        assertTrue(row.waitingForData(), row.toString());

        Rulebook official = loadOfficial(officialBundleSettingPlanned(JAR_PLANNED, false));
        Rulebook merged = RulebookSources.merge(
                new Rulebook("b", "1", List.of(), Map.of(), Map.of(), Map.of(), Set.of()), official, Switches.none());
        Facts facts = Facts.builder(FactCatalogue.builtin()).scope(new ServerScope("1.21.1", "neoforge")).build();
        List<String> reasons = new ArrayList<>();
        List<String> ranIds = new ArrayList<>();
        RuleRunner.Observer watch = new RuleRunner.Observer() {
            public void ran(String id) {
                ranIds.add(id);
            }

            public void skipped(String id, String reason, String message, List<String> missing) {
                reasons.add(id + ":" + reason);
            }
        };
        RunResult ran = RuleRunner.run(merged.rules(), merged, facts, LIMITS, LimitResolver.bookOnly(merged),
                dev.mcstatus.watchtower.core.findings.RunBudget.start(() -> 0L, Duration.ofSeconds(5)), "issues", watch);
        assertEquals(0, ran.findings().size());
        assertEquals(List.of(), ranIds);
        assertEquals(List.of(RULE_ID + ":planned_fact"), reasons);
    }

    @Test
    void theSameRulesPackToTheSameBytesAtAnyTime() throws Exception {
        RulebookBundleWriter.Header header = new RulebookBundleWriter.Header("test", "9", Map.of(), Map.of(), Map.of());
        List<RulebookBundleWriter.RuleFile> files = List.of(
                new RulebookBundleWriter.RuleFile("rules/" + RULE_ID.replace('.', '/') + ".yaml", rule()));
        byte[] first = RulebookBundleWriter.write(header, files);
        Thread.sleep(1100);
        assertEquals(java.util.Arrays.toString(first), java.util.Arrays.toString(RulebookBundleWriter.write(header, files)));
    }
}
