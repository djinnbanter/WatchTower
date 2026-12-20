package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Beta.4 task 3.1: a packed log picked in full goes into the pack whole. */
class SupportWholeGzLogTest {

    private static Path gz(Path dir, String name, int lines) throws Exception {
        Path logs = Files.createDirectories(dir.resolve("logs"));
        Path file = logs.resolve(name);
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            for (int i = 1; i <= lines; i++) {
                out.write(("[12:00:00] [Server thread/INFO]: line " + i + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        return file;
    }

    private static SupportEvidenceCollector.BudgetState budget(long hard) {
        return new SupportEvidenceCollector.BudgetState(0, hard, hard, new ArrayList<>());
    }

    private static String packed(Path dir, SupportEvidenceCollector.EvidenceStream stream) throws Exception {
        Path zip = dir.resolve("collected-" + System.nanoTime() + ".zip");
        try (RedactingWriter w = new RedactingWriter(zip, RedactionRules.standard(), PlayerTokens.keepNames(), List.of())) {
            stream.addTo(w);
            w.commit();
        }
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(zip.toFile())) {
            byte[] raw = zf.getInputStream(zf.getEntry(stream.zipName())).readAllBytes();
            if (raw.length > 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) {
                raw = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(raw)).readAllBytes();
            }
            return new String(raw, StandardCharsets.UTF_8);
        }
    }

    @Test
    void wholeGzLogGoesInWhole(@TempDir Path dir) throws Exception {
        gz(dir, "2026-12-01-1.log.gz", 5_000);
        SupportComposeOptions.LogSelection sel = new SupportComposeOptions.LogSelection(
                "2026-12-01-1.log.gz", SupportComposeOptions.LogMode.FULL, 0);
        SupportComposeOptions o = SupportComposeOptions.quickDefaults();
        SupportEvidenceCollector.EvidenceStream s = SupportEvidenceCollector.collectLog(
                dir, sel, o.maxLogBytesTotal(), SupportEvidenceCollector.newBudget(o));
        assertTrue(s.included(), String.valueOf(s.skipReason()));
        assertFalse(s.truncated());
        assertEquals(0L, s.tailLines());
        String text = packed(dir, s);
        assertEquals(5_000, text.lines().count());
        assertTrue(text.startsWith("[12:00:00] [Server thread/INFO]: line 1\n"));
    }

    @Test
    void tailModeStillWorks(@TempDir Path dir) throws Exception {
        gz(dir, "2026-12-01-2.log.gz", 5_000);
        SupportComposeOptions.LogSelection sel = new SupportComposeOptions.LogSelection(
                "2026-12-01-2.log.gz", SupportComposeOptions.LogMode.TAIL, 500);
        SupportComposeOptions o = SupportComposeOptions.quickDefaults();
        SupportEvidenceCollector.EvidenceStream s = SupportEvidenceCollector.collectLog(
                dir, sel, o.maxLogBytesTotal(), SupportEvidenceCollector.newBudget(o));
        assertEquals(500L, s.tailLines());
        String text = packed(dir, s);
        // The writer adds one marker line saying older lines were left out.
        assertEquals(501, text.lines().count());
        assertTrue(text.endsWith("line 5000\n"));
    }

    @Test
    void hardBudgetStillApplies(@TempDir Path dir) throws Exception {
        gz(dir, "2026-12-01-3.log.gz", 50_000);
        SupportComposeOptions.LogSelection sel = new SupportComposeOptions.LogSelection(
                "2026-12-01-3.log.gz", SupportComposeOptions.LogMode.FULL, 0);
        SupportComposeOptions o = SupportComposeOptions.quickDefaults();
        SupportEvidenceCollector.BudgetState small = budget(100_000);
        SupportEvidenceCollector.EvidenceStream s = SupportEvidenceCollector.collectLog(
                dir, sel, o.maxLogBytesTotal(), small);
        assertFalse(s.included());
        assertEquals("budget", s.skipReason());
    }
}
