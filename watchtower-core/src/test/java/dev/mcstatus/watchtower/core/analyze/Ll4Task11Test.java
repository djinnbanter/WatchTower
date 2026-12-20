package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.collect.CrashReportScanner;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.SilentFailSignatures;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.ops.ModIssuePeekBuilder;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.ops.write.CacheBlocks;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.util.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * LL4 task 11. Inputs in which a row or a title could be wrong, from samples/rulebook-conformance/ll4-task11.json and the cases of
 * ll4-task15.json. The DR twins are ll4Task11.test.mjs and ll4Task15.test.mjs in web/dr-viewer/analyze. A report is read by the live scan and by the report; both must agree.
 */
class Ll4Task11Test {

    private static final JsonObject SHARED = withReview(shared("ll4-task11.json"));
    private static final Set<String> IDS = ids();

    @TempDir
    Path tmp;
    private int dirs;

    @BeforeEach
    void clean() {
        InstalledModIds.clearForTests();
    }

    @AfterEach
    void closeStores() throws Exception {
        OpsStoreTestAdapters.cleanUp();
    }

    /** Task 11 and the final review ask the same of a row. */
    private static JsonObject withReview(JsonObject task11) {
        task11.getAsJsonArray("cases").addAll(shared("ll4-task15.json").getAsJsonArray("cases"));
        return task11;
    }

    private static JsonObject shared(String name) {
        try {
            for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
                Path f = p.resolve("samples/rulebook-conformance").resolve(name);
                if (Files.isRegularFile(f)) {
                    return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
                }
            }
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        throw new AssertionError(name + " not found");
    }

    private static Set<String> ids() {
        Set<String> out = new LinkedHashSet<>();
        SHARED.getAsJsonArray("installed").forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static JsonArray mods() {
        JsonArray out = new JsonArray();
        for (String id : IDS) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            out.add(m);
        }
        return out;
    }

    private static List<String> strings(JsonObject c, String key) {
        List<String> out = new ArrayList<>();
        if (c.has(key)) {
            c.getAsJsonArray(key).forEach(e -> out.add(e.getAsString()));
        }
        return out;
    }

    private static Stream<JsonObject> cases(String... kinds) {
        return SHARED.getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(c -> List.of(kinds).contains(c.get("kind").getAsString()));
    }

    private static DynamicTest dynamic(JsonObject c, org.junit.jupiter.api.function.Executable run) {
        return DynamicTest.dynamicTest(c.get("id").getAsString(), run);
    }

    // ------------------------------------------------------------------ crash rows

    /** The words, the kind, the rule and the mod of one row. */
    private static void check(JsonObject c, String kind, String rule, String primary, String suspect, String said) {
        if (c.has("kindOf")) {
            assertEquals(c.get("kindOf").getAsString(), kind, said);
        }
        if (c.has("rule")) {
            assertEquals(c.get("rule").getAsString(), rule, said);
        }
        if (c.has("notRule")) {
            assertNotEquals(c.get("notRule").getAsString(), rule, said);
        }
        if (c.has("primary")) {
            String want = c.get("primary").isJsonNull() ? null : c.get("primary").getAsString();
            assertEquals(want, primary, said);
            assertTrue(suspect == null || suspect.equals(want), said);
        }
        for (String w : strings(c, "says")) {
            assertTrue(said.contains(w), w + " in " + said);
        }
        for (String w : strings(c, "saysNot")) {
            assertFalse(said.contains(w), w + " in " + said);
        }
    }

    private static void check(JsonObject c, JsonObject row) {
        CrashClassifier.ClassifyContext cx = new CrashClassifier.ClassifyContext(mods(), MixinConfigIndex.empty(), false);
        CrashClassifier.Classified d = CrashClassifier.classifyFull(row, cx);
        CrashClassifier.Classification a = d.classification();
        CrashNarrator.Narrative n = CrashNarrator.narrate(row, mods(), cx, a);
        check(c, a.failureKind(), d.ruleId(), a.primaryModId(), a.suspectModId(),
                n.plainEnglish() + " " + String.join(" ", hints(n.fixHints())));
    }

    private static List<String> hints(JsonArray a) {
        List<String> out = new ArrayList<>();
        a.forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static void checkStored(JsonObject c, JsonObject row) {
        for (String w : strings(c, "summaryNot")) {
            assertFalse(Json.str(row, "rule_summary", "").contains(w), w + " in " + row);
        }
        check(c, Json.str(row, "failure_kind", null), Json.str(row, "rule_id", null), Json.str(row, "primary_mod_id", null),
                Json.str(row, "suspect_mod_id", null),
                Json.str(row, "plain_english", "") + " " + String.join(" ", hints(row.getAsJsonArray("fix_hints"))));
    }

    @TestFactory
    Stream<DynamicTest> logRows() {
        return cases("log").map(c -> dynamic(c, () -> {
            boolean done = Json.bool(c, "done", false);
            List<String> lines = strings(c, "lines");
            Optional<JsonObject> row = LogFatalCrash.active().fromBootWindow(
                    done ? StartupProfileScanner.extractFinishedBootWindow(lines) : lines, done,
                    Json.bool(c, "reportPresent", false), IDS);
            if (c.has("row")) {
                assertTrue(row.isEmpty(), String.valueOf(row));
            } else {
                check(c, row.orElseThrow());
            }
        }));
    }

    private Path server(String report) throws Exception {
        Path server = tmp.resolve("s" + dirs++);
        Files.createDirectories(server.resolve("crash-reports"));
        Files.createDirectories(server.resolve("mods"));
        Files.writeString(server.resolve("crash-reports/crash-2026-11-30_10.00.00-server.txt"), report, StandardCharsets.UTF_8);
        for (String id : IDS) {
            try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(server.resolve("mods").resolve(id + "-1.0.jar")))) {
                z.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
                z.write(("[[mods]]\nmodId=\"" + id + "\"\nversion=\"1.0\"\n").getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return server;
    }

    private static JsonObject live(Path server) throws Exception {
        return CacheBlocks.buildCrashesBlock(CrashMtimeScanner.scan(server.toString(), server.resolve("state.json"), true, true),
                "scan", null).getAsJsonArray("entries").get(0).getAsJsonObject();
    }

    private static JsonObject deep(Path server) {
        JsonObject staging = new JsonObject();
        staging.add("meta", new JsonObject());
        staging.add("minecraft", new JsonObject());
        staging.add("events", new JsonArray());
        JsonObject optional = new JsonObject();
        optional.add("mods", ModJarMetadataReader.listModsFromDir(server.toString()));
        staging.add("optional", optional);
        CrashReportScanner.scanCrashReports(server.toString(), staging, 0, ReportProgress.NOOP);
        GatheredInputs in = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits(),
                new RulebookService(RulebookService.builtinBook()));
        return FactsBuilder.build(in).getAsJsonObject("optional").getAsJsonArray("crash_summaries").get(0).getAsJsonObject();
    }

    @TestFactory
    Stream<DynamicTest> reportRows() {
        return cases("report").map(c -> dynamic(c, () -> {
            Path server = server(c.get("text").getAsString());
            checkStored(c, deep(server));
            checkStored(c, live(server));
        }));
    }

    // ------------------------------------------------------------------ known issues and mod lines

    @TestFactory
    Stream<DynamicTest> knownIssues() {
        return cases("known").map(c -> dynamic(c, () -> {
            LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(IDS);
            List<LogKnownIssues.Hit> hits = new ArrayList<>();
            strings(c, "lines").forEach(l -> hits.addAll(scan.line(l)));
            hits.addAll(scan.finish());
            JsonArray got = new JsonArray();
            for (LogKnownIssues.Hit h : hits) {
                JsonArray one = new JsonArray();
                one.add(h.id());
                one.add(h.severity());
                one.add(h.mod());
                got.add(one);
            }
            assertEquals(c.getAsJsonArray("hits"), got);
        }));
    }

    @TestFactory
    Stream<DynamicTest> modLines() {
        return cases("modline").map(c -> dynamic(c, () -> {
            ModErrorCategory.Hit hit = ModErrorCategory.classify(c.get("line").getAsString(), IDS, null);
            String mod = hit == null || "unknown".equals(hit.primaryMod()) ? null : hit.primaryMod();
            String want = c.get("mod").isJsonNull() ? null : c.get("mod").getAsString();
            if (want != null && want.startsWith("not:")) {
                assertNotEquals(want.substring(4), mod);
            } else {
                assertEquals(want, mod);
            }
        }));
    }

    // ------------------------------------------------------------------ G10 severities

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static String peek(String category) {
        JsonObject row = JsonParser.parseString("{\"mod_id\":\"alphamod\",\"total\":3,\"top_category\":\"" + category
                + "\",\"by_category\":{\"" + category + "\":3}}").getAsJsonObject();
        JsonObject entry = ModIssuePeekBuilder.buildPeekEntry(row, limits());
        assertNotNull(entry.get("title"));
        return entry.get("severity").getAsString();
    }

    @Test
    void anErrorLineAloneIsInfoAndAFailedLoadIsCritical() {
        for (String c : List.of("recipe_compat", "recipe_format", "recipe_missing_item", "registry_missing", "loot_parse",
                "kubejs_script", "create_contraption", "ae2_grid", "mod_missing_migration", "logger_error", "mod_version_mismatch")) {
            assertEquals("info", peek(c), c);
        }
        for (String c : List.of("mod_load_failed", "mod_corrupt", "server_config_corrupt", "engine_packaging")) {
            assertEquals("critical", peek(c), c);
        }
    }

    private static JsonObject conflict(String modRows, String crash) {
        JsonObject staging = JsonParser.parseString("{\"flags\":{\"java_running\":true},\"minecraft\":{\"new_crash_reports\":["
                + crash + "]},\"optional\":{\"mod_log_errors\":[" + modRows + "]}}").getAsJsonObject();
        for (JsonElement e : FactsBuilder.buildFacts(staging, Instant.parse("2026-11-30T10:00:00Z"), limits()).getAsJsonArray("issues")) {
            if ("issue.mod.update-conflict".equals(e.getAsJsonObject().get("id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        return null;
    }

    private static final String RECIPE = "{\"mod_id\":\"alphamod\",\"total\":4,\"by_category\":{\"recipe_compat\":4}}";

    @Test
    void anUpdateConflictIsInfoUntilACrashOrAFailedStartNamesTheMod() {
        assertEquals("info", conflict(RECIPE, "").get("severity").getAsString());
        assertEquals("warning", conflict("{\"mod_id\":\"alphamod\",\"total\":4,\"by_category\":{\"mod_load_failed\":4}}", "")
                .get("severity").getAsString());
        String crash = "{\"file\":\"crash-x.txt\",\"time\":\"2026-11-30T09:59:00Z\",\"exception\":\"java.lang.NullPointerException: x\","
                + "\"primary_mod_id\":\"%s\",\"description\":\"Ticking entity\"}";
        assertEquals("warning", conflict(RECIPE, crash.formatted("alphamod")).get("severity").getAsString());
        assertEquals("info", conflict(RECIPE, crash.formatted("betamod")).get("severity").getAsString());
    }

    @Test
    void aFailedModInAListOfTwoConfirmsTheConflict() {
        String crash = "{\"file\":\"crash-x.txt\",\"time\":\"2026-11-30T09:59:00Z\",\"exception\":\"x.ModLoadingException: x\",\"failed_mods\":[\"%s\",\"betamod\"]}";
        assertEquals("warning", conflict(RECIPE, crash.formatted("alphamod")).get("severity").getAsString());
        assertEquals("info", conflict(RECIPE, crash.formatted("gammamod")).get("severity").getAsString());
    }

    @Test
    void theGameAndKubeJsNeverAskForAnUpdate() {
        for (String id : List.of("minecraft", "neoforge", "kubejs")) {
            assertEquals(null, conflict("{\"mod_id\":\"" + id + "\",\"total\":4,\"by_category\":{\"recipe_compat\":4}}", ""), id);
        }
    }

    @Test
    void aCompatFileOfAModThatIsNotInstalledIsInfo() {
        SilentFailSignatures.Hit compat = SilentFailSignatures.match("[10:00:00] [Server thread/ERROR] [minecraft/RecipeManager]: "
                + "Couldn't parse data file 'alphamod:compat/x' from 'alphamod:recipe/compat/x.json': unknown item");
        assertEquals("datapack_json", compat.kind());
        assertEquals("info", compat.severity());
        SilentFailSignatures.Hit broken = SilentFailSignatures.match("[10:00:00] [Server thread/ERROR] [minecraft/RecipeManager]: "
                + "Couldn't parse data file 'alphamod:x' from 'alphamod:x.json': com.google.gson.JsonSyntaxException: x");
        assertEquals("warning", broken.severity());
    }

    // ------------------------------------------------------------------ the log file and the report file

    @Test
    void aVeryLongLineIsReadInLinearTime() {
        String longText = "a".repeat(100_000);
        long at = System.nanoTime();
        for (String l : List.of(longText, "[30Nov2026 10:00:20.000] [Server thread/ERROR] [" + longText, "Attempted to load class " + longText,
                "Mod " + longText + " requires " + longText, "java.lang.NoClassDefFoundError: " + longText, "at TRANSFORMER/" + longText)) {
            JsonObject row = new JsonObject();
            CrashReportScanner.addReportFields(row, "---- Minecraft Crash Report ----\nDescription: x\n\n" + l + "\n\tat a.B.c(A.java:1)\n",
                    List.copyOf(IDS), false);
            CrashClassifier.classifyFull(row, null);
            LogFatalCrash.active().fromBootWindow(List.of(l, l), true, false, IDS);
            LogFatalCrash.active().fromBootWindow(List.of(l, l), false, false, IDS);
            SilentFailSignatures.match(l);
            SilentFailSignatures.match("[10:00:00] [Server thread/ERROR] [x/]: Couldn't parse data file '" + l);
            SilentFailSignatures.matchNext("[10:00:00] [Server thread/ERROR] [x/]: Couldn't parse data file 'a:b'", l);
            CrashClassifier.classifyMissingDependency("Mod alphamod requires betamod 1.0 or above, and below " + l, null);
            CrashClassifier.classifyMissingDependency("Mod alphamod only supports betamod " + l, null);
            CrashClassifier.classifyMissingDependency("Mod a requires b any\n".repeat(4000), null);
            ModErrorCategory.classify(l, IDS, null);
        }
        assertTrue(System.nanoTime() - at < 20_000_000_000L);
    }
}
