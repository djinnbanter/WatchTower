package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** R29: first-sight counting of a backup's files and size, and storing it on the backup row. */
class BackupCountTest {

    @Test
    void zipCountFromCentralDirectory(@TempDir Path dir) throws IOException {
        Path zip = dir.resolve("world.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String n : new String[]{"world/level.dat", "world/region/r.0.0.mca", "world/region/r.0.1.mca"}) {
                zos.putNextEntry(new ZipEntry(n));
                zos.write("data".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        long[] c = BackupVerifier.countFiles(zip, () -> false);
        assertNotNull(c);
        assertEquals(3, c[0]);
        assertEquals(Files.size(zip), c[1], "an archive's size is the file size");
    }

    @Test
    void folderCountReadsNoContents(@TempDir Path dir) throws IOException {
        Path folder = Files.createDirectories(dir.resolve("snap"));
        Files.createDirectories(folder.resolve("world/region"));
        Files.write(folder.resolve("world/level.dat"), new byte[100]);
        Files.write(folder.resolve("world/region/r.0.0.mca"), new byte[250]);
        // A link to a folder outside the backup is not followed.
        Path outside = Files.createDirectories(dir.resolve("outside"));
        Files.write(outside.resolve("big.bin"), new byte[9000]);
        boolean linked = true;
        try {
            Files.createSymbolicLink(folder.resolve("link"), outside);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            linked = false;
        }
        long[] c = BackupVerifier.countFiles(folder, () -> false);
        assertNotNull(c);
        assertEquals(2, c[0], "only the real files, no link followed");
        assertEquals(350, c[1], "size comes from file attributes");
        assumeTrue(linked, "symbolic links not allowed here, the link half was skipped");
    }

    @Test
    void unsupportedFormatHasNoCount(@TempDir Path dir) throws IOException {
        Path other = dir.resolve("world.7z");
        Files.write(other, new byte[10]);
        assertNull(BackupVerifier.countFiles(other, () -> false));
        assertNull(BackupVerifier.countFiles(dir.resolve("gone.zip"), () -> false));
    }

    @Test
    void countStoredOnRow() throws IOException {
        InMemoryOpsStore store = new InMemoryOpsStore();
        JsonObject row = new JsonObject();
        row.addProperty("path", "/b/world.zip");
        JsonArray inv = new JsonArray();
        inv.add(row);
        JsonObject live = new JsonObject();
        live.add("inventory", inv);
        store.save(s -> s.document().add(OpsCacheSchema.BACKUPS_LIVE, live));

        JsonObject verify = new JsonObject();
        verify.addProperty("status", BackupVerifier.STATUS_VERIFIED);
        verify.addProperty("file_count", 3);
        verify.addProperty("size_bytes", 1234L);
        OpsCacheWriter.applyBackupVerify(store, "/b/world.zip", verify);

        JsonObject saved = store.readDocument().getAsJsonObject(OpsCacheSchema.BACKUPS_LIVE)
                .getAsJsonArray("inventory").get(0).getAsJsonObject();
        assertEquals(3, saved.get("file_count").getAsInt());
        assertEquals(1234L, saved.get("size_bytes").getAsLong());
        assertEquals("verified", saved.getAsJsonObject("verify").get("status").getAsString());
        assertFalse(saved.getAsJsonObject("verify").has("file_count"), "the count lives on the row, not in verify");
    }

    @Test
    void countSurvivesInventoryRebuild() {
        JsonObject old = new JsonObject();
        old.addProperty("path", "/b/world.zip");
        old.addProperty("file_count", 7);
        old.addProperty("size_bytes", 99L);
        JsonArray oldInv = new JsonArray();
        oldInv.add(old);
        JsonObject previous = new JsonObject();
        previous.add("inventory", oldInv);

        JsonObject fresh = new JsonObject();
        fresh.addProperty("path", "/b/world.zip");
        JsonArray freshInv = new JsonArray();
        freshInv.add(fresh);

        JsonObject merged = BackupVerifyAttacher.mergePreserving(freshInv, previous).get(0).getAsJsonObject();
        assertEquals(7, merged.get("file_count").getAsInt());
        assertEquals(99L, merged.get("size_bytes").getAsLong());
        assertTrue(merged.has("path"));
    }

    @Test
    void rewrittenBackupIsRecountedAndReverified() {
        JsonObject verify = new JsonObject();
        verify.addProperty("status", BackupVerifier.STATUS_VERIFIED);
        JsonObject old = new JsonObject();
        old.addProperty("path", "/b/latest.zip");
        old.addProperty("time", "2026-11-15T03:00:00+00:00");
        old.addProperty("size_gb", 1.5);
        old.addProperty("file_count", 7);
        old.addProperty("size_bytes", 99L);
        old.add("verify", verify);
        JsonArray oldInv = new JsonArray();
        oldInv.add(old);
        JsonObject previous = new JsonObject();
        previous.add("inventory", oldInv);

        // Same name, new time: a different backup.
        JsonObject rewritten = new JsonObject();
        rewritten.addProperty("path", "/b/latest.zip");
        rewritten.addProperty("time", "2026-11-16T03:00:00+00:00");
        rewritten.addProperty("size_gb", 1.5);
        JsonArray f1 = new JsonArray();
        f1.add(rewritten);
        JsonObject r1 = BackupVerifyAttacher.mergePreserving(f1, previous).get(0).getAsJsonObject();
        assertFalse(r1.has("file_count"), "a rewritten backup is counted again");
        assertFalse(r1.has("size_bytes"));
        assertFalse(r1.has("verify"), "and verified again");

        // Same name, same time, new size: also a different backup.
        JsonObject grown = new JsonObject();
        grown.addProperty("path", "/b/latest.zip");
        grown.addProperty("time", "2026-11-15T03:00:00+00:00");
        grown.addProperty("size_gb", 2.0);
        JsonArray f2 = new JsonArray();
        f2.add(grown);
        JsonObject r2 = BackupVerifyAttacher.mergePreserving(f2, previous).get(0).getAsJsonObject();
        assertFalse(r2.has("file_count"));
        assertFalse(r2.has("verify"));

        // Same name, same time, same size: the same backup keeps its count and verify.
        JsonObject same = new JsonObject();
        same.addProperty("path", "/b/latest.zip");
        same.addProperty("time", "2026-11-15T03:00:00+00:00");
        same.addProperty("size_gb", 1.5);
        JsonArray f3 = new JsonArray();
        f3.add(same);
        JsonObject r3 = BackupVerifyAttacher.mergePreserving(f3, previous).get(0).getAsJsonObject();
        assertEquals(7, r3.get("file_count").getAsInt());
        assertEquals(99L, r3.get("size_bytes").getAsLong());
        assertTrue(r3.has("verify"));
    }

    @Test
    void tarGzCountRecordedFromVerify(@TempDir Path dir) throws IOException {
        Path tgz = dir.resolve("world.tar.gz");
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(Files.newOutputStream(tgz))) {
            gz.write(BackupVerifierTest.tarHeader("world/level.dat"));
            gz.write(BackupVerifierTest.tarHeader("world/region/r.0.0.mca"));
            gz.write(BackupVerifierTest.tarHeader("world/region/r.0.1.mca"));
            gz.write(new byte[1024]);
        }
        JsonObject r = BackupVerifier.lightVerify(tgz);
        assertEquals(3, r.get("file_count").getAsInt(), "the listing the check already makes gives the count");
        assertEquals(Files.size(tgz), r.get("size_bytes").getAsLong());
    }

    @Test
    void folderVerifyListingCarriesCountOnce(@TempDir Path dir) throws IOException {
        Path folder = Files.createDirectories(dir.resolve("snap/world/region"));
        Files.write(folder.resolve("r.0.0.mca"), new byte[40]);
        Files.write(dir.resolve("snap/world/level.dat"), new byte[60]);
        JsonObject r = BackupVerifier.lightVerify(dir.resolve("snap"));
        assertEquals(2, r.get("file_count").getAsInt());
        assertEquals(100L, r.get("size_bytes").getAsLong());
    }
}
