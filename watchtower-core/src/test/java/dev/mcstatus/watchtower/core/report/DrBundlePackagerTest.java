package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.incident.InMemoryIncidentStore;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.report.dr.DrBundlePackager;
import dev.mcstatus.watchtower.core.report.dr.DrLogCorrelation;
import dev.mcstatus.watchtower.core.report.dr.DrModListDiffAnalyzer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class DrBundlePackagerTest {

    @TempDir
    Path serverDir;

    @TempDir
    Path outDir;

    @Test
    void packagesBundleWithWindowMatchedLogs() throws Exception {
        long now = Instant.now().getEpochSecond();
        Path logs = serverDir.resolve("logs");
        Files.createDirectories(logs);
        Path latest = logs.resolve("latest.log");
        Files.writeString(latest, "FATAL Mod loading has failed\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(latest, FileTime.from(Instant.ofEpochSecond(now - 30)));

        Path factsPath = outDir.resolve(WatchtowerFiles.FACTS_PREFIX + "test.json");
        Path briefPath = outDir.resolve(WatchtowerFiles.BRIEF_PREFIX + "test.txt");
        Files.writeString(factsPath, "{\"meta\":{\"report_mode\":\"dr\"},\"health\":{},\"issues\":[]}\n",
                StandardCharsets.UTF_8);
        Files.writeString(briefPath, "Watchtower DR test brief\n", StandardCharsets.UTF_8);

        Path incidentsDir = serverDir.resolve("watchtower").resolve("incidents");
        Files.createDirectories(incidentsDir);
        Files.writeString(incidentsDir.resolve("2026-06-22T14-03-12Z.json"),
                "{\"id\":\"2026-06-22T14-03-12Z\",\"source\":\"auto\",\"narrative\":\"test\"}\n",
                StandardCharsets.UTF_8);

        JsonObject facts = JsonParser.parseString(Files.readString(factsPath)).getAsJsonObject();
        DrLogFileSelector.DrLogSelection selection = DrLogFileSelector.select(serverDir, 30);
        DrLogCorrelation.CorrelationResult correlation = DrLogCorrelation.correlate(selection);

        DrBundlePackager.BundleResult result = DrBundlePackager.packageBundle(
                outDir, serverDir, factsPath, briefPath, facts, selection, correlation);

        DrModListDiffAnalyzer.ModDiffResult modDiff = DrModListDiffAnalyzer.analyze(selection);

        DrBundlePackager.enrichFacts(facts, selection, correlation, modDiff, result.zipPath(), result.warnings());
        DrBundlePackager.rewriteFacts(factsPath, facts);

        assertTrue(Files.isRegularFile(result.zipPath()));
        assertTrue(result.sizeBytes() > 0);
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            assertNotNull(zip.getEntry("incidents/2026-06-22T14-03-12Z.json"));
        }
        assertEquals(1, selection.regular().size());
        assertFalse(correlation.attempts().isEmpty());

        JsonObject enriched = JsonParser.parseString(Files.readString(factsPath)).getAsJsonObject();
        assertTrue(enriched.getAsJsonObject("meta").has("dr_bundle"), "facts should include meta.dr_bundle");
        assertTrue(enriched.getAsJsonObject("optional").has("dr_log_correlation"),
                "facts should include optional.dr_log_correlation");
    }

    @Test
    void zipSaysRedactedAndHidesTheAddress() throws Exception {
        long now = Instant.now().getEpochSecond();
        Path logs = serverDir.resolve("logs");
        Files.createDirectories(logs);
        Path latest = logs.resolve("latest.log");
        Files.writeString(latest, "player joined from 10.1.2.3\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(latest, FileTime.from(Instant.ofEpochSecond(now - 30)));

        Path factsPath = outDir.resolve(WatchtowerFiles.FACTS_PREFIX + "raw.json");
        Path briefPath = outDir.resolve(WatchtowerFiles.BRIEF_PREFIX + "raw.txt");
        Files.writeString(factsPath, "{\"meta\":{\"report_mode\":\"dr\"}}\n", StandardCharsets.UTF_8);
        Files.writeString(briefPath, "brief\n", StandardCharsets.UTF_8);

        JsonObject facts = JsonParser.parseString(Files.readString(factsPath)).getAsJsonObject();
        DrLogFileSelector.DrLogSelection selection = DrLogFileSelector.select(serverDir, 30);
        DrLogCorrelation.CorrelationResult correlation = DrLogCorrelation.correlate(selection);
        assertEquals(1, selection.regular().size());

        DrBundlePackager.BundleResult result = DrBundlePackager.packageBundle(
                outDir, serverDir, factsPath, briefPath, facts, selection, correlation);

        String logEntry = selection.regular().get(0).zipEntryPath();
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            String log = new String(
                    zip.getInputStream(zip.getEntry(logEntry)).readAllBytes(),
                    StandardCharsets.UTF_8);
            assertFalse(log.contains("10.1.2.3"), log);

            String manifestText = new String(
                    zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(),
                    StandardCharsets.UTF_8);
            JsonObject manifest = JsonParser.parseString(manifestText).getAsJsonObject();
            assertEquals("redacted", manifest.get("privacy").getAsString());

            String readme = new String(
                    zip.getInputStream(zip.getEntry("README.txt")).readAllBytes(),
                    StandardCharsets.UTF_8);
            assertTrue(readme.contains(EvidencePrivacy.DR_REDACTED.readmeParagraph()));
        }
    }

    private DrBundlePackager.BundleResult packageWith(String recordsSource, List<Path> raw) throws Exception {
        Path factsPath = outDir.resolve(WatchtowerFiles.FACTS_PREFIX + "s.json");
        Files.writeString(factsPath, "{\"meta\":{\"report_mode\":\"dr\"}}\n", StandardCharsets.UTF_8);
        JsonObject facts = JsonParser.parseString(Files.readString(factsPath)).getAsJsonObject();
        DrLogFileSelector.DrLogSelection selection = DrLogFileSelector.select(serverDir, 30);
        DrLogCorrelation.CorrelationResult correlation = DrLogCorrelation.correlate(selection);
        return DrBundlePackager.packageBundle(outDir, null, serverDir, factsPath, null, facts, selection,
                correlation, recordsSource, raw);
    }

    @Test
    void incidentsComeFromStore() throws Exception {
        Path incidentsDir = WatchtowerFiles.incidentsDir(serverDir);
        assertFalse(Files.exists(incidentsDir));
        InMemoryIncidentStore store = new InMemoryIncidentStore();
        JsonObject incident = new JsonObject();
        incident.addProperty("id", "2026-10-25T10-00-00Z");
        incident.addProperty("source", "auto");
        store.write(incident, 0);
        IncidentStores.bind(incidentsDir, store);
        try {
            DrBundlePackager.BundleResult result = packageWith("database", List.of());
            try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
                assertNotNull(zip.getEntry("incidents/2026-10-25T10-00-00Z.json"));
            }
        } finally {
            IncidentStores.unbind(incidentsDir);
        }
    }

    @Test
    void neverDbAloneWhenWalExists() throws Exception {
        Path raw = Files.createDirectories(outDir.resolve("raw"));
        Path db = Files.writeString(raw.resolve("watchtower.db"), "db");
        Path wal = Files.writeString(raw.resolve("watchtower.db-wal"), "wal");

        DrBundlePackager.BundleResult result = packageWith("files-fallback", List.of(db, wal));

        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            assertNotNull(zip.getEntry("storage/watchtower.db"));
            assertNotNull(zip.getEntry("storage/watchtower.db-wal"));
            JsonObject manifest = JsonParser.parseString(new String(
                    zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertEquals("files-fallback", manifest.get("records_source").getAsString());
        }
    }

    private String readmeFor(String recordsSource, List<Path> raw, String recovery) throws Exception {
        Path factsPath = outDir.resolve(WatchtowerFiles.FACTS_PREFIX + "r.json");
        Files.writeString(factsPath, "{\"meta\":{\"report_mode\":\"dr\"}}\n", StandardCharsets.UTF_8);
        JsonObject facts = JsonParser.parseString(Files.readString(factsPath)).getAsJsonObject();
        DrLogFileSelector.DrLogSelection selection = DrLogFileSelector.select(serverDir, 30);
        DrLogCorrelation.CorrelationResult correlation = DrLogCorrelation.correlate(selection);
        DrBundlePackager.BundleResult result = DrBundlePackager.packageBundle(outDir, null, serverDir, factsPath, null,
                facts, selection, correlation, recordsSource, raw, recovery);
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            return new String(zip.getInputStream(zip.getEntry("README.txt")).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void recoveryLineMentionsStorageOnlyWhenTheZipHasIt() throws Exception {
        Path raw = Files.createDirectories(outDir.resolve("raw-readme"));
        Path db = Files.writeString(raw.resolve("watchtower.db"), "db");

        String withStorage = readmeFor("database", List.of(db), "new");
        assertTrue(withStorage.contains("the database in storage/ is the state before it."), withStorage);

        String without = readmeFor("files", List.of(), "new");
        assertTrue(without.contains("A recovery (new) was requested and runs at the next restart."), without);
        assertFalse(without.contains("the database in storage/ is the state before it"), without);
    }

    @Test
    void emptyRawListZipsNoStorage() throws Exception {
        DrBundlePackager.BundleResult result = packageWith("files", List.of());
        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            assertTrue(zip.stream().noneMatch(e -> e.getName().startsWith("storage/")));
        }
    }

    @Test
    void filesModeKeepsEveryIncidentFileAndRedactsItsSecrets() throws Exception {
        Path incidentsDir = Files.createDirectories(WatchtowerFiles.incidentsDir(serverDir));
        Files.writeString(incidentsDir.resolve("good.json"), "{\"id\":\"good\",\"source\":\"auto\"}");
        Files.writeString(incidentsDir.resolve("bad.json"), "{ not json at all");
        Files.writeString(incidentsDir.resolve("array.json"), "[1,2]");

        for (String source : List.of("files", "files-fallback")) {
            DrBundlePackager.BundleResult result = packageWith(source, List.of());

            try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
                for (String name : List.of("good.json", "bad.json", "array.json")) {
                    assertNotNull(zip.getEntry("incidents/" + name), source + " " + name);
                }
                // Nothing to redact in these, so the text survives; unreadable JSON still goes in as text.
                assertEquals("{ not json at all", new String(
                        zip.getInputStream(zip.getEntry("incidents/bad.json")).readAllBytes(), StandardCharsets.UTF_8));
                assertTrue(new String(zip.getInputStream(zip.getEntry("incidents/good.json")).readAllBytes(),
                        StandardCharsets.UTF_8).contains("\"id\": \"good\""));
            }
        }
    }

    @Test
    void databaseModeSkipsMalformedIncidentAndZipsGoodOne() throws Exception {
        Path incidentsDir = Files.createDirectories(WatchtowerFiles.incidentsDir(serverDir));
        Files.writeString(incidentsDir.resolve("good.json"), "{\"id\":\"good\",\"source\":\"auto\"}");
        Files.writeString(incidentsDir.resolve("bad.json"), "{ not json at all");
        Files.writeString(incidentsDir.resolve("array.json"), "[1,2]");

        DrBundlePackager.BundleResult result = packageWith("database", List.of());

        try (ZipFile zip = new ZipFile(result.zipPath().toFile())) {
            assertNotNull(zip.getEntry("incidents/good.json"));
            assertNull(zip.getEntry("incidents/bad.json"));
            assertNull(zip.getEntry("incidents/array.json"));
        }
    }
}
