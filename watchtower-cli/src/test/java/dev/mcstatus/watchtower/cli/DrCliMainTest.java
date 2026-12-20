package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.EvidencePrivacy;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrCliMainTest {

    @TempDir
    Path serverDir;

    @TempDir
    Path outDir;

    @Test
    void drHelpNamesTheJarBeingRun() {
        Captured help = runCaptured("dr", "--help");
        assertEquals(0, help.exit());
        assertTrue(help.out().contains("java -jar " + DrCliMain.cliJarName() + " dr"), help.out());
        assertFalse(help.out().contains("{jar}"), "placeholder left in help");
        assertFalse(help.out().contains("watchtower-cli-1.0.0.jar"), "old jar name in help");
    }

    @Test
    void drZipKeepsLogOmitsAuthAndSaysRaw() throws Exception {
        String now = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS"));
        Path logs = serverDir.resolve("logs");
        Path crashes = serverDir.resolve("crash-reports");
        Files.createDirectories(logs);
        Files.createDirectories(crashes);
        Files.writeString(logs.resolve("latest.log"), """
                [%s] [main/INFO]: Starting minecraft server version 1.21.1
                [%s] [main/ERROR]: player joined from 10.1.2.3
                [%s] [main/FATAL]: Mod loading has failed
                """.formatted(now, now, now), StandardCharsets.UTF_8);
        Files.writeString(crashes.resolve("crash-test-server.txt"), """
                ---- Minecraft Crash Report ----
                Description: Mod loading error has occurred
                java.lang.RuntimeException: Mod loading has failed
                """, StandardCharsets.UTF_8);
        Path auth = WatchtowerFiles.dashboardAuth(serverDir);
        Files.createDirectories(auth.getParent());
        Files.writeString(auth, "{\"password\":\"do-not-pack\"}\n", StandardCharsets.UTF_8);

        Path zipPath = outDir.resolve("bundle.zip");
        int exit = DrCliMain.run(new String[] {
                "dr",
                "--server", serverDir.toString(),
                "--out", zipPath.toString(),
                "--minutes", "30"
        });
        assertEquals(0, exit);
        assertTrue(Files.isRegularFile(zipPath));

        boolean sawAddress = false;
        boolean sawCrash = false;
        boolean sawAuthName = false;
        boolean sawRedactionReport = false;
        String readme = "";
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace('\\', '/');
                if (name.endsWith(WatchtowerFiles.DASHBOARD_AUTH_FILENAME)) {
                    sawAuthName = true;
                }
                if ("redaction.json".equals(name)) {
                    sawRedactionReport = true;
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String text = new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8);
                if (text.contains("10.1.2.3")) {
                    sawAddress = true;
                }
                if (text.contains("Mod loading has failed")) {
                    sawCrash = true;
                }
                if ("README.txt".equals(name)) {
                    readme = text;
                }
            }
        }
        assertFalse(sawAddress, "DR logs are redacted now");
        assertTrue(sawCrash);
        assertFalse(sawAuthName);
        assertTrue(sawRedactionReport, "the CLI bundle carries redaction.json");
        assertTrue(readme.contains(EvidencePrivacy.DR_REDACTED.readmeParagraph()));
    }

    private static final String REFUSAL = "This server keeps its records in a database, so watchtower-cli report"
            + " cannot run here. Use the dashboard, or run watchtower-cli dr for a recovery bundle.";
    private static final String STILL_RUNNING = "The server looks like it is still running, so the database copy"
            + " may be a few seconds behind.";
    private static final String STOP_FOR_EXACT = "Stop the server for an exact copy.";
    private static final String INCIDENT_ID = "2026-10-25T10-00-00Z";

    @BeforeAll
    static void warmDriver() throws Exception {
        SqliteTestFixture.warmDriver();
    }

    private record Captured(int exit, String out, String err) {
    }

    @Test
    void reportPrintsIssuesAndAdvice() throws Exception {
        writeLogs();
        seedOpsCache();
        Path out = serverDir.resolve("out");

        Captured report = runCaptured("report", "--server", serverDir.toString(), "--preset", "quick",
                "--out", out.toString());

        assertEquals(0, report.exit(), report.err());
        assertTrue(Files.isRegularFile(out.resolve("issues.json")), "issues.json missing");
        assertTrue(Files.isRegularFile(out.resolve("advice.json")), "advice.json missing");
        assertTrue(JsonParser.parseString(Files.readString(out.resolve("issues.json"))).isJsonArray());
        assertTrue(JsonParser.parseString(Files.readString(out.resolve("advice.json"))).isJsonArray());
        assertTrue(report.out().contains("Issues ("), report.out());
        assertTrue(report.out().contains("Advice ("), report.out());
    }

    private void seedOpsCache() throws Exception {
        Path ops = WatchtowerFiles.opsCache(serverDir);
        Files.createDirectories(ops.getParent());
        Files.writeString(ops, "{\"disk_jump\":{\"disk_use_pct\":10}}", StandardCharsets.UTF_8);
    }

    @Test
    void reportWithoutAnOpsCacheSaysIssuesWereNotChecked() throws Exception {
        writeLogs();
        Path out = serverDir.resolve("out");

        Captured report = runCaptured("report", "--server", serverDir.toString(), "--preset", "quick",
                "--out", out.toString());

        assertEquals(0, report.exit(), report.err());
        assertTrue(report.out().contains("Issues: not checked"), report.out());
        assertFalse(report.out().contains("Issues (0)"), report.out());
        assertFalse(Files.exists(out.resolve("issues.json")), "issues.json must not exist when issues were not checked");
        assertFalse(report.out().contains("issues.json"), report.out());
        assertTrue(report.out().contains("Advice ("), report.out());
    }

    @Test
    void drWritesIssuesAndAdviceIntoOutAndNotTheZip() throws Exception {
        writeLogs();
        seedOpsCache();
        Path zipPath = outDir.resolve("bundle.zip");

        Captured dr = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                "--minutes", "30");

        assertEquals(0, dr.exit(), dr.err());
        assertTrue(Files.isRegularFile(outDir.resolve("issues.json")), "issues.json missing from --out");
        assertTrue(Files.isRegularFile(outDir.resolve("advice.json")), "advice.json missing from --out");
        List<String> names = entryNames(zipPath);
        assertFalse(names.stream().anyMatch(n -> n.endsWith("issues.json") || n.endsWith("advice.json")), names.toString());
    }

    @Test
    void drFindingsWriteFailureHasItsOwnMessage() throws Exception {
        writeLogs();
        seedOpsCache();
        Files.createDirectories(outDir.resolve("issues.json"));
        Path zipPath = outDir.resolve("bundle.zip");

        Captured dr = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                "--minutes", "30");

        assertEquals(CliExit.FAILED, dr.exit());
        assertTrue(dr.err().contains("issues.json and advice.json could not be"), dr.err());
        assertFalse(dr.err().contains("Failed to create DR bundle"), dr.err());
        assertTrue(dr.out().contains("Bundle: "), dr.out());
    }

    private static Captured runCaptured(String... args) {
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = DrCliMain.run(args);
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        return new Captured(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private void writeLogs() throws Exception {
        String now = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS"));
        Path logs = serverDir.resolve("logs");
        Files.createDirectories(logs);
        Files.writeString(logs.resolve("latest.log"), """
                [%s] [main/INFO]: Starting minecraft server version 1.21.1
                [%s] [main/FATAL]: Mod loading has failed
                """.formatted(now, now), StandardCharsets.UTF_8);
    }

    private void sqliteLayout() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Files.createDirectories(serverDir.resolve("mods"));
        Files.writeString(WatchtowerFiles.conf(serverDir), "STORAGE_ENGINE=sqlite\n");
        writeLogs();
    }

    private static List<String> entryNames(Path zipPath) throws Exception {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            var e = zip.entries();
            while (e.hasMoreElements()) {
                names.add(e.nextElement().getName().replace('\\', '/'));
            }
        }
        return names;
    }

    private static JsonObject manifest(Path zipPath) throws Exception {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            return JsonParser.parseString(new String(
                    zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }
    }

    @Test
    void reportRefusesOnDatabase() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Files.writeString(WatchtowerFiles.conf(serverDir), "STORAGE_ENGINE=sqlite\n");
        Files.writeString(WatchtowerFiles.database(serverDir), "not opened");

        Captured r = runCaptured("report", "--server", serverDir.toString());

        assertEquals(2, r.exit());
        assertEquals(REFUSAL, r.err().trim());
        // The report folder is the watchtower/ root, which holds the conf. Nothing else may appear in it.
        try (java.util.stream.Stream<Path> files = Files.list(WatchtowerFiles.reportDir(serverDir))) {
            assertEquals(java.util.Set.of(WatchtowerFiles.conf(serverDir).getFileName().toString(),
                    WatchtowerFiles.database(serverDir).getFileName().toString()),
                    files.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toSet()));
        }
    }

    @Test
    void drTellsAboutTheRawDatabaseEvenWhenIssuesJsonCannotBeWritten() throws Exception {
        sqliteLayout();
        SqliteTestFixture.fakeModJar(serverDir.resolve("mods"), true);
        Path zipPath = outDir.resolve("bundle.zip");
        // A folder where issues.json belongs makes CliFindings.write fail after the bundle is on disk.
        Files.createDirectories(outDir.resolve("issues.json"));
        try (Connection live = SqliteTestFixture.buildDbWithIncident(WatchtowerFiles.database(serverDir),
                INCIDENT_ID)) {
            Captured r = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                    "--minutes", "30");

            assertEquals(CliExit.FAILED, r.exit(), r.err());
            assertTrue(r.err().contains("issues.json and advice.json could not be"), r.err());
            assertTrue(entryNames(zipPath).contains("storage/watchtower.db"));
            assertTrue(r.out().contains("unredacted"), r.out());
        }
    }

    @Test
    void drOnDatabaseZipsDbFilesAndRecords() throws Exception {
        sqliteLayout();
        SqliteTestFixture.fakeModJar(serverDir.resolve("mods"), true);
        Path zipPath = outDir.resolve("bundle.zip");
        try (Connection live = SqliteTestFixture.buildDbWithIncident(WatchtowerFiles.database(serverDir),
                INCIDENT_ID)) {
            assertTrue(Files.exists(Path.of(WatchtowerFiles.database(serverDir) + "-wal")), "test needs a live -wal");

            Captured r = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                    "--minutes", "30");

            assertEquals(0, r.exit(), r.err());
            assertFalse(r.err().contains("Could not read watchtower.db"), r.err());
        }
        List<String> names = entryNames(zipPath);
        assertTrue(names.contains("storage/watchtower.db"), names.toString());
        // R38 spec 3.6: the copy is one VACUUM INTO file, so no -wal or -shm goes into the zip
        assertFalse(names.contains("storage/watchtower.db-wal"), names.toString());
        assertFalse(names.contains("storage/watchtower.db-shm"), names.toString());
        assertTrue(names.contains("incidents/" + INCIDENT_ID + ".json"), names.toString());
        assertEquals("database", manifest(zipPath).get("records_source").getAsString());
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            String incident = new String(zip.getInputStream(
                    zip.getEntry("incidents/" + INCIDENT_ID + ".json")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(incident.contains("from-the-database-incident"));
        }
        assertFalse(Files.exists(WatchtowerFiles.databaseLock(serverDir)));
    }

    /** R51 T3d: the CLI reads any schema version from 1 up to the one it was built with, and refuses a newer one. */
    @Test
    void acceptsSchemaRange() throws Exception {
        for (int version = 1; version <= 3; version++) {
            sqliteLayout();
            SqliteTestFixture.fakeModJar(serverDir.resolve("mods"), true);
            Path zipPath = outDir.resolve("bundle-v" + version + ".zip");
            Path dbFile = WatchtowerFiles.database(serverDir);
            try (Connection live = version == 3
                    ? SqliteTestFixture.buildDb(dbFile) : SqliteTestFixture.buildOlderDb(dbFile, version)) {
                Captured r = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                        "--minutes", "30");

                assertEquals(0, r.exit(), "v" + version + ": " + r.err());
                assertFalse(r.err().contains("Could not read watchtower.db"), "v" + version + ": " + r.err());
            }
            assertEquals("database", manifest(zipPath).get("records_source").getAsString(), "v" + version);
            assertTrue(entryNames(zipPath).contains("storage/watchtower.db"), "v" + version);
            for (String f : new String[] {"watchtower.db", "watchtower.db-wal", "watchtower.db-shm"}) {
                Files.deleteIfExists(WatchtowerFiles.root(serverDir).resolve(f));
            }
        }
    }

    @Test
    void drFallbackStillZipsDb() throws Exception {
        sqliteLayout();
        Path zipPath = outDir.resolve("bundle.zip");
        try (Connection live = SqliteTestFixture.buildDbWithIncident(WatchtowerFiles.database(serverDir),
                INCIDENT_ID)) {
            assertTrue(Files.exists(Path.of(WatchtowerFiles.database(serverDir) + "-wal")), "test needs a live -wal");

            Captured r = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                    "--minutes", "30");

            assertEquals(0, r.exit(), r.err());
            String line = "Could not read watchtower.db (" + DatabaseRecords.NO_JAR
                    + "). Using the JSON files on disk instead; they may be out of date.";
            assertEquals(1, r.err().split(java.util.regex.Pattern.quote(line), -1).length - 1, r.err());
        }
        List<String> names = entryNames(zipPath);
        assertTrue(names.contains("storage/watchtower.db"), names.toString());
        assertTrue(names.contains("storage/watchtower.db-wal"), names.toString());
        assertEquals("files-fallback", manifest(zipPath).get("records_source").getAsString());
    }

    @Test
    void drSaysServerStillRunning() throws Exception {
        sqliteLayout();
        SqliteTestFixture.fakeModJar(serverDir.resolve("mods"), true);
        SqliteTestFixture.buildDb(WatchtowerFiles.database(serverDir)).close();
        Files.writeString(WatchtowerFiles.databaseLock(serverDir),
                "pid=1 boot=abcd beat=" + System.currentTimeMillis());

        Captured r = runCaptured("dr", "--server", serverDir.toString(), "--out",
                outDir.resolve("bundle.zip").toString(), "--minutes", "30");

        assertEquals(0, r.exit(), r.err());
        assertTrue(r.out().contains(STILL_RUNNING), r.out());
        assertTrue(r.out().contains(STOP_FOR_EXACT), r.out());
    }

    @Test
    void fallbackCopiesTheWalBeforeTheMainFile() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Path db = WatchtowerFiles.database(serverDir);
        Files.writeString(db, "main");
        Files.writeString(Path.of(db + "-wal"), "wal");
        Files.writeString(Path.of(db + "-shm"), "shm");
        Path dest = Files.createDirectory(outDir.resolve("raw-copy"));

        List<Path> copies = DrCliMain.copyRawDbFiles(serverDir, dest);

        String dbName = db.getFileName().toString();
        assertEquals(List.of(dbName + "-wal", dbName, dbName + "-shm"),
                copies.stream().map(p -> p.getFileName().toString()).toList());
    }

    @Test
    void drOnJsonUnchanged() throws Exception {
        writeLogs();
        Path incidents = WatchtowerFiles.incidentsDir(serverDir);
        Files.createDirectories(incidents);
        Files.writeString(incidents.resolve(INCIDENT_ID + ".json"),
                "{\"id\":\"" + INCIDENT_ID + "\",\"source\":\"auto\"}\n", StandardCharsets.UTF_8);
        Path zipPath = outDir.resolve("bundle.zip");

        Captured r = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                "--minutes", "30");

        assertEquals(0, r.exit(), r.err());
        List<String> names = entryNames(zipPath);
        assertTrue(names.stream().noneMatch(n -> n.startsWith("storage/")), names.toString());
        assertTrue(names.contains("manifest.json"));
        assertTrue(names.contains("README.txt"));
        assertTrue(names.contains("incidents/" + INCIDENT_ID + ".json"), names.toString());
        assertEquals("files", manifest(zipPath).get("records_source").getAsString());
    }

    private static final String RECOVERY_LINE_NO_STORAGE = "A recovery (new) was requested and runs at the next"
            + " restart.";

    private String readmeText(Path zipPath) throws Exception {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            return new String(zip.getInputStream(zip.getEntry("README.txt")).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Path drWithConf(String confText) throws Exception {
        Files.createDirectories(WatchtowerFiles.root(serverDir));
        Files.writeString(WatchtowerFiles.conf(serverDir), confText);
        writeLogs();
        Path zipPath = outDir.resolve("bundle.zip");
        Captured r = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                "--minutes", "30");
        assertEquals(0, r.exit(), r.err());
        return zipPath;
    }

    @Test
    void drSaysARecoveryWasRequested() throws Exception {
        Path zipPath = drWithConf("STORAGE_RECOVERY=new by owner\n");
        assertEquals("new", manifest(zipPath).get("storage_recovery_requested").getAsString());
        assertTrue(readmeText(zipPath).contains(RECOVERY_LINE_NO_STORAGE), readmeText(zipPath));
        assertFalse(readmeText(zipPath).contains("storage/ is the state before it"), readmeText(zipPath));
    }

    @Test
    void drWithNoRecoveryKeyHasNoRecoveryField() throws Exception {
        Path zipPath = drWithConf("STORAGE_ENGINE=json\n");
        assertFalse(manifest(zipPath).has("storage_recovery_requested"));
        assertFalse(readmeText(zipPath).contains("was requested and runs at the next restart"));
    }

    @Test
    void drWithUnknownRecoveryWordHasNoRecoveryField() throws Exception {
        Path zipPath = drWithConf("STORAGE_RECOVERY=banana\n");
        assertFalse(manifest(zipPath).has("storage_recovery_requested"));
        assertFalse(readmeText(zipPath).contains("was requested and runs at the next restart"));
    }

    @Test
    void drWithBadlyFormedRecoverySuffixHasNoRecoveryField() throws Exception {
        Path zipPath = drWithConf("STORAGE_RECOVERY=new bye\n");
        assertFalse(manifest(zipPath).has("storage_recovery_requested"));
        assertFalse(readmeText(zipPath).contains("was requested and runs at the next restart"));
    }

    @Test
    void drInFilesModeKeepsUnreadableIncidentFileByteForByte() throws Exception {
        writeLogs();
        Path incidents = WatchtowerFiles.incidentsDir(serverDir);
        Files.createDirectories(incidents);
        Files.writeString(incidents.resolve(INCIDENT_ID + ".json"),
                "{\"id\":\"" + INCIDENT_ID + "\",\"source\":\"auto\"}\n", StandardCharsets.UTF_8);
        byte[] broken = "{not json".getBytes(StandardCharsets.UTF_8);
        Files.write(incidents.resolve("half-written.json"), broken);
        Path zipPath = outDir.resolve("bundle.zip");

        Captured r = runCaptured("dr", "--server", serverDir.toString(), "--out", zipPath.toString(),
                "--minutes", "30");

        assertEquals(0, r.exit(), r.err());
        List<String> names = entryNames(zipPath);
        assertTrue(names.contains("incidents/" + INCIDENT_ID + ".json"), names.toString());
        assertTrue(names.contains("incidents/half-written.json"), names.toString());
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            assertTrue(java.util.Arrays.equals(broken,
                    zip.getInputStream(zip.getEntry("incidents/half-written.json")).readAllBytes()));
        }
    }

    @Test
    void viewerSaysFixListIsGuidance() throws Exception {
        String sentence = "The Fix list is guidance from the zip. Someone still has to apply it on the server.";
        String html = Files.readString(repoFile(
                "../web/dr-viewer/index.html",
                "web/dr-viewer/index.html"));
        String viewer = Files.readString(repoFile(
                "../docs/wiki/DR-Viewer.md",
                "docs/wiki/DR-Viewer.md"));
        String cli = Files.readString(repoFile(
                "../docs/wiki/DR-CLI-Reference.md",
                "docs/wiki/DR-CLI-Reference.md"));
        String recovery = Files.readString(repoFile(
                "../docs/wiki/Disaster-Recovery.md",
                "docs/wiki/Disaster-Recovery.md"));
        assertTrue(html.contains("Start with the recovery zip."));
        assertFalse(html.contains("We'll help you fix it."));
        assertFalse(html.contains("We&rsquo;ll help you fix it."));
        assertTrue(html.contains(sentence));
        assertTrue(viewer.contains(sentence));
        assertTrue(cli.contains(sentence));
        assertTrue(recovery.contains(sentence));
        assertFalse(viewer.contains("Coming soon"));
        assertFalse(cli.contains("Coming soon"));
        assertFalse(recovery.contains("Coming soon"));
    }

    private static Path repoFile(String fromModule, String fromRepo) {
        Path module = Path.of(fromModule);
        if (Files.isRegularFile(module)) {
            return module;
        }
        return Path.of(fromRepo);
    }

    @Test
    void cliSourcesUseWatchtowerFilesForRuntimePaths() throws Exception {
        String drConfig = Files.readString(cliSource("DrReportConfig.java"));
        String headless = Files.readString(cliSource("HeadlessReportConfig.java"));
        String main = Files.readString(cliSource("DrCliMain.java"));
        assertFalse(drConfig.contains("resolve(\"watchtower/"));
        assertFalse(headless.contains("resolve(\"watchtower/"));
        assertTrue(drConfig.contains("WatchtowerFiles.state("));
        assertTrue(drConfig.contains("WatchtowerFiles.conf("));
        assertTrue(headless.contains("WatchtowerFiles.state("));
        assertTrue(headless.contains("WatchtowerFiles.conf("));
        assertTrue(main.contains("PERFORMANCE_ROLLUPS_FILENAME"));
        assertFalse(main.contains("\"performance-rollups.json\""));
    }

    private static Path cliSource(String name) {
        Path fromModule = Path.of("src/main/java/dev/mcstatus/watchtower/cli").resolve(name);
        if (Files.isRegularFile(fromModule)) {
            return fromModule;
        }
        return Path.of("watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli").resolve(name);
    }

    @Test
    void cliTellsTheAdminAboutAnUnredactedDatabaseCopy() {
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        java.io.PrintStream out = new java.io.PrintStream(buf, true, StandardCharsets.UTF_8);
        DrCliMain.printStorageNotice(out, java.util.List.of(Path.of("watchtower.db")));
        String text = buf.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("unredacted"), text);
        assertTrue(text.contains("Share it only with people you trust"), text);
        assertFalse(text.contains("{"), text);

        java.io.ByteArrayOutputStream none = new java.io.ByteArrayOutputStream();
        DrCliMain.printStorageNotice(new java.io.PrintStream(none, true, StandardCharsets.UTF_8), java.util.List.of());
        assertEquals("", none.toString(StandardCharsets.UTF_8));
    }
}
