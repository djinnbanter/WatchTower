package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.runtime.ServerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveMetricsServiceDegradedTest {

    @TempDir
    Path server;

    @AfterEach
    void tearDown() {
        WatchtowerStorage.close();
        WatchtowerStorage.forgetBindingsForTest();
        OpsStores.unbindServer(server);
        StateStores.unbind(WatchtowerFiles.state(server));
        AuditStores.unbind(WatchtowerFiles.auditLog(server));
        IncidentStores.unbind(WatchtowerFiles.incidentsDir(server));
        ReportStores.unbind(WatchtowerFiles.reportDir(server));
        SnapshotStores.unbind(WatchtowerFiles.root(server));
        WatchtowerStorage.resetHealthForTest();
    }

    /** A server with nothing loaded: every call answers empty, false or zero. */
    static ServerContext stubServer(Path dir) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.isDefault()) {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            switch (method.getName()) {
                case "serverDirectory":
                    return dir;
                case "logger":
                    return NOPLogger.NOP_LOGGER;
                case "onlinePlayers":
                    return List.of();
                case "execute":
                    ((Runnable) args[0]).run();
                    return null;
                case "modId":
                    return "watchtower";
                case "modVersion":
                    return "test";
                case "minecraftVersion":
                    return "1.21.1";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "stub server";
                default:
                    break;
            }
            Class<?> type = method.getReturnType();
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
            return null;
        };
        return (ServerContext) Proxy.newProxyInstance(ServerContext.class.getClassLoader(),
                new Class<?>[] {ServerContext.class}, handler);
    }

    @Test
    void degradedBootBindsInMemoryMetrics() throws Exception {
        // a pending quarantine folder makes the next SQLite boot degraded without touching the driver
        Path db = WatchtowerFiles.database(server);
        Files.createDirectories(db.getParent());
        Files.writeString(db, "damaged", StandardCharsets.UTF_8);
        StorageQuarantine.quarantine(server, "damaged", Instant.parse("2026-10-19T14:02:11Z"));
        Path conf = WatchtowerPaths.confPath(server);
        Files.writeString(conf, "STORAGE_ENGINE=sqlite\n", StandardCharsets.UTF_8);
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, null, name -> null, new WatchtowerStorageTest.RecordingLogger());
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> Runtime.version().feature());
        assertTrue(WatchtowerStorage.degraded());

        // a fresh service, so the shared one keeps its JSON default for the other tests in this JVM
        LiveMetricsService service = new LiveMetricsService(new JsonMetricsStore());
        try {
            service.bindServer(stubServer(server));
            assertInstanceOf(InMemoryMetricsStore.class, service.metrics());
        } finally {
            service.unbindServer();
            LiveHostSampler.stop();
        }
    }

    @Test
    void injectedMemoryStoreSurvivesBind() {
        // a store handed to the constructor is the caller's; bindServer only swaps one it made itself
        InMemoryMetricsStore injected = new InMemoryMetricsStore();
        LiveMetricsService service = new LiveMetricsService(injected);
        try {
            service.bindServer(stubServer(server));
            assertSame(injected, service.metrics());
        } finally {
            service.unbindServer();
            LiveHostSampler.stop();
        }
    }
}
