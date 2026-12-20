package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashPageWriterTest {

    @TempDir
    Path server;

    private Path crashDir() throws IOException {
        Path d = server.resolve("crash-reports");
        Files.createDirectories(d);
        return d;
    }

    private Path txt(String name, long mtimeSec) throws IOException {
        Path p = crashDir().resolve(name);
        Files.writeString(p, "---- Minecraft Crash Report ----\nDescription: Watching Server\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(p, FileTime.fromMillis(mtimeSec * 1000L));
        return p;
    }

    private static JsonObject pre() {
        return JsonParser.parseString("{\"tps\":{\"points\":[19.9,19.8,5.0]}}").getAsJsonObject();
    }

    private static JsonObject embedded(Path txt) throws IOException {
        return CrashPageHtml.embeddedRow(Files.readString(CrashPageFiles.pagePathFor(txt))).orElseThrow();
    }

    @Test
    void bootWritesMissingPages() throws IOException {
        Path a = txt("crash-a.txt", 1_700_000_000L);
        CrashPageWriter.Result r = CrashPageWriter.writeForBoot(server, null, 20);
        assertEquals(1, r.written());
        assertTrue(CrashPageWriter.hasPage(a));
        assertEquals(CrashPage.Source.BOOT, CrashPageHtml.mark(Files.readString(CrashPageFiles.pagePathFor(a))).orElseThrow().source());
    }

    @Test
    void bootRespectsBudget() throws IOException {
        for (int i = 0; i < 30; i++) {
            txt("crash-" + i + ".txt", 1_700_000_000L + i * 100L);
        }
        CrashPageWriter.Result r = CrashPageWriter.writeForBoot(server, null, 20);
        assertEquals(20, r.written());
        for (int i = 0; i < 30; i++) {
            assertEquals(i >= 10, CrashPageWriter.hasPage(crashDir().resolve("crash-" + i + ".txt")), "file " + i);
        }
    }

    @Test
    void bootKeepsDyingSnapshot() throws IOException {
        Path a = txt("crash-a.txt", 1_700_000_000L);
        CrashPageWriter.writeDying(a, server, pre());
        assertEquals(CrashPage.Source.DYING, CrashPageHtml.mark(Files.readString(CrashPageFiles.pagePathFor(a))).orElseThrow().source());
        CrashPageWriter.Result r = CrashPageWriter.writeForBoot(server, null, 20);
        assertEquals(1, r.written());
        assertEquals(CrashPage.Source.BOOT, CrashPageHtml.mark(Files.readString(CrashPageFiles.pagePathFor(a))).orElseThrow().source());
        assertEquals(3, embedded(a).getAsJsonObject("pre_crash").getAsJsonObject("tps").getAsJsonArray("points").size());
    }

    @Test
    void bootTakesSnapshotFromFacts() throws IOException {
        Path a = txt("crash-a.txt", 1_700_000_000L);
        JsonObject summary = new JsonObject();
        summary.addProperty("file", "crash-reports/crash-a.txt");
        summary.add("pre_crash", pre());
        JsonArray rows = new JsonArray();
        rows.add(summary);
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", rows);
        JsonObject facts = new JsonObject();
        facts.add("optional", optional);
        CrashPageWriter.writeForBoot(server, facts, 20);
        assertTrue(embedded(a).has("pre_crash"));
    }

    @Test
    void bootSkipsCurrentPages() throws IOException {
        txt("crash-a.txt", 1_700_000_000L);
        assertEquals(1, CrashPageWriter.writeForBoot(server, null, 20).written());
        CrashPageWriter.Result second = CrashPageWriter.writeForBoot(server, null, 20);
        assertEquals(0, second.written());
        assertEquals(1, second.skipped());
    }

    @Test
    void oneBadFileDoesNotStopOthers() throws IOException {
        txt("crash-a.txt", 1_700_000_000L);
        // A folder named like a crash file cannot be read as one.
        Files.createDirectories(crashDir().resolve("crash-bad.txt"));
        txt("crash-c.txt", 1_700_000_200L);
        CrashPageWriter.Result r = CrashPageWriter.writeForBoot(server, null, 20);
        assertEquals(2, r.written());
        assertEquals(java.util.List.of("crash-bad.txt"), r.failedFiles());
        assertFalse(CrashPageWriter.hasPage(crashDir().resolve("crash-bad.txt")));
    }

    @Test
    void writeDyingSwallowsErrors() throws IOException {
        Path missing = crashDir().resolve("not-there.txt");
        assertDoesNotThrow(() -> CrashPageWriter.writeDying(missing, server, null));
        Path a = txt("crash-a.txt", 1_700_000_000L);
        a.getParent().toFile().setReadOnly();
        try {
            assertDoesNotThrow(() -> CrashPageWriter.writeDying(a, server, pre()));
        } finally {
            a.getParent().toFile().setWritable(true);
        }
    }

    @Test
    void bigCrashFileShowsTheCutNote() throws IOException {
        Path a = crashDir().resolve("crash-big.txt");
        StringBuilder sb = new StringBuilder("---- Minecraft Crash Report ----\nDescription: Watching Server\n");
        while (sb.length() < 600 * 1024) {
            sb.append("filler line of crash text for the size test\n");
        }
        Files.writeString(a, sb.toString(), StandardCharsets.UTF_8);
        long size = Files.size(a);
        CrashPageWriter.writeForBoot(server, null, 20);
        String html = Files.readString(CrashPageFiles.pagePathFor(a));
        String note = dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.crash_page.text_cut",
                dev.mcstatus.watchtower.core.rulebook.RulebookText.values("shown", CrashPageHtml.MAX_TEXT_BYTES, "total", size));
        assertTrue(html.contains(note), note);
    }

    @org.junit.jupiter.api.AfterEach
    void resetCrashedFlag() {
        CrashPageWriter.resetProcessCrashedForTest();
    }

    @Test
    void bootWriterDoesNothingAfterTheProcessCrashed() throws IOException {
        Path a = txt("crash-a.txt", 1_700_000_000L);
        CrashPageWriter.markProcessCrashed();
        assertTrue(CrashPageWriter.processCrashed());
        CrashPageWriter.Result r = CrashPageWriter.writeForBoot(server, null, 20);
        assertEquals(0, r.written());
        assertFalse(CrashPageWriter.hasPage(a));
        CrashPageWriter.resetProcessCrashedForTest();
        assertEquals(1, CrashPageWriter.writeForBoot(server, null, 20).written());
    }

    @Test
    void factsAreLoadedOnlyWhenAPageNeedsThem() throws IOException {
        Path a = txt("crash-a.txt", 1_700_000_000L);
        int[] calls = {0};
        CrashPageWriter.writeForBoot(server, () -> {
            calls[0]++;
            return null;
        }, 20, java.util.Map.of());
        assertEquals(1, calls[0]);
        calls[0] = 0;
        CrashPageWriter.writeForBoot(server, () -> {
            calls[0]++;
            return null;
        }, 20, java.util.Map.of());
        assertEquals(0, calls[0], "nothing stale, so no facts copy");
        assertTrue(CrashPageWriter.hasPage(a));
    }

    @Test
    void spentBudgetStopsTheFileChecks() throws IOException {
        txt("crash-a.txt", 1_700_000_003L);
        txt("crash-b.txt", 1_700_000_002L);
        txt("crash-c.txt", 1_700_000_001L);
        CrashPageWriter.Result r = CrashPageWriter.writeForBoot(server, null, 1);
        assertEquals(1, r.written());
        assertEquals(0, r.skipped());
    }

}
