package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashPageFilesTest {

    @TempDir
    Path temp;

    private Path txt() throws IOException {
        Path p = temp.resolve("crash-x.txt");
        Files.writeString(p, "---- Minecraft Crash Report ----\nDescription: Watchdog timeout\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(p, FileTime.fromMillis(1_700_000_123_000L));
        return p;
    }

    private void page(Path txt, CrashPage.Source source) throws IOException {
        CrashPage cp = new CrashPage(new JsonObject(), "t", Files.getLastModifiedTime(txt).toInstant().getEpochSecond(),
                Files.size(txt), source, Instant.parse("2026-12-07T10:00:00Z"), null);
        Files.writeString(CrashPageFiles.pagePathFor(txt), CrashPageHtml.render(cp), StandardCharsets.UTF_8);
    }

    @Test
    void pagePathSwapsExtension() {
        assertEquals(Path.of("d", "crash-x.html"), CrashPageFiles.pagePathFor(Path.of("d", "crash-x.txt")));
    }

    @Test
    void needsWriteWhenMissing() throws IOException {
        assertTrue(CrashPageFiles.needsWrite(txt()));
    }

    @Test
    void needsWriteWhenTxtSizeChanged() throws IOException {
        Path t = txt();
        page(t, CrashPage.Source.BOOT);
        assertFalse(CrashPageFiles.needsWrite(t));
        Files.writeString(t, "longer text than before, much longer\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(t, FileTime.fromMillis(1_700_000_123_000L));
        assertTrue(CrashPageFiles.needsWrite(t));
    }

    @Test
    void needsWriteWhenTxtMtimeChanged() throws IOException {
        Path t = txt();
        page(t, CrashPage.Source.BOOT);
        Files.setLastModifiedTime(t, FileTime.fromMillis(1_700_000_999_000L));
        assertTrue(CrashPageFiles.needsWrite(t));
    }

    @Test
    void needsWriteWhenSourceDying() throws IOException {
        Path t = txt();
        page(t, CrashPage.Source.DYING);
        assertTrue(CrashPageFiles.needsWrite(t));
    }

    @Test
    void needsWriteWhenVersionOld() throws IOException {
        Path t = txt();
        page(t, CrashPage.Source.BOOT);
        Path p = CrashPageFiles.pagePathFor(t);
        String html = Files.readString(p, StandardCharsets.UTF_8)
                .replace("content=\"v=" + CrashPageHtml.VERSION + ";", "content=\"v=0;");
        Files.writeString(p, html, StandardCharsets.UTF_8);
        assertTrue(CrashPageFiles.needsWrite(t));
    }

    @Test
    void aRecoveryToolPageIsNeverRewrittenForAVersionBump() throws IOException {
        Path t = txt();
        page(t, CrashPage.Source.CLI);
        Path p = CrashPageFiles.pagePathFor(t);
        Files.writeString(p, Files.readString(p, StandardCharsets.UTF_8)
                .replace("content=\"v=" + CrashPageHtml.VERSION + ";", "content=\"v=0;"), StandardCharsets.UTF_8);
        assertFalse(CrashPageFiles.needsWrite(t), "old v=, CLI source, txt unchanged");
        Files.writeString(t, "changed text that is longer", StandardCharsets.UTF_8);
        assertTrue(CrashPageFiles.needsWrite(t), "a changed txt still rewrites it");
    }

    @Test
    void noWriteWhenCurrentBootPage() throws IOException {
        Path t = txt();
        page(t, CrashPage.Source.BOOT);
        assertFalse(CrashPageFiles.needsWrite(t));
    }

    @Test
    void writeAtomicLeavesNoTempOnSuccess() throws IOException {
        Path target = temp.resolve("crash-y.html");
        CrashPageFiles.writeAtomic(target, "one");
        CrashPageFiles.writeAtomic(target, "two");
        assertEquals("two", Files.readString(target));
        try (Stream<Path> s = Files.list(temp)) {
            assertEquals(1, s.count());
        }
    }

    @Test
    void readCrashTextIsCapped() throws IOException {
        Path t = temp.resolve("big.txt");
        Files.write(t, new byte[CrashPageHtml.MAX_TEXT_BYTES + 100]);
        assertEquals(CrashPageHtml.MAX_TEXT_BYTES, CrashPageFiles.readCrashText(t).length());
    }

    @Test
    void headRowHasFixWords() throws IOException {
        Path server = temp.resolve("server");
        Files.createDirectories(server.resolve("crash-reports"));
        Path crash = server.resolve("crash-reports").resolve("crash-w.txt");
        Files.writeString(crash, """
                ---- Minecraft Crash Report ----
                Description: Watching Server

                java.lang.Error: Watchdog
                \tat net.minecraft.server.MinecraftServer.tickServer(MinecraftServer.java:1)
                """, StandardCharsets.UTF_8);
        JsonObject row = CrashMtimeScanner.headRow(crash, server.toString());
        assertEquals("crash-w.txt", row.get("file").getAsString());
        assertTrue(row.has("title"), row.toString());
        assertTrue(row.has("fix_plan"), row.toString());
        assertTrue(row.has("failure_kind"));
    }

    private static JsonObject withoutWords(JsonObject row) {
        JsonObject c = row.deepCopy();
        for (String k : new String[] {"title", "fix_headline", "fix_headline_first", "fix_steps", "fix_plan",
                "create_issue", "confidence_label"}) {
            c.remove(k);
        }
        return c;
    }

    /** What the Crashes tab does to a row that has no words (CrashRoutes.fillMissingCrashWords), step for step. */
    private static JsonObject tabWords(JsonObject row, java.util.Map<String, String> families) {
        JsonObject c = withoutWords(row);
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.carryCreateIssue(c);
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(c);
        dev.mcstatus.watchtower.core.analyze.CrashFixPlan.fill(c,
                dev.mcstatus.watchtower.core.collect.mods.InstalledModIds.rowsForServer(null), families);
        return c;
    }

    private void assertSameWords(JsonObject row, java.util.Map<String, String> families) {
        JsonObject tab = tabWords(row, families);
        assertEquals(tab.get("title"), row.get("title"));
        assertEquals(tab.get("fix_headline"), row.get("fix_headline"));
        assertEquals(tab.getAsJsonObject("fix_plan").get("chip_label"), row.getAsJsonObject("fix_plan").get("chip_label"));
        assertEquals(tab.getAsJsonObject("fix_plan").get("chip_tone"), row.getAsJsonObject("fix_plan").get("chip_tone"));
        assertEquals(tab.getAsJsonObject("fix_plan").get("family"), row.getAsJsonObject("fix_plan").get("family"));
    }

    @Test
    void headRowCarriesModFieldsAndTabWords() throws IOException {
        Path server = temp.resolve("server2");
        Files.createDirectories(server.resolve("crash-reports"));
        Path crash = server.resolve("crash-reports").resolve("crash-m.txt");
        Files.writeString(crash, """
                ---- Minecraft Crash Report ----
                Description: Ticking block entity

                java.lang.NullPointerException: Cannot read field "axis" because "mf.axis" is null
                	at com.simibubi.create.content.contraptions.ContraptionHandler.tick(ContraptionHandler.java:1)
                """, StandardCharsets.UTF_8);
        java.util.Map<String, String> families = java.util.Map.of("mod_runtime", "mod");
        JsonObject row = CrashMtimeScanner.headRow(crash, server.toString(), families);
        assertSameWords(row, families);
        assertSameWords(CrashMtimeScanner.headRow(crash, server.toString()), java.util.Map.of());
    }

    @Test
    void createContraptionRowGetsCreateIssueLikeTheTab() {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-c.txt");
        row.addProperty("failure_kind", "mod_runtime");
        row.addProperty("primary_mod_id", "create");
        row.addProperty("plain_english", "A Create contraption hit a null axis.");
        JsonObject viaHead = row.deepCopy();
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.carryCreateIssue(viaHead);
        assertEquals("contraption_collision", viaHead.get("create_issue").getAsString());
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(viaHead);
        JsonObject noCarry = row.deepCopy();
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(noCarry);
        assertTrue(!viaHead.get("title").equals(noCarry.get("title"))
                || !viaHead.get("fix_headline").equals(noCarry.get("fix_headline")),
                "create_issue should change the words");
    }

    @Test
    void needsWriteReadsOnlyTheHead() throws IOException {
        Path t = txt();
        page(t, CrashPage.Source.BOOT);
        Path p = CrashPageFiles.pagePathFor(t);
        byte[] good = Files.readAllBytes(p);
        byte[] big = new byte[good.length + 200_000];
        System.arraycopy(good, 0, big, 0, good.length);
        // Invalid UTF-8 and junk far past the head: a full read would not change the answer, a bad head would.
        for (int i = good.length; i < big.length; i++) {
            big[i] = (byte) 0xFF;
        }
        Files.write(p, big);
        assertFalse(CrashPageFiles.needsWrite(t));
    }

}
