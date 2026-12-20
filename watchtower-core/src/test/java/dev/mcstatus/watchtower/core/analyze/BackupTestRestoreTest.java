package dev.mcstatus.watchtower.core.analyze;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class BackupTestRestoreTest {

    @Test
    void refuseZipSlip(@TempDir Path server) throws Exception {
        Path dest = BackupTestRestore.sandboxForId(server, "t1");
        Files.createDirectories(dest);
        assertThrows(Exception.class, () -> BackupTestRestore.resolveZipSlip(dest, "../escape.txt"));
        assertThrows(Exception.class, () -> BackupTestRestore.resolveZipSlip(dest, "/etc/passwd"));
    }

    @Test
    void extractZipAndVerify(@TempDir Path server) throws Exception {
        Path backups = server.resolve("backups");
        Files.createDirectories(backups);
        Path zip = backups.resolve("ok.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            zos.putNextEntry(new ZipEntry("world/level.dat"));
            zos.write("x".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("world/region/r.0.0.mca"));
            zos.write("c".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        Path dest = BackupTestRestore.sandboxForId(server, "job1");
        var result = BackupTestRestore.extract(zip, dest, null);
        assertEquals(BackupVerifier.STATUS_VERIFIED, result.get("status").getAsString());
        assertTrue(Files.isRegularFile(dest.resolve("world/level.dat")));
        assertTrue(BackupTestRestore.isInsideRestoreRoot(server, dest));
        BackupTestRestore.deleteSandbox(server, "job1");
        assertFalse(Files.exists(dest));
    }

    private static final long GIB = 1024L * 1024 * 1024;

    private static Path zipOf(Path file, String[] names, byte[][] data) throws Exception {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(file))) {
            for (int i = 0; i < names.length; i++) {
                zos.putNextEntry(new ZipEntry(names[i]));
                zos.write(data[i]);
                zos.closeEntry();
            }
        }
        return file;
    }

    private static boolean hasAnyFile(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return false;
        }
        try (var walk = Files.walk(dir)) {
            return walk.anyMatch(Files::isRegularFile);
        }
    }

    private static byte[] tarGz(String[] names, byte[][] data, long[] declared) throws Exception {
        java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(raw)) {
            for (int i = 0; i < names.length; i++) {
                byte[] h = new byte[512];
                byte[] nb = names[i].getBytes(StandardCharsets.UTF_8);
                System.arraycopy(nb, 0, h, 0, nb.length);
                String size = String.format("%011o", declared[i]);
                System.arraycopy(size.getBytes(StandardCharsets.US_ASCII), 0, h, 124, 11);
                h[156] = '0';
                gz.write(h);
                gz.write(data[i]);
                gz.write(new byte[(int) ((512 - (data[i].length % 512)) % 512)]);
            }
            gz.write(new byte[1024]);
        }
        return raw.toByteArray();
    }

    @Test
    void refusesWhenUnpackedTooBig(@TempDir Path server) throws Exception {
        Path zip = zipOf(server.resolve("big.zip"), new String[] {"world/a.bin"}, new byte[][] {new byte[5000]});
        Path dest = BackupTestRestore.sandboxForId(server, "big");
        // free = 1 GiB + 100 bytes, so only 100 bytes may unpack
        var ex = assertThrows(java.io.IOException.class,
                () -> BackupTestRestore.extract(zip, dest, null, () -> GIB + 100));
        assertEquals("insufficient_disk", ex.getMessage());
        assertFalse(hasAnyFile(dest));
    }

    @Test
    void lyingSizeStops(@TempDir Path server) throws Exception {
        Path zip = zipOf(server.resolve("lie.zip"), new String[] {"world/a.bin"}, new byte[][] {new byte[100_000]});
        byte[] all = Files.readAllBytes(zip);
        int patched = 0;
        for (int i = 0; i + 28 < all.length; i++) {
            // central directory header PK 01 02: uncompressed size sits at +24
            if (all[i] == 0x50 && all[i + 1] == 0x4b && all[i + 2] == 0x01 && all[i + 3] == 0x02) {
                all[i + 24] = 0x00;
                all[i + 25] = 0x04;
                all[i + 26] = 0x00;
                all[i + 27] = 0x00;
                patched++;
            }
        }
        assertEquals(1, patched);
        Files.write(zip, all);
        Path dest = BackupTestRestore.sandboxForId(server, "lie");
        assertThrows(java.io.IOException.class, () -> BackupTestRestore.extract(zip, dest, null));
        assertFalse(Files.exists(dest));
    }

    @Test
    void refusesDotDotEntry(@TempDir Path server) throws Exception {
        Path zip = zipOf(server.resolve("dd.zip"), new String[] {"ok/a.txt", "../escape.txt"},
                new byte[][] {new byte[3], new byte[3]});
        Path dest = BackupTestRestore.sandboxForId(server, "dd");
        assertThrows(java.io.IOException.class, () -> BackupTestRestore.extract(zip, dest, null));
        assertFalse(hasAnyFile(dest));
        assertFalse(Files.exists(dest.resolveSibling("escape.txt")));
    }

    @Test
    void refusesAbsoluteEntry(@TempDir Path server) throws Exception {
        Path zip = zipOf(server.resolve("abs.zip"), new String[] {"ok/a.txt", "/etc/passwd"},
                new byte[][] {new byte[3], new byte[3]});
        Path dest = BackupTestRestore.sandboxForId(server, "abs");
        assertThrows(java.io.IOException.class, () -> BackupTestRestore.extract(zip, dest, null));
        assertFalse(hasAnyFile(dest));
    }

    @Test
    void innerDotDotStaysInsideAndIsAllowed(@TempDir Path server) throws Exception {
        Path zip = zipOf(server.resolve("in.zip"), new String[] {"a/../b.txt"}, new byte[][] {new byte[3]});
        Path dest = BackupTestRestore.sandboxForId(server, "in");
        BackupTestRestore.extract(zip, dest, null);
        assertTrue(Files.isRegularFile(dest.resolve("b.txt")));
    }

    @Test
    void tarRefusesDotDotEntryBeforeWriting(@TempDir Path server) throws Exception {
        Path tgz = server.resolve("dd.tar.gz");
        Files.write(tgz, tarGz(new String[] {"ok/a.txt", "../escape.txt"},
                new byte[][] {new byte[3], new byte[3]}, new long[] {3, 3}));
        Path dest = BackupTestRestore.sandboxForId(server, "tdd");
        assertThrows(java.io.IOException.class, () -> BackupTestRestore.extract(tgz, dest, null));
        assertFalse(hasAnyFile(dest));
    }

    @Test
    void tarRefusesWhenUnpackedTooBig(@TempDir Path server) throws Exception {
        Path tgz = server.resolve("big.tar.gz");
        Files.write(tgz, tarGz(new String[] {"world/a.bin"}, new byte[][] {new byte[5000]}, new long[] {5000}));
        Path dest = BackupTestRestore.sandboxForId(server, "tbig");
        var ex = assertThrows(java.io.IOException.class,
                () -> BackupTestRestore.extract(tgz, dest, null, () -> GIB + 100));
        assertEquals("insufficient_disk", ex.getMessage());
        assertFalse(hasAnyFile(dest));
    }

    @Test
    void runningAtBootBecomesInterrupted() {
        var job = BackupTestRestore.newJob("j1", "a.zip", "d");
        var out = BackupTestRestore.interruptIfStale(job, false, java.time.Instant.now());
        assertEquals("interrupted", out.get("status").getAsString());
        assertEquals("The server stopped during the test restore.", out.get("error").getAsString());
    }

    @Test
    void oldRunningBecomesInterrupted() {
        var now = java.time.Instant.parse("2026-11-02T12:00:00Z");
        var job = BackupTestRestore.newJob("j1", "a.zip", "d");
        job.addProperty("started_at", now.minusSeconds(7 * 3600).toString());
        assertEquals("interrupted",
                BackupTestRestore.interruptIfStale(job, true, now).get("status").getAsString());
        job.addProperty("started_at", now.minusSeconds(3600).toString());
        assertEquals("running",
                BackupTestRestore.interruptIfStale(job, true, now).get("status").getAsString());
    }

    @Test
    void sandboxMustStayUnderRestoreRoot(@TempDir Path server) {
        Path outside = server.resolve("world");
        assertFalse(BackupTestRestore.isInsideRestoreRoot(server, outside));
    }

    // ---- GNU long names and PAX headers ----

    private static void tarEntry(java.io.OutputStream gz, String name, char type, byte[] body) throws Exception {
        byte[] h = new byte[512];
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nb, 0, h, 0, Math.min(100, nb.length));
        String size = String.format("%011o", body.length);
        System.arraycopy(size.getBytes(StandardCharsets.US_ASCII), 0, h, 124, 11);
        h[156] = (byte) type;
        gz.write(h);
        gz.write(body);
        gz.write(new byte[(512 - (body.length % 512)) % 512]);
    }

    private static void gnuLongName(java.io.OutputStream gz, String realName) throws Exception {
        byte[] nb = (realName + "\0").getBytes(StandardCharsets.UTF_8);
        tarEntry(gz, "././@LongLink", 'L', nb);
    }

    private static void paxPath(java.io.OutputStream gz, String realName) throws Exception {
        String rest = " path=" + realName + "\n";
        int len = rest.length() + 1;
        while (String.valueOf(len).length() + rest.length() != len) {
            len = String.valueOf(len).length() + rest.length();
        }
        tarEntry(gz, "PaxHeader/x", 'x', (len + rest).getBytes(StandardCharsets.UTF_8));
    }

    private static Path tarOf(Path file, ThrowingWriter w) throws Exception {
        java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(raw)) {
            w.write(gz);
            gz.write(new byte[1024]);
        }
        Files.write(file, raw.toByteArray());
        return file;
    }

    private interface ThrowingWriter {
        void write(java.io.OutputStream gz) throws Exception;
    }

    private static final String LONG_DIR = "world/region/" + "d".repeat(110) + "/";

    @Test
    void gnuLongNameExtractsUnderRealName(@TempDir Path server) throws Exception {
        String real = LONG_DIR + "r.0.0.mca";
        assertTrue(real.length() > 130);
        Path tgz = tarOf(server.resolve("gnu.tar.gz"), gz -> {
            gnuLongName(gz, real);
            tarEntry(gz, real.substring(0, 100), '0', "region".getBytes(StandardCharsets.UTF_8));
        });
        Path dest = BackupTestRestore.sandboxForId(server, "gnu");
        BackupTestRestore.extract(tgz, dest, null);
        assertEquals("region", Files.readString(dest.resolve(real)));
        assertFalse(Files.exists(dest.resolve("@LongLink")));
        assertFalse(Files.exists(dest.resolve("././@LongLink")));
    }

    @Test
    void paxPathExtractsUnderRealName(@TempDir Path server) throws Exception {
        String real = LONG_DIR + "level.dat";
        Path tgz = tarOf(server.resolve("pax.tar.gz"), gz -> {
            paxPath(gz, real);
            tarEntry(gz, "PaxHeaders/level.dat", '0', "lvl".getBytes(StandardCharsets.UTF_8));
        });
        Path dest = BackupTestRestore.sandboxForId(server, "pax");
        BackupTestRestore.extract(tgz, dest, null);
        assertEquals("lvl", Files.readString(dest.resolve(real)));
    }

    @Test
    void longNameTraversalStillRefused(@TempDir Path server) throws Exception {
        String evil = "../" + "e".repeat(120) + "/escape.txt";
        Path tgz = tarOf(server.resolve("evil.tar.gz"), gz -> {
            gnuLongName(gz, evil);
            tarEntry(gz, "short.txt", '0', new byte[3]);
        });
        Path dest = BackupTestRestore.sandboxForId(server, "evil");
        assertThrows(java.io.IOException.class, () -> BackupTestRestore.extract(tgz, dest, null));
        assertFalse(hasAnyFile(dest));
    }

    private static void paxRecord(java.io.OutputStream gz, String record) throws Exception {
        String rest = " " + record + "\n";
        int len = rest.length() + 1;
        while (String.valueOf(len).length() + rest.length() != len) {
            len = String.valueOf(len).length() + rest.length();
        }
        tarEntry(gz, "PaxHeader/x", 'x', (len + rest).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void paxNegativeSizeRejected(@TempDir Path server) throws Exception {
        Path tgz = tarOf(server.resolve("neg.tar.gz"), gz -> {
            paxRecord(gz, "size=-1");
            tarEntry(gz, "a.txt", '0', new byte[3]);
        });
        Path dest = BackupTestRestore.sandboxForId(server, "neg");
        java.io.IOException e = assertThrows(java.io.IOException.class, () -> BackupTestRestore.extract(tgz, dest, null));
        assertEquals("tar_header_invalid", e.getMessage());
        assertFalse(hasAnyFile(dest));
    }

    @Test
    void paxHugeSizeRejected(@TempDir Path server) throws Exception {
        Path tgz = tarOf(server.resolve("huge.tar.gz"), gz -> {
            paxRecord(gz, "size=9223372036854775807");
            tarEntry(gz, "a.txt", '0', new byte[3]);
        });
        Path dest = BackupTestRestore.sandboxForId(server, "huge");
        java.io.IOException e = assertThrows(java.io.IOException.class, () -> BackupTestRestore.extract(tgz, dest, null));
        assertEquals("tar_header_invalid", e.getMessage());
        assertFalse(hasAnyFile(dest));
    }

    @Test
    void paxPathWithNulRejected(@TempDir Path server) throws Exception {
        Path tgz = tarOf(server.resolve("nul.tar.gz"), gz -> {
            paxRecord(gz, "path=ok.txt\u0000../../x");
            tarEntry(gz, "a.txt", '0', new byte[3]);
        });
        Path dest = BackupTestRestore.sandboxForId(server, "nul");
        java.io.IOException e = assertThrows(java.io.IOException.class, () -> BackupTestRestore.extract(tgz, dest, null));
        assertEquals("tar_header_invalid", e.getMessage());
    }

    @Test
    void headerEntriesNotCounted(@TempDir Path server) throws Exception {
        String real = LONG_DIR + "a.bin";
        Path tgz = tarOf(server.resolve("count.tar.gz"), gz -> {
            gnuLongName(gz, real);
            tarEntry(gz, real.substring(0, 100), '0', new byte[5]);
        });
        Path dest = BackupTestRestore.sandboxForId(server, "count");
        // free = 1 GiB + 10 bytes: the 5 real bytes fit, the long-name body (over 100 bytes) would not
        BackupTestRestore.extract(tgz, dest, null, () -> GIB + 10);
        try (var walk = Files.walk(dest)) {
            assertEquals(1, walk.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void twoLongNamesNoCollision(@TempDir Path server) throws Exception {
        String a = LONG_DIR + "first.dat";
        String b = LONG_DIR + "second.dat";
        assertEquals(a.substring(0, 100), b.substring(0, 100));
        Path tgz = tarOf(server.resolve("two.tar.gz"), gz -> {
            gnuLongName(gz, a);
            tarEntry(gz, a.substring(0, 100), '0', "one".getBytes(StandardCharsets.UTF_8));
            gnuLongName(gz, b);
            tarEntry(gz, b.substring(0, 100), '0', "two".getBytes(StandardCharsets.UTF_8));
        });
        Path dest = BackupTestRestore.sandboxForId(server, "two");
        BackupTestRestore.extract(tgz, dest, null);
        assertEquals("one", Files.readString(dest.resolve(a)));
        assertEquals("two", Files.readString(dest.resolve(b)));
    }

    @Test
    void supplierDecidesCompressedSizeCheck(@TempDir Path server) throws Exception {
        // The archive has a traversal entry, so a prescan would say zip_slip. The size check must come first.
        Path zip = zipOf(server.resolve("tiny.zip"), new String[] {"../escape.txt"}, new byte[][] {new byte[50]});
        Path dest = BackupTestRestore.sandboxForId(server, "supplier");
        var ex = assertThrows(java.io.IOException.class,
                () -> BackupTestRestore.extract(zip, dest, null, () -> 1L));
        assertEquals("insufficient_disk", ex.getMessage());
    }

    @Test
    void deleteFailureCounted(@TempDir Path server) throws Exception {
        Path dir = BackupTestRestore.sandboxForId(server, "stuck");
        Files.createDirectories(dir);
        Path locked = dir.resolve("locked.bin");
        Files.write(locked, new byte[4]);
        var dos = Files.getFileAttributeView(locked, java.nio.file.attribute.DosFileAttributeView.class);
        org.junit.jupiter.api.Assumptions.assumeTrue(dos != null && System.getProperty("os.name").startsWith("Windows"),
                "a read-only file blocks a delete only on Windows");
        dos.setReadOnly(true);
        try {
            int failed = BackupTestRestore.deleteSandbox(server, "stuck");
            assertTrue(failed > 0);
        } finally {
            dos.setReadOnly(false);
        }
        assertEquals(0, BackupTestRestore.deleteSandbox(server, "stuck"));
        assertFalse(Files.exists(dir));
    }
}
