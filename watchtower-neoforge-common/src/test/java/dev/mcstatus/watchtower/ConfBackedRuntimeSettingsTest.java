package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ModRuntimeConfig;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * R41: lookback, incremental and live retention come from watchtower.conf. The consumers (DashboardHttpServer,
 * LiveMetricsService, StateSampler, ModReportConfig) call {@code ModRuntime.config()}, so the conf must reach them there.
 */
class ConfBackedRuntimeSettingsTest {

    @TempDir Path temp;
    private int n;

    @AfterEach
    void unbind() {
        ModRuntime.clear();
    }

    private ModRuntimeConfig bind(String confText) throws Exception {
        Path root = temp.resolve("srv" + (n++));
        Files.createDirectories(root.resolve("watchtower"));
        Files.writeString(root.resolve("watchtower").resolve("watchtower.conf"), confText, StandardCharsets.UTF_8);
        ModRuntime.set(new Stub(root), null);
        return ModRuntime.config();
    }

    @Test
    void liveRetentionInTheConfReachesTheConsumersAndIsClamped() throws Exception {
        assertEquals(168, bind("LIVE_RETENTION_HOURS=168\n").liveRetentionHours());
        assertEquals(8760, bind("LIVE_RETENTION_HOURS=99999\n").liveRetentionHours());
        assertEquals(0, bind("LIVE_RETENTION_HOURS=0\n").liveRetentionHours());
        assertEquals(0, bind("LIVE_RETENTION_HOURS=-5\n").liveRetentionHours());
        assertEquals(2160, bind("LIVE_RETENTION_HOURS=oops\n").liveRetentionHours());
        assertEquals(Integer.parseInt(ConfKeys.LIVE_RETENTION_HOURS.defaultValue()), bind("MSPT_WARN=50\n").liveRetentionHours());
    }

    @Test
    void lookbackAndIncrementalComeFromTheConf() throws Exception {
        ModRuntimeConfig cfg = bind("LOOKBACK_HOURS=96\nINCREMENTAL=false\n");
        assertEquals(96, cfg.lookbackHours());
        assertFalse(cfg.incremental());
        assertEquals(720, bind("LOOKBACK_HOURS=5000\n").lookbackHours());
        assertTrue(bind("MSPT_WARN=50\n").incremental());
    }

    @Test
    void noBoundServerReadsTheDefaults() {
        ModRuntime.clear();
        assertEquals(2160, ModRuntime.config().liveRetentionHours());
        assertEquals(24, ModRuntime.config().lookbackHours());
        assertTrue(ModRuntime.config().incremental());
    }

    private static final class Stub implements ServerContext {
        private final Path root;

        Stub(Path root) {
            this.root = root;
        }

        @Override public Path serverDirectory() { return root; }
        @Override public void execute(Runnable task) { task.run(); }
        @Override public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) { return false; }
        @Override public boolean isModLoaded(String modId) { return false; }
        @Override public int playerCount() { return 0; }
        @Override public String modId() { return "watchtower"; }
        @Override public String modVersion() { return "test"; }
        @Override public String minecraftVersion() { return "1.21.1"; }
        @Override public Logger logger() { return LoggerFactory.getLogger("ConfBackedRuntimeSettingsTest"); }
        @Override public WatchtowerSample.Sample collectSample() { return null; }
        @Override public WatchtowerSample.Sample collectSampleLight() { return null; }
        @Override public List<OnlinePlayerView> onlinePlayers() { return new ArrayList<>(); }
        @Override public double smoothedMspt() { return 0; }
        @Override public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, java.time.Instant.EPOCH);
        }
    }
}
