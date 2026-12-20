package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Test-restore progress and step reporting (board data B24). */
class BackupTestRestoreProgressTest {

    private static final long TEN_GIB = 10L * 1024 * 1024 * 1024;

    private static void tarEntry(OutputStream gz, String name, byte[] body) throws Exception {
        byte[] h = new byte[512];
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nb, 0, h, 0, nb.length);
        System.arraycopy(String.format("%011o", body.length).getBytes(StandardCharsets.US_ASCII), 0, h, 124, 11);
        h[156] = '0';
        gz.write(h);
        gz.write(body);
        gz.write(new byte[(512 - (body.length % 512)) % 512]);
    }

    /** About 5 MB of random bytes (it does not compress) over ten entries. */
    private static Path bigTarGz(Path file) throws Exception {
        Random rnd = new Random(42);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(raw)) {
            for (int i = 0; i < 10; i++) {
                byte[] body = new byte[512 * 1024];
                rnd.nextBytes(body);
                tarEntry(gz, "world/region/r." + i + ".mca", body);
            }
            tarEntry(gz, "world/level.dat", "lvl".getBytes(StandardCharsets.UTF_8));
            gz.write(new byte[1024]);
        }
        Files.write(file, raw.toByteArray());
        return file;
    }

    @Test
    void tarGzProgressRisesThroughSeveralValuesBeforeHundred(@TempDir Path server) throws Exception {
        Path tgz = bigTarGz(server.resolve("big.tar.gz"));
        assertTrue(Files.size(tgz) > 5_000_000L);
        Path dest = BackupTestRestore.sandboxForId(server, "p1");
        List<Integer> seen = new ArrayList<>();
        BackupTestRestore.extract(tgz, dest, seen::add, () -> TEN_GIB);
        TreeSet<Integer> before100 = new TreeSet<>();
        int prev = -1;
        for (int v : seen) {
            assertTrue(v >= prev, "progress never goes back: " + seen);
            prev = v;
            if (v < 100) {
                before100.add(v);
            }
        }
        assertTrue(before100.size() >= 4, "several distinct values before 100, got " + seen);
        assertTrue(before100.last() > 50, "progress reaches past half before the end, got " + seen);
        assertEquals(100, seen.get(seen.size() - 1).intValue());
    }

    private static final class Recorder implements BackupTestRestore.StepListener {
        final List<String> steps = new ArrayList<>();
        long needed = -1;
        long free = -1;

        @Override
        public void step(String step) {
            if (steps.isEmpty() || !steps.get(steps.size() - 1).equals(step)) {
                steps.add(step);
            }
        }

        @Override
        public void space(long neededBytes, long freeBytes) {
            needed = neededBytes;
            free = freeBytes;
        }
    }

    private static Path zipOf(Path file, int bodyBytes) throws Exception {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(file))) {
            zos.putNextEntry(new ZipEntry("world/level.dat"));
            zos.write(new byte[bodyBytes]);
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("world/region/r.0.0.mca"));
            zos.write(new byte[bodyBytes]);
            zos.closeEntry();
        }
        return file;
    }

    @Test
    void stepsRunInOrderAndZipReportsPrescanTotal(@TempDir Path server) throws Exception {
        Path zip = zipOf(server.resolve("a.zip"), 3000);
        Path dest = BackupTestRestore.sandboxForId(server, "s1");
        Recorder rec = new Recorder();
        BackupTestRestore.extract(zip, dest, null, () -> TEN_GIB, rec);
        assertEquals(List.of("checking_space", "unpacking", "reading_world", "done"), rec.steps);
        assertEquals(6000L, rec.needed);
        assertEquals(TEN_GIB, rec.free);
    }

    @Test
    void tarGzNeededBytesEqualsPrescanTotal(@TempDir Path server) throws Exception {
        Path tgz = bigTarGz(server.resolve("t.tar.gz"));
        Recorder rec = new Recorder();
        BackupTestRestore.extract(tgz, BackupTestRestore.sandboxForId(server, "s2"), null, () -> TEN_GIB, rec);
        assertEquals(10L * 512 * 1024 + 3, rec.needed);
        assertEquals(List.of("checking_space", "unpacking", "reading_world", "done"), rec.steps);
    }

    @Test
    void refusedForSpaceStopsAtCheckingSpace(@TempDir Path server) throws Exception {
        Path zip = zipOf(server.resolve("b.zip"), 3000);
        Recorder rec = new Recorder();
        var ex = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> BackupTestRestore.extract(zip, BackupTestRestore.sandboxForId(server, "s3"), null,
                        () -> 10L, rec));
        assertEquals("insufficient_disk", ex.getMessage());
        assertEquals(List.of("checking_space"), rec.steps);
        assertFalse(rec.steps.contains("unpacking"));
    }

    @Test
    void sandboxIsRelativeToTheWatchtowerFolder(@TempDir Path server) {
        String rel = BackupTestRestore.sandboxRelative(server, "t-1");
        assertTrue(rel.endsWith("/t-1"), rel);
        assertFalse(rel.contains(":"), rel);
        assertFalse(rel.startsWith("/"), rel);
        assertFalse(rel.contains(server.getFileName().toString() + "/"), rel);
    }
}
