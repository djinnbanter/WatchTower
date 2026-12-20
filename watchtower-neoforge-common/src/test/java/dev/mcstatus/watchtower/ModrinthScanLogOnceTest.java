package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.EngineAvailability;
import dev.mcstatus.watchtower.runtime.Jobs;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.TestJobExecutors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** beta.24 T1: the Modrinth scan start (and every other scan line) reaches the server log once, not twice. */
class ModrinthScanLogOnceTest {

    @TempDir
    Path dir;

    private final List<String> lines = Collections.synchronizedList(new ArrayList<>());

    private Logger recordingLogger() {
        return (Logger) Proxy.newProxyInstance(Logger.class.getClassLoader(), new Class<?>[] {Logger.class},
                (proxy, method, args) -> {
                    String n = method.getName();
                    if ((n.equals("info") || n.equals("warn") || n.equals("error")) && args != null
                            && args.length > 0 && args[0] instanceof String fmt) {
                        String text = fmt;
                        for (int i = 1; i < args.length; i++) {
                            text = text.replaceFirst("\\{}", java.util.regex.Matcher.quoteReplacement(String.valueOf(args[i])));
                        }
                        lines.add(text);
                    }
                    Class<?> rt = method.getReturnType();
                    return rt == boolean.class ? Boolean.FALSE : null;
                });
    }

    private ServerContext server() {
        Logger log = recordingLogger();
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "serverDirectory" -> dir;
                    case "logger" -> log;
                    case "modVersion" -> "test";
                    case "onlinePlayers" -> List.of();
                    case "toString" -> "stub-server";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> method.getReturnType() == boolean.class ? Boolean.FALSE
                            : method.getReturnType() == int.class ? (Object) 0 : null;
                });
    }

    @Test
    void startingLineAppearsOnce() throws Exception {
        JobsTestKit.conf(dir, "MODRINTH_LOOKUP=true\nMODS_DEEP_ON_JAR_CHANGE=false\n");
        TestJobExecutors exec = new TestJobExecutors();
        Jobs jobs = JobsTestKit.jobs(exec);
        ServerContext server = server();
        try (AutoCloseable ignored = JobsTestKit.bound(jobs)) {
            ModRuntime.set(server, null);
            WatchtowerSetup.ensureReady(server);
            assertTrue(WatchtowerSetup.isReady() && EngineAvailability.isAvailable(), "engine must be ready here");
            lines.clear();
            OpsScanService.startModrinthScan(server);
            long starting = lines.stream().filter(l -> l.contains("Starting Modrinth scan")).count();
            assertEquals(1, starting, "start line once, got " + lines);
        } finally {
            ModRuntime.clear();
        }
    }
}
