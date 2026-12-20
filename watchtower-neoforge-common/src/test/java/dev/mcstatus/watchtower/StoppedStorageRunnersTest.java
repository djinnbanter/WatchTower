package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;
import dev.mcstatus.watchtower.core.storage.SwappableStores;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R51 T5c fix round (D34): background runners survive a storage view that was closed under them. */
class StoppedStorageRunnersTest {

    @TempDir
    Path serverDir;

    private WatchtowerRuntimeState state;

    @BeforeEach
    void setUp() {
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("StoppedStorageRunnersTest"));
        jobs.bindServerExecutor(Runnable::run);
        ServerThread.bind(Thread.currentThread());
        state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
    }

    @AfterEach
    void tearDown() {
        ServerThread.unbind();
    }

    @Test
    void composeFinishStillRunsWhenTheOpsViewIsClosed() throws Exception {
        StorageHandles.of(serverDir).close();
        AtomicInteger finished = new AtomicInteger();
        SupportComposeRunner.ComposeOutcome outcome = new SupportComposeRunner.ComposeOutcome(true, "Support bundle ready",
                new dev.mcstatus.watchtower.core.report.support.SupportComposer.ComposeResult(Path.of("support.zip"),
                        "support-test", "{}", "brief", 1L, false));

        CompletableFuture<Void> done = SupportComposeRunner.finishAfterCompose(CompletableFuture.completedFuture(outcome),
                () -> StorageHandles.opsStoreForServer(serverDir), Runnable::run, o -> finished.incrementAndGet());

        done.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(1, finished.get(), "the finish step ran even though the timestamp could not be saved");
    }

    @Test
    void discoveryStaysSuccessfulWhenTheStorageClosesAfterTheReport() throws Exception {
        StorageHandles.of(serverDir).close();
        assertTrue(state.tryBeginDiscovery());
        assertTrue(state.tryBeginReport());
        JsonObject facts = new JsonObject();
        ReportEngine.ReportResult result = new ReportEngine.ReportResult(true, "ok", null, null, facts);

        CompletableFuture<Void> done = InitialDiscoveryRunner.finishOnServerThread(new FakeServerContext(serverDir),
                state, msg -> { }, new InitialDiscoveryRunner.Outcome(true, "Initial discovery done", new JsonObject(), result));

        assertFalse(done.isCompletedExceptionally(), "a stopped store must not fail a finished report");
        assertEquals("Initial discovery done", state.getLastDiscoveryMessage());
    }

    @Test
    void aStoppedStoreShowsOnePlainSentenceInAScanResult() {
        String plain = "WatchTower storage for this world has stopped.";
        assertEquals(plain, ModrinthScanRunner.userMessage(new IllegalStateException(SwappableStores.STOPPED_MESSAGE)));
        assertEquals(plain, ModrinthScanRunner.userMessage(new StorageStoppedException("x", null)));
        assertEquals(plain, ModrinthScanRunner.userMessage(
                new CompletionException(new IllegalStateException(SwappableStores.STOPPED_MESSAGE))));
        assertEquals("disk full", ModrinthScanRunner.userMessage(new RuntimeException("disk full")));
        assertEquals("Modrinth scan failed", ModrinthScanRunner.userMessage(new RuntimeException()));
    }
}
