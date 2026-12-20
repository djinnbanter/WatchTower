package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportModFrozen;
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
 * R15b task 10: the report's mod and security rows (a known backdoor mod, mod update or compat conflicts, severe mod
 * problems) come from {@code window: report} rules. On a grid around each limit and with each fact absent, the
 * built-in rules give the same row or no row, and the same severity, as today's Java ({@link ReportModFrozen}), and
 * never through the fallback. {@code FactsBuilder} still gives the stored rows: one backdoor row for all flagged
 * mods (first wins, ruling D27), the conflict sentence for one or many, and critical only when the first severe
 * problem's rank is 5.
 */
class ReportModRulesTest {

    private static final RulebookService BUILTIN = RulebookService.builtin();
    private static final LimitResolver LIMITS = LimitResolver.bookOnly(BUILTIN.current());
    private static final Object ABSENT = new Object();

    @TempDir
    Path temp;

    // ------------------------------------------------------------------ the grid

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

    private record Grid(String id, Map<String, List<Object>> dims) {
    }

    private static List<Grid> grids() {
        List<Grid> g = new ArrayList<>();
        g.add(new Grid(ReportModFrozen.BACKDOOR, Map.of(
                ReportModFrozen.BACKDOOR_COUNT, around(1, 0, 2, 3))));
        g.add(new Grid(ReportModFrozen.UPDATE_CONFLICT, Map.of(
                ReportModFrozen.UPDATE_CONFLICT_COUNT, around(1, 0, 2, 7),
                ReportModFrozen.UPDATE_CONFLICT_CONFIRMED, around(1, 0, 2))));
        g.add(new Grid(ReportModFrozen.LOAD_FAILED, Map.of(
                ReportModFrozen.SEVERE_COUNT, around(1, 0, 2),
                ReportModFrozen.FIRST_SEVERE_RANK, around(ReportModFrozen.CRITICAL_RANK, 0, 4, 6))));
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
            return ReportModFrozen.answer(ruleId, bag);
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
                AdviceDecision want = ReportModFrozen.answer(id, bag);
                assertFalse(got.fromFallback(), id + " at " + point + " came from the fallback: " + got);
                assertEquals(want.severity(), got.severity(), id + " at " + point);
                points++;
                if (!want.severity().isEmpty()) {
                    rows.merge(id, 1, Integer::sum);
                    severities.computeIfAbsent(id, k -> new TreeSet<>()).add(want.severity());
                }
            }
        }
        assertTrue(points > 50, "grid points " + points);
        assertEquals(ReportModFrozen.IDS, rows.keySet(), "every id has rows on the grid: " + rows);
        assertTrue(rows.values().stream().mapToInt(Integer::intValue).sum() < points, "the grid has no-row points");
        // Built-in criticals stay critical (D4 caps local rules only).
        assertEquals(Set.of("critical"), severities.get(ReportModFrozen.BACKDOOR));
        // Was warning only. LL4 G10: info unless a crash or a failed start confirms a conflict.
        assertEquals(Set.of("warning", "info"), severities.get(ReportModFrozen.UPDATE_CONFLICT));
        assertEquals(Set.of("critical", "warning"), severities.get(ReportModFrozen.LOAD_FAILED));
    }

    @Test
    void notFromFallback() {
        Asked asked = new Asked();
        for (Grid grid : grids()) {
            for (Map<String, Object> point : product(grid.dims())) {
                Map<String, AdviceDecision> all = ReportIssueRules.decideAll(BUILTIN, bag(point),
                        ReportModFrozen.IDS, asked, LIMITS);
                for (String id : ReportModFrozen.IDS) {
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

    private static final String BASE = "staging-security-backdoor-mod";

    /**
     * A variant of {@code staging-security-backdoor-mod}: the mods list (ids) and the mod log errors given as JSON
     * (null leaves them out).
     */
    private static JsonObject variant(List<String> modIds, String modLogErrors) throws IOException {
        JsonObject in = stagingInput(stagingCase(BASE));
        JsonObject optional = in.getAsJsonObject("optional");
        JsonArray mods = new JsonArray();
        for (String id : modIds) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            m.addProperty("version", "1.0.0");
            m.addProperty("jar_file", id + "-1.0.0.jar");
            mods.add(m);
        }
        optional.add("mods", mods);
        if (modLogErrors != null) {
            optional.add("mod_log_errors", JsonParser.parseString(modLogErrors));
        }
        return in;
    }

    /** The facts the report gives for {@code staging}. */
    private static JsonObject facts(JsonObject staging, LimitResolver limits) throws IOException {
        return FactsBuilder.buildFacts(staging, Instant.parse(stagingCase(BASE).now()), limits);
    }

    /** The mod and security rows, in order: id, message, severity, historical and evidence. */
    private static List<List<String>> modRows(JsonObject facts) {
        List<List<String>> out = new ArrayList<>();
        for (JsonElement el : facts.getAsJsonArray("issues")) {
            JsonObject i = el.getAsJsonObject();
            if (ReportModFrozen.IDS.contains(i.get("id").getAsString())) {
                out.add(List.of(i.get("id").getAsString(), i.get("message").getAsString(),
                        i.get("severity").getAsString(), i.get("historical").getAsString(),
                        i.has("evidence") ? i.get("evidence").toString() : "-"));
            }
        }
        return out;
    }

    private static List<String> row(String id, String message, String severity) {
        return List.of(id, message, severity, "false", "-");
    }

    /**
     * HEAD's conflict row, worked out from the mod recommendations the report wrote (they are not this task's): the
     * recommendations that are a version or compat conflict or ask for an action; for one, its action detail, else
     * its fix, else the default; for several, the count sentence.
     */
    private static List<List<String>> headConflictRow(JsonObject facts) {
        JsonObject optional = facts.getAsJsonObject("optional");
        if (!optional.has("mod_recommendations")) {
            return List.of();
        }
        List<JsonObject> conflicts = new ArrayList<>();
        for (JsonElement el : optional.getAsJsonArray("mod_recommendations")) {
            JsonObject rec = el.getAsJsonObject();
            String cat = rec.has("category") && !rec.get("category").isJsonNull()
                    ? rec.get("category").getAsString() : null;
            if ("recipe_compat".equals(cat) || "mod_load_failed".equals(cat) || "registry_missing".equals(cat)
                    || rec.has("action")) {
                conflicts.add(rec);
            }
        }
        if (conflicts.isEmpty()) {
            return List.of();
        }
        String message;
        if (conflicts.size() == 1) {
            JsonObject rec = conflicts.get(0);
            message = rec.has("action_detail") ? rec.get("action_detail").getAsString()
                    : rec.has("fix") ? rec.get("fix").getAsString() : "Mod version or compat conflict detected.";
        } else {
            message = conflicts.size() + " mod update or compat conflicts — see Mods tab for actions.";
        }
        boolean confirmed = conflicts.stream().anyMatch(r -> "mod_load_failed".equals(r.get("category").getAsString()));
        return List.of(row(ReportModFrozen.UPDATE_CONFLICT, message, confirmed ? "warning" : "info"));
    }

    private static final String BACKDOOR_IRLANDA =
            "Mod 'irlandacore' is a known creative-mode backdoor — remove it from mods/ immediately.";

    /** The steps of a log line about a failed load and about a missing listed file (LL4 task 14). */
    private static final String LOAD_STEPS = "Back up the server first. Then read the line and the lines under it in latest.log. "
            + "They may name a mod that is missing or a version that does not fit. "
            + "Check that each mod is made for your Minecraft and NeoForge versions.";
    private static final String CORRUPT_STEPS = "Back up the server first. Then find the line in latest.log. "
            + "It names the file. Check the page of badjar for the version that is made for your Minecraft and NeoForge versions. "
            + "If yours is another one, change it.";

    private static List<List<String>> concat(List<List<String>> a, List<List<String>> b) {
        List<List<String>> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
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
            // The shipped denylist is empty (A19, C-2): no staging case raises the backdoor row. The cases below carry its coverage.
            assertFalse(seen.contains(ReportModFrozen.BACKDOOR), seen.toString());

            String backdoor = ReportModFrozen.BACKDOOR;
            String load = ReportModFrozen.LOAD_FAILED;

            // The golden: one flagged mod, one critical row with its own sentence.
            assertEquals(List.of(row(backdoor, BACKDOOR_IRLANDA, "critical")),
                    modRows(facts(stagingInput(stagingCase(BASE)), twoFlagLimits())));
            // The grid above saw no row only because the shipped list is empty: with the explicit list the same case still sees it.
            assertFalse(modRows(facts(stagingInput(stagingCase(BASE)), twoFlagLimits())).isEmpty());
            // Nothing flagged, no mod log errors: no mod row at all.
            assertEquals(List.of(), modRows(facts(variant(List.of("create"), null), LIMITS)));
            assertEquals(List.of(), modRows(facts(variant(List.of(), null), LIMITS)));

            // Two flagged mods: one row, the first flag's sentence (first wins, D27).
            LimitResolver twoFlags = twoFlagLimits();
            assertEquals(List.of(row(backdoor, BACKDOOR_IRLANDA, "critical")),
                    modRows(facts(variant(List.of("create", "irlandacore", "fakebackdoor"), null), twoFlags)));
            assertEquals(List.of(row(backdoor,
                            "Mod 'fakebackdoor' is a known creative-mode backdoor — remove it from mods/ immediately.",
                            "critical")),
                    modRows(facts(variant(List.of("create", "fakebackdoor"), null), twoFlags)));

            // A mod that failed to load (rank 5): critical, after the backdoor row and the conflict row.
            JsonObject loadFailed = facts(variant(List.of("irlandacore"),
                    "[{\"mod_id\":\"badmod\",\"total\":5,\"by_category\":{\"mod_load_failed\":5}}]"), twoFlags);
            List<List<String>> conflict = headConflictRow(loadFailed);
            assertEquals(1, conflict.size(), loadFailed.toString());
            assertEquals(concat(concat(List.of(row(backdoor, BACKDOOR_IRLANDA, "critical")), conflict),
                            List.of(row(load, "Mod issue(s) detected: badmod: " + LOAD_STEPS, "critical"))),
                    modRows(loadFailed));

            // A corrupt jar (rank 4): a warning.
            JsonObject corrupt = facts(variant(List.of("create"),
                    "[{\"mod_id\":\"badjar\",\"total\":3,\"by_category\":{\"mod_corrupt\":3}}]"), LIMITS);
            assertEquals(concat(headConflictRow(corrupt),
                            List.of(row(load, "Mod issue(s) detected: badjar: " + CORRUPT_STEPS, "warning"))),
                    modRows(corrupt));

            // Two severe: the first decides (rank 4 first, so a warning, though the second is rank 5). The
            // sentence joins both; two conflicts or one, as the recommendations say.
            JsonObject firstNotWorst = facts(variant(List.of("create"),
                    "[{\"mod_id\":\"badjar\",\"total\":9,\"by_category\":{\"mod_corrupt\":9}},"
                            + "{\"mod_id\":\"badmod\",\"total\":5,\"by_category\":{\"mod_load_failed\":5}}]"), LIMITS);
            assertEquals(concat(headConflictRow(firstNotWorst),
                            List.of(row(load, "Mod issue(s) detected: badjar: " + CORRUPT_STEPS + " | badmod: " + LOAD_STEPS, "warning"))),
                    modRows(firstNotWorst));
            // Rank 5 first, rank 4 second: critical.
            JsonObject worstFirst = facts(variant(List.of("create"),
                    "[{\"mod_id\":\"badmod\",\"total\":9,\"by_category\":{\"mod_load_failed\":9}},"
                            + "{\"mod_id\":\"badjar\",\"total\":5,\"by_category\":{\"mod_corrupt\":5}}]"), LIMITS);
            assertEquals("critical", modRows(worstFirst).get(modRows(worstFirst).size() - 1).get(2));

            // Many conflicts: the count sentence, one row.
            JsonObject many = facts(variant(List.of("create"),
                    "[{\"mod_id\":\"badmod\",\"total\":9,\"by_category\":{\"mod_load_failed\":9}},"
                            + "{\"mod_id\":\"othermod\",\"total\":5,\"by_category\":{\"mod_load_failed\":5}}]"), LIMITS);
            assertEquals(List.of(row(ReportModFrozen.UPDATE_CONFLICT,
                    "2 mod update or compat conflicts — see Mods tab for actions.", "warning")),
                    headConflictRow(many));
            assertEquals(headConflictRow(many), modRows(many).subList(0, 1));

            // A recipe conflict only (rank 2, not severe): the conflict row alone.
            JsonObject recipe = facts(variant(List.of("create"),
                    "[{\"mod_id\":\"recipemod\",\"total\":4,\"by_category\":{\"recipe_compat\":4}}]"), LIMITS);
            assertEquals(1, headConflictRow(recipe).size(), recipe.toString());
            assertEquals(headConflictRow(recipe), modRows(recipe));

            // Errors with a zero total are not severe.
            JsonObject zero = facts(variant(List.of("create"),
                    "[{\"mod_id\":\"badmod\",\"total\":0,\"by_category\":{\"mod_corrupt\":0}}]"), LIMITS);
            assertEquals(headConflictRow(zero), modRows(zero));
        } finally {
            java.util.TimeZone.setDefault(zone);
            java.util.Locale.setDefault(locale);
        }
    }

    /** The built-in limits with a backdoor list of two mods, the way an admin's own list would read. */
    private LimitResolver twoFlagLimits() throws IOException {
        Path root = temp.resolve("two-flags");
        Path p = root.resolve("lists/mods-security.yaml");
        Files.createDirectories(p.getParent());
        Files.createDirectories(root.resolve("rules"));
        Files.writeString(p, "- name: list.mods.security_denylist\n  items: [irlandacore, fakebackdoor]\n",
                StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        LimitResolver limits = LimitResolver.bookOnly(RulebookSources.merge(
                BUILTIN.current(), local.book(), Switches.none()));
        assertEquals(List.of("irlandacore", "fakebackdoor"), limits.list("list.mods.security_denylist"));
        return limits;
    }

    // ------------------------------------------------------------------ the fact list (D34)

    private static List<Facts> sampleBags() {
        List<Facts> bags = new ArrayList<>();
        JsonObject meta = new JsonObject();
        JsonArray flags = new JsonArray();
        JsonObject flag = new JsonObject();
        flag.addProperty("mod_id", "irlandacore");
        flags.add(flag);
        bags.add(FactsBuilder.securityReportBag(flags, meta));
        bags.add(FactsBuilder.securityReportBag(new JsonArray(), meta));
        bags.add(FactsBuilder.conflictReportBag(2, 1, meta));
        bags.add(FactsBuilder.severeModReportBag(List.of(new ModIssueAdvisor.SevereModIssue("badmod", "fix",
                ModErrorCategory.MOD_LOAD_FAILED)), meta));
        bags.add(FactsBuilder.severeModReportBag(List.of(), meta));
        return bags;
    }

    /**
     * Every name in this family's {@link ReportModFrozen#FACTS} is put in one of its bags, every {@code report.*}
     * name a bag holds is listed there and in {@link FactsBuilder#REPORT_FACT_NAMES}, and the family's rules read
     * exactly those facts (ruling D34).
     */
    @Test
    void reportFactNamesAreTheBag() {
        Set<String> put = new TreeSet<>();
        for (Facts bag : sampleBags()) {
            for (String name : bag.own()) {
                if (name.startsWith("report.")) {
                    assertTrue(ReportModFrozen.FACTS.contains(name), name + " is put but not listed");
                    put.add(name);
                }
            }
        }
        assertEquals(new TreeSet<>(ReportModFrozen.FACTS), put, "every listed name is really put");
        assertTrue(FactsBuilder.REPORT_FACT_NAMES.containsAll(put), "the report's fact list names the family's");
        Set<String> read = new TreeSet<>();
        for (Rule r : BUILTIN.current().rules()) {
            if (ReportModFrozen.IDS.contains(r.id())) {
                r.factsRead().stream().filter(f -> f.startsWith("report.")).forEach(read::add);
            }
        }
        assertEquals(put, read, "the family's rules read exactly the facts its bags hold");
    }

    /** The bags hold the raisers' numbers: object flags only, the conflict count, the first severe rank. */
    @Test
    void bagHoldsTheRaisersNumbers() {
        JsonObject meta = new JsonObject();
        JsonArray flags = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("mod_id", "irlandacore");
        flags.add(a);
        flags.add("not an object");
        JsonObject b = new JsonObject();
        b.addProperty("mod_id", "fakebackdoor");
        flags.add(b);
        Facts security = FactsBuilder.securityReportBag(flags, meta);
        assertEquals(2, ((Number) security.get(ReportModFrozen.BACKDOOR_COUNT).orElseThrow()).intValue());
        assertEquals(0, ((Number) FactsBuilder.securityReportBag(new JsonArray(), meta)
                .get(ReportModFrozen.BACKDOOR_COUNT).orElseThrow()).intValue());
        assertEquals(3, ((Number) FactsBuilder.conflictReportBag(3, 0, meta)
                .get(ReportModFrozen.UPDATE_CONFLICT_COUNT).orElseThrow()).intValue());
        Facts severe = FactsBuilder.severeModReportBag(List.of(
                new ModIssueAdvisor.SevereModIssue("badjar", "fix", ModErrorCategory.MOD_CORRUPT),
                new ModIssueAdvisor.SevereModIssue("badmod", "fix", ModErrorCategory.MOD_LOAD_FAILED)), meta);
        assertEquals(2, ((Number) severe.get(ReportModFrozen.SEVERE_COUNT).orElseThrow()).intValue());
        assertEquals(4, ((Number) severe.get(ReportModFrozen.FIRST_SEVERE_RANK).orElseThrow()).intValue());
        Facts none = FactsBuilder.severeModReportBag(List.of(), meta);
        assertEquals(0, ((Number) none.get(ReportModFrozen.SEVERE_COUNT).orElseThrow()).intValue());
        assertTrue(none.get(ReportModFrozen.FIRST_SEVERE_RANK).isEmpty());
    }

    // ------------------------------------------------------------------ local rules

    /** A local book holding one rule, at the path its id names ({@code issue.<group>.<name>}). */
    private RulebookService withLocal(String id, String yaml) throws IOException {
        String[] parts = id.split("[.]");
        Path root = temp.resolve(parts[1] + "-" + parts[2]);
        Path p = root.resolve("rules/issue/" + parts[1] + "/" + parts[2] + ".yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, yaml, StandardCharsets.UTF_8);
        LoadResult local = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(List.of(), local.diagnostics());
        return new RulebookService(RulebookSources.merge(BUILTIN.current(), local.book(), Switches.none()));
    }

    private static List<String> ids(JsonObject facts) {
        List<String> out = new ArrayList<>();
        facts.getAsJsonArray("issues").forEach(i -> out.add(i.getAsJsonObject().get("id").getAsString()));
        return out;
    }

    private static JsonObject build(RulebookService service) throws IOException {
        return build(service, LIMITS);
    }

    private static JsonObject build(RulebookService service, LimitResolver limits) throws IOException {
        RulebookGoldenRecorder.GoldenCase c = stagingCase(BASE);
        return FactsBuilder.build(FactsGather.gather(stagingInput(c), Instant.parse(c.now()), limits, service));
    }

    /** Spec 5.2 call 2: an admin's report rule reading a mod fact adds one row with its own summary. */
    @Test
    void localModRuleAddsItsOwnRow() throws Exception {
        RulebookService service = withLocal("issue.test.local-mod", """
                id: issue.test.local-mod
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.mod.backdoor_count, at_least: 1 }
                result: { severity: warning, window: report }
                text: { title: Local mod row, summary: A mod row from the admin's own rule. }
                """);
        JsonArray issues = build(service, twoFlagLimits()).getAsJsonArray("issues");
        List<String> ids = new ArrayList<>();
        issues.forEach(i -> ids.add(i.getAsJsonObject().get("id").getAsString()));
        assertEquals(1, ids.stream().filter("issue.test.local-mod"::equals).count(), issues.toString());
        assertTrue(ids.contains(ReportModFrozen.BACKDOOR), issues.toString());
        for (JsonElement i : issues) {
            if (i.getAsJsonObject().get("id").getAsString().equals("issue.test.local-mod")) {
                assertEquals("A mod row from the admin's own rule.", i.getAsJsonObject().get("message").getAsString());
            }
        }
    }

    /** D4: an admin's rule that takes over the backdoor id is capped at warning; the sentence stays Java's. */
    @Test
    void localBackdoorRuleCappedAtWarning() throws Exception {
        RulebookService service = withLocal("issue.security.backdoor-mod", """
                id: issue.security.backdoor-mod
                shows_on: issues
                priority: 100
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                when: { fact: report.mod.backdoor_count, at_least: 1 }
                result: { severity: critical, window: report }
                text: { title: Backdoor, summary: Local backdoor row. }
                """);
        assertEquals(List.of(row(ReportModFrozen.BACKDOOR, BACKDOOR_IRLANDA, "warning")), modRows(build(service, twoFlagLimits())));
    }

    /** A switched-off built-in mod rule removes its row and nothing else. */
    @Test
    void switchedOffRuleRemovesItsRow() throws Exception {
        RulebookService off = new RulebookService(RulebookSources.merge(BUILTIN.current(), null,
                new Switches(Map.of(ReportModFrozen.BACKDOOR, false))));
        LimitResolver flagged = twoFlagLimits();
        List<String> on = ids(build(BUILTIN, flagged));
        List<String> without = ids(build(off, flagged));
        assertTrue(on.contains(ReportModFrozen.BACKDOOR), on.toString());
        List<String> expected = new ArrayList<>(on);
        expected.remove(ReportModFrozen.BACKDOOR);
        assertEquals(expected, without);
    }
}
