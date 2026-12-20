package dev.mcstatus.watchtower.core.report.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SharedReportConfigTest {

    @TempDir
    Path root;

    @Test
    void detectsFabricLoader() throws Exception {
        assertEquals("unknown", SharedReportConfig.detectLoader(root));
        Files.writeString(root.resolve("fabric-server-launch.jar"), "x");
        assertEquals("fabric", SharedReportConfig.detectLoader(root));
        Files.delete(root.resolve("fabric-server-launch.jar"));
        Files.createDirectories(root.resolve(".fabric"));
        assertEquals("fabric", SharedReportConfig.detectLoader(root));
        Files.delete(root.resolve(".fabric"));
        Files.writeString(root.resolve("quilt-server-launch.jar"), "x");
        assertEquals("quilt", SharedReportConfig.detectLoader(root));
        Files.delete(root.resolve("quilt-server-launch.jar"));
        Files.createDirectories(root.resolve("libraries/net/neoforged/neoforge/21.1.233"));
        assertEquals("neoforge", SharedReportConfig.detectLoader(root));
    }

    @Test
    void hostKeysFollowTheOwnersChoiceThenDetection() {
        PanelInfo ptero = new PanelInfo("pterodactyl", null, true, true, true, true);
        Map<String, String> m = new HashMap<>();
        SharedReportConfig.hostKeys(ptero, WatchtowerConf.parse(""), m);
        assertEquals("pterodactyl", m.get("HOST_ID"));
        assertEquals("panel", m.get("HOST_KIND"));
        assertEquals("Pterodactyl", m.get("HOST_NAME"));
        assertEquals("detected", m.get("HOST_SOURCE"));

        m.clear();
        SharedReportConfig.hostKeys(ptero, WatchtowerConf.parse("HOST_CHOICE=shockbyte\n"), m);
        assertEquals("shockbyte", m.get("HOST_ID"));
        assertEquals("host", m.get("HOST_KIND"));
        assertEquals("owner", m.get("HOST_SOURCE"));

        m.clear();
        SharedReportConfig.hostKeys(ptero, WatchtowerConf.parse("HOST_CHOICE=not-a-host\n"), m);
        assertEquals("pterodactyl", m.get("HOST_ID"), "an invalid choice reads as auto");

        m.clear();
        SharedReportConfig.hostKeys(PanelInfo.unknown(), WatchtowerConf.parse(""), m);
        assertEquals(java.util.Map.of(), m, "nothing is written when the setup is not known");

        m.clear();
        SharedReportConfig.hostKeys(PanelInfo.nativeLinux(), WatchtowerConf.parse(""), m);
        assertEquals("self", m.get("HOST_ID"));
        assertEquals("none", m.get("HOST_KIND"));
    }

    @Test
    void hostKeysNeverTouchThePanelKeys() {
        PanelInfo ptero = new PanelInfo("pterodactyl", "/srv/wings", true, true, true, true);
        Map<String, String> before = new HashMap<>();
        SharedReportConfig.panelKeys(ptero, before);
        Map<String, String> after = new HashMap<>(before);
        SharedReportConfig.hostKeys(ptero, WatchtowerConf.parse("HOST_CHOICE=shockbyte\n"), after);
        for (Map.Entry<String, String> e : before.entrySet()) {
            assertEquals(e.getValue(), after.get(e.getKey()), e.getKey());
        }
        assertEquals("pterodactyl", after.get("PANEL_DETECTED"));
        assertEquals("true", after.get("PANEL_HAS_DAEMON"));
    }

    @Test
    void panelKeysAreWrittenOnce() {
        Map<String, String> m = new HashMap<>();
        SharedReportConfig.panelKeys(new PanelInfo("crafty", "/srv/crafty", true, true, true, true), m);
        assertEquals("true", m.get("PANEL_RUNNING"));
        assertEquals("/srv/crafty", m.get("CRAFTY_APP"));
        m.clear();
        SharedReportConfig.panelKeys(new PanelInfo("crafty", "/srv/crafty", false, true, true, false), m);
        assertEquals("unknown", m.get("PANEL_RUNNING"));
        m.clear();
        SharedReportConfig.panelKeys(new PanelInfo("crafty", null, false, true, true, true), m);
        assertEquals("false", m.get("PANEL_RUNNING"));

        Map<String, String> g = new HashMap<>();
        SharedReportConfig.defaultLogGzip(WatchtowerConf.parse(""), g);
        assertEquals("12", g.get("LOG_GZIP_COUNT"));
        g.clear();
        SharedReportConfig.defaultLogGzip(WatchtowerConf.parse("LOG_GZIP_COUNT=5\n"), g);
        assertEquals(null, g.get("LOG_GZIP_COUNT"));
    }
}
