package dev.mcstatus.watchtower.core.report.engine;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.panel.HostChoices;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelLabels;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * The parts of a report config that the mod, the headless report and the DR report all build the same way.
 * Each caller keeps its own paths and options; the shared keys live here so they cannot drift apart.
 */
public final class SharedReportConfig {

    private SharedReportConfig() {
    }

    /** Writes the panel keys for a resolved panel. PANEL_RUNNING is true, false, or unknown when the check could not be made. */
    public static void panelKeys(PanelInfo panel, Map<String, String> map) {
        map.put("PANEL_DETECTED", panel.panelId());
        if (panel.panelRoot() != null) {
            map.put(ConfKeys.PANEL_ROOT.name(), panel.panelRoot());
        }
        if ("crafty".equals(panel.panelId()) && panel.panelRoot() != null) {
            map.put(ConfKeys.CRAFTY_APP.name(), panel.panelRoot());
        }
        map.put("PANEL_RUNNING", panel.panelRunningKnown() ? String.valueOf(panel.panelRunning()) : "unknown");
        map.put("PANEL_HAS_DAEMON", String.valueOf(panel.hasPanelDaemon()));
        map.put("PANEL_DISPLAY_NAME", PanelLabels.displayName(panel.panelId()));
    }

    /**
     * Writes HOST_ID, HOST_KIND, HOST_NAME and HOST_SOURCE: where the server runs, from the owner's HOST_CHOICE in the
     * conf or else from what detection found. Nothing is written when the setup is not known. The panel keys and the
     * panel checks are not touched.
     */
    public static void hostKeys(PanelInfo panel, WatchtowerConf conf, Map<String, String> map) {
        HostChoices.Resolved host = HostChoices.resolve(conf == null ? null : conf.raw(ConfKeys.HOST_CHOICE.name()).orElse(null), panel);
        if (host == null) {
            return;
        }
        map.put("HOST_ID", host.id());
        map.put("HOST_KIND", host.kind());
        map.put("HOST_NAME", host.name());
        map.put("HOST_SOURCE", host.source());
    }

    /** Keeps a LOG_GZIP_COUNT the admin set; otherwise reads 12 old logs. */
    public static void defaultLogGzip(WatchtowerConf conf, Map<String, String> map) {
        if (conf.raw(ConfKeys.LOG_GZIP_COUNT.name()).isEmpty()) {
            map.put(ConfKeys.LOG_GZIP_COUNT.name(), "12");
        }
    }

    /** neoforge, forge, fabric, quilt, or unknown when the folder shows none of them. */
    public static String detectLoader(Path serverRoot) {
        if (Files.isDirectory(serverRoot.resolve("libraries/net/neoforged"))) {
            return "neoforge";
        }
        if (Files.isDirectory(serverRoot.resolve("libraries/net/minecraftforge"))) {
            return "forge";
        }
        if (Files.isRegularFile(serverRoot.resolve("fabric-server-launch.jar"))
                || Files.isDirectory(serverRoot.resolve(".fabric"))) {
            return "fabric";
        }
        if (Files.isRegularFile(serverRoot.resolve("quilt-server-launch.jar"))
                || Files.isDirectory(serverRoot.resolve(".quilt"))) {
            return "quilt";
        }
        return "unknown";
    }
}
