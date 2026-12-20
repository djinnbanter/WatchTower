package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CpuUsageSampler;
import dev.mcstatus.watchtower.core.collect.snapshot.ExtrasCollector;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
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
            // R49 T4a: wait for the first finished pass instead of polling with sleeps.
            CountDownLatch pass = new CountDownLatch(1);
            LiveHostSampler.setAfterPassForTest(pass::countDown);
            LiveHostSampler.start(new StubServer(root));
            assertTrue(pass.await(20, TimeUnit.SECONDS), "the sampler finished a pass");

            boolean hostThreadSeen = false;
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if ("watchtower-live-host".equals(t.getName())) {
                    hostThreadSeen = true;
                    assertTrue(t.isDaemon(), "host sampler must be a daemon thread");
                }
            }
            CpuUsageSampler.Reading published = LiveHostSampler.cpu();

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
            CountDownLatch pass = new CountDownLatch(1);
            LiveHostSampler.setAfterPassForTest(pass::countDown);
            LiveHostSampler.start(new StubServer(root));
            assertTrue(pass.await(20, TimeUnit.SECONDS), "the sampler finished a pass");
            JsonObject disk = LiveMetricsService.get().latestDiskIo();
            if (disk != null && !disk.has("latency_source")) {
                disk = null;
            }

            assertNotNull(probeThread.get(), "diskstats miss must enter probeWriteLatency");
            assertTrue(probeThread.get().startsWith("watchtower-live-host"),
                    "probeWriteLatency must run on a live-host job thread, not watchtower-disk-writer: "
                            + probeThread.get());
            assertNotEquals("watchtower-disk-writer", probeThread.get());
            assertNotNull(disk, "diskstats miss must publish a latency cache from one sampler cycle");
            assertFalse(disk.has("read_bytes"),
                    "forced diskstats miss must not publish diskstats counters");
            assertEquals("fsync_probe", disk.get("latency_source").getAsString());
        } finally {
            LiveHostSampler.stop();
            deleteTree(root);
        }
    }

    /** A4: no device found, but the fsync probe worked. /api/live must still carry the latency, top level. */
    @Test
    void liveAnswerCarriesWriteLatencyWhenNoDeviceIsFound() throws Exception {
        Path root = Files.createTempDirectory("wt-live-latency");
        try {
            LiveHostSampler.setHostIoSeamsForTest(dir -> null, dir -> {
                JsonObject probe = new JsonObject();
                probe.addProperty("write_latency_ms", 4.2);
                return probe;
            });
            CountDownLatch pass = new CountDownLatch(1);
            LiveHostSampler.setAfterPassForTest(pass::countDown);
            LiveHostSampler.start(new StubServer(root));
            assertTrue(pass.await(20, TimeUnit.SECONDS), "the sampler finished a pass");

            JsonObject live = LiveMetricsService.get().getLiveResponse();
            assertFalse(live.has("disk_io"), "no device, so no disk_io block");
            assertEquals(4.2, live.get("disk_write_latency_ms").getAsDouble(), 0.001);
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
            CountDownLatch pass = new CountDownLatch(1);
            LiveHostSampler.setAfterPassForTest(pass::countDown);
            LiveHostSampler.start(new StubServer(root), LiveMetricsService.get().metrics(), false);
            assertTrue(pass.await(20, TimeUnit.SECONDS), "the sampler finished a pass");
            JsonObject disk = LiveMetricsService.get().latestDiskIo();
            if (disk != null && !disk.has("latency_source")) {
                disk = null;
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

    /** Lets a blocked probe finish and waits for its flight to clear, so no test leaves a flight running. */
    private static void releaseAndDrain(CountDownLatch release, String... flights) throws InterruptedException {
        release.countDown();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        for (String name : flights) {
            while (CurrentJobs.get().singleFlight("live-host-" + name,
                    dev.mcstatus.watchtower.runtime.Owner.WORLD).isRunning() && System.nanoTime() < end) {
                Thread.sleep(20);
            }
        }
    }

    private static CpuUsageSampler.Reading reading(double n) {
        return new CpuUsageSampler.Reading(n, n, "test", null);
    }

    private static void holdUntil(CountDownLatch pass, CountDownLatch hold) {
        pass.countDown();
        try {
            hold.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void hungDiskProbeDoesNotStopCpu() throws Exception {
        Path root = Files.createTempDirectory("wt-hung-disk");
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> blockedThread = new AtomicReference<>();
        AtomicInteger cpuCalls = new AtomicInteger();
        List<CpuUsageSampler.Reading> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
        try {
            LiveHostSampler.probeTimeoutMs = 100;
            LiveHostSampler.setCpuSeamsForTest(() -> reading(cpuCalls.incrementAndGet()), null);
            LiveHostSampler.setHostIoSeamsForTest(dir -> {
                blockedThread.set(Thread.currentThread().getName());
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }, null);
            CountDownLatch passes = new CountDownLatch(3);
            LiveHostSampler.setAfterPassForTest(() -> {
                seen.add(LiveHostSampler.cpu());
                passes.countDown();
            });
            LiveHostSampler.start(new StubServer(root));
            assertTrue(passes.await(20, TimeUnit.SECONDS), "three passes finish while one disk probe hangs");
            assertTrue(seen.size() >= 3);
            assertNotEquals(seen.get(0), seen.get(seen.size() - 1), "the CPU reading kept moving");
            assertNotNull(blockedThread.get(), "the disk probe ran");
            assertNotEquals("watchtower-live-host", blockedThread.get(),
                    "the loop thread must not be the one that blocks in a probe");
        } finally {
            LiveHostSampler.stop();
            LiveHostSampler.probeTimeoutMs = 5_000;
            releaseAndDrain(release, "disk-io");
            deleteTree(root);
        }
    }

    @Test
    void hungProbeIsNotStartedTwice() throws Exception {
        Path root = Files.createTempDirectory("wt-hung-once");
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger starts = new AtomicInteger();
        try {
            LiveHostSampler.probeTimeoutMs = 50;
            LiveHostSampler.setHostIoSeamsForTest(dir -> {
                starts.incrementAndGet();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }, null);
            CountDownLatch passes = new CountDownLatch(3);
            LiveHostSampler.setAfterPassForTest(passes::countDown);
            LiveHostSampler.start(new StubServer(root));
            assertTrue(passes.await(20, TimeUnit.SECONDS));
            assertEquals(1, starts.get(), "a probe still running is not started again");
        } finally {
            LiveHostSampler.stop();
            LiveHostSampler.probeTimeoutMs = 5_000;
            releaseAndDrain(release, "disk-io");
            deleteTree(root);
        }
    }

    @Test
    void aSamplerThatHasNeverReadAnythingAnswersEveryGetterWithItsEmptyValue() {
        LiveHostSampler.stop();
        LiveHostSampler.resetAllReadingsForTest();
        assertNull(LiveHostSampler.cpu().hostCpuPct());
        assertEquals(0, LiveHostSampler.diskIo().size());
        assertEquals(0, LiveHostSampler.bandwidth().size());
        assertEquals(0, LiveHostSampler.perCoreCpu().size());
        assertNull(LiveHostSampler.javaRssGb());
    }

    @Test
    void oldReadingsGoEmpty() throws Exception {
        Path root = Files.createTempDirectory("wt-old-readings");
        CountDownLatch hold = new CountDownLatch(1);
        AtomicLong clock = new AtomicLong(1_000_000L);
        try {
            JsonObject disk = new JsonObject();
            disk.addProperty("read_bytes", 1L);
            disk.addProperty("write_bytes", 2L);
            LiveHostSampler.setCpuSeamsForTest(() -> reading(5), clock::get);
            LiveHostSampler.setHostIoSeamsForTest(dir -> disk.deepCopy(), dir -> null);
            CountDownLatch pass = new CountDownLatch(1);
            LiveHostSampler.setAfterPassForTest(() -> holdUntil(pass, hold));
            LiveHostSampler.start(new StubServer(root));
            assertTrue(pass.await(20, TimeUnit.SECONDS));
            assertNotNull(LiveHostSampler.cpu().hostCpuPct(), "fresh right after the pass");
            assertTrue(LiveHostSampler.diskIo().has("read_bytes"));
            JsonObject cores = new JsonObject();
            cores.addProperty("cores", 8);
            JsonObject net = new JsonObject();
            net.addProperty("rx_mbps", 1.5);
            LiveHostSampler.putReadingsForTest(cores, net, 3.2);
            assertEquals(1, LiveHostSampler.perCoreCpu().size(), "fresh per-core reading");
            assertEquals(1, LiveHostSampler.bandwidth().size(), "fresh bandwidth reading");
            assertEquals(3.2, LiveHostSampler.javaRssGb());

            clock.set(1_000_000L + LiveHostSampler.staleAfterSec + 1);
            assertNull(LiveHostSampler.cpu().hostCpuPct());
            assertEquals(0, LiveHostSampler.diskIo().size());
            assertEquals(0, LiveHostSampler.perCoreCpu().size());
            assertEquals(0, LiveHostSampler.bandwidth().size());
            assertNull(LiveHostSampler.javaRssGb());
        } finally {
            hold.countDown();
            LiveHostSampler.stop();
            deleteTree(root);
        }
    }

    @Test
    void freshReadingsStay() throws Exception {
        Path root = Files.createTempDirectory("wt-fresh-readings");
        CountDownLatch hold = new CountDownLatch(1);
        AtomicLong clock = new AtomicLong(2_000_000L);
        try {
            JsonObject disk = new JsonObject();
            disk.addProperty("read_bytes", 1L);
            disk.addProperty("write_bytes", 2L);
            LiveHostSampler.setCpuSeamsForTest(() -> reading(5), clock::get);
            LiveHostSampler.setHostIoSeamsForTest(dir -> disk.deepCopy(), dir -> null);
            CountDownLatch pass = new CountDownLatch(1);
            LiveHostSampler.setAfterPassForTest(() -> holdUntil(pass, hold));
            LiveHostSampler.start(new StubServer(root));
            assertTrue(pass.await(20, TimeUnit.SECONDS));
            clock.set(2_000_000L + 60);
            assertNotNull(LiveHostSampler.cpu().hostCpuPct());
            assertTrue(LiveHostSampler.diskIo().has("read_bytes"));
        } finally {
            hold.countDown();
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
