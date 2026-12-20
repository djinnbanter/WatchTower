package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.CrashReportScanner;
import dev.mcstatus.watchtower.core.collect.CrashStack;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.ops.CrashRowCarry;
import dev.mcstatus.watchtower.core.ops.write.CacheBlocks;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.util.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * LL4 task 10 round 3: one owner decision for the live crash row and the report row, and the inputs of the second review.
 * Names are made up. The DR twin of the log and report inputs is web/dr-viewer/analyze/ll4Task10Round3.test.mjs.
 */
class Ll4Task10Round3Test {

    private static final String FATAL = "[30Nov2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModLoader/]: Mod loading has failed";
    private static final String STOP = "[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server";
    private static final String HEADER = "---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\nDescription: ";
    private static final String HEAD = HEADER + "Exception in server tick loop\n\n";
    private static final String TAIL = "\n\nA detailed walkthrough of the error, its code path and all known details is as follows:\n"
            + "-----\n\n-- Head --\nThread: Server thread\nStacktrace:\n\tat java.base/java.lang.Thread.run(Thread.java:1583)\n"
            + "\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n\tMemory: 1000 bytes (1 MiB) / 2000 bytes (2 MiB) up to 3000 bytes (3 MiB)\n";
    private static final String NPE = "java.lang.NullPointerException: x";
    private static final String FILE = "crash-2026-11-30_10.00.00-server.txt";
    private static final List<String> IDS = List.of("alphamod", "betamod", "gammamod", "squaremap");

    @TempDir
    Path tmp;

    @BeforeEach
    void clean() {
        InstalledModIds.clearForTests();
    }

    private static String l(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private static String xf(String id, String cls) {
        return "\tat TRANSFORMER/" + id + "@1.0/" + cls + ".run(A.java:1)";
    }

    private static String mc(String cls, String method) {
        return "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft." + cls + "." + method + "(A.java:1)";
    }

    private static String mc(String cls) {
        return mc(cls, "tick");
    }

    private static final String ALPHA = xf("alphamod", "com.ex.alphamod.A");
    private static final String BETA = xf("betamod", "com.ex.betamod.B");

    private static String[] game(int n) {
        String[] out = new String[n];
        for (int i = 0; i < n; i++) {
            out[i] = mc("G" + i);
        }
        return out;
    }

    private static String many(String... lines) {
        return String.join("\n", lines);
    }

    private static String repeat(int n, String... lines) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.addAll(List.of(lines));
        }
        return String.join("\n", out);
    }

    // ------------------------------------------------------------------ the live row and the report row

    private Path server(String name, String report) throws Exception {
        Path server = tmp.resolve(name);
        Files.createDirectories(server.resolve("crash-reports"));
        Files.createDirectories(server.resolve("mods"));
        Files.writeString(server.resolve("crash-reports").resolve(FILE), report, StandardCharsets.UTF_8);
        for (String id : IDS) {
            try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(server.resolve("mods").resolve(id + "-1.0.jar")))) {
                z.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
                z.write(("[[mods]]\nmodId=\"" + id + "\"\nversion=\"1.0\"\n").getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
                z.putNextEntry(new ZipEntry(id + ".mixins.json"));
                z.write(("{\"package\":\"com.ex." + id + ".mixin\",\"mixins\":[\"M\"]}").getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return server;
    }

    /** File on disk, the background scan, the row the dashboard reads. */
    private static JsonObject live(Path server, JsonObject priorCache) throws Exception {
        CrashMtimeScanner.ScanResult scan = CrashMtimeScanner.scan(server.toString(), server.resolve("state.json"), true, true);
        JsonObject block = CacheBlocks.buildCrashesBlock(scan, "scan", priorCache);
        return block.getAsJsonArray("entries").get(0).getAsJsonObject();
    }

    private static JsonObject live(Path server) throws Exception {
        return live(server, null);
    }

    /** The same file, read by the report. */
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

    private static String str(JsonObject row, String key) {
        return Json.str(row, key, null);
    }

    private static final String NSME = "Caused by: java.lang.NoSuchMethodError: 'void com.ex.gammamod.api.Thing.run(int)'";

    /** name to {report, the mod both rows must name (null: none)}. */
    private static Map<String, String[]> shapes() {
        Map<String, String[]> out = new LinkedHashMap<>();
        // The three inputs of the review.
        out.put("the cause is in another mod", new String[] {HEAD + l("java.lang.RuntimeException: outer", ALPHA, mc("A"),
                "Caused by: " + NPE, BETA, mc("B")) + TAIL, "betamod"});
        out.put("two mods repeat in an overflow", new String[] {HEAD + l("java.lang.StackOverflowError: null",
                repeat(5, ALPHA, BETA)) + TAIL, null});
        out.put("the missing method is called by the inner mod", new String[] {HEAD + l("java.lang.RuntimeException: outer", ALPHA,
                NSME, BETA, mc("B")) + TAIL, "betamod"});
        out.put("one mod throws", new String[] {HEAD + l(NPE, mc("A"), ALPHA, mc("B")) + TAIL, "alphamod"});
        out.put("only the game", new String[] {HEAD + l(NPE, mc("A"), mc("B")) + TAIL, null});
        out.put("one mod owns the loop", new String[] {HEAD + l("java.lang.StackOverflowError: null",
                repeat(5, ALPHA, mc("A"))) + TAIL, "alphamod"});
        out.put("only the game repeats", new String[] {HEAD + l("java.lang.StackOverflowError: null",
                repeat(20, mc("A"), mc("B")), ALPHA) + TAIL, null});
        out.put("a class cast below the game", new String[] {HEAD + l(
                "java.lang.ClassCastException: class a.B cannot be cast to class c.D", mc("A"), ALPHA, BETA) + TAIL, null});
        out.put("one loading issue", new String[] {loadReport("alphamod"), "alphamod"});
        out.put("two loading issues", new String[] {loadReport("alphamod", "betamod"), null});
        out.put("a watchdog stall on a map mod", new String[] {HEADER + "Watching Server\n\n"
                + l("java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds (should be max 0.05)",
                mc("A"), xf("squaremap", "xyz.jpenilla.squaremap.Render"), mc("B")) + TAIL, "squaremap"});
        out.put("a worker of a dump", new String[] {HEADER + "Watching Server\n\n"
                + l("java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds (should be max 0.05)",
                mc("A"), mc("B")) + "\n\nA detailed walkthrough of the error, its code path and all known details is as follows:\n"
                + "-----\n\n-- Thread Dump --\nDetails:\n\tThreads: \"Server thread\" prio=8 Id=42 RUNNABLE\n" + mc("A")
                + "\n\n\"Worker-1\" prio=5 Id=43 WAITING\n" + ALPHA + "\n\n-- System Details --\n", null});
        out.put("a mixin handler threw", new String[] {HEAD + l(NPE, mc("Level", "handler$abc000$betamod$onTick"), mc("B")) + TAIL, "betamod"});
        out.put("a library throws below a mod", new String[] {HEAD + l("java.lang.IllegalStateException: x",
                xf("fabric_api_base", "net.fabricmc.fabric.impl.A"), ALPHA) + TAIL, "alphamod"});
        out.put("an out of memory stop", new String[] {HEAD + l("java.lang.OutOfMemoryError: Java heap space", mc("A")) + TAIL, null});
        out.put("a frame with no prefix", new String[] {HEAD + l("java.lang.RuntimeException: outer",
                "\tat com.ex.alphamod.A.run(A.java:1)", "Caused by: " + NPE, "\tat com.ex.betamod.B.run(B.java:1)") + TAIL, null});
        return out;
    }

    private static String loadReport(String... ids) {
        StringBuilder sb = new StringBuilder(HEADER).append("Mod loading failures have occurred; consult the issue messages for more details\n\n")
                .append("net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed\n\n\n")
                .append("A detailed walkthrough of the error, its code path and all known details is as follows:\n-----\n\n-- Head --\nThread: main\n\n");
        for (String id : ids) {
            sb.append("-- Mod loading issue for: ").append(id).append(" --\nDetails:\n\tMod file: /srv/mods/").append(id).append("-1.0.jar\n")
                    .append("\tFailure message: The Mod (").append(id).append(") has failed to load correctly\n\t\t").append(NPE).append('\n')
                    .append("\tException message: ").append(NPE).append("\nStacktrace:\n").append(xf(id, "com.ex." + id + ".A")).append("\n\n");
        }
        return sb.append("\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n").toString();
    }

    @Test
    void theLiveRowAndTheReportRowNameTheSameModKindAndTitle() throws Exception {
        int n = 0;
        for (Map.Entry<String, String[]> e : shapes().entrySet()) {
            Path server = server("s" + n++, e.getValue()[0]);
            JsonObject live = live(server);
            JsonObject deep = deep(server);
            String why = e.getKey() + "\nlive " + live + "\ndeep " + deep;
            assertEquals(e.getValue()[1], str(live, "primary_mod_id"), why);
            assertEquals(str(deep, "primary_mod_id"), str(live, "primary_mod_id"), why);
            assertEquals(str(deep, "suspect_mod_id"), str(live, "suspect_mod_id"), why);
            assertEquals(str(deep, "stall_mod_id"), str(live, "stall_mod_id"), why);
            assertEquals(str(deep, "failure_kind"), str(live, "failure_kind"), why);
            assertEquals(str(deep, "rule_id"), str(live, "rule_id"), why);
            assertEquals(CrashFixWords.title(deep), CrashFixWords.title(live), why);
            // The live row is told without the time of the file.
            assertEquals(str(deep, "plain_english").replace(" (" + str(deep, "time") + ")", ""), str(live, "plain_english"), why);
            if (e.getValue()[1] == null) {
                assertNull(str(live, "suspect_mod_id"), why);
            }
        }
        assertTrue(n >= 10);
    }

    @Test
    void theStepsOfClientOnlyModsStayAboveTheListStep() throws Exception {
        String client = "java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER";
        JsonObject row = deep(server("client", loadReport("alphamod", "betamod").replace(NPE, client)));
        assertEquals("mod_client_on_server", str(row, "failure_kind"), row.toString());
        assertEquals("2 mods failed to load: alphamod, betamod.", str(row, "plain_english"));
        String hints = row.getAsJsonArray("fix_hints").toString();
        assertTrue(hints.contains("alphamod loads client code") && hints.contains("betamod loads client code"), hints);
        assertTrue(hints.contains("one at a time"), hints);
    }

    /** A report longer than the 32,768 bytes the live scan reads. */
    private static String longReport(String end) {
        StringBuilder sb = new StringBuilder(HEAD).append("java.lang.RuntimeException: outer\n").append(ALPHA).append('\n');
        for (int i = 0; sb.length() < 40_000; i++) {
            sb.append(mc("G" + i)).append('\n');
        }
        return sb.append(end).append(TAIL).toString();
    }

    @Test
    void aCauseBelowTheHeadCapNamesNoneUntilTheReportReadsIt() throws Exception {
        Path server = server("cut", longReport(l("Caused by: " + NPE, BETA)));
        JsonObject live = live(server);
        assertNull(str(live, "primary_mod_id"), live.toString());
        assertNull(str(live, "suspect_mod_id"), live.toString());
        assertFalse((live.toString()).contains("alphamod"), live.toString());
        assertEquals("betamod", str(deep(server), "primary_mod_id"));
    }

    @Test
    void aWholeThrownStackNamesItsModWhenOnlyALaterSectionIsCut() throws Exception {
        StringBuilder sb = new StringBuilder(HEAD).append(l("java.lang.RuntimeException: outer", ALPHA, "Caused by: " + NPE, BETA))
                .append("\n\nA detailed walkthrough of the error, its code path and all known details is as follows:\n-----\n\n-- Block entity --\nDetails:\n");
        while (sb.length() < 40_000) {
            sb.append("\tName: some block // a.b.C\n");
        }
        Path server = server("cut2", sb.append(TAIL).toString());
        assertEquals("betamod", str(live(server), "primary_mod_id"));
        assertEquals("betamod", str(deep(server), "primary_mod_id"));
    }

    @Test
    void aCutHeadWithNoProvenModOrWithLoadingIssuesNamesNone() {
        String walk = "\n\nA detailed walkthrough of the error, its code path and all known details is as follows:\n-----\n\n-- Head --\nStacktrace:\n";
        assertNull(CrashReportParser.parse(HEAD + l(NPE, mc("A")) + walk + ALPHA + "\n", IDS, true).primaryModId());
        assertEquals("alphamod", CrashReportParser.parse(HEAD + l(NPE, mc("A")) + walk + ALPHA + "\n", IDS, false).primaryModId());
        String oneIssue = loadReport("alphamod");
        oneIssue = oneIssue.substring(0, oneIssue.indexOf("\n-- System Details"));
        assertNull(CrashReportParser.parse(oneIssue, IDS, true).primaryModId());
        assertEquals("alphamod", CrashReportParser.parse(oneIssue, IDS, false).primaryModId());
        // An abstract method needs the frames of the whole report. A caller on top of the thrown stack stands.
        String abs = HEAD + l("java.lang.AbstractMethodError: Receiver class com.ex.alphamod.A does not define or inherit an implementation"
                + " of the resolved method 'abstract void run()' of interface com.ex.gammamod.api.Thing.", mc("A"), ALPHA) + walk;
        assertNull(CrashReportParser.parse(abs, IDS, true).primaryModId());
        assertEquals("betamod", CrashReportParser.parse(HEAD + l("java.lang.RuntimeException: o", ALPHA, NSME, BETA) + walk, IDS, true).primaryModId());
    }

    @Test
    void aReportThatFitsTheCapExactlyIsNotCut() throws Exception {
        String text = HEAD + l("java.lang.RuntimeException: outer", ALPHA, "Caused by: " + NPE, BETA);
        StringBuilder sb = new StringBuilder(text);
        while (sb.length() < 32_768) {
            sb.append(' ');
        }
        assertEquals("betamod", str(live(server("exact", sb.toString())), "primary_mod_id"));
    }

    @Test
    void aFreshReadDropsTheModOfAnOlderRow() throws Exception {
        Path server = server("carry", shapes().get("two mods repeat in an overflow")[0]);
        for (String source : List.of("scan", "report")) {
            JsonObject row = live(server, prior(source));
            assertNull(str(row, "primary_mod_id"), source);
            assertNull(str(row, "suspect_mod_id"), source);
            assertNull(str(row, "stall_mod_id"), source);
        }
        // Only the head was read: the mod a report named from the whole file stays, the one of an older scan goes.
        Path cut = server("carrycut", longReport(l("Caused by: " + NPE, BETA)));
        assertEquals("gammamod", str(live(cut, prior("report")), "primary_mod_id"));
        assertNull(str(live(cut, prior("scan")), "primary_mod_id"));
        // A row that was not read again keeps what it had.
        assertFalse(CrashRowCarry.blocksModCarry("primary_mod_id", null, prior("scan")));
        assertFalse(CrashRowCarry.blocksModCarry("exception", CrashMtimeScanner.CrashEntry.OWNER_WHOLE, prior("scan")));
    }

    private static JsonObject prior(String source) {
        JsonObject row = new JsonObject();
        row.addProperty("file", FILE);
        row.addProperty("source", source);
        row.addProperty("primary_mod_id", "gammamod");
        row.addProperty("suspect_mod_id", "gammamod");
        row.addProperty("stall_mod_id", "squaremap");
        JsonArray entries = new JsonArray();
        entries.add(row);
        JsonObject crashes = new JsonObject();
        crashes.add("entries", entries);
        JsonObject cache = new JsonObject();
        cache.add("crashes", crashes);
        return cache;
    }

    @Test
    void theReportRowWithNoModClearsTheModOfTheLiveRow() throws Exception {
        Path server = server("rec", HEAD + l(NPE, ALPHA) + TAIL);
        JsonObject summary = new JsonObject();
        summary.addProperty("file", FILE);
        summary.addProperty("failure_kind", "unknown");
        JsonArray summaries = new JsonArray();
        summaries.add(summary);
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", summaries);
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", server.toString());
        JsonObject facts = new JsonObject();
        facts.add("meta", meta);
        facts.add("optional", optional);
        dev.mcstatus.watchtower.core.ops.InMemoryOpsStore store = new dev.mcstatus.watchtower.core.ops.InMemoryOpsStore();
        dev.mcstatus.watchtower.core.ops.OpsCacheWriter.reconcileFromFacts(store, server.resolve("state.json"),
                server.resolve("rollups.json"), facts, 24 * 365);
        JsonObject row = store.readDocument().getAsJsonObject("crashes").getAsJsonArray("entries").get(0).getAsJsonObject();
        assertNull(str(row, "primary_mod_id"), row.toString());
    }

    @Test
    void theNameOfAJarIsNotASecondGuessForACrashWithNoMod() {
        JsonObject row = new JsonObject();
        row.addProperty("file", FILE);
        row.addProperty("category", "mod");
        row.addProperty("mod_file", "alphamod-1.0.jar");
        JsonArray rows = new JsonArray();
        rows.add(row);
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", rows);
        JsonObject rec = new JsonObject();
        rec.addProperty("mod_id", "alphamod");
        rec.addProperty("category", "mod_load_failed");
        JsonArray recs = new JsonArray();
        recs.add(rec);
        FactsBuilder.enrichCrashModLinks(optional, recs);
        assertFalse(row.has("linked_mod_id"), row.toString());
        row.addProperty("suspect_mod_id", "alphamod");
        FactsBuilder.enrichCrashModLinks(optional, recs);
        assertEquals("alphamod", str(row, "linked_mod_id"));
    }

    // ------------------------------------------------------------------ R2-2: the end of a long log entry

    private static JsonObject logRow(Set<String> ids, String... lines) {
        List<String> all = new ArrayList<>();
        for (String line : lines) {
            all.addAll(List.of(line.split("\n")));
        }
        return LogFatalCrash.active().fromBootWindow(all, false, false, ids).orElseThrow();
    }

    private static String logMod(String... lines) {
        return str(logRow(Set.of(), lines), "primary_mod_id");
    }

    @Test
    void theCauseOfALogEntryIsReadPastTheExcerpt() {
        assertEquals("betamod", logMod(FATAL, "java.lang.RuntimeException: one", ALPHA, many(game(90)),
                "Caused by: java.lang.RuntimeException: two", ALPHA, many(game(90)), "Caused by: " + NPE, many(game(20)), BETA, STOP));
        assertEquals("betamod", logMod(FATAL, "java.lang.RuntimeException: one", ALPHA, many(game(198)), "Caused by: " + NPE, BETA, STOP));
        assertEquals("alphamod", logMod(FATAL, "java.lang.RuntimeException: one", ALPHA, many(game(198)), "Caused by: " + NPE, mc("A"), STOP));
        // The next entry still says nothing about this failure, and the excerpt keeps its size.
        assertEquals("alphamod", logMod(FATAL, NPE, ALPHA, many(game(300)), STOP, BETA));
        JsonObject row = logRow(Set.of(), FATAL, "java.lang.RuntimeException: one", ALPHA, many(game(300)), STOP);
        assertEquals(200, str(row, "log_excerpt").split("\n").length);
    }

    @Test
    void anEntryLongerThanTheBoundNamesNone() {
        String[] endless = game(CrashStack.MAX_LINES + 10);
        assertNull(logMod(FATAL, "java.lang.RuntimeException: one", ALPHA, many(endless), "Caused by: " + NPE, BETA, STOP));
        assertEquals("alphamod", logMod(FATAL, "java.lang.RuntimeException: one", ALPHA, many(game(CrashStack.MAX_LINES - 10)), STOP));
        // A long entry of another kind after the fatal one does not matter.
        assertEquals("alphamod", logMod(FATAL, NPE, ALPHA, STOP, many(endless)));
    }

    @Test
    void anEndlessEntryIsReadInTime() {
        List<String> lines = new ArrayList<>();
        lines.add(FATAL);
        lines.add("[30Nov2026 10:00:03.000] [main/WARN] [x/]: next");
        for (int i = 0; i < 20_000; i++) {
            lines.add("Mod loading has failed");
        }
        long t = System.nanoTime();
        LogFatalCrash.active().fromBootWindow(lines, false, false, Set.of("alphamod"));
        assertTrue((System.nanoTime() - t) / 1_000_000 < 3_000, "took " + (System.nanoTime() - t) / 1_000_000 + " ms");
    }

    // ------------------------------------------------------------------ R2-3: what repeats in an overflow

    private static CrashReportParser.ParsedCrash parse(String body, String... ids) {
        return CrashReportParser.parse(HEAD + body, List.of(ids));
    }

    private static String soe(String... frames) {
        return parse("java.lang.StackOverflowError: null\n" + l(frames), "alphamod", "betamod", "sodium").primaryModId();
    }

    @Test
    void onlyTheModWhoseFramesRepeatOwnsAnOverflow() {
        String sodium = xf("sodium", "net.caffeinemc.mods.sodium.A");
        assertNull(soe(repeat(20, mc("A"), mc("B")), ALPHA));
        assertNull(soe(repeat(20, sodium, xf("sodium", "net.caffeinemc.mods.sodium.B")), ALPHA));
        assertNull(soe(repeat(20, mc("A")), ALPHA, BETA));
        assertNull(soe(ALPHA, mc("A")));
        assertEquals("alphamod", soe(repeat(20, ALPHA)));
        assertEquals("alphamod", soe(repeat(20, ALPHA, mc("A")), BETA));
        assertNull(soe(repeat(20, ALPHA, BETA)));
        String log = logMod(FATAL, "java.lang.StackOverflowError: null", repeat(20, mc("A"), mc("B")), ALPHA, STOP);
        assertNull(log);
    }

    // ------------------------------------------------------------------ the minor findings

    @Test
    void aJstackDumpNamesNoWorkerMod() {
        for (String head : List.of("\"W\" #31 prio=5 tid=0x2 waiting", "\"W\" #31 [1234] daemon prio=5 os_prio=0 cpu=1.0ms tid=0x2 nid=0x4 waiting",
                "#31 \"W\" virtual", "\"W\" prio=5 Id=31 WAITING")) {
            assertNull(logMod(FATAL, NPE, mc("A"), head, ALPHA, STOP), head);
            assertNull(parse(l(NPE, mc("A"), "", head, ALPHA), "alphamod").primaryModId(), head);
        }
        assertEquals("alphamod", logMod(FATAL, NPE, mc("A"), "\"Server thread\" #31 prio=5 tid=0x2 waiting", ALPHA, STOP));
        assertEquals("alphamod", logMod(FATAL, "java.lang.IllegalStateException: \"W\" is not here", ALPHA, STOP));
    }

    @Test
    void aHandlerThatMetADiskOrDatabaseErrorIsNotNamed() {
        String handler = mc("Level", "handler$abc000$alphamod$onTick");
        for (String e : List.of("java.util.zip.ZipException: x", "java.sql.SQLException: x", "java.util.concurrent.TimeoutException: x")) {
            assertNull(parse(l(e, handler), "alphamod").primaryModId(), e);
        }
        assertEquals("alphamod", parse(l("java.util.ConcurrentModificationException: x", handler), "alphamod").primaryModId());
    }

    @Test
    void theBootstrapLayerIsNotAMod() {
        String boot = xf("mc-bootstrap", "com.ex.Boot");
        assertNull(parse(l(NPE, boot)).primaryModId());
        assertNull(logMod(FATAL, NPE, boot, STOP));
        assertEquals("alphamod", parse(l(NPE, boot, ALPHA)).primaryModId());
    }

    @Test
    void aFrameWithAKnotPrefixOrNoneReadsTheSame() {
        for (String p : List.of("knot//", "")) {
            String a = "\tat " + p + "com.ex.alphamod.A.run(A.java:1)";
            String b = "\tat " + p + "com.ex.betamod.B.run(B.java:1)";
            // No name by the words of a package: only the class is kept, for the jar class index (round 4).
            assertNull(parse(l(NPE, a), "alphamod", "betamod").primaryModId(), p);
            assertEquals("com.ex.alphamod.A", parse(l(NPE, a), "alphamod").owner().firstClass(), p);
            assertEquals("com.ex.betamod.B", parse(l("java.lang.RuntimeException: o", a, "Caused by: " + NPE, b), "alphamod").owner().firstClass(), p);
            JsonObject row = logRow(Set.of("alphamod", "betamod"), FATAL, NPE, a, STOP);
            assertNull(str(row, "primary_mod_id"), p);
            assertEquals("com.ex.alphamod.A", str(row, "first_class"), p);
        }
    }

    @Test
    void bareCarriageReturnsReadLikeLineFeeds() {
        String text = HEAD + l("java.lang.RuntimeException: outer", ALPHA, "Caused by: " + NPE, BETA) + "\n-- System Details --\n" + xf("gammamod", "com.ex.G");
        for (String end : List.of("\n", "\r\n", "\r")) {
            assertEquals("betamod", CrashReportParser.parse(text.replace("\n", end), IDS).primaryModId());
        }
        String plain = HEAD + l(NPE, mc("A")) + "\n-- System Details --\n" + ALPHA;
        for (String end : List.of("\n", "\r\n", "\r")) {
            assertNull(CrashReportParser.parse(plain.replace("\n", end), IDS).primaryModId());
        }
    }

    @Test
    void aLineOfProseIsNotAFrame() {
        assertNull(CrashStack.frameOfLine("at least one mod failed (see above)"));
        assertNull(CrashStack.frameOfLine("\tat first(sight)"));
        assertNotNull(CrashStack.frameOfLine("\tat LAYER PLUGIN/x@1/com.ex.A.run(A.java:1)"));
        assertNotNull(CrashStack.frameOfLine("\tat com.ex.A$$Lambda/0x0000012.run(Unknown Source)"));
        assertEquals("alphamod", parse(l(NPE, "at least one mod failed", mc("Level", "handler$abc000$alphamod$onTick")), "alphamod").primaryModId());
    }

    @Test
    void aSecondReportOrAPastedLogNamesNoMod() {
        String first = HEAD + l(NPE, mc("A")) + "\n\nA detailed walkthrough\n\n-- Head --\nThread: x\n";
        assertNull(CrashReportParser.parse(first + "\n" + HEAD + l(NPE, ALPHA), IDS).primaryModId());
        assertNull(CrashReportParser.parse(first + "\n[10:00:01] [main/ERROR]: x\n" + ALPHA + "\n", IDS).primaryModId());
        assertNull(CrashReportParser.parse(first + "\n[30Nov2026 10:00:01.000] [main/ERROR]: x\n" + ALPHA + "\n", IDS).primaryModId());
        assertNull(CrashReportParser.parse(first + "\n2026-11-30 10:00:01 x\n" + ALPHA + "\n", IDS).primaryModId());
        assertNull(CrashReportParser.parse(first + "\nDescription: y\n" + ALPHA + "\n", IDS).primaryModId());
        // A frame of the report's own later section still names its mod.
        assertEquals("alphamod", CrashReportParser.parse(first + "Stacktrace:\n" + ALPHA + "\n", IDS).primaryModId());
    }

    @Test
    void theLoadingIssueSectionsNameOneModOrListThemAll() {
        assertEquals("alphamod", CrashReportParser.parse(loadReport("alphamod"), IDS).primaryModId());
        CrashReportParser.ParsedCrash two = CrashReportParser.parse(loadReport("alphamod", "betamod"), IDS);
        assertNull(two.primaryModId());
        assertTrue(two.owner().unclear());
        assertEquals(List.of("alphamod", "betamod"), two.owner().failed());
        assertNull(CrashReportParser.parse(loadReport("neoforge"), IDS).primaryModId());
    }

    @Test
    void aVeryLongLineIsReadInTime() {
        String a = "A ".repeat(50_000);
        for (String line : List.of("\tat " + a, "\"" + a, "#1 \"" + a, "-- Mod loading issue for: " + a, "[10" + a, "\"W\" " + "p".repeat(100_000))) {
            long t = System.nanoTime();
            CrashStack.frameOfLine(line);
            CrashStack.threadOfLine(line);
            CrashReportParser.parse(HEAD + l(NPE, line), IDS);
            assertTrue((System.nanoTime() - t) / 1_000_000 < 600, line.substring(0, 20) + " took " + (System.nanoTime() - t) / 1_000_000);
        }
    }
}
