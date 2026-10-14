package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsScanServiceLightSampleTest {

    @TempDir
    Path serverDir;

    @Test
    void buildManualIncident_does_not_walk_or_sample_host_cpu() throws Exception {
        AtomicBoolean light = new AtomicBoolean();
        AtomicBoolean full = new AtomicBoolean();
        ServerContext server = new StubContext(serverDir) {
            @Override
            public WatchtowerSample.Sample collectSample() {
                full.set(true);
                return emptySample();
            }

            @Override
            public WatchtowerSample.Sample collectSampleLight() {
                light.set(true);
                return emptySample();
            }
        };
        OpsScanService.buildManualIncident(server, null, "auto_mspt");
        assertFalse(light.get(), "dashboard and command incidents must not call collectSampleLight");
        assertFalse(full.get());

        String text = Files.readString(
                Path.of("src/main/java/dev/mcstatus/watchtower/OpsScanService.java"),
                StandardCharsets.UTF_8);
        int start = text.indexOf("public static JsonObject buildManualIncident");
        int end = text.indexOf("public static JsonObject writeIncident");
        assertTrue(start >= 0 && end > start);
        String body = text.substring(start, end);
        assertFalse(body.contains("collectSampleLight"));
        assertFalse(body.contains("HostCpuProbe.sample"));
        assertTrue(body.contains("entitySnapshot()"));
        assertTrue(body.contains("LiveHostSampler.cpu()"));
    }

    @Test
    void unknownEntityTotalIsOmitted() {
        JsonObject incident = OpsScanService.buildManualIncident(
                new StubContext(serverDir),
                null,
                "manual",
                new LiveMetricsService.EntitySnapshot(-1, -1, null, -1));
        assertFalse(incident.has("entities"));
        assertFalse(incident.has("chunks"));
    }

    @Test
    void cachedEntityTotalIsCopiedOntoTheIncident() {
        JsonObject incident = OpsScanService.buildManualIncident(
                new StubContext(serverDir),
                null,
                "manual",
                new LiveMetricsService.EntitySnapshot(42, 7, null, 3));
        assertEquals(42, incident.get("entities").getAsLong());
        assertEquals(7, incident.get("chunks").getAsLong());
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
        public boolean runConsoleCommand(String command) {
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
            return LoggerFactory.getLogger("OpsScanServiceLightSampleTest");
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
