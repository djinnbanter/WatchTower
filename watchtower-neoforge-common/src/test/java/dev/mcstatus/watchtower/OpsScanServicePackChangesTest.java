package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OpsScanServicePackChangesTest {

    @TempDir
    Path serverDir;

    @Test
    void snapshotNotSavedWhenEventsFailToWrite() throws Exception {
        Path mods = serverDir.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("a.jar"), "jar-bytes");
        ServerContext server = new StubContext(serverDir);
        OpsScanService.scanPackChanges(server);
        Path statePath = WatchtowerPaths.statePath(server);
        JsonObject baseline = StateManager.getPackChangeSnapshot(statePath);

        Files.writeString(mods.resolve("b.jar"), "more");
        Path opsFile = dev.mcstatus.watchtower.core.ops.OpsStores.serverFile(serverDir);
        Files.deleteIfExists(opsFile);
        Files.createDirectories(opsFile.resolve("blocker"));
        try {
            OpsScanService.scanPackChanges(server);
        } catch (Exception | Error expected) {
            // the write may throw or be swallowed; either way the snapshot must stay put
        }
        assertEquals(baseline, StateManager.getPackChangeSnapshot(statePath),
                "the snapshot must not move past events that were never written");
    }

    private static WatchtowerSample.Sample emptySample() {
        return new WatchtowerSample.Sample(
                50, 20, 0, -1, -1, 0, List.of(),
                new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH),
                new WatchtowerSample.HeapMb(100, 200, 512),
                List.of(),
                List.of());
    }

    private static class StubContext implements ServerContext {
        private final Path dir;

        StubContext(Path dir) {
            this.dir = dir;
        }

        @Override
        public Path serverDirectory() {
            return dir;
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
            return LoggerFactory.getLogger("OpsScanServicePackChangesTest");
        }

        @Override
        public List<OnlinePlayerView> onlinePlayers() {
            return new ArrayList<>();
        }

        @Override
        public WatchtowerSample.Sample collectSample() {
            return emptySample();
        }

        @Override
        public WatchtowerSample.Sample collectSampleLight() {
            return emptySample();
        }

        @Override
        public double smoothedMspt() {
            return 50;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH);
        }
    }
}
