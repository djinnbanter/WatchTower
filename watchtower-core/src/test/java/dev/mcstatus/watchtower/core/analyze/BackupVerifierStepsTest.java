package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The steps a backup check reports while it runs (board data B23). Memory only: the verdict keeps no step. */
class BackupVerifierStepsTest {

    private static final class Rec implements BackupVerifier.Progress {
        final List<String> steps = new ArrayList<>();
        long maxSeen = -1;
        boolean decreased;

        @Override
        public void step(String step) {
            steps.add(step);
        }

        @Override
        public void filesSeen(long n) {
            if (n < maxSeen) {
                decreased = true;
            }
            maxSeen = Math.max(maxSeen, n);
        }
    }

    private static Path bigZip(Path dir, int entries) throws IOException {
        Path zip = dir.resolve("big.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("world/level.dat"));
            zos.write(1);
            zos.closeEntry();
            for (int i = 0; i < entries; i++) {
                zos.putNextEntry(new ZipEntry("world/region/r." + i + ".mca"));
                zos.write(1);
                zos.closeEntry();
            }
        }
        return zip;
    }

    @Test
    void zipReportsOpeningListingDoneAndFilesSeen(@TempDir Path dir) throws IOException {
        Rec rec = new Rec();
        JsonObject r = BackupVerifier.lightVerify(bigZip(dir, 2500), () -> false, rec);
        assertEquals(List.of("opening", "listing", "done"), rec.steps);
        assertEquals(2501, rec.maxSeen);
        assertEquals(false, rec.decreased);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
        assertTrue(r.has("checked_at"), "the verdict carries the time it was reached");
        assertTrue(!r.has("step"), "the step is memory only, never stored with the verdict");
    }

    @Test
    void tarGzReportsTheSameSteps(@TempDir Path dir) throws Exception {
        Path tgz = dir.resolve("w.tar.gz");
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(raw)) {
            for (String name : new String[] {"world/level.dat", "world/region/r.0.0.mca"}) {
                byte[] h = new byte[512];
                byte[] nb = name.getBytes(StandardCharsets.UTF_8);
                System.arraycopy(nb, 0, h, 0, nb.length);
                System.arraycopy("00000000000".getBytes(StandardCharsets.US_ASCII), 0, h, 124, 11);
                h[156] = '0';
                gz.write(h);
            }
            gz.write(new byte[1024]);
        }
        Files.write(tgz, raw.toByteArray());
        Rec rec = new Rec();
        BackupVerifier.lightVerify(tgz, () -> false, rec);
        assertEquals(List.of("opening", "listing", "done"), rec.steps);
        assertEquals(2, rec.maxSeen);
    }

    @Test
    void folderReportsTheSameSteps(@TempDir Path dir) throws IOException {
        Path root = dir.resolve("copy");
        Files.createDirectories(root.resolve("world/region"));
        Files.writeString(root.resolve("world/level.dat"), "x");
        Files.writeString(root.resolve("world/region/r.0.0.mca"), "x");
        Rec rec = new Rec();
        BackupVerifier.lightVerify(root, () -> false, rec);
        assertEquals(List.of("opening", "listing", "done"), rec.steps);
        assertEquals(2, rec.maxSeen);
    }

    @Test
    void aBrokenArchiveStillEndsDone(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("broken.zip");
        Files.writeString(zip, "not-a-zip");
        Rec rec = new Rec();
        JsonObject r = BackupVerifier.lightVerify(zip, () -> false, rec);
        assertEquals(BackupVerifier.STATUS_BROKEN, r.get("status").getAsString());
        assertEquals("opening", rec.steps.get(0));
        assertEquals("done", rec.steps.get(rec.steps.size() - 1));
    }

    @Test
    void aStoppedCheckNeverReportsDone(@TempDir Path dir) throws IOException {
        Rec rec = new Rec();
        org.junit.jupiter.api.Assertions.assertThrows(BackupVerifier.VerifyStoppedException.class,
                () -> BackupVerifier.lightVerify(bigZip(dir, 2500), () -> true, rec));
        assertTrue(!rec.steps.contains("done"));
    }

    @Test
    void withoutAListenerNothingChanges(@TempDir Path dir) throws IOException {
        JsonObject r = BackupVerifier.lightVerify(bigZip(dir, 10), () -> false, null);
        assertEquals(BackupVerifier.STATUS_VERIFIED, r.get("status").getAsString());
    }
}
