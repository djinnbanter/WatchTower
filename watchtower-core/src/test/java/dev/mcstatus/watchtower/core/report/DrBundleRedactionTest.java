package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.dr.DrBundlePackager;
import dev.mcstatus.watchtower.core.report.dr.DrLogCorrelation;
import dev.mcstatus.watchtower.core.report.support.PlayerTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/** R52 T3b: the DR bundle goes through RedactingWriter; raw storage/ copies stay in, with a note. */
class DrBundleRedactionTest {

    private static final String SECRET = "hunter2-SECRET-VALUE";

    @TempDir
    Path serverDir;
    @TempDir
    Path outDir;

    private Path factsPath;
    private JsonObject facts;
    private DrLogFileSelector.DrLogSelection selection;
    private DrLogCorrelation.CorrelationResult correlation;

    @BeforeEach
    void setUp() throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        Path latest = logs.resolve("latest.log");
        Files.writeString(latest, "player joined from 10.1.2.3\nrcon.password=" + SECRET + "\n");
        Files.setLastModifiedTime(latest, FileTime.from(Instant.now().minusSeconds(30)));
        factsPath = outDir.resolve(WatchtowerFiles.FACTS_PREFIX + "t.json");
        Files.writeString(factsPath, "{\"meta\":{\"report_mode\":\"dr\"},\"health\":{},\"issues\":[],\"token\":\"" + SECRET + "\"}\n");
        facts = JsonParser.parseString(Files.readString(factsPath)).getAsJsonObject();
        selection = DrLogFileSelector.select(serverDir, 30);
        correlation = DrLogCorrelation.correlate(selection);
    }

    private Path incident(String name, String body) throws Exception {
        Path dir = Files.createDirectories(WatchtowerFiles.incidentsDir(serverDir));
        return Files.writeString(dir.resolve(name), body);
    }

    private DrBundlePackager.BundleResult pack(String source, List<Path> raw) throws Exception {
        return DrBundlePackager.packageBundle(outDir, null, serverDir, factsPath, null, facts, selection,
                correlation, source, raw);
    }

    private static String entry(ZipFile zip, String name) throws Exception {
        assertNotNull(zip.getEntry(name), "missing " + name);
        return new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
    }

    @Test
    void secretsInAnIncidentFileAreRedacted() throws Exception {
        incident("a.json", "{\"id\":\"a\",\"source\":\"auto\",\"api_key\":\"" + SECRET + "\",\"note\":\"from 10.9.8.7\"}");
        incident("bad.json", "{ not json\npassword=" + SECRET + "\n");
        DrBundlePackager.BundleResult r = pack("files", List.of());
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            for (String n : List.of("incidents/a.json", "incidents/bad.json")) {
                String text = entry(zip, n);
                assertFalse(text.contains(SECRET), n + ": " + text);
            }
            assertFalse(entry(zip, "incidents/a.json").contains("10.9.8.7"));
            assertFalse(entry(zip, WatchtowerFiles.FACTS_PREFIX + "t.json").contains(SECRET));
            assertFalse(entry(zip, selection.regular().get(0).zipEntryPath()).contains(SECRET));
        }
    }

    @Test
    void rawStorageFilesArePresentByteForByte() throws Exception {
        Path raw = Files.createDirectories(outDir.resolve("raw"));
        byte[] dbBytes = new byte[] {0, 1, 2, (byte) 0xFF, 'p', 'a', 's', 's', 'w', 'o', 'r', 'd', '=', 'x', 0};
        Path db = Files.write(raw.resolve("watchtower.db"), dbBytes);
        Path wal = Files.write(raw.resolve("watchtower.db-wal"), new byte[] {9, 8, 7, 0});
        DrBundlePackager.BundleResult r = pack("database", List.of(db, wal));
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            assertArrayEquals(dbBytes, zip.getInputStream(zip.getEntry("storage/watchtower.db")).readAllBytes());
            assertArrayEquals(new byte[] {9, 8, 7, 0}, zip.getInputStream(zip.getEntry("storage/watchtower.db-wal")).readAllBytes());
        }
    }

    @Test
    void noteBesideTheRawFilesListsThem() throws Exception {
        Path raw = Files.createDirectories(outDir.resolve("raw"));
        Path db = Files.writeString(raw.resolve("watchtower.db"), "db");
        Path wal = Files.writeString(raw.resolve("watchtower.db-wal"), "wal");
        DrBundlePackager.BundleResult r = pack("database", List.of(db, wal));
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            String note = entry(zip, "storage/NOT-REDACTED.txt");
            assertTrue(note.contains("not redacted"), note);
            assertTrue(note.contains("watchtower.db"), note);
            assertTrue(note.contains("watchtower.db-wal"), note);
            assertFalse(note.contains("{"), "template left unfilled: " + note);
        }
    }

    @Test
    void noNoteWhenThereAreNoRawFiles() throws Exception {
        DrBundlePackager.BundleResult r = pack("files", List.of());
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            assertNull(zip.getEntry("storage/NOT-REDACTED.txt"));
            assertEquals(0, JsonParser.parseString(entry(zip, "redaction.json")).getAsJsonObject()
                    .get("raw_unredacted_files").getAsInt());
        }
    }

    @Test
    void redactionJsonHasCountsOnly() throws Exception {
        incident("a.json", "{\"id\":\"a\",\"api_key\":\"" + SECRET + "\"}");
        Path raw = Files.createDirectories(outDir.resolve("raw"));
        Path db = Files.writeString(raw.resolve("watchtower.db"), "db");
        DrBundlePackager.BundleResult r = pack("database", List.of(db));
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            String text = entry(zip, "redaction.json");
            assertFalse(text.contains(SECRET), text);
            assertFalse(text.contains("10.1.2.3"), text);
            JsonObject j = JsonParser.parseString(text).getAsJsonObject();
            assertTrue(j.get("total").getAsLong() > 0);
            assertEquals(1, j.get("raw_unredacted_files").getAsInt());
            assertEquals("storage/watchtower.db", j.getAsJsonArray("raw_unredacted_entries").get(0).getAsString());
        }
    }

    @Test
    void aFailedPackagingLeavesNoZipAndNoSpool() throws Exception {
        Path missing = outDir.resolve("raw").resolve("gone.db");
        Path zip = outDir.resolve("bundle.zip");
        assertThrows(java.io.IOException.class, () -> DrBundlePackager.packageBundle(outDir, zip, serverDir,
                factsPath, null, facts, selection, correlation, "database", List.of(missing)));
        assertFalse(Files.exists(zip));
        try (Stream<Path> kids = Files.list(outDir)) {
            assertTrue(kids.noneMatch(p -> p.getFileName().toString().startsWith(".wt-pack-spool-")
                    || p.getFileName().toString().endsWith(".zip")));
        }
    }

    private Path gzLog(String name, byte[] content) throws Exception {
        Path f = serverDir.resolve("logs").resolve(name);
        try (java.util.zip.GZIPOutputStream g = new java.util.zip.GZIPOutputStream(Files.newOutputStream(f))) {
            g.write(content);
        }
        Files.setLastModifiedTime(f, FileTime.from(Instant.now().minusSeconds(60)));
        selection = DrLogFileSelector.select(serverDir, 30);
        correlation = DrLogCorrelation.correlate(selection);
        return f;
    }

    private static String gunzip(byte[] gz) throws Exception {
        try (java.util.zip.GZIPInputStream g = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(gz))) {
            return new String(g.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void archivedGzLogIsInTheBundleAndRedacted() throws Exception {
        gzLog("2026-01-01-1.log.gz", ("[boot] ok\nplayer from 10.4.4.4\nrcon.password=" + SECRET + "\n")
                .getBytes(StandardCharsets.UTF_8));
        assertTrue(selection.regular().stream().anyMatch(f -> f.zipEntryPath().endsWith(".log.gz")));
        DrBundlePackager.BundleResult r = pack("files", List.of());
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            assertNotNull(zip.getEntry("logs/regular/2026-01-01-1.log.gz"), "gz log dropped");
            String text = gunzip(zip.getInputStream(zip.getEntry("logs/regular/2026-01-01-1.log.gz")).readAllBytes());
            assertTrue(text.contains("[boot] ok"), text);
            assertFalse(text.contains(SECRET), text);
            assertFalse(text.contains("10.4.4.4"), text);
            // the viewer reads this bundle: keep a copy for the node ingest check
            Path build = Path.of("build");
            if (Files.isDirectory(build)) {
                Files.copy(r.zipPath(), build.resolve("t3b-gz-bundle.zip"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @Test
    void corruptGzLogIsMarkedAndTheBundleStillBuilds() throws Exception {
        Path f = serverDir.resolve("logs").resolve("2026-01-02-1.log.gz");
        Files.write(f, new byte[] {0x1f, (byte) 0x8b, 8, 0, 1, 2, 3, 4, 9, 9, 9, 9, 9});
        Files.setLastModifiedTime(f, FileTime.from(Instant.now().minusSeconds(60)));
        selection = DrLogFileSelector.select(serverDir, 30);
        correlation = DrLogCorrelation.correlate(selection);
        DrBundlePackager.BundleResult r = pack("files", List.of());
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            assertNotNull(zip.getEntry("logs/regular/2026-01-02-1.log.gz"));
            String text = gunzip(zip.getInputStream(zip.getEntry("logs/regular/2026-01-02-1.log.gz")).readAllBytes());
            assertTrue(text.contains("could not be read"), text);
            JsonObject j = JsonParser.parseString(entry(zip, "redaction.json")).getAsJsonObject();
            assertEquals(1, j.getAsJsonObject("rules").get("archive_unreadable").getAsInt());
        }
    }

    @Test
    void gzipBombIsCutAtTheCapWithOneCountedMarker() throws Exception {
        byte[] line = "x".repeat(99).concat("\n").getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream big = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < 5000; i++) {
            big.write(line);
        }
        Path f = gzLog("2026-01-03-1.log.gz", big.toByteArray());
        Path zipPath = outDir.resolve("cap.zip");
        try (RedactingWriter w = new RedactingWriter(zipPath, RedactionRules.standard(), PlayerTokens.keepNames(),
                List.of())) {
            w.addGzipLog("logs/regular/cap.log.gz", f, 10_000);
            w.commit();
        }
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            String text = gunzip(zip.getInputStream(zip.getEntry("logs/regular/cap.log.gz")).readAllBytes());
            assertTrue(text.length() < 11_000, "length " + text.length());
            assertTrue(text.contains("cut at the size limit"), text.substring(Math.max(0, text.length() - 200)));
            JsonObject j = JsonParser.parseString(entry(zip, "redaction.json")).getAsJsonObject();
            assertEquals(1, j.getAsJsonObject("rules").get("archive_capped").getAsInt());
        }
    }

    @Test
    void signedPacksAreNotCountedAsUnredactedAndTheListsMatchTheNote() throws Exception {
        // a bundle with only a database copy: the report lists exactly the files the note lists
        Path raw = Files.createDirectories(outDir.resolve("raw"));
        Path db = Files.writeString(raw.resolve("watchtower.db"), "db");
        Path wal = Files.writeString(raw.resolve("watchtower.db-wal"), "wal");
        DrBundlePackager.BundleResult r = pack("database", List.of(db, wal));
        try (ZipFile zip = new ZipFile(r.zipPath().toFile())) {
            JsonObject j = JsonParser.parseString(entry(zip, "redaction.json")).getAsJsonObject();
            String note = entry(zip, "storage/NOT-REDACTED.txt");
            var listed = j.getAsJsonArray("raw_unredacted_entries");
            assertEquals(2, listed.size());
            for (var e : listed) {
                assertTrue(note.contains(e.getAsString()), e + " not in note");
            }
            assertEquals(2, j.get("raw_unredacted_files").getAsInt());
        }
    }

    @Test
    void publicFileIsCountedSeparately() throws Exception {
        Path pack = Files.writeString(outDir.resolve("p.gz"), "signed");
        Path zipPath = outDir.resolve("pub.zip");
        try (RedactingWriter w = new RedactingWriter(zipPath, RedactionRules.standard(), PlayerTokens.keepNames(),
                List.of())) {
            w.addPublicFile("rulebook/current/p.gz", pack);
            w.commit();
        }
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            JsonObject j = JsonParser.parseString(entry(zip, "redaction.json")).getAsJsonObject();
            assertEquals(0, j.get("raw_unredacted_files").getAsInt());
            assertEquals(1, j.get("signed_pack_files").getAsInt());
        }
    }
}
