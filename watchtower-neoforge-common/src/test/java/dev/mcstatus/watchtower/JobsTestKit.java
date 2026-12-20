package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.runtime.JobExecutorFactory;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Shared bits for the R49 T4a scheduler tests: a test {@link Jobs}, a stub server, a sample. */
final class JobsTestKit {

    private JobsTestKit() {
    }

    static Jobs jobs(TestJobExecutors executors) {
        return new Jobs(executors.clock(), executors, LoggerFactory.getLogger("watchtower-test"));
    }

    static WatchtowerSample.Sample sample(double mspt) {
        return new WatchtowerSample.Sample(mspt, 20.0, 0, 0, 0, 0, List.of(), null, null, List.of(), List.of());
    }

    /** A server whose {@code collectSample()} answers {@code sample} and whose folder is {@code dir}. */
    static ServerContext server(Path dir, WatchtowerSample.Sample sample) {
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "collectSample", "collectSampleLight" -> sample;
                    case "serverDirectory" -> dir;
                    case "logger" -> LoggerFactory.getLogger("watchtower-test");
                    case "onlinePlayers" -> List.of();
                    case "toString" -> "stub-server";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultFor(method.getReturnType());
                });
    }

    private static Object defaultFor(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == String.class) {
            return "";
        }
        return null;
    }

    /** Binds {@code jobs} as the one holder (ruling D6) for the length of a try block, then puts back what was bound. */
    static AutoCloseable bound(Jobs jobs) {
        WatchtowerRuntimeState before = ModRuntime.state();
        WatchtowerScheduler beforeScheduler = ModRuntime.scheduler();
        WatchtowerRuntimeState state = new WatchtowerRuntimeState();
        state.bindJobs(jobs);
        ModRuntime.bindServices(state, beforeScheduler);
        return () -> ModRuntime.bindServices(before, beforeScheduler);
    }

    static void conf(Path dir, String body) throws Exception {
        Path conf = dir.resolve("watchtower").resolve("watchtower.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, body, StandardCharsets.UTF_8);
    }

    /** One scheduled or submitted piece of work: its thread name and timing. */
    record Planned(String thread, String kind, Duration first, Duration every, boolean fixedRate) {
    }

    /** {@link TestJobExecutors} that also records each job's timing, so a test can pin delays and rates. */
    static final class Recording implements JobExecutorFactory {
        final TestJobExecutors inner = new TestJobExecutors();
        final List<Planned> planned = new ArrayList<>();

        @Override
        public synchronized Running schedule(String threadName, Duration firstDelay, Duration every, boolean fixedRate,
                                             Runnable work) {
            planned.add(new Planned(threadName, "periodic", firstDelay, every, fixedRate));
            return inner.schedule(threadName, firstDelay, every, fixedRate, work);
        }

        @Override
        public synchronized Running submit(String threadName, Duration delay, Runnable work) {
            planned.add(new Planned(threadName, "once", delay, null, false));
            return inner.submit(threadName, delay, work);
        }

        @Override
        public synchronized OwnThread newThread(String threadName, Runnable body) {
            planned.add(new Planned(threadName, "thread", null, null, false));
            return inner.newThread(threadName, body);
        }

        synchronized List<Planned> named(String threadName) {
            return planned.stream().filter(p -> p.thread().equals(threadName)).toList();
        }

        Jobs jobs() {
            return new Jobs(inner.clock(), this, LoggerFactory.getLogger("watchtower-test"));
        }
    }
}
