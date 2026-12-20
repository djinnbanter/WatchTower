package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** MN1 task 6, fix round 1: the live tail names a client-class line's mod from the installed set and the next frame. */
class OpsLogTailScannerMn1Test {

    private static final String CLIENT_LINE =
            "[12Jun2024 10:00:00] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                    + " for invalid dist DEDICATED_SERVER";
    private static final String FRAMEWORK_FRAME = "\tat net.neoforged.fml.loading.Something.load(Something.java:1)";
    private static final String MOD_FRAME = "\tat com.examplemod.client.Hud.<clinit>(Hud.java:3)";
    private static final String OTHER_FRAME = "\tat com.othermod.client.Hud.<clinit>(Hud.java:3)";

    @TempDir
    Path temp;

    @BeforeEach
    void fresh() {
        InstalledModIds.clearForTests();
    }

    private static void jar(Path mods, String id) throws IOException {
        Files.createDirectories(mods);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(mods.resolve(id + "-1.0.jar")))) {
            zos.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zos.write(("[[mods]]\nmodId=\"" + id + "\"\nversion=\"1.0\"\n").getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
    }

    private Path server(String installedId, String... lines) throws IOException {
        Path server = Files.createDirectories(temp.resolve("server"));
        jar(server.resolve("mods"), installedId);
        Files.createDirectories(server.resolve("logs"));
        Files.writeString(server.resolve("logs").resolve("latest.log"), String.join("\n", lines) + "\n",
                StandardCharsets.UTF_8);
        return server;
    }

    private static JsonObject row(JsonArray rows, String modId) {
        for (JsonElement e : rows) {
            if (modId.equals(e.getAsJsonObject().get("mod_id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        return null;
    }

    private OpsLogTailScanner.ScanResult incremental(Path server) throws Exception {
        Path statePath = temp.resolve("watchtower").resolve(".watchtower-state.json");
        Files.createDirectories(statePath.getParent());
        return OpsLogTailScanner.scanIncremental(server.toString(), statePath, 100);
    }

    @Test
    void frameLineNamesTheInstalledMod() throws Exception {
        Path server = server("examplemod", CLIENT_LINE, FRAMEWORK_FRAME, MOD_FRAME);
        JsonArray rows = incremental(server).modLogErrors();
        JsonObject named = row(rows, "examplemod");
        assertNotNull(named, rows.toString());
        assertEquals(1, named.get("total").getAsInt());
        assertNull(row(rows, "client_noise"));
    }

    @Test
    void frameOfALaterRecordLeavesTheLineUnnamed() throws Exception {
        Path server = server("othermod", CLIENT_LINE,
                "[12Jun2024 10:00:01] [Server thread/INFO]: Steve joined the game", OTHER_FRAME);
        JsonArray rows = incremental(server).modLogErrors();
        assertNull(row(rows, "othermod"), rows.toString());
        assertEquals(1, row(rows, "client_noise").get("total").getAsInt());
    }

    @Test
    void tailScanNamesTheKnownIssueRowFromTheFrame() throws Exception {
        Path server = server("examplemod", CLIENT_LINE, FRAMEWORK_FRAME, MOD_FRAME);
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanTail(server.toString(), 100, 100);
        JsonObject known = scan.silentFails().stream()
                .filter(r -> "known.client-on-server".equals(r.get("kind").getAsString()))
                .findFirst().orElse(null);
        assertNotNull(known, scan.silentFails().toString());
        assertEquals("examplemod", known.get("mod_id").getAsString());
        assertTrue(scan.modLogErrors().size() > 0);
    }

    // MN1 B1 fix round 1: a window closed on age names a mod only when it is installed, like the live path.
    @Test
    void staleWindowClosedWithoutLogUsesTheInstalledSet() throws Exception {
        String held = "[12Jun2024 10:00:01] [main/ERROR]: Attempted to load class net/minecraft/client/gui/screens/Screen"
                + " for invalid dist DEDICATED_SERVER";
        String frame = "	at TRANSFORMER/smithingtemplateviewer@1.0/com.example.smithingtemplateviewer.client.Viewer"
                + ".<clinit>(Viewer.java:12)";
        Path server = server("othermod", held, frame);
        Path statePath = temp.resolve("watchtower").resolve(".watchtower-state.json");
        Files.createDirectories(statePath.getParent());
        java.time.Instant t0 = java.time.Instant.parse("2026-11-29T10:00:00Z");
        OpsLogTailScanner.scanIncremental(server.toString(), statePath, 100, 0, t0);
        Files.delete(server.resolve("logs").resolve("latest.log"));
        OpsLogTailScanner.ScanResult late = OpsLogTailScanner.scanIncremental(
                server.toString(), statePath, 100, 0, t0.plusSeconds(130));
        for (JsonObject r : late.silentFails()) {
            if ("known.client-on-server".equals(r.get("kind").getAsString())) {
                assertTrue(!r.has("mod_id") || !"smithingtemplateviewer".equals(r.get("mod_id").getAsString()),
                        r.toString());
            }
        }
    }
}
