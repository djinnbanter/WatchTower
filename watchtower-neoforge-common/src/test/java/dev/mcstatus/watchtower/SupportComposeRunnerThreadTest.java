package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsChange;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import dev.mcstatus.watchtower.core.util.ServerThread;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SupportComposeRunnerThreadTest {

    private static final String SERVER_THREAD = "Server thread";

    private static final class ThreadRecordingStore implements OpsStore {
        final InMemoryOpsStore inner = new InMemoryOpsStore();
        final AtomicReference<String> saveThread = new AtomicReference<>();

        @Override
        public JsonObject readDocument() throws IOException {
            return inner.readDocument();
        }

        @Override
        public JsonElement readSection(String section) throws IOException {
            return inner.readSection(section);
        }

        @Override
        public JsonObject save(OpsChange change) throws IOException {
            saveThread.set(Thread.currentThread().getName());
            return inner.save(change);
        }

        @Override
        public void flush() throws IOException {
            inner.flush();
        }

        @Override
        public void close() throws IOException {
            inner.close();
        }
    }

    private static SupportComposeRunner.ComposeOutcome ok() {
        Path zip = Path.of("support.zip");
        return new SupportComposeRunner.ComposeOutcome(true, "Support bundle ready",
                new SupportComposer.ComposeResult(zip, "support-test", "{}", "brief", 1L, false));
    }

    @Test
    void composeTimestampIsSavedBeforeTheHopToTheServerThread() throws Exception {
        ExecutorService serverThread = Executors.newSingleThreadExecutor(r -> new Thread(r, SERVER_THREAD));
        serverThread.submit(() -> ServerThread.bind(Thread.currentThread())).get(5, TimeUnit.SECONDS);
        try {
            ThreadRecordingStore store = new ThreadRecordingStore();
            AtomicReference<String> finishedOn = new AtomicReference<>();
            SupportComposeRunner.finishAfterCompose(CompletableFuture.completedFuture(ok()), () -> store,
                    serverThread::execute, outcome -> finishedOn.set(Thread.currentThread().getName()));
            serverThread.submit(() -> { }).get(5, TimeUnit.SECONDS);

            assertEquals(SERVER_THREAD, finishedOn.get());
            assertNotNull(store.saveThread.get());
            assertFalse(SERVER_THREAD.equals(store.saveThread.get()), "ops save ran on " + store.saveThread.get());
            assertTrue(store.readDocument().has(OpsCacheSchema.LAST_SUPPORT_COMPOSE_AT));
        } finally {
            serverThread.shutdownNow();
            ServerThread.unbind();
        }
    }

    @Test
    void failedComposeSavesNothing() throws Exception {
        ThreadRecordingStore store = new ThreadRecordingStore();
        AtomicReference<SupportComposeRunner.ComposeOutcome> finished = new AtomicReference<>();
        SupportComposeRunner.finishAfterCompose(
                CompletableFuture.completedFuture(new SupportComposeRunner.ComposeOutcome(false, "no", null)),
                () -> store, Runnable::run, finished::set);

        assertNull(store.saveThread.get());
        assertFalse(finished.get().success());
    }
}
