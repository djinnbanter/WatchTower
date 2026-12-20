package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.log.LogScanner;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R11 T16: one lag-line list; each scanner filters it and counts what it counted at HEAD. */
class LagLinesTest {

    // HEAD's patterns, copied from LogPatterns and the two scanners at 9974503.
    private static final Pattern HEAD_SHTREIMEL = Pattern.compile("shtreimel\\.lag", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEAD_TABTPS = Pattern.compile(
            "TabTPS.*MSPT|\\bMSPT\\b.*TabTPS", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEAD_WATCHDOG = Pattern.compile(
            "ServerHangWatchdog|\\bwatchdog\\b.*\\bFATAL\\b|\\bFATAL\\b.*\\bwatchdog\\b",
            Pattern.CASE_INSENSITIVE);

    private static boolean headScan(String s) {
        return s.contains("Can't keep up") || HEAD_SHTREIMEL.matcher(s).find()
                || HEAD_TABTPS.matcher(s).find() || HEAD_WATCHDOG.matcher(s).find();
    }

    private static boolean headTail(String s) {
        return s.contains("Can't keep up");
    }

    @TempDir
    Path temp;

    private static Path root() {
        Path here = Path.of("").toAbsolutePath();
        return Files.isDirectory(here.resolve("watchtower-core")) ? here : here.getParent();
    }

    private static final Set<String> TEXT_EXT = Set.of(".log", ".txt", ".json", ".md", ".yaml", ".yml",
            ".tsv", ".csv", ".properties", ".toml", ".cfg", ".conf", ".html");

    private static List<String> corpusLines() throws IOException {
        Path root = root();
        List<String> lines = new ArrayList<>(List.of(
                "[12Jun2024 10:00:01] [Server thread/WARN]: Can't keep up! Is the server overloaded? Running 2500ms behind",
                "[12Jun2024 10:00:02] [Server thread/INFO]: shtreimel.lag spike",
                "[12Jun2024 10:00:03] [Server thread/INFO]: TabTPS reports MSPT 80",
                "[12Jun2024 10:00:04] [Server thread/FATAL]: watchdog tripped FATAL",
                "[12Jun2024 10:00:05] [Server thread/ERROR]: ServerHangWatchdog saw a stall",
                "[12Jun2024 10:00:06] [Server thread/INFO]: can't keep up lowercase is not a lag line",
                "[12Jun2024 10:00:07] [Server thread/INFO]: nothing to see"));
        for (String dir : List.of("samples", "fixtures", "watchtower-core/src/test/resources",
                "watchtower-neoforge-common/src/test/resources", "watchtower-cli/src/test/resources")) {
            Path d = root.resolve(dir);
            if (!Files.isDirectory(d)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(d)) {
                for (Path f : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                    String n = f.getFileName().toString().toLowerCase();
                    boolean gz = n.endsWith(".log.gz");
                    if (!gz && TEXT_EXT.stream().noneMatch(n::endsWith)) {
                        continue;
                    }
                    if (Files.size(f) > 40L * 1024 * 1024) {
                        continue;
                    }
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(
                            gz ? new GZIPInputStream(Files.newInputStream(f)) : Files.newInputStream(f),
                            StandardCharsets.UTF_8))) {
                        String l;
                        while ((l = r.readLine()) != null) {
                            lines.add(l);
                        }
                    }
                }
            }
        }
        return lines;
    }

    @Test
    void bothScannersAgree() throws IOException {
        // One list in the book, read by one object that both scanners call.
        List<String> items = RulebookService.builtinBook().lists().get(LogLagLines.LIST);
        assertNotNull(items, "list.log.lag_lines is in the built-in book");
        assertFalse(items.isEmpty());
        assertEquals(items, LogLagLines.builtin().items());
        assertEquals(List.of(), LogLagLines.problems(items));

        // Neither scanner keeps a pattern list of its own.
        Path src = root().resolve("watchtower-core/src/main/java/dev/mcstatus/watchtower/core");
        String scan = Files.readString(src.resolve("collect/log/LogScanner.java"));
        String tail = Files.readString(src.resolve("ops/OpsLogTailScanner.java"));
        for (String s : List.of(scan, tail)) {
            assertFalse(s.contains("contains(\"Can't keep up\")"), "scanner holds its own lag text");
            assertFalse(s.contains("SHTREIMEL_LAG"));
            assertFalse(s.contains("TABTPS_MSPT"));
            assertFalse(s.contains("WATCHDOG_FATAL_LOG"));
        }
        assertTrue(scan.contains("LogLagLines"));
        assertTrue(tail.contains("LogLagLines"));

        // Each scanner's matched set equals HEAD's on every sample line.
        List<String> lines = corpusLines();
        assertTrue(lines.size() > 1000, "corpus too small: " + lines.size());
        int scanHits = 0;
        int tailHits = 0;
        int scanOnly = 0;
        List<String> diffs = new ArrayList<>();
        for (String l : lines) {
            boolean s = LogScanner.countsAsLag(l);
            boolean t = OpsLogTailScanner.countsAsLag(l);
            if ((s != headScan(l) || t != headTail(l)) && diffs.size() < 5) {
                diffs.add(l);
            }
            scanHits += s ? 1 : 0;
            tailHits += t ? 1 : 0;
            scanOnly += (s && !t) ? 1 : 0;
        }
        assertEquals(List.of(), diffs, "lines where a scanner moved off HEAD");
        assertTrue(tailHits > 0 && scanOnly > 0,
                "corpus must hold both kinds: scan=" + scanHits + " tail=" + tailHits);
    }

    @Test
    void perScannerCountsStayAtHead() throws IOException {
        Path serverDir = Files.createDirectories(temp.resolve("srv"));
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        String body = String.join("\n",
                "[12Jun2024 10:00:01] [Server thread/WARN]: Can't keep up! Running 2500ms behind",
                "[12Jun2024 10:05:02] [Server thread/INFO]: shtreimel.lag spike",
                "[12Jun2024 10:10:03] [Server thread/INFO]: TabTPS reports MSPT 80",
                "[12Jun2024 10:15:04] [Server thread/FATAL]: watchdog tripped FATAL",
                "[12Jun2024 10:20:05] [Server thread/INFO]: nothing to see") + "\n";
        Files.writeString(logs.resolve("latest.log"), body, StandardCharsets.UTF_8);

        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        LogScanner.scanLogs(serverDir.toString(), staging, 0, ReportConfig.builder().build());
        // LL5 Task 9 (Seam 4): only the WARN "Can't keep up" line is counted; the other three stay as lag evidence.
        assertEquals(1, staging.getAsJsonObject("minecraft").get("cant_keep_up_count").getAsInt());
        assertEquals(4, staging.getAsJsonObject("minecraft").getAsJsonArray("tick_lag_evidence").size());

        OpsLogTailScanner.ScanResult tail = OpsLogTailScanner.scanTail(serverDir.toString(), 50, 0);
        long tickLagEvents = tail.activityEvents().stream()
                .filter(e -> "tick_lag".equals(e.get("type").getAsString())).count();
        assertEquals(1, tickLagEvents, "the tail counts only Can't keep up");
    }

    @Test
    void missingListFallsBackToHeadLines() {
        for (List<String> bad : java.util.Arrays.<List<String>>asList(null, List.of(),
                List.of("scan contains only the scanner"))) {
            LogLagLines lines = LogLagLines.of(bad);
            assertTrue(lines.countedByScan("Can't keep up! Is the server overloaded?"), String.valueOf(bad));
            assertTrue(lines.countedByTail("Can't keep up! Is the server overloaded?"), String.valueOf(bad));
            assertTrue(lines.countedByScan("[x] shtreimel.lag spike"), String.valueOf(bad));
            assertFalse(lines.countedByTail("[x] shtreimel.lag spike"), String.valueOf(bad));
            assertTrue(lines.countedByScan("ServerHangWatchdog tripped"), String.valueOf(bad));
            assertTrue(lines.countedByScan("TabTPS says MSPT is high"), String.valueOf(bad));
            assertFalse(lines.countedByScan("a quiet line"), String.valueOf(bad));
        }
        assertEquals(LogLagLines.fallbackItems(), LogLagLines.of(null).items());
        assertTrue(LogLagLines.problems(LogLagLines.fallbackItems()).isEmpty());
    }

    @Test
    void badPatternMessageNamesTheProblem() {
        List<String> problems = LogLagLines.problems(List.of("both contains x", "scan regex a(b"));
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("Unclosed group"), problems.get(0));
    }

    @Test
    void scanItemsSurviveWhenThereIsNoBothItem() {
        // T16: a list with only scan items keeps them and gains the built-in lines, so lag counting still runs.
        LogLagLines lines = LogLagLines.of(List.of("scan contains only the scanner"));
        assertTrue(lines.countedByScan("x only the scanner x"), "the valid scan item is kept");
        assertFalse(lines.countedByTail("x only the scanner x"));
        assertTrue(lines.countedByTail("Can't keep up! Is the server overloaded?"), "the built-in both line is added");
    }

    @Test
    void aBadItemLogsOneWarningEach() {
        java.util.logging.Logger log = java.util.logging.Logger.getLogger(LogLagLines.class.getName());
        List<String> seen = new ArrayList<>();
        java.util.logging.Handler h = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord r) {
                seen.add(r.getMessage());
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        log.addHandler(h);
        try {
            LogLagLines.of(List.of("both contains ok", "all contains nope", "scan regex a(b"));
        } finally {
            log.removeHandler(h);
        }
        assertEquals(2, seen.size(), seen.toString());
        assertTrue(seen.get(0).contains("all contains nope"), seen.get(0));
        assertTrue(seen.get(1).contains("scan regex a(b"), seen.get(1));
    }

    @Test
    void aPatternOverTwoHundredCharactersIsAProblemAndSkipped() {
        String longRegex = "both regex " + "a".repeat(201);
        List<String> problems = LogLagLines.problems(List.of("both contains ok", longRegex));
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("200"), problems.get(0));
        LogLagLines lines = LogLagLines.of(List.of("both contains ok", longRegex));
        assertFalse(lines.countedByTail("a".repeat(201)), "the long pattern is skipped, not run");
        assertEquals(List.of(), LogLagLines.problems(List.of("both regex " + "a".repeat(200))));
    }

    @Test
    void aRegexReadsOnlyTheFirstTwoThousandCharactersOfALine() {
        LogLagLines lines = LogLagLines.of(List.of("both regex ZZTAIL$"));
        assertFalse(lines.countedByTail("x".repeat(5000) + "ZZTAIL"), "the tail past 2000 characters is not read");
        assertTrue(lines.countedByTail("x".repeat(100) + "ZZTAIL"));
    }

    // LL5 Task 9 (Seam 4, 5089513227): one "Can't keep up!" line and four watchdog lines count 1, not 5, and the
    // watchdog lines stay as tick-lag evidence. A chat line that quotes the words is not counted anywhere.
    @Test
    void cantKeepUpCountIsSeparateFromWatchdogEvidence() throws IOException {
        Path serverDir = Files.createDirectories(temp.resolve("srv-ll5"));
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        String body = String.join("\n",
                "[07Aug2026 09:58:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: <Bob> Can't keep up! my pc is slow",
                "[07Aug2026 10:00:00.000] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2400ms or 48 ticks behind",
                "[07Aug2026 10:01:00.000] [Server Watchdog/FATAL] [minecraft/ServerWatchdog]: A single server tick took 60.00 seconds (should be max 0.05)",
                "[07Aug2026 10:01:00.001] [Server Watchdog/FATAL] [minecraft/ServerWatchdog]: Considering it to be crashed, server will forcibly shutdown.",
                "[07Aug2026 10:01:00.002] [Server Watchdog/ERROR] [minecraft/ServerWatchdog]: java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds",
                "[07Aug2026 10:01:00.003] [Server Watchdog/ERROR] [minecraft/ServerWatchdog]: ServerHangWatchdog thread dump follows") + "\n";
        Files.writeString(logs.resolve("latest.log"), body, StandardCharsets.UTF_8);

        assertFalse(LogLagLines.builtin().matchesCantKeepUp(body.lines().findFirst().orElseThrow()),
                "a chat line is not a lag line");
        assertTrue(LogLagLines.builtin().matchesCantKeepUp(body.lines().skip(1).findFirst().orElseThrow()));
        assertTrue(LogLagLines.builtin().matchesCantKeepUp("[10:00:00 WARN]: Can't keep up! Is the server overloaded?"),
                "a thread-less Paper header still counts");

        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        LogScanner.scanLogs(serverDir.toString(), staging, 0, ReportConfig.builder().build());
        JsonObject mc = staging.getAsJsonObject("minecraft");
        assertEquals(1, mc.get("cant_keep_up_count").getAsInt());
        assertEquals(1, mc.get("cant_keep_up_session_count").getAsInt() + mc.get("cant_keep_up_historical_count").getAsInt());
        assertEquals(5, mc.getAsJsonArray("tick_lag_evidence").size(), "the watchdog lines stay as evidence");

        OpsLogTailScanner.ScanResult tail = OpsLogTailScanner.scanTail(serverDir.toString(), 50, 0);
        long tickLagEvents = tail.activityEvents().stream()
                .filter(e -> "tick_lag".equals(e.get("type").getAsString())).count();
        assertEquals(1, tickLagEvents, "the tail counts the one WARN line, not the chat line");
    }

    // RFC gap 15 (R16): a "Can't keep up" line of 300 s or more is a frozen VM, not a slow server. It counts nowhere, and a
    // 10-digit-or-longer number must not throw.
    private void hugeStallScan(String name, String... lagLines) throws IOException {
        Path serverDir = Files.createDirectories(temp.resolve(name));
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        StringBuilder body = new StringBuilder();
        int s = 0;
        for (String l : lagLines) {
            body.append(String.format("[07Aug2026 10:00:%02d.000] [Server thread/WARN] [minecraft/MinecraftServer]: ", s++)).append(l).append("\n");
        }
        Files.writeString(logs.resolve("latest.log"), body.toString(), StandardCharsets.UTF_8);
        hugeServerDir = serverDir;
    }

    private Path hugeServerDir;

    @Test
    void hugeStallIsNotCountedAsCantKeepUp() throws IOException {
        hugeStallScan("srv-huge",
                "Can't keep up! Is the server overloaded? Running 2400ms or 48 ticks behind",
                "Can't keep up! Is the server overloaded? Running 43999696ms or 879993 ticks behind",
                "Can't keep up! Is the server overloaded? Running 99999999999ms or 1999999999 ticks behind",
                "Can't keep up! Is the server overloaded? Running 304621ms or 6092 ticks behind");
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        LogScanner.scanLogs(hugeServerDir.toString(), staging, 0, ReportConfig.builder().build());
        JsonObject mc = staging.getAsJsonObject("minecraft");
        assertEquals(1, mc.get("cant_keep_up_count").getAsInt());
        assertEquals(2400, mc.get("worst_tick_lag_ms").getAsInt());
        assertEquals(1, mc.getAsJsonArray("tick_lag_evidence").size());
        OpsLogTailScanner.ScanResult tail = OpsLogTailScanner.scanTail(hugeServerDir.toString(), 50, 0);
        assertEquals(1, tail.activityEvents().stream()
                .filter(e -> "tick_lag".equals(e.get("type").getAsString())).count());
    }

    @Test
    void oldRunningBehindFormIsReadToo() {
        org.junit.jupiter.api.Assertions.assertEquals(400000L, dev.mcstatus.watchtower.core.collect.LogPatterns
                .tickLagMs("Can't keep up! Running 400000ms behind, skipping 8000 tick(s)"));
        org.junit.jupiter.api.Assertions.assertEquals(2400L, dev.mcstatus.watchtower.core.collect.LogPatterns
                .tickLagMs("Can't keep up! Is the server overloaded? Running 2400ms or 48 ticks behind"));
    }

    @Test
    void lineJustUnderFiveMinutesStillCounts() throws IOException {
        hugeStallScan("srv-edge", "Can't keep up! Is the server overloaded? Running 299999ms or 5999 ticks behind");
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        LogScanner.scanLogs(hugeServerDir.toString(), staging, 0, ReportConfig.builder().build());
        JsonObject mc = staging.getAsJsonObject("minecraft");
        assertEquals(1, mc.get("cant_keep_up_count").getAsInt());
        assertEquals(299999, mc.get("worst_tick_lag_ms").getAsInt());
    }

    // LL3 task 9 (M2): the lag lines the scanners use come from the live book; builtin() stays the jar's list.
    @Test
    void activeListsFollowBookSwap() {
        var base = RulebookService.builtinBook();
        java.util.Map<String, List<String>> lists = new java.util.HashMap<>(base.lists());
        List<String> items = new ArrayList<>(lists.get(LogLagLines.LIST));
        items.add("both contains zzswaplagzz");
        lists.put(LogLagLines.LIST, items);
        var next = new dev.mcstatus.watchtower.core.rulebook.Rulebook(base.id(), base.version(), base.rules(),
                base.limits(), lists, base.text(), base.factsRead(), base.minWatchtower(), base.maxWatchtower());
        var service = new RulebookService(next);
        dev.mcstatus.watchtower.core.rulebook.RulebookHolder.install(service);
        try {
            assertTrue(LogLagLines.active().countedByTail("x zzswaplagzz y"));
            assertTrue(LogScanner.countsAsLag("x zzswaplagzz y"));
            assertTrue(OpsLogTailScanner.countsAsLag("x zzswaplagzz y"));
            assertFalse(LogLagLines.builtin().countedByTail("x zzswaplagzz y"));
            service.swap(base);
            assertFalse(LogLagLines.active().countedByTail("x zzswaplagzz y"), "active follows the next swap");
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookHolder.install(null);
        }
    }
}
