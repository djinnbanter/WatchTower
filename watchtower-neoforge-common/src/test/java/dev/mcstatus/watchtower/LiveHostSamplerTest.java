package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CpuUsageSampler;
import dev.mcstatus.watchtower.core.collect.ExtrasCollector;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class LiveHostSamplerTest {

    @AfterEach
    void tearDown() {
        LiveHostSampler.stop();
    }

    @Test
    void stopIsSafeWhenStartNeverRan() {
        assertDoesNotThrow(LiveHostSampler::stop);
    }

    @Test
    void startedSamplerPublishesCpuReadingWithoutCallerSampling() throws Exception {
        Path root = Files.createTempDirectory("wt-host-cpu");
        try {
            CpuUsageSampler.Reading before = LiveHostSampler.cpu();
            LiveHostSampler.start(new StubServer(root));

            boolean hostThreadSeen = false;
            CpuUsageSampler.Reading published = before;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                for (Thread t : Thread.getAllStackTraces().keySet()) {
                    if ("watchtower-live-host".equals(t.getName())) {
                        hostThreadSeen = true;
                        assertTrue(t.isDaemon(), "host sampler must be a daemon thread");
                    }
                }
                published = LiveHostSampler.cpu();
                if (published != before) {
                    break;
                }
                Thread.sleep(50);
            }

            assertTrue(hostThreadSeen, "watchtower-live-host thread must start");
            assertNotSame(before, published,
                    "host thread must publish a CPU reading; caller must not invoke HostCpuProbe.sample");
        } finally {
            LiveHostSampler.stop();
            deleteTree(root);
        }
    }

    @Test
    void absentDiskstatsOneCycleSetsFsyncProbeOffTheDiskWriter() throws Exception {
        Path root = Files.createTempDirectory("wt-diskstats-absent");
        AtomicReference<String> probeThread = new AtomicReference<>();
        try {
            LiveHostSampler.setHostIoSeamsForTest(
                    dir -> null,
                    dir -> {
                        probeThread.set(Thread.currentThread().getName());
                        return ExtrasCollector.probeWriteLatency(dir);
                    });
            LiveHostSampler.start(new StubServer(root));

            JsonObject disk = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                JsonObject current = LiveMetricsService.get().latestDiskIo();
                if (probeThread.get() != null && current != null && current.has("latency_source")) {
                    disk = current;
                    break;
                }
                Thread.sleep(25);
            }

            assertNotNull(probeThread.get(), "diskstats miss must enter probeWriteLatency");
            assertEquals("watchtower-live-host", probeThread.get(),
                    "probeWriteLatency must run on watchtower-live-host, not watchtower-disk-writer");
            assertNotNull(disk, "diskstats miss must publish a latency cache from one sampler cycle");
            assertFalse(disk.has("read_bytes"),
                    "forced diskstats miss must not publish diskstats counters");
            assertEquals("fsync_probe", disk.get("latency_source").getAsString());
        } finally {
            LiveHostSampler.stop();
            deleteTree(root);
        }
    }

    @Test
    void probeSwitchOffNeverRunsTheProbe() throws Exception {
        Path root = Files.createTempDirectory("wt-probe-off");
        AtomicReference<String> probeThread = new AtomicReference<>();
        try {
            LiveHostSampler.setHostIoSeamsForTest(
                    dir -> null,
                    dir -> {
                        probeThread.set(Thread.currentThread().getName());
                        return ExtrasCollector.probeWriteLatency(dir);
                    });
            LiveHostSampler.start(new StubServer(root), LiveMetricsService.get().metrics(), false);

            JsonObject disk = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                JsonObject current = LiveMetricsService.get().latestDiskIo();
                if (current != null && current.has("latency_source")) {
                    disk = current;
                    break;
                }
                Thread.sleep(25);
            }

            assertNotNull(disk, "a diskstats miss with the probe off still publishes a latency source");
            assertEquals("unavailable", disk.get("latency_source").getAsString());
            assertFalse(disk.has("write_await_ms"));
            assertEquals(null, probeThread.get(), "DISK_IO_PROBE_ENABLED=false must not fsync");
        } finally {
            LiveHostSampler.stop();
            deleteTree(root);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        }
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
        public Logger logger() {
            return LoggerFactory.getLogger(LiveHostSamplerTest.class);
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
            return List.of();
        }

        @Override
        public double smoothedMspt() {
            return 20.0;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH);
        }

        @Override
        public String minecraftVersion() {
            return "1.21.1";
        }
    }
}
