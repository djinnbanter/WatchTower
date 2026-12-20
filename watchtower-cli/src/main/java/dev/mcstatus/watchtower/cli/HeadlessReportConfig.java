package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.SharedReportConfig;
import dev.mcstatus.watchtower.core.report.engine.ReportPreset;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds {@link ReportConfig} for headless live reports from server directory + preset.
 */
final class HeadlessReportConfig {


    private HeadlessReportConfig() {
    }

    static ReportConfig forPreset(
            Path serverDir,
            ReportPreset preset,
            Integer lookbackOverride,
            Boolean incrementalOverride) throws IOException {
        return forPreset(serverDir, preset, lookbackOverride, incrementalOverride, null);
    }

    static ReportConfig forPreset(
            Path serverDir,
            ReportPreset preset,
            Integer lookbackOverride,
            Boolean incrementalOverride,
            Path stateFile) throws IOException {
        return forPreset(serverDir, preset, lookbackOverride, incrementalOverride, stateFile,
                ServerLiveness.probe(serverDir));
    }

    /**
     * As above; a non-null {@code stateFile} replaces the live {@code state.json} the report would update.
     * {@code liveness} becomes {@code JAVA_RUNNING}, so a server that may be running is never reported as down.
     */
    static ReportConfig forPreset(
            Path serverDir,
            ReportPreset preset,
            Integer lookbackOverride,
            Boolean incrementalOverride,
            Path stateFile,
            ServerLiveness.Liveness liveness) throws IOException {
        WatchtowerConf conf = WatchtowerConf.read(WatchtowerFiles.conf(serverDir));
        Map<String, String> map = new HashMap<>();
        int lookback = lookbackOverride != null ? lookbackOverride : preset.lookbackHours();
        boolean incremental = incrementalOverride != null ? incrementalOverride : preset.incremental();

        map.put("SERVER_DIR", serverDir.toAbsolutePath().toString());
        map.put("STATE_FILE", (stateFile != null ? stateFile : WatchtowerFiles.state(serverDir))
                .toAbsolutePath().toString());
        map.put("REPORT_MODE", "live");
        if (stateFile != null) {
            // Not writing into the live folder: the class index cache lives there, so the report may not build it.
            map.put(ConfKeys.FORENSICS_INDEX_ON_REPORT.name(), "false");
        }
        map.put(ConfKeys.LOOKBACK_HOURS.name(), String.valueOf(lookback));
        map.put(ConfKeys.INCREMENTAL.name(), incremental ? "true" : "false");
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
