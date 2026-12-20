package dev.mcstatus.watchtower.core.ops.write;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.FactsBuilder;
import dev.mcstatus.watchtower.core.analyze.ModIssueAdvisor;
import dev.mcstatus.watchtower.core.analyze.WeeklyDigestBuilder;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.SupportFactsMapper;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * One row per error, chat raises nothing, no mod on a host crash, no internal name as a mod. The cases are
 * samples/rulebook-conformance/ll4-task15.json, shared with web/dr-viewer/analyze/logFatalCrash.crashOwner.test.mjs.
 */
class CrashOwnerRowsTest {

    private static final JsonObject SHARED = shared();
    private static final Set<String> IDS = new LinkedHashSet<>(strings(SHARED, "installed"));

    @TempDir
    Path tmp;

    @BeforeEach
    @AfterEach
    void clean() {
        InstalledModIds.clearForTests();
    }

    private static JsonObject shared() {
        try {
            for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
                Path f = p.resolve("samples/rulebook-conformance/ll4-task15.json");
                if (Files.isRegularFile(f)) {
                    return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
                }
            }
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        throw new AssertionError("ll4-task15.json not found");
    }

    private static List<String> strings(JsonObject c, String key) {
        List<String> out = new ArrayList<>();
        c.getAsJsonArray(key).forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static Stream<JsonObject> all(String key) {
        return SHARED.getAsJsonArray(key).asList().stream().map(JsonElement::getAsJsonObject);
    }

    private static String id(JsonObject c) {
        return c.get("id").getAsString();
    }

    private static List<JsonObject> rows(List<String> lines) {
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(IDS);
        List<JsonObject> out = new ArrayList<>();
        LogKnownIssues.Rows rows = new LogKnownIssues.Rows(out, new LinkedHashSet<>());
        lines.forEach(l -> rows.add(scan.line(l), null));
        rows.add(scan.finish(), null);
        return out;
    }

    private static JsonObject cacheOf(JsonArray entries) {
        JsonObject block = new JsonObject();
        block.add(OpsCacheSchema.SILENT_FAILS_ENTRIES, entries);
        JsonObject cache = new JsonObject();
        cache.add(OpsCacheSchema.SILENT_FAILS, block);
        return cache;
    }

    private static List<String> kinds(JsonObject cache) {
        List<String> out = new ArrayList<>();
        raise(cache).stream().filter(r -> r.ruleId().startsWith("issue.known.")).forEach(r -> out.add(r.ruleId()));
        return out;
    }

    @TestFactory
    Stream<DynamicTest> oneRowForOneError() {
        return all("oneRow").map(c -> DynamicTest.dynamicTest(id(c), () -> {
            List<String> log = strings(c, "lines");
            assertTrue(LogFatalCrash.builtin().fromBootWindow(log, log.stream().anyMatch(l -> l.contains("]: Done (")), false, IDS)
                    .isPresent(), "the crash row");
            assertEquals(List.of(), rows(log));
        }));
    }

    @TestFactory
    Stream<DynamicTest> aSurvivedErrorKeepsItsRow() {
        return all("stays").map(c -> DynamicTest.dynamicTest(id(c), () -> {
            List<JsonObject> found = rows(strings(c, "lines"));
            assertEquals(List.of("known." + c.get("known").getAsString()),
                    found.stream().map(r -> r.get("kind").getAsString()).toList());
            if (c.has("count")) {
                assertEquals(c.get("count").getAsInt(), found.get(0).get("count").getAsInt());
            }
        }));
    }

    /** One scan or two polls, cut anywhere: the crash row alone, and a row that was raised is gone. */
    @TestFactory
    Stream<DynamicTest> whereverThePollsCutTheLog() {
        return all("oneRow").map(c -> DynamicTest.dynamicTest(id(c), () -> {
            List<String> log = strings(c, "lines");
            for (int cut = 1; cut < log.size(); cut++) {
                assertEquals(List.of(), kinds(twoPolls(id(c), log, cut)), "cut " + cut);
            }
        }));
    }

    /** The fatal block lists another mod, so the crash row does not tell this error. The row is there after the last poll. */
    @TestFactory
    Stream<DynamicTest> aModTheListLeavesOutKeepsItsRowInAnyPoll() {
        return all("stays").filter(c -> id(c).startsWith("failedModNotInTheList")).map(c -> DynamicTest.dynamicTest(id(c), () -> {
            List<String> log = strings(c, "lines");
            for (int cut = 1; cut < log.size(); cut++) {
                assertEquals(List.of("issue.known." + c.get("known").getAsString()), kinds(twoPolls(id(c), log, cut)), "cut " + cut);
            }
        }));
    }

    private JsonObject twoPolls(String name, List<String> log, int cut) throws Exception {
        Path server = Files.createDirectories(tmp.resolve(name + cut + "/logs")).getParent();
        Path state = Files.createDirectories(tmp.resolve(name + cut + "-w")).resolve(".watchtower-state.json");
        Path file = server.resolve("logs/latest.log");
        Files.writeString(file, String.join("\n", log.subList(0, cut)) + "\n", StandardCharsets.UTF_8);
        Instant at = Instant.now();
        JsonObject cache = cacheOf(ModWriters.mergeSilentFails(new JsonObject(),
                OpsLogTailScanner.scanIncremental(server.toString(), state, 100, 0, at).silentFails()));
        Files.writeString(file, String.join("\n", log.subList(cut, log.size())) + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        cache = cacheOf(ModWriters.mergeSilentFails(cache,
                OpsLogTailScanner.scanIncremental(server.toString(), state, 100, 0, at.plusSeconds(60)).silentFails()));
        return cacheOf(ModWriters.mergeSilentFails(cache,
                OpsLogTailScanner.scanIncremental(server.toString(), state, 100, 0, at.plusSeconds(900)).silentFails()));
    }

    /** The issue that a survived error raised is resolved in the save in which the crash tells the same error. */
    @Test
    void aRaisedIssueClosesWhenTheCrashTellsIt() {
        JsonObject stays = all("stays").filter(c -> id(c).equals("survivedConfig")).findFirst().orElseThrow();
        JsonObject stop = all("oneRow").filter(c -> id(c).equals("configAtTheFatalLine")).findFirst().orElseThrow();
        JsonObject doc = cacheOf(ModWriters.mergeSilentFails(new JsonObject(), rows(strings(stays, "lines"))));
        IssuesLiveStore.writeAll(doc, raise(doc), "2026-12-01T10:00:00Z");
        assertEquals(1, active(doc));
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(IDS);
        List<JsonObject> told = new ArrayList<>();
        LogKnownIssues.Rows rows = new LogKnownIssues.Rows(told, new LinkedHashSet<>());
        strings(stop, "lines").forEach(l -> rows.add(scan.line(l), null));
        rows.add(scan.finish(), null);
        told.addAll(rows.told());
        assertEquals(0, ModWriters.mergeSilentFails(doc, told).size());
        assertEquals(0, active(doc));
    }

    private static long active(JsonObject doc) {
        return IssuesLiveStore.activeOnly(IssuesLiveStore.readAll(doc)).stream().map(IssuesLiveRecord::ruleId)
                .filter(r -> r.startsWith("issue.known.")).count();
    }

    private static JsonObject scanned(Path server) {
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new JsonArray());
        LogScanner.scanLogs(server.toString(), staging, 0, ReportConfig.builder().build(), ReportProgress.NOOP, Instant.now());
        return staging;
    }

    @TestFactory
    Stream<DynamicTest> outOfMemory() {
        return all("oom").map(c -> DynamicTest.dynamicTest(id(c), () -> {
            Path logs = Files.createDirectories(tmp.resolve(id(c) + "/logs"));
            Files.writeString(logs.resolve("latest.log"), String.join("\n", strings(c, "lines")) + "\n", StandardCharsets.UTF_8);
            JsonObject mc = scanned(logs.getParent()).getAsJsonObject("minecraft");
            assertEquals(c.get("want").getAsBoolean(), mc.has("oom_in_logs") && mc.get("oom_in_logs").getAsBoolean());
        }));
    }

    @TestFactory
    Stream<DynamicTest> modLog() {
        return all("modlog").map(c -> DynamicTest.dynamicTest(id(c), () -> {
            ModLogAnalyzer a = new ModLogAnalyzer(IDS);
            a.processLine(c.get("line").getAsString());
            a.finish();
            assertEquals(new JsonArray(), a.toJsonArray());
        }));
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static JsonArray issues(String modRows) {
        JsonObject staging = JsonParser.parseString("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"mod_log_errors\":"
                + modRows + "}}").getAsJsonObject();
        return FactsBuilder.buildFacts(staging, Instant.parse("2026-12-01T10:00:00Z"), limits()).getAsJsonArray("issues");
    }

    @Test
    void anUnprovenLineRaisesNoUpdateConflict() {
        ModLogAnalyzer a = new ModLogAnalyzer(IDS);
        a.processLine("[01Dec2026 10:00:30.000] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: "
                + "<Bob> Mod loading has failed. Mod (betamod) has failed to load");
        a.finish();
        for (JsonElement e : issues(a.toJsonArray().toString())) {
            if (e.getAsJsonObject().get("id").getAsString().equals("issue.mod.update-conflict")) {
                assertEquals("info", e.getAsJsonObject().get("severity").getAsString());
            }
        }
    }

    @Test
    void noInternalNameIsShownAsAMod() {
        for (String id : List.of("client_noise", "unknown", "multiple")) {
            String rows = "[{\"mod_id\":\"" + id + "\",\"total\":3,\"by_category\":{\"client_on_server\":3},\"top_category\":\"client_on_server\"},"
                    + "{\"mod_id\":\"" + id + "\",\"total\":3,\"by_category\":{\"mod_load_failed\":3},\"top_category\":\"mod_load_failed\"}]";
            JsonObject optional = JsonParser.parseString("{\"mod_log_errors\":" + rows + "}").getAsJsonObject();
            assertEquals(0, ModIssueAdvisor.analyze(optional, limits()).recommendations().size(), id);
            assertFalse(issues(rows).toString().contains("client_noise"), id);
        }
    }

    /** An older version wrote a report row. The first live scan reads the file whole, so nothing of the old answer stays. */
    @Test
    void anOlderReportRowLeavesNothingBehind() throws Exception {
        String file = "crash-2026-12-01_10.00.00-server.txt";
        Path server = Files.createDirectories(tmp.resolve("m2/crash-reports")).getParent();
        JsonObject c = all("cases").filter(x -> id(x).equals("strangerFrameReport")).findFirst().orElseThrow();
        Files.writeString(server.resolve("crash-reports").resolve(file), c.get("text").getAsString(), StandardCharsets.UTF_8);
        JsonObject row = JsonParser.parseString("{\"file\":\"" + file + "\",\"mtime\":1,\"source\":\"report\",\"failure_kind\":\"mod_runtime\","
                + "\"rule_id\":\"crash.mod.runtime\",\"category\":\"mod\",\"primary_mod_id\":\"alphamod\",\"suspect_mod_id\":\"alphamod\","
                + "\"summary\":\"The crash points to mod alphamod.\",\"plain_english\":\"The crash points to mod alphamod.\"}").getAsJsonObject();
        JsonArray entries = new JsonArray();
        entries.add(row);
        JsonObject block = new JsonObject();
        block.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        JsonObject prior = new JsonObject();
        prior.add(OpsCacheSchema.CRASHES, block);
        JsonObject now = CacheBlocks.buildCrashesBlock(CrashMtimeScanner.scan(server.toString(), server.resolve("state.json"), true, true),
                "scan", prior).getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES).get(0).getAsJsonObject();
        assertFalse(now.toString().contains("points to mod"), now.toString());
        assertFalse(now.toString().contains("mod_runtime"), now.toString());
    }

    /** A saved row of an older version still has a mod beside a kind that is no mod's. */
    @Test
    void noReaderNamesAModForAHostCrash() {
        JsonObject row = JsonParser.parseString("{\"file\":\"crash-x.txt\",\"mtime\":" + Instant.now().getEpochSecond()
                + ",\"failure_kind\":\"host_resource\",\"primary_mod_id\":\"alphamod\",\"exception\":\"x\"}").getAsJsonObject();
        JsonArray entries = new JsonArray();
        entries.add(row);
        JsonObject block = new JsonObject();
        block.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        JsonObject cache = new JsonObject();
        cache.add(OpsCacheSchema.CRASHES, block);
        assertFalse(SupportFactsMapper.fromOpsCache(cache,
                new SupportFactsMapper.Context("/srv", "h", "neoforge", null, true, 30)).toString().contains("alphamod"));
        assertFalse(WeeklyDigestBuilder.build(cache, new JsonObject(), List.of(), null, "auto",
                WeeklyDigestBuilder.Settings.defaults(), Instant.now(), limits()).toString().contains("alphamod"));
    }
}
