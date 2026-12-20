package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.SharedReportConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds {@link ReportConfig} for headless DR reports from server directory + CLI options.
 */
final class DrReportConfig {


    private DrReportConfig() {
    }

    static ReportConfig forServer(Path serverDir, int fallbackMinutes) throws IOException {
        return forServer(serverDir, fallbackMinutes, null);
    }

    static ReportConfig forServer(Path serverDir, int fallbackMinutes, Instant windowStart) throws IOException {
        return forServer(serverDir, fallbackMinutes, windowStart, ServerLiveness.probe(serverDir));
    }

    /** {@code liveness} becomes {@code JAVA_RUNNING}, so a server that may be running is never reported as down. */
    static ReportConfig forServer(
            Path serverDir,
            int fallbackMinutes,
            Instant windowStart,
            ServerLiveness.Liveness liveness) throws IOException {
        WatchtowerConf conf = WatchtowerConf.read(WatchtowerFiles.conf(serverDir));
        Map<String, String> map = new HashMap<>();

        map.put("SERVER_DIR", serverDir.toAbsolutePath().toString());
        map.put("STATE_FILE", WatchtowerFiles.state(serverDir).toAbsolutePath().toString());
        map.put("REPORT_MODE", "dr");
        map.put("LOOKBACK_MINUTES", String.valueOf(fallbackMinutes));
        if (windowStart != null) {
            map.put("WINDOW_START", windowStart.toString());
        }
        map.put(ConfKeys.INCREMENTAL.name(), "false");
        map.put("JAVA_RUNNING", liveness.javaRunningValue());
        map.put("LOADER", SharedReportConfig.detectLoader(serverDir));
        String cliVersion = CliVersion.current();
        if (!cliVersion.isEmpty()) {
            map.put("WATCHTOWER_VERSION", cliVersion);
        }

        if (conf.raw(ConfKeys.PANEL.name()).isEmpty()) {
            map.put(ConfKeys.PANEL.name(), "auto");
        }

        PanelInfo panel = PanelResolver.resolve(ReportConfig.combine(conf, map), serverDir);
        SharedReportConfig.panelKeys(panel, map);
        SharedReportConfig.hostKeys(panel, conf, map);

        SharedReportConfig.defaultLogGzip(conf, map);

        return ReportConfig.fromConf(conf, map);
    }
}
