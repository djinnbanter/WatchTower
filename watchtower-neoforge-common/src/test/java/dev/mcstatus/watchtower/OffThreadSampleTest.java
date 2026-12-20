package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R49 T4b (D6): off the server thread, the running-mods scan and discovery read the last sample, not the server. */
class OffThreadSampleTest {

    @TempDir
    Path serverDir;

    @AfterEach
    void tearDown() {
        ServerThread.unbind();
        clearLastSample(); // the service is shared: the next test class must not see this one's sample
    }

    /** Forgets the shared service's last sample the way a world stop does. */
    private static void clearLastSample() {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("OffThreadSampleTest"));
        LiveMetricsService.get().registerWorldStop(jobs);
        jobs.stopWorld(Duration.ZERO);
    }

    private static WatchtowerSample.Sample sampleWith(String modId) {
        return new WatchtowerSample.Sample(50.0, 20.0, 0, 0, 0, 1, List.of(), null, null, List.of(),
                List.of(new WatchtowerSample.ModSample(modId, "1.0", modId)));
    }

    private final class CountingServer extends FakeServerContext {
        final AtomicInteger full = new AtomicInteger();

        CountingServer() {
            super(serverDir);
        }

        @Override
        public WatchtowerSample.Sample collectSample() {
            full.incrementAndGet();
            return sampleWith("from-the-server");
        }
    }

    @Test
    void offThreadScanReadsTheLastSample() throws Exception {
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        CountingServer server = new CountingServer();
        LiveMetricsService.get().recordSample(sampleWith("from-the-last-sample"));

        JsonArray mods = OpsScanService.scanRunningMods(server);

        assertEquals(0, server.full.get(), "an off-thread scan must not sample the server");
        assertEquals(1, mods.size());
        assertEquals("from-the-last-sample", mods.get(0).getAsJsonObject().get("id").getAsString());
    }

    @Test
    void offThreadScanWithNoSampleKeepsTheStoredList() throws Exception {
        Files.createDirectories(WatchtowerPaths.watchtowerRoot(serverDir));
        CountingServer server = new CountingServer();
        JsonArray stored = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "kept-mod");
        stored.add(mod);
        OpsCacheWriter.applyRunningMods(server.storage().ops(), stored);
        JsonObject before = server.storage().ops().readDocument();
        clearLastSample();

        JsonArray mods = OpsScanService.scanRunningMods(server);

        assertEquals(0, server.full.get(), "an off-thread scan must not sample the server");
        assertEquals(0, mods.size());
        JsonObject after = server.storage().ops().readDocument();
        assertEquals(before.get("running_mods"), after.get("running_mods"), "the stored list is not overwritten");
        assertTrue(after.toString().contains("kept-mod"), after.toString());
    }

    @Test
    void onTheServerThreadTheServerIsSampled() {
        ServerThread.bind(Thread.currentThread());
        CountingServer server = new CountingServer();

        WatchtowerSample.Sample s = OpsScanService.sampleForThisThread(server);

        assertEquals(1, server.full.get());
        assertEquals("from-the-server", s.mods().get(0).id());
    }
}
