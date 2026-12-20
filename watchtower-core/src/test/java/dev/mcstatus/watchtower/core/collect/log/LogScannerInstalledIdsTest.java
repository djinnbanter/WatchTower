package dev.mcstatus.watchtower.core.collect.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import java.io.IOException;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** MN1 Task 5: one installed-mod set per scan. Jar ids win; with no jars the log's own mod list fills in. */
class LogScannerInstalledIdsTest {

    private static final String FABRIC_LIST = String.join("\n",
            "[28Nov2026 10:00:00.000] [main/INFO]: Loading 2 mods:",
            "\t- othermod 0.4.1",
            "[28Nov2026 10:00:01.000] [main/INFO]: Done") + "\n";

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

    private static void latestLog(Path server, String text) throws IOException {
        Files.createDirectories(server.resolve("logs"));
        Files.writeString(server.resolve("logs").resolve("latest.log"), text, StandardCharsets.UTF_8);
    }

    @Test
    void jarIdsWinOverLogList(@TempDir Path server) throws IOException {
        jar(server.resolve("mods"), "examplemod");
        latestLog(server, FABRIC_LIST);
        assertEquals(Set.of("examplemod"), LogScanner.installedIds(server.toString()));
    }

    @Test
    void logListFillsInWithNoJars(@TempDir Path server) throws IOException {
        latestLog(server, FABRIC_LIST);
        assertEquals(Set.of("othermod"), LogScanner.installedIds(server.toString()));
    }

    private static final String MIXIN_LINE = "[28Nov2026 10:00:02.200] [main/ERROR] [mixin/]: "
            + "Mixin apply failed examplemod.mixins.json:ExampleMixin from mod othermod -> net.minecraft.Foo";
    private static final String STOP_LINE = "[28Nov2026 10:00:30.000] [Server thread/INFO] "
            + "[minecraft/MinecraftServer]: Stopping server";

    private static JsonObject scan(Path server) {
        JsonObject staging = new JsonObject();
        staging.add("minecraft", new JsonObject());
        staging.add("optional", new JsonObject());
        staging.add("events", new JsonArray());
        LogScanner.scanLogs(server.toString(), staging, 0, ReportConfig.builder().build(),
                ReportProgress.NOOP, Instant.now());
        return staging;
    }

    private static String crashMod(JsonObject staging) {
        JsonObject row = staging.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports")
                .get(0).getAsJsonObject();
        return row.has("primary_mod_id") ? row.get("primary_mod_id").getAsString() : null;
    }

    // Wiring: the per-scan set reaches the fatal row. The client attributor cannot be fed a row today:
    // ModErrorCategory.classify never returns CLIENT_ON_SERVER (known issues take those lines), so it is unobservable.
    @Test
    void scanSetReachesFatalRow(@TempDir Path server) throws IOException {
        latestLog(server, String.join("\n",
                "[28Nov2026 10:00:00.000] [main/INFO]: Loading 1 mods:",
                "\t- examplemod 1.2.0",
                MIXIN_LINE, STOP_LINE) + "\n");
        JsonObject staging = scan(server);
        assertEquals(null, crashMod(staging), "othermod is not in the log list, so the fatal row drops it");
    }

    @Test
    void scanSetKeepsListedModOnFatalRow(@TempDir Path server) throws IOException {
        latestLog(server, String.join("\n",
                "[28Nov2026 10:00:00.000] [main/INFO]: Loading 2 mods:",
                "\t- examplemod 1.2.0", "\t- othermod 0.4.1", MIXIN_LINE, STOP_LINE) + "\n");
        assertEquals("othermod", crashMod(scan(server)));
    }

    @Test
    void listAfterTheLineCapIsNotRead(@TempDir Path server) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            sb.append("[28Nov2026 10:00:00.000] [main/INFO]: filler ").append(i).append("\n");
        }
        sb.append("[28Nov2026 10:00:01.000] [main/INFO]: Loading 1 mods:\n\t- examplemod 1.2.0\n");
        latestLog(server, sb.toString());
        assertTrue(LogScanner.installedIds(server.toString(), 10).isEmpty());
        assertEquals(Set.of("examplemod"), LogScanner.installedIds(server.toString(), 100));
    }

    @Test
    void nothingAnywhereGivesEmpty(@TempDir Path server) {
        assertTrue(LogScanner.installedIds(server.toString()).isEmpty());
    }

    // Final fix M6: a disabled jar is in the cache token but not in the naming set.
    @Test
    void disabledJarIsNotInTheNamingSet(@TempDir Path server) throws IOException {
        jar(server.resolve("mods"), "examplemod");
        jar(server.resolve("mods"), "offmod");
        Path off = server.resolve("mods").resolve("offmod-1.0.jar");
        Files.move(off, server.resolve("mods").resolve("offmod-1.0.jar.disabled"));
        assertEquals(Set.of("examplemod"), LogScanner.installedIds(server.toString()));
        Files.move(server.resolve("mods").resolve("offmod-1.0.jar.disabled"), off);
        assertEquals(Set.of("examplemod", "offmod"), LogScanner.installedIds(server.toString()));
    }

    // Final fix M7: the jar-less answer is kept while latest.log keeps its size and time.
    @Test
    void logListAnswerIsCachedOnPathSizeAndTime(@TempDir Path server) throws IOException {
        latestLog(server, FABRIC_LIST);
        Path log = server.resolve("logs").resolve("latest.log");
        java.nio.file.attribute.FileTime t = Files.getLastModifiedTime(log);
        assertEquals(Set.of("othermod"), LogScanner.installedIds(server.toString()));
        Files.writeString(log, FABRIC_LIST.replace("othermod", "swapmodz"), StandardCharsets.UTF_8);
        Files.setLastModifiedTime(log, t);
        assertEquals(Set.of("othermod"), LogScanner.installedIds(server.toString()), "same size and time: kept");
        Files.writeString(log, FABRIC_LIST.replace("othermod", "swapmodz") + "x", StandardCharsets.UTF_8);
        assertEquals(Set.of("swapmodz"), LogScanner.installedIds(server.toString()), "size changed: read again");
    }
}
