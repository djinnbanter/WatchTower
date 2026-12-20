package dev.mcstatus.watchtower;


import dev.mcstatus.watchtower.runtime.ServerContext;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.panel.PanelInfo;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
import dev.mcstatus.watchtower.core.panel.PanelResolver;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.engine.SharedReportConfig;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Loads report configuration from watchtower/watchtower.conf and server context.
 */
public final class ModReportConfig {

    private ModReportConfig() {
    }

    private static void putIfKnown(Map<String, String> map, String key, String value) {
        String known = knownOrEmpty(value);
        if (!known.isEmpty()) {
            map.put(key, known);
        }
    }

    /** The value stripped, or empty when it is null, blank or the word "unknown". One filter for every scope source. */
    static String knownOrEmpty(String value) {
        return value == null || value.isBlank() || "unknown".equalsIgnoreCase(value.strip()) ? "" : value.strip();
    }

    public static ReportConfig forServer(ServerContext server) throws IOException {
        return forServer(server, ReportRunOptions.empty());
    }

    public static ReportConfig forServer(ServerContext server, ReportRunOptions opts) throws IOException {
        WatchtowerConfStore store = WatchtowerConfStore.forServerDir(server.serverDirectory());
        store.requireDecodable();
        WatchtowerConf confNow = store.currentFresh();
        Map<String, String> map = new HashMap<>();

        map.put("SERVER_DIR", server.serverDirectory().toAbsolutePath().toString());
        map.put("STATE_FILE", WatchtowerPaths.statePath(server).toAbsolutePath().toString());
        map.put("JAVA_RUNNING", "true");
        map.put("LOADER", "neoforge");
        putIfKnown(map, "LOADER_VERSION", server.loaderVersion());
        putIfKnown(map, "WATCHTOWER_VERSION", server.modVersion());

        PanelInfo panel = PanelResolver.resolve(ReportConfig.combine(confNow, map), server.serverDirectory());
        SharedReportConfig.panelKeys(panel, map);
        SharedReportConfig.hostKeys(panel, confNow, map);

        if (opts != null && opts.lookbackHours() != null) {
            int lookback = Math.max(1, Math.min(720, opts.lookbackHours()));
            map.put(ConfKeys.LOOKBACK_HOURS.name(), String.valueOf(lookback));
        } else if (confNow.raw(ConfKeys.LOOKBACK_HOURS.name()).isEmpty()) {
            map.put(ConfKeys.LOOKBACK_HOURS.name(), String.valueOf(confNow.integer(ConfKeys.LOOKBACK_HOURS)));
        } else {
            map.put(ConfKeys.LOOKBACK_HOURS.name(), String.valueOf(confNow.integer(ConfKeys.LOOKBACK_HOURS)));
        }

        if (opts != null && opts.incremental() != null) {
            map.put(ConfKeys.INCREMENTAL.name(), opts.incremental() ? "true" : "false");
        } else if (confNow.raw(ConfKeys.INCREMENTAL.name()).isEmpty()) {
            map.put(ConfKeys.INCREMENTAL.name(), confNow.bool(ConfKeys.INCREMENTAL) ? "true" : "false");
        }

        if (opts != null && opts.since() != null && !opts.since().isBlank()) {
            map.put("SINCE", opts.since().strip());
        }

        SharedReportConfig.defaultLogGzip(confNow, map);

        return ReportConfig.fromConf(confNow, map);
    }
}
