package dev.mcstatus.watchtower.core.collect.log;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ChunkyLogSupport;
import dev.mcstatus.watchtower.core.collect.PregenLogSupport;
import dev.mcstatus.watchtower.core.collect.PregenParser;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

/**
 * Stand-alone Distant Horizons scan of the rotated logs. The report itself no longer calls
 * this: {@link LogScanner} reads every log once and builds both pregen blocks through {@link PregenParser}.
 */
public final class DhPregenScanner {

    private DhPregenScanner() {
    }

    public static void scanDhPregenLogs(String serverDir, JsonObject staging, double cutoff, ReportConfig config) {
        scanDhPregenLogs(serverDir, staging, cutoff, config, Instant.now());
    }

    public static void scanDhPregenLogs(
            String serverDir, JsonObject staging, double cutoff, ReportConfig config, Instant nowInstant) {
        Path base = Path.of(serverDir, "logs");
        if (!Files.isDirectory(base)) {
            return;
        }
        List<Path> files = PregenParser.recentGzLogs(base, Math.max(12, config.logGzipCount()));

        ZonedDateTime cutoffAt = Instant.ofEpochSecond((long) cutoff).atZone(ZoneId.systemDefault());
        ChunkyLogSupport.ChunkyState unused = new ChunkyLogSupport.ChunkyState();
        PregenLogSupport.DhState dh = new PregenLogSupport.DhState();
        for (Path logPath : files) {
            try {
                PregenParser.parse(logPath, staging, cutoffAt, unused, dh);
            } catch (IOException ignored) {
                // skip
            }
        }

        ZonedDateTime now = nowInstant.atZone(ZoneId.systemDefault());
        ZonedDateTime serverStarted = null;
        JsonObject mc = staging.getAsJsonObject("minecraft");
        if (mc.has("server_started") && !mc.get("server_started").isJsonNull()) {
            serverStarted = CollectSupport.parseTime(mc.get("server_started").getAsString());
        }
        JsonObject block = PregenParser.dhBlock(dh, now, serverStarted);
        if (block != null) {
            staging.getAsJsonObject("optional").add("dh_pregen", block);
        }
    }
}
