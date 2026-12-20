package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.util.ServerThread;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** R62 T15: the server-thread part of a finished discovery flips state only; the disk part runs on the worker. */
class InitialDiscoveryFinishThreadTest {

    @TempDir
    Path serverDir;

    private Jobs jobs;
    private WatchtowerRuntimeState state;
    private FakeServerContext server;

    @BeforeEach
    void setUp() {
        TestJobExecutors exec = new TestJobExecutors();
        jobs = new Jobs(exec.clock(), exec, LoggerFactory.getLogger("InitialDiscoveryFinishThreadTest"));
        jobs.bindServerExecutor(Runnable::run);
        ServerThread.bind(Thread.currentThread());
        state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        server = new FakeServerContext(serverDir);
    }

    @AfterEach
    void tearDown() {
        ServerThread.unbind();
        StorageHandles.of(serverDir).close();
    }

    private InitialDiscoveryRunner.Outcome success() {
        JsonObject facts = new JsonObject();
        ReportEngine.ReportResult result = new ReportEngine.ReportResult(true, "ok", null, null, facts);
        return new InitialDiscoveryRunner.Outcome(true, "Discovery done", new JsonObject(), result);
    }

    private Path readme() {
        return DrReadmeWriter.drReadmePath(server);
    }

    private Path status() {
        return WatchtowerPaths.watchtowerRoot(server).resolve(InitialDiscoveryRunner.STATUS_FILENAME);
    }

    private Path seedOldReport() throws Exception {
        Path dir = WatchtowerPaths.reportDir(server);
        Files.createDirectories(dir);
        Path facts = dir.resolve(WatchtowerFiles.FACTS_PREFIX + "ancient.json");
        Files.writeString(facts, "{}");
        Files.setLastModifiedTime(facts, FileTime.from(Instant.now().minus(400, ChronoUnit.DAYS)));
        return facts;
    }

    private List<String> listing() throws Exception {
        List<String> names = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(serverDir)) {
            walk.filter(Files::isRegularFile).forEach(p -> names.add(serverDir.relativize(p).toString()));
        }
        Collections.sort(names);
        return names;
    }

    @Test
    void tickBodyWritesNoFiles() throws Exception {
        Path oldReport = seedOldReport();
        List<String> before = listing();
        InitialDiscoveryRunner.finishOnServerThread(server, state, msg -> { }, success()).get();
        assertFalse(Files.exists(readme()), "DR README written on the tick");
        assertFalse(Files.exists(status()), "status file written on the tick");
        assertTrue(Files.exists(oldReport), "old report pruned on the tick");
        assertEquals(before, listing(), "the tick created or changed files (ops cache, README, status)");
    }

    @Test
    void diskWorkRunsOnTheWorker() throws Exception {
        Path oldReport = seedOldReport();
        List<String> before = listing();
        AtomicBoolean onServerThread = new AtomicBoolean(true);
        Thread worker = new Thread(() -> {
            onServerThread.set(ServerThread.isCurrent());
            InitialDiscoveryRunner.finishDiskWork(server, success());
            // Checked again after the work, on the same thread: still not the server thread.
            onServerThread.compareAndSet(false, ServerThread.isCurrent());
        }, "wt-worker");
        worker.start();
        worker.join(10_000);
        assertFalse(onServerThread.get());
        assertTrue(Files.exists(readme()), "DR README missing after the disk work");
        assertTrue(Files.exists(status()), "status file missing after the disk work");
        assertFalse(Files.exists(oldReport), "old report not pruned by the disk work");
        assertTrue(listing().size() > before.size(), "no ops cache or other file written by the disk work");
    }

    @Test
    void finishDiskWorkSurvivesAStoppedStore() throws Exception {
        StorageHandles.of(serverDir).close();
        InitialDiscoveryRunner.Outcome outcome = success();
        assertEquals(outcome, InitialDiscoveryRunner.finishDiskWork(server, outcome));
    }

    @Test
    void finishDiskWorkReturnsTheOutcomeWhenAWriterThrows() {
        FakeServerContext broken = new FakeServerContext(serverDir) {
            @Override
            public Path serverDirectory() {
                throw new IllegalStateException("server folder gone");
            }
        };
        InitialDiscoveryRunner.Outcome outcome = success();
        assertSame(outcome, InitialDiscoveryRunner.finishDiskWork(broken, outcome));
    }

    @Test
    void preCompletedRunStillDoesTheDiskWorkOffTheCaller() throws Exception {
        AtomicReference<String> ranOn = new AtomicReference<>();
        Executor diskThread = task -> {
            Thread t = new Thread(() -> {
                ranOn.set(Thread.currentThread().getName());
                task.run();
            }, "wt-disk");
            t.start();
        };
        String caller = Thread.currentThread().getName();
        CompletableFuture<InitialDiscoveryRunner.Outcome> run = CompletableFuture.completedFuture(success());
        InitialDiscoveryRunner.chainFinish(server, state, msg -> { }, state.jobs(), run, diskThread).get();
        assertEquals("wt-disk", ranOn.get());
        assertFalse(caller.equals(ranOn.get()));
        assertTrue(Files.exists(readme()), "disk work did not run");
    }

    @Test
    void aRefusedDiskJobPassesTheOutcomeOnWithoutDiskWork() throws Exception {
        Executor refusing = task -> {
            throw new IllegalStateException("the world is stopping");
        };
        CompletableFuture<InitialDiscoveryRunner.Outcome> run = CompletableFuture.completedFuture(success());
        InitialDiscoveryRunner.chainFinish(server, state, msg -> { }, state.jobs(), run, refusing).get();
        assertFalse(Files.exists(readme()), "a refused disk job wrote the README");
        assertFalse(Files.exists(status()), "a refused disk job wrote the status file");
    }

    @Test
    void aRefusedDiskJobAfterAFailedRunWritesNoStatusFile() throws Exception {
        Executor refusing = task -> {
            throw new IllegalStateException("the world is stopping");
        };
        CompletableFuture<InitialDiscoveryRunner.Outcome> run = CompletableFuture.failedFuture(new RuntimeException("boom"));
        InitialDiscoveryRunner.chainFinish(server, state, msg -> { }, state.jobs(), run, refusing).get();
        assertFalse(Files.exists(status()), "a refused disk job wrote the status file after a failed run");
    }

    @Test
    void finishFromAnEarlierServerStartDoesNoDiskWork() throws Exception {
        Jobs earlier = new Jobs(new TestJobExecutors().clock(), new TestJobExecutors(),
                LoggerFactory.getLogger("earlier"));
        CompletableFuture<InitialDiscoveryRunner.Outcome> run = CompletableFuture.completedFuture(success());
        InitialDiscoveryRunner.chainFinish(server, state, msg -> { }, earlier, run, Runnable::run).get();
        assertFalse(Files.exists(readme()), "an earlier start's finish wrote the README");
        assertFalse(Files.exists(status()), "an earlier start's finish wrote the status file");
    }
}
