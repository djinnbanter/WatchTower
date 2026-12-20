package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** A check stops on an interrupt or a stopped world, and reports no status. */
class BackupVerifierStopTest {

    private static Path smallZip(Path dir) throws IOException {
        Path zip = dir.resolve("w.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("world/level.dat"));
            zos.write("x".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("world/region/r.0.0.mca"));
            zos.closeEntry();
        }
        return zip;
    }

    @Test
    void stoppedWorldStopsTheCheck(@TempDir Path dir) throws IOException {
        Path zip = smallZip(dir);
        assertThrows(BackupVerifier.VerifyStoppedException.class, () -> BackupVerifier.lightVerify(zip, () -> true));
    }

    @Test
    void stopIsHonoredInsideOneHugeTarEntry(@TempDir Path dir) throws IOException {
        Path tgz = dir.resolve("huge.tar.gz");
        long size = 64L << 20;
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(Files.newOutputStream(tgz))) {
            byte[] h = BackupVerifierTest.tarHeader("world/region/huge.mca");
            byte[] octal = String.format("%011o", size).getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(octal, 0, h, 124, octal.length);
            gz.write(h);
            byte[] zeros = new byte[1 << 16];
            for (long w = 0; w < size; w += zeros.length) {
                gz.write(zeros);
            }
            gz.write(new byte[1024]);
        }
        int[] asked = {0};
        // false at the first header, true on the first check made while skipping the entry's data
        assertThrows(BackupVerifier.VerifyStoppedException.class,
                () -> BackupVerifier.listTarGzNames(tgz, () -> ++asked[0] > 1));
    }

    @Test
    void notStoppedStillVerifies(@TempDir Path dir) throws IOException {
        JsonObject r = BackupVerifier.lightVerify(smallZip(dir), () -> false);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
    }

    @Test
    void interruptStopsZipTarAndFolder(@TempDir Path dir) throws IOException {
        Path zip = smallZip(dir);
        Path folder = dir.resolve("f");
        Files.createDirectories(folder.resolve("world/region"));
        Files.writeString(folder.resolve("world/level.dat"), "x");
        Path tgz = dir.resolve("t.tar.gz");
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(Files.newOutputStream(tgz))) {
            gz.write(BackupVerifierTest.tarHeader("world/level.dat"));
            gz.write(new byte[1024]);
        }
        Thread.currentThread().interrupt();
        try {
            assertThrows(BackupVerifier.VerifyStoppedException.class, () -> BackupVerifier.lightVerify(zip));
            assertThrows(BackupVerifier.VerifyStoppedException.class, () -> BackupVerifier.lightVerify(tgz));
            assertThrows(BackupVerifier.VerifyStoppedException.class, () -> BackupVerifier.lightVerify(folder));
        } finally {
            Thread.interrupted();
        }
    }
}
