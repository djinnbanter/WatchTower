package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.EvidencePrivacy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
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
        String readme = "";
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace('\\', '/');
                if (name.endsWith(WatchtowerFiles.DASHBOARD_AUTH_FILENAME)) {
                    sawAuthName = true;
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
        assertTrue(sawAddress);
        assertTrue(sawCrash);
        assertFalse(sawAuthName);
        assertTrue(readme.contains(EvidencePrivacy.RAW.readmeParagraph()));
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
}
