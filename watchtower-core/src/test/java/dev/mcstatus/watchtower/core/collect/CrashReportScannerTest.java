package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The crash-report scanners hand the installed mod ids to the parser, so the frame guess works on a real server. */
class CrashReportScannerTest {

    @TempDir
    Path tmp;

    private static final String HEAD =
            "---- Minecraft Crash Report ----\nDescription: Ticking\n\njava.lang.NullPointerException: x\n";

    @BeforeEach
    void clean() {
        InstalledModIds.clearForTests();
    }

    private Path server(String frame, boolean withMods) throws Exception {
        Path server = tmp.resolve("server");
        Path crashes = server.resolve("crash-reports");
        Files.createDirectories(crashes);
        Files.writeString(crashes.resolve("crash-2026-11-29_10.00.00-server.txt"),
                HEAD + "\tat " + frame + "(X.java:1)\n", StandardCharsets.UTF_8);
        if (withMods) {
            Path mods = server.resolve("mods");
            Files.createDirectories(mods);
            try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(mods.resolve("examplemod-1.0.jar")))) {
                z.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
                z.write("[[mods]]\nmodId=\"examplemod\"\nversion=\"1.0\"\n".getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return server;
    }

    private static JsonObject scanReport(Path server) {
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("events", new com.google.gson.JsonArray());
        CrashReportScanner.scanCrashReports(server.toString(), staging, 0, ReportProgress.NOOP);
        return staging.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports").get(0).getAsJsonObject();
    }

    @Test
    void scannerPassesInstalledIdsToParser() throws Exception {
        JsonObject report = scanReport(server("com.examplemod.X.tick", true));
        // The installed ids reach the frames. The owner of a plain frame needs the jar class index (LL4 task 10 round 4).
        assertEquals("examplemod", report.getAsJsonArray("stack_frames").get(0).getAsJsonObject().get("mod_id").getAsString());
        assertFalse(report.has("primary_mod_id"));
        assertEquals("com.examplemod.X", report.get("first_class").getAsString());
    }

    @Test
    void noModsFolderKeepsTransformerName() throws Exception {
        JsonObject report = scanReport(server("TRANSFORMER/examplemod@1.0/com.examplemod.X.tick", false));
        assertEquals("examplemod", report.get("primary_mod_id").getAsString());
    }

    @Test
    void noModsFolderGuessesNothingFromAPackage() throws Exception {
        JsonObject report = scanReport(server("com.examplemod.X.tick", false));
        assertFalse(report.has("primary_mod_id"), report.toString());
    }

    @Test
    void installedIdsAreReadOnceAndRefreshedWhenAJarChanges() throws Exception {
        Path server = server("com.examplemod.X.tick", true);
        java.util.List<String> first = InstalledModIds.forServer(server.toString());
        assertEquals(java.util.List.of("examplemod"), first);
        assertSame(first, InstalledModIds.forServer(server.toString()), "second call reuses the kept list");
        Path jar = server.resolve("mods").resolve("examplemod-1.0.jar");
        Files.write(jar, new byte[0]);
        assertNotSame(first, InstalledModIds.forServer(server.toString()), "a changed jar is read again");
        Files.delete(jar);
        assertEquals(java.util.List.of(), InstalledModIds.forServer(server.toString()));
        assertEquals(java.util.List.of(), InstalledModIds.forServer(tmp.resolve("nowhere").toString()));
    }

    /**
     * Smoke test only: it checks the mtime scan does not throw with the list wired in. The head's primary mod comes
     * from the classifier, which overrides the parser, so no value in the scan result depends on the list.
     */
    @Test
    void mtimeScanRunsWithTheInstalledListSmoke() throws Exception {
        Path server = server("com.examplemod.X.tick", true);
        CrashMtimeScanner.ScanResult r = CrashMtimeScanner.scan(server.toString(), tmp.resolve("state.json"), true, true);
        assertEquals(1, r.entries().size());
    }

    @Test
    void onlyADisabledJarIsListedByTheReaderButLeftOutOfTheNamingSet() throws Exception {
        Path server = server("com.examplemod.X.tick", true);
        Files.move(server.resolve("mods/examplemod-1.0.jar"), server.resolve("mods/examplemod-1.0.jar.disabled"));
        java.util.List<String> fromReader = dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader
                .readFromModsDir(server.toString()).stream().map(e -> e.id()).sorted().toList();
        assertEquals(java.util.List.of("examplemod"), fromReader);
        // Final-review M6: a disabled jar is not installed, so its id is not used to name a mod.
        assertEquals(java.util.List.of(), InstalledModIds.forServer(server.toString()));
    }

    @Test
    void renamingAJarToDisabledRefreshesTheList() throws Exception {
        Path server = server("com.examplemod.X.tick", true);
        java.util.List<String> first = InstalledModIds.forServer(server.toString());
        Files.move(server.resolve("mods/examplemod-1.0.jar"), server.resolve("mods/examplemod-1.0.jar.disabled"));
        java.util.List<String> disabled = InstalledModIds.forServer(server.toString());
        assertNotSame(first, disabled);
        // Two steps: a rename that only changes letter case is a no-op on Windows.
        Files.move(server.resolve("mods/examplemod-1.0.jar.disabled"), server.resolve("mods/step.tmp"));
        Files.move(server.resolve("mods/step.tmp"), server.resolve("mods/examplemod-1.0.JAR"));
        assertNotSame(disabled, InstalledModIds.forServer(server.toString()));
    }

    @Test
    void sameFolderUnderTwoSpellingsSharesOneEntry() throws Exception {
        Path server = server("com.examplemod.X.tick", true);
        java.util.List<String> a = InstalledModIds.forServer(server.toString());
        assertSame(a, InstalledModIds.forServer(server + java.io.File.separator + "."));
    }

    @Test
    void anUnreadableJarIsNotKeptSoTheNextScanRetries() throws Exception {
        Path server = server("com.examplemod.X.tick", true);
        Files.write(server.resolve("mods/broken-1.0.jar"), new byte[] {1, 2, 3});
        java.util.List<String> a = InstalledModIds.forServer(server.toString());
        assertFalse(a.isEmpty());
        assertNotSame(a, InstalledModIds.forServer(server.toString()));
    }
}
