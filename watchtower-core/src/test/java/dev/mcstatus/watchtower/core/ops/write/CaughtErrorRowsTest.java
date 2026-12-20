package dev.mcstatus.watchtower.core.ops.write;

import static dev.mcstatus.watchtower.core.ops.LiveRuleSupport.raise;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.CrashStack;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.ModLogAnalyzer;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.storage.SqliteSchema;
import dev.mcstatus.watchtower.core.storage.SqliteTestSupport;
import dev.mcstatus.watchtower.core.storage.SqliteWriter;
import dev.mcstatus.watchtower.core.storage.StorageTestHooks;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Errors the server caught, plugin errors, boots that ended in the main thread, loggers that are no mod. The cases
 * are samples/rulebook-conformance/ll4-task13.json, shared with web/dr-viewer/analyze/logKnownIssues.caughtErrors.test.mjs.
 */
class CaughtErrorRowsTest {

    private static final JsonObject SHARED = shared();
    private static final Set<String> IDS = new LinkedHashSet<>(strings(SHARED, "installed"));
    private static final LogFatalCrash BOOK = LogFatalCrash.builtin();
    private static final Pattern DONE = Pattern.compile("^\\[[^\\]]+\\] \\[[^\\]]+/INFO\\].*: Done \\(");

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
                Path f = p.resolve("samples/rulebook-conformance/ll4-task13.json");
                if (Files.isRegularFile(f)) {
                    return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
                }
            }
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        throw new AssertionError("ll4-task13.json not found");
    }

    private static List<String> strings(JsonObject c, String key) {
        List<String> out = new ArrayList<>();
        if (c.has(key)) {
            c.getAsJsonArray(key).forEach(e -> out.add(e.getAsString()));
        }
        return out;
    }

    private static Stream<JsonObject> all(String key) {
        return SHARED.getAsJsonArray(key).asList().stream().map(JsonElement::getAsJsonObject);
    }

    private static List<String> lines(String id) {
        return strings(all("cases").filter(c -> c.get("id").getAsString().equals(id)).findFirst().orElseThrow(), "lines");
    }

    private static List<LogKnownIssues.Hit> hits(List<String> lines, Set<String> installed) {
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(installed);
        List<LogKnownIssues.Hit> out = new ArrayList<>();
        lines.forEach(l -> out.addAll(scan.line(l)));
        out.addAll(scan.finish());
        return out;
    }

    private static List<JsonObject> rows(List<String> lines) {
        List<JsonObject> rows = new ArrayList<>();
        new LogKnownIssues.Rows(rows, new LinkedHashSet<>()).add(hits(lines, null), null);
        return rows;
    }

    private static JsonArray merged(List<JsonObject> rows) {
        return ModWriters.mergeSilentFails(new JsonObject(), rows);
    }

    private static JsonObject cacheOf(JsonArray entries) {
        JsonObject block = new JsonObject();
        block.add(OpsCacheSchema.SILENT_FAILS_ENTRIES, entries);
        JsonObject cache = new JsonObject();
        cache.add(OpsCacheSchema.SILENT_FAILS, block);
        return cache;
    }

    /** The one row of this rule, whatever its key is. */
    private static IssuesLiveRecord one(List<IssuesLiveRecord> rows, String rule) {
        List<IssuesLiveRecord> hit = rows.stream().filter(r -> rule.equals(r.ruleId())).toList();
        assertEquals(1, hit.size(), rows.stream().map(IssuesLiveRecord::id).toList().toString());
        return hit.getFirst();
    }

    private static Optional<JsonObject> crash(List<String> lines, Set<String> installed) {
        return BOOK.fromBootWindow(lines, lines.stream().anyMatch(l -> DONE.matcher(l).find()), false, installed);
    }

    @TestFactory
    Stream<DynamicTest> knownIssues() {
        return all("cases").map(c -> DynamicTest.dynamicTest(c.get("id").getAsString(), () -> {
            List<String> installed = strings(c, "installed");
            Map<String, JsonObject> out = new LinkedHashMap<>();
            for (LogKnownIssues.Hit h : hits(strings(c, "lines"), installed.isEmpty() ? null : Set.copyOf(installed))) {
                String key = h.id() + "|" + (h.mod() == null ? "" : h.mod());
                if (h.drop()) {
                    out.remove(key);
                    continue;
                }
                JsonObject o = new JsonObject();
                o.addProperty("id", h.id());
                o.addProperty("mod", h.mod());
                if (h.count() > 0) {
                    o.addProperty("count", h.count());
                }
                out.put(key, o);
            }
            JsonArray got = new JsonArray();
            out.values().forEach(got::add);
            assertEquals(c.getAsJsonArray("hits"), got);
        }));
    }

    @TestFactory
    Stream<DynamicTest> crashRows() {
        return all("crash").map(c -> DynamicTest.dynamicTest(c.get("id").getAsString(), () -> {
            Optional<JsonObject> got = crash(strings(c, "lines"), IDS);
            if (c.get("row").isJsonNull()) {
                assertTrue(got.isEmpty(), got.toString());
                return;
            }
            JsonElement mod = c.getAsJsonObject("row").get("mod");
            assertEquals(mod.isJsonNull() ? null : mod.getAsString(),
                    got.orElseThrow().has("primary_mod_id") ? got.get().get("primary_mod_id").getAsString() : null);
        }));
    }

    @TestFactory
    Stream<DynamicTest> modLog() {
        return all("modlog").map(c -> DynamicTest.dynamicTest(c.get("id").getAsString(), () -> {
            ModLogAnalyzer a = new ModLogAnalyzer(c.has("installed") ? Set.copyOf(strings(c, "installed")) : IDS);
            a.processLine(c.get("line").getAsString());
            a.finish();
            List<String> named = new ArrayList<>();
            a.toJsonArray().forEach(e -> named.add(e.getAsJsonObject().get("mod_id").getAsString()));
            assertEquals(c.get("mod").isJsonNull() ? List.of() : List.of(c.get("mod").getAsString()), named);
            if (c.get("mod").isJsonNull()) {
                ModLogAnalyzer unknown = new ModLogAnalyzer(Set.of());
                unknown.processLine(c.get("line").getAsString());
                unknown.finish();
                unknown.toJsonArray().forEach(e -> assertEquals("gone", e.getAsJsonObject().get("mod_id").getAsString()));
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> oneRow() {
        return all("oneRow").map(c -> DynamicTest.dynamicTest(c.get("id").getAsString(), () -> {
            List<String> log = strings(c, "lines");
            assertEquals(List.of(), rows(log).stream().filter(r -> r.get("kind").getAsString().equals("known.handler-error")).toList());
            JsonObject got = crash(log, IDS).orElseThrow();
            assertEquals(c.get("mod").isJsonNull() ? null : c.get("mod").getAsString(),
                    got.has("primary_mod_id") ? got.get("primary_mod_id").getAsString() : null);
        }));
    }

    private static List<String> oneRowLines(String id) {
        return strings(all("oneRow").filter(c -> c.get("id").getAsString().equals(id)).findFirst().orElseThrow(), "lines");
    }

    /** The saved rows after the log was read in two polls, cut before this line. A quiet time follows a whole record. */
    private JsonObject twoPolls(String name, List<String> log, int cut) throws Exception {
        Path server = Files.createDirectories(tmp.resolve(name + cut + "/logs")).getParent();
        Path state = Files.createDirectories(tmp.resolve(name + cut + "-w")).resolve(".watchtower-state.json");
        Path file = server.resolve("logs/latest.log");
        Files.writeString(file, String.join("\n", log.subList(0, cut)) + "\n", StandardCharsets.UTF_8);
        Instant at = Instant.now();
        JsonObject cache = cacheAfter(new JsonObject(),
                OpsLogTailScanner.scanIncremental(server.toString(), state, 100, 0, at).silentFails());
        if (log.get(cut).startsWith("[")) {
            cache = cacheAfter(cache, OpsLogTailScanner.scanIncremental(server.toString(), state, 100, 0, at.plusSeconds(600)).silentFails());
        }
        Files.writeString(file, String.join("\n", log.subList(cut, log.size()))
                + "\n[01Dec2026 10:00:00.000] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: hello\n",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        return cacheAfter(cache, OpsLogTailScanner.scanIncremental(server.toString(), state, 100, 0, at.plusSeconds(700)).silentFails());
    }

    /** One scan or two polls, cut anywhere: the crash row alone. */
    @Test
    void aStopTellsTheErrorWhereverThePollsCutTheLog() throws Exception {
        for (String id : List.of("noMessage", "busThenFailedToStart", "busThenMainThread", "busThenDatapacks", "stopWithoutABootLine")) {
            List<String> log = oneRowLines(id);
            for (int cut = 1; cut < log.size(); cut++) {
                JsonObject cache = twoPolls(id, log, cut);
                assertFalse(shown(cache), id + " cut " + cut + " " + cache);
            }
        }
    }

    @Test
    void aBootThatWaitsForDoneIsCarriedOverThePolls() throws Exception {
        List<String> ended = new ArrayList<>(oneRowLines("taskErrorEndsTheBoot"));
        ended.addFirst("[01Dec2026 10:00:00.000] [main/INFO] [x/]: ModLauncher starting");
        for (int cut = 1; cut < ended.size(); cut++) {
            assertFalse(shown(twoPolls("ended", ended, cut)), "cut " + cut);
        }
        List<String> over = oneRowLines("overflowInABoot");
        List<String> worked = new ArrayList<>(over);
        worked.add("[01Dec2026 10:00:00.000] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: Done (5.1s)! For help");
        for (int cut = 1; cut < over.size(); cut += 7) {
            assertFalse(shown(twoPolls("over", over, cut)), "cut " + cut);
            assertTrue(shown(twoPolls("worked", worked, cut)), "cut " + cut);
        }
        assertTrue(shown(twoPolls("workedLast", worked, worked.size() - 1)));
    }

    /** A saved row of an error at another place of the same mod stays, and a report text with no message tells nothing. */
    @Test
    void anotherErrorWithTheSameTextStays() throws Exception {
        List<String> log = lines("stoppedOnTheSameTextElsewhere");
        for (int cut = 1; cut < log.size(); cut++) {
            assertTrue(shown(twoPolls("same", log, cut)), "cut " + cut);
        }
        JsonObject cache = cacheOf(merged(rows(log)));
        long now = Instant.now().getEpochSecond();
        for (String text : List.of("java.util.ConcurrentModificationException", "java.util.ConcurrentModificationException: null")) {
            assertTrue(shown(withCrash(cache, "alphamod", text, now)), text);
        }
    }

    private static final String SECRET = "player Bob at 203.0.113.9 in /home/bob/srv";

    /** Only hashes of masked text are kept, nothing of it leaves the server, and the hash is the same over a poll boundary. */
    @Test
    void noTextOfAnErrorIsKept() throws Exception {
        List<String> log = new ArrayList<>(oneRowLines("stopWithoutABootLine").stream().map(l -> l.replace("boom", SECRET)).toList());
        List<String> issue = log.subList(0, log.stream().map(l -> l.contains("Encountered")).toList().indexOf(true));
        JsonArray entries = merged(rows(issue));
        JsonArray ids = entries.get(0).getAsJsonObject().getAsJsonArray("errors").get(0).getAsJsonArray();
        assertEquals(3, ids.size());
        ids.forEach(e -> assertTrue(e.getAsString().matches("[0-9a-f]{16}"), e.toString()));
        JsonObject doc = cacheOf(entries);
        String pack = SupportComposer.opsPackText(doc);
        assertFalse(pack.contains("\"errors\"") || pack.contains("errors_more"), pack);
        assertTrue(doc.toString().contains("\"errors\""), "the document itself is not changed");
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(null);
        issue.subList(0, issue.size() - 2).forEach(scan::line);
        String state = scan.pendingState().toString();
        assertTrue(state.contains("alphamod"), state);
        assertFalse(state.contains("203.0.113.9") || state.contains("/home/bob"), state);
        for (int cut = 1; cut < log.size(); cut++) {
            assertFalse(shown(twoPolls("secret", log, cut)), "cut " + cut);
        }
        JsonObject report = withCrash(doc, "alphamod", "java.lang.NullPointerException: "
                + dev.mcstatus.watchtower.core.report.SupportRedactor.redactLine(SECRET), Instant.now().getEpochSecond());
        assertFalse(shown(report), "a report row shows the masked text");
    }

    /** The issue is resolved in the save that stores the crash, on both engines, and other issues are left alone. */
    @Test
    void noReaderSeesTheIssueAndTheCrash() throws Exception {
        resolvedAtOnce(new JsonOpsStore(tmp.resolve("ops.json"), tmp.resolve("s1.json")));
        java.sql.Connection c = SqliteTestSupport.openFile(tmp.resolve("w.db"));
        SqliteSchema.createVersion1(c);
        SqliteWriter writer = new SqliteWriter(c, SqliteTestSupport.loadRealDriver());
        writer.start();
        try {
            resolvedAtOnce(SqliteOpsStore.open(writer, tmp.resolve("s2.json")));
        } finally {
            StorageTestHooks.closeWriter(writer);
        }
    }

    private void resolvedAtOnce(OpsStore store) throws Exception {
        List<String> log = new ArrayList<>(lines("eventWithListeners"));
        lines("eventWithListeners").forEach(l -> log.add(l.replace("alphamod", "betamod")));
        OpsCacheSave.save(store, save -> {
            JsonObject doc = save.document();
            doc.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            cacheOf(merged(rows(log))).entrySet().forEach(e -> doc.add(e.getKey(), e.getValue()));
            IssuesLiveStore.writeAll(doc, raise(doc), "2026-12-01T10:00:00Z");
        });
        assertEquals(Set.of("alphamod", "betamod"), active(store));
        OpsCacheSave.save(store, save -> withCrash(new JsonObject(), "alphamod", BOOM, Instant.now().getEpochSecond())
                .entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue())));
        assertEquals(Set.of("betamod"), active(store));
        IssuesLiveRecord gone = IssuesLiveStore.readAll(store.readDocument()).stream().filter(r -> r.id().endsWith(".alphamod"))
                .findFirst().orElseThrow();
        assertEquals("superseded", gone.resolvedReason());
        // The log tells the other one: the server stopped on it.
        List<String> stop = new ArrayList<>(lines("stoppedOnIt").stream().map(l -> l.replace("alphamod", "betamod")).toList());
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(null);
        List<JsonObject> told = new ArrayList<>();
        LogKnownIssues.Rows rows = new LogKnownIssues.Rows(told, new LinkedHashSet<>());
        stop.forEach(l -> rows.add(scan.line(l), null));
        rows.add(scan.finish(), null);
        told.addAll(rows.told());
        OpsCacheSave.save(store, save -> save.document().getAsJsonObject(OpsCacheSchema.SILENT_FAILS)
                .add(OpsCacheSchema.SILENT_FAILS_ENTRIES, ModWriters.mergeSilentFails(save.document(), told)));
        assertEquals(Set.of(), active(store));
        assertEquals(0, store.readDocument().getAsJsonObject(OpsCacheSchema.SILENT_FAILS)
                .getAsJsonArray(OpsCacheSchema.SILENT_FAILS_ENTRIES).size());
    }

    /** The unnamed row closes by the key its rule gives it, and the rows of mods stay open. The other way round too. */
    @Test
    void theUnnamedIssueResolvesAtOnceAndOnlyThatOne() {
        List<String> log = new ArrayList<>(lines("classForName"));
        log.addAll(lines("eventWithListeners"));
        lines("eventWithListeners").forEach(l -> log.add(l.replace("alphamod", "alpha_mod")));
        JsonArray entries = merged(rows(log));
        JsonObject doc = cacheOf(entries);
        IssuesLiveStore.writeAll(doc, raise(doc), "2026-12-01T10:00:00Z");
        assertEquals(Set.of("known-handler-error", "alphamod", "alpha-mod"), activeIn(doc));
        for (JsonElement e : entries) {
            JsonObject row = e.getAsJsonObject();
            String mod = row.has("mod_id") ? row.get("mod_id").getAsString().replace('_', '-') : "known-handler-error";
            JsonObject one = doc.deepCopy();
            dev.mcstatus.watchtower.core.ops.issues.ToldIssues.resolve(one, row, Instant.now());
            Set<String> left = new java.util.TreeSet<>(activeIn(doc));
            assertTrue(left.remove(mod), mod);
            assertEquals(left, activeIn(one), mod);
        }
    }

    private static Set<String> active(OpsStore store) throws Exception {
        return activeIn(store.readDocument());
    }

    private static Set<String> activeIn(JsonObject doc) {
        Set<String> out = new java.util.TreeSet<>();
        for (IssuesLiveRecord r : IssuesLiveStore.activeOnly(IssuesLiveStore.readAll(doc))) {
            if (r.ruleId().startsWith("issue.known.handler-error")) {
                out.add(r.id().substring(r.id().lastIndexOf('.') + 1));
            }
        }
        return out;
    }

    /** A log that rolled over at midnight has no Done line. The time grows with the number of errors, not with its square. */
    @Test
    void manyTaskErrorsAreReadInLinearTime() {
        List<String> one = new ArrayList<>(List.of("[01Dec2026 10:00:00.000] [Server thread/ERROR] "
                + "[net.minecraft.util.thread.BlockableEventLoop/FATAL]: Error executing task on Server",
                "java.lang.NullPointerException: boom"));
        for (int i = 0; i < 40; i++) {
            one.add("\tat TRANSFORMER/alphamod@1.0/com.alphamod.A.b(X.java:1) ~[alphamod-1.0.jar%23300!/:?] {re:classloading}");
        }
        long[] took = new long[5];
        for (int n : new int[] {1, 1, 4}) {
            List<String> log = new ArrayList<>();
            for (int i = 0; i < n * 1000; i++) {
                log.addAll(one);
            }
            long t = System.nanoTime();
            assertTrue(BOOK.fromBootWindow(log, false, false, IDS).isEmpty());
            took[n] = System.nanoTime() - t;
        }
        assertTrue(took[4] < 10 * Math.max(took[1], 20_000_000L), took[1] + " " + took[4]);
    }

    @Test
    void aCaughtErrorIsAWarningIssueAndNoCrash() {
        List<String> log = lines("eventWithListeners");
        IssuesLiveRecord row = one(raise(cacheOf(merged(rows(log)))), "issue.known.handler-error");
        assertEquals("warning", row.severity());
        assertEquals(IssuesLiveSchema.STATUS_OPEN, row.status());
        assertTrue(row.id().endsWith("alphamod"), row.id());
        assertTrue(crash(log, IDS).isEmpty());
        one(raise(cacheOf(merged(rows(lines("classForName"))))), "issue.known.handler-error-unnamed");
        one(raise(cacheOf(merged(rows(lines("pluginEvent"))))), "issue.known.plugin-error");
    }

    @Test
    void aServerThatStoppedOnItHasNoIssueRow() {
        for (String id : List.of("stoppedOnIt", "stoppedOnItSaved", "stoppedOnItWrapped")) {
            assertTrue(rows(lines(id)).isEmpty(), id);
        }
        assertEquals("alphamod", all("crash").filter(c -> c.get("id").getAsString().equals("stopAfterDone")).findFirst()
                .map(c -> crash(strings(c, "lines"), IDS).orElseThrow().get("primary_mod_id").getAsString()).orElseThrow());
    }

    @Test
    void theIssueGoesAwayWhenTheErrorStops() {
        JsonArray entries = merged(rows(lines("eventWithListeners")));
        assertEquals(1, ModWriters.mergeSilentFails(cacheOf(entries), List.of()).size());
        entries.get(0).getAsJsonObject().addProperty("last_seen_epoch",
                Instant.now().getEpochSecond() - (OpsCacheSchema.SILENT_FAIL_RETENTION_DAYS * 86400L + 60));
        JsonArray left = ModWriters.mergeSilentFails(cacheOf(entries), List.of());
        assertEquals(0, left.size());
        List<IssuesLiveRecord> before = raise(cacheOf(merged(rows(lines("eventWithListeners")))));
        one(before, "issue.known.handler-error");
        List<IssuesLiveRecord> quiet = raise(cacheOf(left), before, RulebookService.builtin(), "2026-11-09T12:20:00Z");
        List<IssuesLiveRecord> after = raise(cacheOf(left), quiet, RulebookService.builtin(), "2026-11-09T12:31:00Z");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(after, "issue.known.handler-error").status());
    }

    @Test
    void theCountNeverAddsWhatWasAlreadyRead() {
        List<JsonObject> rows = rows(lines("repeatsAreCounted"));
        JsonArray once = merged(rows);
        JsonArray twice = ModWriters.mergeSilentFails(cacheOf(once), rows);
        assertEquals(1, twice.size());
        assertEquals(once.get(0).getAsJsonObject().get("count"), twice.get(0).getAsJsonObject().get("count"));
    }

    private JsonObject cacheAfter(JsonObject cache, List<JsonObject> rows) {
        JsonObject next = cacheOf(ModWriters.mergeSilentFails(cache, rows));
        if (cache.has(OpsCacheSchema.CRASHES)) {
            next.add(OpsCacheSchema.CRASHES, cache.get(OpsCacheSchema.CRASHES));
        }
        return next;
    }

    private static JsonObject withCrash(JsonObject cache, String mod, String exception, long mtime) {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-2026-12-01_10.05.00-server.txt");
        row.addProperty("primary_mod_id", mod);
        row.addProperty("exception", exception);
        row.addProperty("mtime", mtime);
        JsonArray entries = new JsonArray();
        entries.add(row);
        JsonObject block = new JsonObject();
        block.add(OpsCacheSchema.CRASHES_ENTRIES, entries);
        JsonObject out = cache.deepCopy();
        out.add(OpsCacheSchema.CRASHES, block);
        return out;
    }

    private static boolean shown(JsonObject cache) {
        return raise(cache).stream().anyMatch(r -> r.ruleId().startsWith("issue.known.handler-error"));
    }

    private static final String BOOM = "java.lang.NullPointerException: boom";

    /** Issue poll, then a poll in which a crash report of the same error is there, then the rows. */
    @Test
    void aLaterReportOfTheSameErrorTakesTheIssueAway() {
        JsonObject cache = cacheOf(merged(rows(lines("eventWithListeners"))));
        assertTrue(shown(cache));
        long now = Instant.now().getEpochSecond();
        JsonObject after = withCrash(cache, "alphamod", BOOM, now);
        assertFalse(shown(after), "the reader hides it before the next log scan");
        JsonObject saved = cacheAfter(after, List.of());
        assertEquals(0, saved.getAsJsonObject(OpsCacheSchema.SILENT_FAILS).getAsJsonArray("entries").size());
        assertEquals(0, cacheAfter(after, rows(lines("eventWithListeners"))).getAsJsonObject(OpsCacheSchema.SILENT_FAILS)
                .getAsJsonArray("entries").size(), "a full scan of the same log does not bring it back");

        List<IssuesLiveRecord> before = raise(cache);
        List<IssuesLiveRecord> quiet = raise(after, before, RulebookService.builtin(), "2026-11-09T12:20:00Z");
        List<IssuesLiveRecord> gone = raise(after, quiet, RulebookService.builtin(), "2026-11-09T12:31:00Z");
        assertEquals(IssuesLiveSchema.STATUS_RESOLVED, one(gone, "issue.known.handler-error").status());

        assertTrue(shown(withCrash(cache, "betamod", BOOM, now)), "another mod");
        assertTrue(shown(withCrash(cache, "alphamod", "java.lang.IllegalStateException: boom", now)), "another error");
        assertTrue(shown(withCrash(cache, "alphamod", "", now)), "a crash row with no exception");
        assertTrue(shown(withCrash(cache, "alphamod", BOOM, 1000L)), "an older crash");
        JsonObject noMod = withCrash(cache, "alphamod", BOOM, now);
        noMod.getAsJsonObject(OpsCacheSchema.CRASHES).getAsJsonArray("entries").get(0).getAsJsonObject().remove("primary_mod_id");
        assertTrue(shown(noMod), "a crash with no mod");
    }

    /** The exception of a real report row is the text the issue row keeps for the same error, with and without causes. */
    @Test
    void theReportRowShowsTheTextTheIssueRowKeeps() {
        String frame = "\tat TRANSFORMER/alphamod@1.0/com.alphamod.Handler.on(X.java:1) ~[alphamod-1.0.jar%23300!/:?] {}";
        List<String> bare = List.of(BOOM, frame);
        List<String> caused = List.of("java.lang.RuntimeException: outer", frame, "Caused by: java.lang.IllegalStateException: mid",
                frame, "\t... 3 more", "Caused by: " + BOOM, frame, "\t... 5 more");
        for (List<String> stack : List.of(bare, caused)) {
            List<String> log = new ArrayList<>(lines("eventWithListeners").subList(0, 1));
            log.addAll(stack);
            log.add(lines("eventWithListeners").get(lines("eventWithListeners").size() - 1));
            JsonObject cache = cacheOf(merged(rows(log)));
            assertTrue(shown(cache));
            String report = "---- Minecraft Crash Report ----\n\nTime: 2026-12-01 10:05:00\nDescription: Ticking entity\n\n"
                    + String.join("\n", stack) + "\n\n\nA detailed walkthrough of the error\n";
            String text = dev.mcstatus.watchtower.core.collect.CrashDetails.parse(report).exception();
            assertFalse(shown(withCrash(cache, "alphamod", text, Instant.now().getEpochSecond())), text);
        }
    }

    @Test
    void aRowThatHoldsAnotherErrorStays() {
        List<String> two = new ArrayList<>(lines("eventWithListeners"));
        lines("eventWithListeners").forEach(l -> two.add(l.replace("boom", "bang")));
        JsonObject cache = cacheOf(merged(rows(two)));
        long now = Instant.now().getEpochSecond();
        assertTrue(shown(withCrash(cache, "alphamod", BOOM, now)));
        JsonObject first = cacheOf(merged(rows(lines("eventWithListeners"))));
        List<String> bang = lines("eventWithListeners").stream().map(l -> l.replace("boom", "bang")).toList();
        JsonObject later = cacheAfter(first, rows(bang));
        assertTrue(shown(withCrash(later, "alphamod", BOOM.replace("boom", "bang"), now)), "both errors are kept on the row");
        for (int i = 0; i < 12; i++) {
            String word = "boom" + i;
            later = cacheAfter(later, rows(lines("eventWithListeners").stream().map(l -> l.replace("boom", word)).toList()));
        }
        assertTrue(shown(withCrash(later, "alphamod", BOOM, now)), "more errors than are kept");
    }

    /** Issue poll, then a poll in which the server stops on the same error, through the log tail. */
    @Test
    void aLaterStopOfTheSameErrorTakesTheIssueAway() throws Exception {
        for (String id : List.of("stoppedOnIt", "stoppedOnItWrapped", "stoppedOnItSaved")) {
            List<String> log = lines(id);
            int stop = 0;
            while (stop < log.size() && !log.get(stop).contains("Encountered an unexpected exception")) {
                stop++;
            }
            assertTrue(stop > 0 && stop < log.size(), id);
            Path server = Files.createDirectories(tmp.resolve(id + "/logs")).getParent();
            Path state = Files.createDirectories(tmp.resolve(id + "-w")).resolve(".watchtower-state.json");
            Path file = server.resolve("logs/latest.log");
            Files.writeString(file, String.join("\n", log.subList(0, stop)) + "\n"
                    + "[01Dec2026 10:00:00.000] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: hello\n",
                    StandardCharsets.UTF_8);
            JsonObject cache = cacheAfter(new JsonObject(), OpsLogTailScanner.scanIncremental(server.toString(), state, 100).silentFails());
            assertTrue(shown(cache), id);
            Files.writeString(file, String.join("\n", log.subList(stop, log.size())) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.APPEND);
            List<JsonObject> second = OpsLogTailScanner.scanIncremental(server.toString(), state, 100).silentFails();
            assertFalse(shown(cacheAfter(cache, second)), id + " " + second);
            assertEquals(0, merged(second).size(), "the marker is never saved");
            JsonObject other = JsonParser.parseString(cache.toString().replace("alphamod", "othermod")).getAsJsonObject();
            assertTrue(shown(cacheAfter(other, second)), "another mod with the same error " + id);
        }
        List<JsonObject> found = rows(lines("stoppedOnAnother"));
        assertFalse(found.isEmpty());
        assertTrue(found.stream().noneMatch(r -> r.has("told_error")));
    }

    @Test
    void aRecordCutByAPollIsReadInTheNextPoll() throws Exception {
        List<String> log = lines("eventWithListeners");
        for (int cut = 1; cut < log.size(); cut++) {
            Path server = Files.createDirectories(tmp.resolve("s" + cut + "/logs")).getParent();
            Path state = Files.createDirectories(tmp.resolve("w" + cut)).resolve(".watchtower-state.json");
            Path file = server.resolve("logs/latest.log");
            Files.writeString(file, String.join("\n", log.subList(0, cut)) + "\n", StandardCharsets.UTF_8);
            List<JsonObject> seen = new ArrayList<>(
                    OpsLogTailScanner.scanIncremental(server.toString(), state, 100).silentFails());
            Files.writeString(file, String.join("\n", log.subList(cut, log.size())) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.APPEND);
            seen.addAll(OpsLogTailScanner.scanIncremental(server.toString(), state, 100).silentFails());
            assertEquals(1, seen.size(), "cut " + cut + " " + seen);
            assertEquals("alphamod", seen.get(0).get("mod_id").getAsString(), "cut " + cut);
            assertEquals(1, seen.get(0).get("count").getAsInt(), "cut " + cut);
        }
    }

    @Test
    void aRecordTooLongToCarryNamesNoMod() {
        List<String> log = lines("eventWithListeners");
        List<String> first = new ArrayList<>(log.subList(0, log.size() - 1));
        for (int i = 0; i < 500; i++) {
            first.add("\tat net.minecraft.A.b(X.java:" + i + ")");
        }
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(null);
        first.forEach(l -> assertTrue(scan.line(l).isEmpty()));
        JsonObject pending = scan.pendingState();
        assertTrue(pending.toString().length() < 400_000);
        LogKnownIssues.Scan next = LogKnownIssues.resume(LogKnownIssues.builtin(), pending, null);
        List<LogKnownIssues.Hit> hits = new ArrayList<>(next.line(log.get(log.size() - 1)));
        hits.addAll(next.finish());
        assertEquals(1, hits.size());
        assertEquals(null, hits.get(0).mod());
    }

    @Test
    void aBadStackOrStopItemIsAProblem() {
        assertEquals(List.of(), LogKnownIssues.problems(List.of("a-b warning stack line=x", "a-b warning stack line=y")));
        assertEquals(4, LogKnownIssues.problems(List.of("a-b warning stack line=x", "a-b warning line=y", "c-d info line=x",
                "c-d info line=y", "e-f info line=x", "e-f info stack line=y", "g-h info stack line=x", "g-h warning stack line=y")).size());
        assertEquals(1, LogKnownIssues.problems(List.of("a-b warning stack line=x near=y", "c-d info stop line=x",
                "e-f info stop bare line=x")).size());
    }

    @Test
    void thePatternsAreLinear() {
        LogKnownIssues.Scan scan = LogKnownIssues.builtin().newScan(null);
        for (String l : List.of("[".repeat(100_000), "[x/ERROR] [".repeat(9_000), "[a] [b/ERROR] [" + "EventBus/".repeat(11_000),
                "[a]" + " [b]".repeat(25_000))) {
            long t = System.nanoTime();
            scan.line(l);
            crash(List.of(l, l), IDS);
            CrashStack.caughtOwner(List.of(l, l), true);
            ModLogAnalyzer a = new ModLogAnalyzer(IDS);
            a.processLine(l);
            a.processLine("[ERROR] " + ".json:a from mod ".repeat(6_000));
            a.finish();
            assertFalse(System.nanoTime() - t > 2_000_000_000L);
        }
    }
}
