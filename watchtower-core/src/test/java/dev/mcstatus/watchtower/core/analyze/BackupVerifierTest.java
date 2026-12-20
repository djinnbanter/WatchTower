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

class BackupVerifierTest {

    @Test
    void intactZipIsVerified(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("world-ok.zip");
        writeZip(zip,
                "world/level.dat", "x",
                "world/region/r.0.0.mca", "chunk");
        JsonObject r = BackupVerifier.lightVerify(zip);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
        assertEquals("light", r.get("mode").getAsString());
        assertTrue(r.getAsJsonArray("findings").toString().contains("archive_ok"));
        assertTrue(r.has("checked_at"));
    }

    @Test
    void zipMissingRegionIsSuspicious(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("world-noregion.zip");
        writeZip(zip, "world/level.dat", "x");
        JsonObject r = BackupVerifier.lightVerify(zip);
        assertEquals(BackupVerifier.STATUS_SUSPICIOUS, r.get("status").getAsString());
        assertTrue(r.getAsJsonArray("findings").toString().contains("missing:region_mca"));
    }

    @Test
    void garbageBytesAreBroken(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("broken.zip");
        Files.writeString(zip, "not-a-zip");
        JsonObject r = BackupVerifier.lightVerify(zip);
        assertEquals(BackupVerifier.STATUS_BROKEN, r.get("status").getAsString());
        assertTrue(r.getAsJsonArray("findings").toString().contains("truncated_or_unreadable")
                || r.getAsJsonArray("findings").toString().contains("unreadable"));
    }

    @Test
    void sevenZipIsNotChecked(@TempDir Path dir) throws IOException {
        Path archive = dir.resolve("world.7z");
        Files.writeString(archive, "fake");
        JsonObject r = BackupVerifier.lightVerify(archive);
        assertEquals(BackupVerifier.STATUS_NOT_CHECKED, r.get("status").getAsString());
        assertTrue(r.getAsJsonArray("findings").toString().contains("unsupported_format"));
    }

    @Test
    void folderBackupIsVerified(@TempDir Path dir) throws IOException {
        Path folder = dir.resolve("backup-folder");
        Files.createDirectories(folder.resolve("world/region"));
        Files.writeString(folder.resolve("world/level.dat"), "x");
        Files.writeString(folder.resolve("world/region/r.0.0.mca"), "c");
        JsonObject r = BackupVerifier.lightVerify(folder);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
    }

    @Test
    void levelDatOldCounts(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("old-level.zip");
        writeZip(zip,
                "world/level.dat_old", "x",
                "DIM-1/region/r.0.0.mca", "n");
        JsonObject r = BackupVerifier.lightVerify(zip);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
    }

    /** More entries than the old 50,000 cap. The needed files come last, so a cap would miss them. */
    private static final int BIG = 50_200;

    @Test
    void bigZipReportsEveryNameAndNoSentinel(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("big.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (int i = 0; i < BIG; i++) {
                zos.putNextEntry(new ZipEntry("world/data/f" + i + ".dat"));
                zos.closeEntry();
            }
            zos.putNextEntry(new ZipEntry("world/level.dat"));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("world/region/r.0.0.mca"));
            zos.closeEntry();
        }
        JsonObject r = BackupVerifier.lightVerify(zip);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
        assertFalse(r.getAsJsonArray("findings").toString().contains("scan_capped"));
    }

    @Test
    void bigTarGzReportsEveryNameAndNoSentinel(@TempDir Path dir) throws IOException {
        Path tgz = dir.resolve("big.tar.gz");
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(Files.newOutputStream(tgz))) {
            for (int i = 0; i < BIG; i++) {
                gz.write(tarHeader("world/data/f" + i + ".dat"));
            }
            gz.write(tarHeader("world/level.dat"));
            gz.write(tarHeader("world/region/r.0.0.mca"));
            gz.write(new byte[1024]);
        }
        java.util.List<String> names = BackupVerifier.listTarGzNames(tgz);
        assertEquals(BIG + 2, names.size());
        assertFalse(names.contains("__scan_capped__"));
        JsonObject r = BackupVerifier.lightVerify(tgz);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
    }

    @Test
    void bigFolderReportsEveryNameAndNoSentinel(@TempDir Path dir) throws IOException {
        Path folder = dir.resolve("big-folder");
        Files.createDirectories(folder.resolve("world/data"));
        for (int i = 0; i < BIG; i++) {
            Files.createFile(folder.resolve("world/data/f" + i + ".dat"));
        }
        // sorts after world/data, so a capped walk never reaches it
        Files.createDirectories(folder.resolve("zregion/region"));
        Files.createFile(folder.resolve("zregion/level.dat"));
        Files.createFile(folder.resolve("zregion/region/r.0.0.mca"));
        JsonObject r = BackupVerifier.lightVerify(folder);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
        assertFalse(r.getAsJsonArray("findings").toString().contains("scan_capped"));
    }

    static byte[] tarHeader(String name) {
        byte[] h = new byte[512];
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(n, 0, h, 0, Math.min(n.length, 100));
        byte[] size = "00000000000".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(size, 0, h, 124, size.length);
        return h;
    }

    private static void writeZip(Path zip, String... pathAndContent) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (int i = 0; i < pathAndContent.length; i += 2) {
                zos.putNextEntry(new ZipEntry(pathAndContent[i]));
                zos.write(pathAndContent[i + 1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
    }
}
