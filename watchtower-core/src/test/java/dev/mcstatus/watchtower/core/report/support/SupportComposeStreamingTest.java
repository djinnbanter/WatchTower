package dev.mcstatus.watchtower.core.report.support;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsChange;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.RedactingWriter;
import dev.mcstatus.watchtower.core.report.RedactingWriterTestAccess;
import dev.mcstatus.watchtower.core.report.ReportKind;
import dev.mcstatus.watchtower.core.report.ReportRef;
import dev.mcstatus.watchtower.core.report.ReportStore;
import dev.mcstatus.watchtower.core.report.SupportEvidenceCollector;
import dev.mcstatus.watchtower.core.report.SupportQualityGate;
import dev.mcstatus.watchtower.core.report.SupportSources;
import dev.mcstatus.watchtower.core.report.SupportSourcesTestAccess;
import com.google.gson.JsonElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R52 T4b: the support pack composes through the redacting writer. Evidence streams from disk, the disk is checked
 * before the zip, facts are saved only after the zip exists, a failed compose leaves nothing, and the pack says what
 * was lifted or hidden.
 */
@Timeout(180)
class SupportComposeStreamingTest {

    @TempDir
    Path temp;

    @AfterEach
    void resetSeams() {
        SupportBundlePackager.beforeCommitHook = null;
        SupportBundlePackager.usableSpace = dir -> {
            try {
                return Files.getFileStore(dir).getUsableSpace();
            } catch (IOException e) {
                return Long.MAX_VALUE;
            }
        };
    }

    // ---- fixtures ----------------------------------------------------------------------------------------------

    private static final String OPS = """
            {"schema_version": 3, "activity": {"events": []}, "issues_live": [
               {"id":"DISK_HIGH","key":"DISK_HIGH","severity":"warning","status":"open","message":"Disk usage high","source":"ops"},
               {"id":"LAG_SPIKE","key":"LAG_SPIKE","severity":"critical","status":"open","message":"Lag spike while Steve was online","source":"ops"}],
             "crashes": {"entries": [], "unreviewed": 0},
             "player_directory": {"online_count": 1, "known_count": 2, "players": [
               {"name":"Steve","uuid":"11111111-2222-3333-4444-555555555555","online":true},
               {"name":"Alexandria","uuid":"66666666-7777-8888-9999-000000000000"}]}}
            """;

    private Path server() throws IOException {
        Path serverDir = temp.resolve("server");
        Path wt = serverDir.resolve("watchtower");
        Files.createDirectories(wt);
        Files.createDirectories(serverDir.resolve("logs"));
        Files.writeString(wt.resolve("ops-cache.json"), OPS, StandardCharsets.UTF_8);
        Files.writeString(wt.resolve("performance-rollups.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(serverDir.resolve("logs/latest.log"), "[12:00:00] [Server thread/INFO]: Steve joined the game\n",
                StandardCharsets.UTF_8);
        return serverDir;
    }

    private static SupportComposeOptions options(String json) {
        return SupportComposeOptions.fromJson(JsonParser.parseString(json).getAsJsonObject());
    }

    private static SupportComposer.ComposeResult compose(Path serverDir, SupportSources sources,
                                                         SupportComposeOptions options) throws IOException {
        return SupportComposer.compose(new SupportComposer.ComposeRequest(
                serverDir.resolve("watchtower"), serverDir, sources, "test-host", "neoforge", "none", true, 15,
                options, null, null, "2.0.0", "1.21.1", null, "21.1.233"));
    }

    private static Map<String, String> readZip(Path zip) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            for (var en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                out.put(e.getName(), new String(zf.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private static void writeLog(Path file, long bytes) throws IOException {
        byte[] line = "[12:00:00] [Server thread/INFO]: Saved the game, chunks flushed to disk without trouble\n"
                .getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(file), 1 << 20)) {
            long written = 0;
            while (written < bytes) {
                out.write(line);
                written += line.length;
            }
        }
    }

    private static List<Path> leftovers(Path outDir) throws IOException {
        List<Path> found = new ArrayList<>();
        try (Stream<Path> s = Files.list(outDir)) {
            s.filter(p -> {
                String n = p.getFileName().toString();
                return n.endsWith(".zip") || n.startsWith(".wt-pack-spool") || n.endsWith(".tmp");
            }).forEach(found::add);
        }
        return found;
    }

    // ---- streaming ---------------------------------------------------------------------------------------------

    @Test
    void allEvidenceStreamsLargeLog() throws Exception {
        Path serverDir = server();
        Path log = serverDir.resolve("logs/latest.log");
        long size = 96L * 1024 * 1024;
        writeLog(log, size);
        SupportSources sources = SupportSourcesTestAccess.forServer(serverDir, "files");

        System.gc();
        Runtime rt = Runtime.getRuntime();
        long base = rt.totalMemory() - rt.freeMemory();
        AtomicLong peak = new AtomicLong(base);
        Thread sampler = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                System.gc(); // count what is still held, not garbage waiting for a collection
                long used = rt.totalMemory() - rt.freeMemory();
                peak.accumulateAndGet(used, Math::max);
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "memory-sampler");
        sampler.setDaemon(true);
        sampler.start();
        SupportComposer.ComposeResult result;
        try {
            result = compose(serverDir, sources, options("{\"preset\":\"custom\",\"all_evidence\":true,"
                    + "\"logs\":[{\"file\":\"latest.log\",\"mode\":\"full\"}]}"));
        } finally {
            sampler.interrupt();
            sampler.join();
        }
        long growth = peak.get() - base;
        assertTrue(growth < 48L * 1024 * 1024,
                "composing a " + (size >> 20) + " MB log grew the heap by " + (growth >> 20) + " MB");

        try (ZipFile zf = new ZipFile(result.zipPath().toFile())) {
            ZipEntry e = zf.getEntry("evidence/logs/latest.log");
            assertNotNull(e);
            long bytes = 0;
            try (var in = zf.getInputStream(e)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bytes += n;
                }
            }
            assertTrue(bytes >= size, "the whole log is in the pack, got " + bytes);
        }
    }

    @Test
    void crashTruncationKeepsTheTopAndStreams() throws Exception {
        Path serverDir = server();
        Path crashes = Files.createDirectories(serverDir.resolve("crash-reports"));
        StringBuilder sb = new StringBuilder("---- Minecraft Crash Report ----\nDescription: Ticking entity\n");
        String filler = "    at some.mod.Class.method(Class.java:42)\n";
        while (sb.length() < 3 * 1024 * 1024) {
            sb.append(filler);
        }
        sb.append("TAIL-MARKER-NEVER-KEPT\n");
        Files.writeString(crashes.resolve("crash-big.txt"), sb.toString(), StandardCharsets.UTF_8);
        SupportSources sources = SupportSourcesTestAccess.forServer(serverDir, "files");

        SupportComposer.ComposeResult result = compose(serverDir, sources, options("{\"preset\":\"custom\","
                + "\"include_crashes\":true,\"crash_files\":[\"crash-big.txt\"],\"max_crash_bytes_each\":1048576}"));

        Map<String, String> zip = readZip(result.zipPath());
        String kept = zip.get("evidence/crashes/crash-big.txt.truncated.txt");
        assertNotNull(kept, "entries: " + zip.keySet());
        assertTrue(kept.startsWith("---- Minecraft Crash Report ----"), "the cause at the top is kept");
        assertFalse(kept.contains("TAIL-MARKER-NEVER-KEPT"));
        assertTrue(kept.length() <= 1_048_576 + 64);
        JsonObject manifest = JsonParser.parseString(zip.get("manifest.json")).getAsJsonObject();
        boolean flagged = false;
        for (JsonElement row : manifest.getAsJsonArray("evidence")) {
            JsonObject o = row.getAsJsonObject();
            if (o.get("file").getAsString().endsWith("crash-big.txt.truncated.txt")) {
                flagged = o.has("included") && o.has("truncated") && o.get("truncated").getAsBoolean() && !o.has("skipped");
            }
        }
        assertTrue(flagged, "the manifest says the crash was truncated");
    }

    @Test
    void evidencePathNeverReadsAWholeFile() throws Exception {
        Path root = Path.of("src/main/java/dev/mcstatus/watchtower/core/report");
        for (String name : List.of("SupportEvidenceCollector.java", "support/SupportComposer.java",
                "support/SupportBundlePackager.java")) {
            String src = Files.readString(root.resolve(name), StandardCharsets.UTF_8);
            assertFalse(src.contains("readAllBytes"), name + " must not read a whole file into memory");
            assertFalse(src.contains("Files.readString("), name + " must not read a whole file into memory");
            if (name.equals("support/SupportComposer.java")) {
                assertFalse(src.contains("String.join(\"\\n\""), name + " must not join a whole log into a string");
            }
        }
    }

    // ---- archived logs, notes, names, huge history (T4b fix round) ----------------------------------------------

    private static String gunzip(Path zipPath, String entry) throws IOException {
        try (ZipFile zf = new ZipFile(zipPath.toFile());
             java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(
                     zf.getInputStream(zf.getEntry(entry)))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void gzLogKeepsTheNewestLines() throws Exception {
        Path serverDir = server();
        Path gz = serverDir.resolve("logs/old-2026-01-01-1.log.gz");
        try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(gz))) {
            for (int i = 1; i <= 5000; i++) {
                out.write(String.format("[12:00:00] [Server thread/INFO]: entry-%05d%n", i)
                        .getBytes(StandardCharsets.UTF_8));
            }
            out.write("[12:00:01] [Server thread/INFO]: password=hunter2-in-tail\n".getBytes(StandardCharsets.UTF_8));
        }
        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                options("{\"preset\":\"custom\",\"logs\":[{\"file\":\"old-2026-01-01-1.log.gz\","
                        + "\"mode\":\"tail\",\"tail_lines\":100}]}"));

        String log = gunzip(result.zipPath(), "evidence/logs/old-2026-01-01-1.log.gz");
        assertTrue(log.contains("entry-05000"), "newest line kept");
        assertTrue(log.contains("entry-04950"), "the last hundred lines are kept");
        assertFalse(log.contains("entry-00001"), "oldest line dropped");
        assertFalse(log.contains("entry-04800"), "lines before the last hundred are dropped");
        assertFalse(log.contains("hunter2-in-tail"), "a secret in the kept tail is redacted");
        assertTrue(log.contains("password="), log);
        assertTrue(log.contains(RedactingWriterTestAccess.archiveOlderLeftOutMarker()), "a marker says older lines are out");
        assertTrue(log.lines().count() <= 103, "about a hundred lines, got " + log.lines().count());
        JsonObject manifest = JsonParser.parseString(readZip(result.zipPath()).get("manifest.json")).getAsJsonObject();
        boolean truncated = false;
        for (JsonElement row : manifest.getAsJsonArray("evidence")) {
            JsonObject o = row.getAsJsonObject();
            if (o.get("file").getAsString().endsWith("old-2026-01-01-1.log.gz")) {
                truncated = o.has("included") && o.has("truncated") && o.get("truncated").getAsBoolean() && !o.has("skipped")
                        && o.get("tail_lines").getAsLong() == 100L;
            }
        }
        assertTrue(truncated, "the manifest row says the archive was cut");
    }

    /**
     * B12: four small archived logs under the default budget. Each is charged for what it holds, not for the 50 MB
     * cap, so none is left out as "budget". The manifest says each was included (and cut), never "skipped".
     */
    @Test
    void severalSmallGzLogsAreAllIncludedAndNeverMarkedSkipped() throws Exception {
        Path serverDir = server();
        List<String> names = List.of("2026-12-10-1.log.gz", "2026-12-11-1.log.gz", "2026-12-12-1.log.gz",
                "2026-12-13-1.log.gz");
        StringBuilder sel = new StringBuilder();
        for (String name : names) {
            try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(
                    Files.newOutputStream(serverDir.resolve("logs").resolve(name)))) {
                for (int i = 1; i <= 3000; i++) {
                    out.write(String.format("[12:00:00] [Server thread/INFO]: line-%05d%n", i)
                            .getBytes(StandardCharsets.UTF_8));
                }
            }
            sel.append(sel.length() == 0 ? "" : ",").append("{\"file\":\"").append(name)
                    .append("\",\"mode\":\"tail\",\"tail_lines\":50}");
        }
        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                options("{\"preset\":\"custom\",\"logs\":[" + sel + "]}"));

        Map<String, String> zip = readZip(result.zipPath());
        JsonObject manifest = JsonParser.parseString(zip.get("manifest.json")).getAsJsonObject();
        int seen = 0;
        for (JsonElement row : manifest.getAsJsonArray("evidence")) {
            JsonObject o = row.getAsJsonObject();
            String file = o.get("file").getAsString();
            if (!names.stream().anyMatch(file::endsWith)) {
                continue;
            }
            seen++;
            assertFalse(o.has("skipped"), file + " was packed, so it is not skipped: " + o);
            assertTrue(o.get("included").getAsBoolean(), file);
            assertTrue(o.get("truncated").getAsBoolean(), file + " was cut to its newest lines");
            assertEquals(50L, o.get("tail_lines").getAsLong(), file);
            assertTrue(o.get("bytes").getAsLong() < 1_000_000L,
                    file + " is charged for what it holds, not the 50 MB cap: " + o);
        }
        assertEquals(4, seen, "every selected log has a manifest row");
        for (String name : names) {
            assertTrue(readZip(result.zipPath()).containsKey("evidence/logs/" + name)
                    || zipHas(result.zipPath(), "evidence/logs/" + name), name + " is in the pack");
        }
    }

    private static boolean zipHas(Path zip, String entry) throws IOException {
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            return zf.getEntry(entry) != null;
        }
    }

    @Test
    void gzipSizeComesFromTheTrailerAndFallsBackToAGuess() throws Exception {
        Path gz = temp.resolve("x.log.gz");
        try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(gz))) {
            out.write(new byte[200_000]);
        }
        assertEquals(200_000L, SupportEvidenceCollector.gzipUnpackedSize(gz, Files.size(gz)));
        Path bogus = temp.resolve("bogus.log.gz");
        Files.write(bogus, new byte[100]);
        assertEquals(1000L, SupportEvidenceCollector.gzipUnpackedSize(bogus, 100L), "a zero trailer is not believed");
    }

    @Test
    void uncappedNoteSaysWhatCanStillBeLeftOut() throws Exception {
        Path serverDir = server();
        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                options("{\"all_evidence\":true}"));
        String readme = readZip(result.zipPath()).get("README.txt");

        assertTrue(readme.contains("not cut by size limits"), readme);
        assertTrue(readme.contains("binary"), readme);
        assertTrue(readme.contains("live history"), readme);
        assertTrue(readme.contains("manifest.json") && readme.contains("redaction.json"), readme);
        assertFalse(readme.contains("are whole"), readme);
    }

    @Test
    void hiddenNamesGetOneTokenEverywhere() throws Exception {
        Path serverDir = server();
        Path crashes = Files.createDirectories(serverDir.resolve("crash-reports"));
        Files.writeString(crashes.resolve("crash-1.txt"),
                "---- Minecraft Crash Report ----\nDescription: Ticking entity\nPlayer: Steve\n",
                StandardCharsets.UTF_8);
        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                options("{\"preset\":\"custom\",\"hide_player_names\":true,\"include_crashes\":true,"
                        + "\"crash_files\":[\"crash-1.txt\"],\"logs\":[{\"file\":\"latest.log\",\"mode\":\"tail\","
                        + "\"tail_lines\":50}]}"));
        Map<String, String> zip = readZip(result.zipPath());

        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(player-\\d+) joined the game")
                .matcher(zip.get("evidence/logs/latest.log"));
        assertTrue(m.find(), zip.get("evidence/logs/latest.log"));
        String token = m.group(1);
        assertTrue(zip.get("evidence/crashes/crash-1.txt").contains("Player: " + token), "crash uses the same token");
        int withIssueText = 0;
        for (Map.Entry<String, String> e : zip.entrySet()) {
            assertFalse(e.getValue().contains("Steve"), e.getKey());
            if (e.getValue().contains("Lag spike while")) {
                withIssueText++;
                assertTrue(e.getValue().contains("Lag spike while " + token + " was online"),
                        e.getKey() + " must use " + token);
            }
        }
        assertTrue(withIssueText >= 2, "the issue text reaches facts/brief/ops entries, got " + withIssueText);
    }

    @Test
    void hugeLiveHistoryIsListedAsSkipped() throws Exception {
        Path serverDir = server();
        StringBuilder sb = new StringBuilder(18_000_000);
        sb.append("{\"schema\":1,\"sample_interval_sec\":30,\"retention_hours\":24,\"latest\":{},"
                + "\"series\":{\"disk_use_pct\":[");
        String point = "{\"t\":\"2020-01-01T00:00:00Z\",\"v\":1.0},";
        while (sb.length() < 17_000_000) {
            sb.append(point);
        }
        sb.append("{\"t\":\"2020-01-01T00:00:00Z\",\"v\":1.0}]}}\n");
        Files.writeString(serverDir.resolve("watchtower/live-history.json"), sb.toString(), StandardCharsets.UTF_8);
        sb = null;
        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.FULL_EVIDENCE)
                .toBuilder().liveHistoryMinutes(0).includeSpark(false).includeCrashes(false).build();

        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"), opts);

        Map<String, String> zip = readZip(result.zipPath());
        assertFalse(zip.containsKey("performance/live-history-window.json"));
        JsonObject manifest = JsonParser.parseString(zip.get("manifest.json")).getAsJsonObject();
        int rows = 0;
        for (JsonElement row : manifest.getAsJsonArray("evidence")) {
            JsonObject o = row.getAsJsonObject();
            if (o.get("file").getAsString().equals("performance/live-history-window.json")) {
                rows++;
                assertEquals("too_large_for_one_file", o.get("skipped").getAsString());
            }
        }
        assertEquals(1, rows, "one evidence row names the skipped history");
        int omissions = 0;
        for (JsonElement om : manifest.getAsJsonArray("omissions")) {
            JsonObject o = om.getAsJsonObject();
            if (o.get("file").getAsString().equals("performance/live-history-window.json")) {
                omissions++;
                assertEquals("too_large_for_one_file", o.get("reason").getAsString());
            }
        }
        assertEquals(1, omissions, "one omission names the skipped history");
    }

    @Test
    void gzLogPastTheScanCapSaysTheNewestLinesAreMissing() throws Exception {
        Path serverDir = server();
        Path gz = serverDir.resolve("logs/big-2026-01-01-1.log.gz");
        try (java.util.zip.GZIPOutputStream out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(gz))) {
            for (int i = 1; i <= 2000; i++) {
                out.write(String.format("[12:00:00] [Server thread/INFO]: entry-%05d%n", i)
                        .getBytes(StandardCharsets.UTF_8));
            }
        }
        long before = RedactingWriterTestAccess.gzipTailScanCap();
        RedactingWriterTestAccess.gzipTailScanCap(20_000);
        SupportComposer.ComposeResult result;
        try {
            result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                    options("{\"preset\":\"custom\",\"logs\":[{\"file\":\"big-2026-01-01-1.log.gz\","
                            + "\"mode\":\"tail\",\"tail_lines\":50}]}"));
        } finally {
            RedactingWriterTestAccess.gzipTailScanCap(before);
        }

        String log = gunzip(result.zipPath(), "evidence/logs/big-2026-01-01-1.log.gz");
        assertTrue(log.contains("larger than 128 MiB unpacked"), log);
        assertTrue(log.contains("newest lines after that point are not included"), log);
        assertFalse(log.contains("entry-02000"), "lines past the scan cap are not there");
        assertTrue(log.contains(RedactingWriterTestAccess.archiveOlderLeftOutMarker()));
        JsonObject report = JsonParser.parseString(readZip(result.zipPath()).get("redaction.json")).getAsJsonObject();
        assertEquals(2, report.getAsJsonObject("rules").get("archive_capped").getAsInt(),
                "both markers are counted");
    }

    // ---- disk --------------------------------------------------------------------------------------------------

    @Test
    void lowDiskStopsBeforeZip() throws Exception {
        Path serverDir = server();
        writeLog(serverDir.resolve("logs/latest.log"), 5L * 1024 * 1024);
        SupportSources sources = SupportSourcesTestAccess.forServer(serverDir, "files");
        SupportBundlePackager.usableSpace = dir -> 1024L * 1024;

        IOException e = assertThrows(IOException.class, () -> compose(serverDir, sources,
                options("{\"preset\":\"custom\",\"all_evidence\":true,\"logs\":[{\"file\":\"latest.log\",\"mode\":\"full\"}]}")));
        assertTrue(e.getMessage().contains("free disk space"), e.getMessage());
        assertTrue(e.getMessage().contains("Nothing was written"), e.getMessage());
        assertFalse(e.getMessage().contains("{need}"), "the gaps are filled");
        assertEquals(List.of(), leftovers(serverDir.resolve("watchtower")));
    }

    // ---- order and cleanup -------------------------------------------------------------------------------------

    private record Recording(SupportSources sources, List<String> events) {
    }

    private Recording recording(Path serverDir, Path outDir) {
        SupportSources real = SupportSourcesTestAccess.forServer(serverDir, "files");
        List<String> events = new ArrayList<>();
        ReportStore reports = new ReportStore() {
            @Override
            public void save(ReportKind kind, String id, String facts, String brief) throws IOException {
                boolean zipThere;
                try (Stream<Path> s = Files.list(outDir)) {
                    zipThere = s.anyMatch(p -> p.getFileName().toString().endsWith(".zip"));
                }
                events.add("save zipPresent=" + zipThere);
                real.reports().save(kind, id, facts, brief);
            }

            @Override
            public String factsJson(String id) throws IOException {
                return real.reports().factsJson(id);
            }

            @Override
            public String brief(String id) throws IOException {
                return real.reports().brief(id);
            }

            @Override
            public List<ReportRef> listReports() throws IOException {
                return real.reports().listReports();
            }

            @Override
            public List<ReportRef> listEveryFactsFile() throws IOException {
                return real.reports().listEveryFactsFile();
            }

            @Override
            public int prune(int retentionCount, int retentionDays) throws IOException {
                return real.reports().prune(retentionCount, retentionDays);
            }

            @Override
            public void flush() throws IOException {
                real.reports().flush();
            }

            @Override
            public void close() throws IOException {
                real.reports().close();
            }
        };
        return new Recording(new SupportSources(real.ops(), real.rollups(), real.state(), real.snapshots(),
                real.live(), reports, real.recordsSource()), events);
    }

    @Test
    void factsSavedAfterZip() throws Exception {
        Path serverDir = server();
        Recording rec = recording(serverDir, serverDir.resolve("watchtower"));

        compose(serverDir, rec.sources(), SupportComposeOptions.quickDefaults());

        assertEquals(List.of("save zipPresent=true"), rec.events());
    }

    @Test
    void killedComposeLeavesNothing() throws Exception {
        Path serverDir = server();
        Path outDir = serverDir.resolve("watchtower");
        writeLog(serverDir.resolve("logs/latest.log"), 3L * 1024 * 1024);
        Recording rec = recording(serverDir, outDir);
        SupportBundlePackager.beforeCommitHook = () -> {
            throw new IllegalStateException("killed mid-compose");
        };

        assertThrows(IllegalStateException.class, () -> compose(serverDir, rec.sources(),
                options("{\"preset\":\"custom\",\"logs\":[{\"file\":\"latest.log\",\"mode\":\"full\"}]}")));

        assertEquals(List.of(), leftovers(outDir), "no zip and no spool");
        assertEquals(List.of(), rec.events(), "no facts or brief were saved");
        try (Stream<Path> s = Files.list(outDir)) {
            assertFalse(s.anyMatch(p -> p.getFileName().toString().startsWith("watchtower-facts-support")),
                    "no facts file");
        }
    }

    @Test
    void opsReadOnce() throws Exception {
        Path serverDir = server();
        SupportSources real = SupportSourcesTestAccess.forServer(serverDir, "files");
        AtomicInteger reads = new AtomicInteger();
        OpsStore counting = new OpsStore() {
            @Override
            public JsonObject readDocument() throws IOException {
                reads.incrementAndGet();
                return real.ops().readDocument();
            }

            @Override
            public JsonElement readSection(String section) throws IOException {
                return real.ops().readSection(section);
            }

            @Override
            public JsonObject save(OpsChange change) throws IOException {
                return real.ops().save(change);
            }

            @Override
            public void flush() throws IOException {
                real.ops().flush();
            }

            @Override
            public void close() throws IOException {
                real.ops().close();
            }
        };
        SupportSources sources = new SupportSources(counting, real.rollups(), real.state(), real.snapshots(),
                real.live(), real.reports(), real.recordsSource());

        compose(serverDir, sources, SupportComposeOptions.quickDefaults());

        assertEquals(1, reads.get(), "the ops document is read once per compose");
    }

    // ---- what the pack says ------------------------------------------------------------------------------------

    @Test
    void packCarriesRedactionJsonAndPlainManifest() throws Exception {
        Path serverDir = server();
        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                SupportComposeOptions.quickDefaults());
        Map<String, String> zip = readZip(result.zipPath());

        JsonObject report = JsonParser.parseString(zip.get("redaction.json")).getAsJsonObject();
        assertFalse(report.get("player_names_hidden").getAsBoolean());
        JsonObject manifest = JsonParser.parseString(zip.get("manifest.json")).getAsJsonObject();
        assertFalse(manifest.has("uncapped"));
        assertFalse(zip.get("README.txt").contains("All evidence was on"));
    }

    @Test
    void allEvidenceMarksThePackUncapped() throws Exception {
        Path serverDir = server();
        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                options("{\"all_evidence\":true}"));
        Map<String, String> zip = readZip(result.zipPath());

        JsonObject manifest = JsonParser.parseString(zip.get("manifest.json")).getAsJsonObject();
        assertTrue(manifest.get("uncapped").getAsBoolean());
        assertTrue(zip.get("README.txt").contains("All evidence was on"));
    }

    @Test
    void playerNamesKeptByDefault() throws Exception {
        Path serverDir = server();
        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                SupportComposeOptions.quickDefaults());
        Map<String, String> zip = readZip(result.zipPath());

        assertTrue(zip.get("evidence/logs/latest.log").contains("Steve joined the game"));
    }

    @Test
    void playersTokenisedWhenHidden() throws Exception {
        Path serverDir = server();
        SupportComposer.ComposeResult result = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                options("{\"hide_player_names\":true}"));
        Map<String, String> zip = readZip(result.zipPath());

        String log = zip.get("evidence/logs/latest.log");
        assertFalse(log.contains("Steve"), log);
        assertTrue(log.contains("player-"), log);
        for (Map.Entry<String, String> e : zip.entrySet()) {
            assertFalse(e.getValue().contains("Alexandria"), e.getKey());
            assertFalse(e.getValue().contains("11111111-2222-3333-4444-555555555555"), e.getKey());
        }
        JsonObject report = JsonParser.parseString(zip.get("redaction.json")).getAsJsonObject();
        assertTrue(report.get("player_names_hidden").getAsBoolean());
    }

    // ---- pre-migrate and the gate -----------------------------------------------------------------------------

    @Test
    void packNeverContainsPreMigrate() throws Exception {
        Path serverDir = server();
        Path backups = Files.createDirectories(serverDir.resolve("watchtower/backups"));
        Path preMigrate = backups.resolve("pre-migrate-2026-11-16.db");
        Files.writeString(preMigrate, "SQLite format 3 PRIVATE-ROWS", StandardCharsets.UTF_8);

        // A pack built from a whole server never names the backups folder.
        SupportComposer.ComposeResult whole = compose(serverDir, SupportSourcesTestAccess.forServer(serverDir, "files"),
                options("{\"all_evidence\":true}"));
        for (Map.Entry<String, String> e : readZip(whole.zipPath()).entrySet()) {
            assertFalse(e.getKey().contains("pre-migrate"), e.getKey());
            assertFalse(e.getValue().contains("PRIVATE-ROWS"), e.getKey());
        }

        // And the packager refuses one even when a caller hands it over.
        SupportBundlePackager.BundleResult packed = SupportBundlePackager.packageSupportBundle(
                new SupportBundlePackager.PackageRequest(
                        temp.resolve("out"), null, null, null, null, null,
                        List.of(SupportBundlePackager.ExtraEntry.stream(new SupportEvidenceCollector.EvidenceStream(
                                "watchtower/backups/pre-migrate-2026-11-16.db", preMigrate, Long.MAX_VALUE, false,
                                false, 28, null, false))),
                        false, SupportComposeOptions.quickDefaults(), null, new JsonArray(), new JsonArray(),
                        "pm", null, "files"));
        for (Map.Entry<String, String> e : readZip(packed.zipPath()).entrySet()) {
            assertFalse(e.getKey().contains("pre-migrate"), e.getKey());
            assertFalse(e.getValue().contains("PRIVATE-ROWS"), e.getKey());
        }
    }

    @Test
    void qualityGateRefusesPostCrashLog() throws Exception {
        Path serverDir = server();
        JsonObject ops = OpsCacheReader.empty();
        long crashMtime = 1_700_000_000L;
        long logMtime = crashMtime + 3L * 60L * 60L; // written three hours after the crash
        JsonObject catalog = new JsonObject();
        JsonArray logs = new JsonArray();
        JsonObject log = new JsonObject();
        log.addProperty("name", "latest.log");
        log.addProperty("mtime", logMtime);
        logs.add(log);
        catalog.add("logs", logs);
        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-1.txt");
        crash.addProperty("mtime", crashMtime);
        crashes.add(crash);
        catalog.add("crashes", crashes);
        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder().crashFiles(List.of("crash-1.txt")).build();

        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, ops, catalog, opts);

        SupportQualityGate.Check c = r.checks().stream().filter(x -> "incident_window".equals(x.id()))
                .findFirst().orElseThrow();
        assertEquals(SupportQualityGate.Status.WARN, c.status());
        assertTrue(c.message().contains("later run"), c.message());
        assertTrue(r.overrideAllowed(), "the admin can still send it");
    }

    @Test
    void qualityGateAcceptsLogNearTheCrash() throws Exception {
        Path serverDir = server();
        long crashMtime = 1_700_000_000L;
        JsonObject catalog = new JsonObject();
        JsonArray logs = new JsonArray();
        JsonObject log = new JsonObject();
        log.addProperty("name", "latest.log");
        log.addProperty("mtime", crashMtime + 600L);
        logs.add(log);
        catalog.add("logs", logs);
        JsonArray crashes = new JsonArray();
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-1.txt");
        crash.addProperty("mtime", crashMtime);
        crashes.add(crash);
        catalog.add("crashes", crashes);
        SupportComposeOptions opts = SupportComposeOptions.forPreset(SupportComposeOptions.Preset.SERVER_TRIAGE)
                .toBuilder().crashFiles(List.of("crash-1.txt")).build();

        SupportQualityGate.Result r = SupportQualityGate.evaluate(serverDir, OpsCacheReader.empty(), catalog, opts);

        assertEquals(SupportQualityGate.Status.PASS,
                r.checks().stream().filter(x -> "incident_window".equals(x.id())).findFirst().orElseThrow().status());
    }
}
