package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ModReportConfigClampTest {

    @TempDir Path temp;

    @Test
    void confLookbackIsClampedOnTheModPath() throws Exception {
        assertEquals(720, lookbackFor("srv1", "LOOKBACK_HOURS=5000\nLOG_GZIP_COUNT=12\n", ReportRunOptions.empty()));
        assertEquals(1, lookbackFor("srv2", "LOOKBACK_HOURS=0\nLOG_GZIP_COUNT=12\n", ReportRunOptions.empty()));
    }

    @Test
    void optionLookbackIsClampedOnTheModPath() throws Exception {
        assertEquals(720, lookbackFor("srv3", "LOG_GZIP_COUNT=12\n", new ReportRunOptions(90000, null, false, false, true)));
    }

    private int lookbackFor(String dir, String conf, ReportRunOptions opts) throws Exception {
        Path root = temp.resolve(dir);
        Files.createDirectories(root.resolve("watchtower"));
        Files.writeString(root.resolve("watchtower").resolve("watchtower.conf"), conf, StandardCharsets.UTF_8);
        return ModReportConfig.forServer(new StubServer(root), opts).lookbackHours();
    }

    private static final class StubServer implements ServerContext {
        private final Path root;

        StubServer(Path root) {
            this.root = root;
        }

        @Override
        public Path serverDirectory() {
            return root;
        }

        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) {
            return false;
        }

        @Override
        public boolean isModLoaded(String modId) {
            return false;
        }

        @Override
        public int playerCount() {
            return 0;
        }

        @Override
        public String modId() {
            return "watchtower";
        }

        @Override
        public String modVersion() {
            return "test";
        }

        @Override
        public String minecraftVersion() {
            return "1.21.1";
        }

        @Override
        public Logger logger() {
            return LoggerFactory.getLogger("ModReportConfigClampTest");
        }

        @Override
        public WatchtowerSample.Sample collectSample() {
            return null;
        }

        @Override
        public WatchtowerSample.Sample collectSampleLight() {
            return null;
        }

        @Override
        public List<OnlinePlayerView> onlinePlayers() {
            return new ArrayList<>();
        }

        @Override
        public double smoothedMspt() {
            return 0;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, java.time.Instant.EPOCH);
        }
    }
}
