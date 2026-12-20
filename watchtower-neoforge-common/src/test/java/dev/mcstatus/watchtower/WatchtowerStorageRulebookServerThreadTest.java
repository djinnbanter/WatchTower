package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.audit.AuditStores;
import dev.mcstatus.watchtower.core.incident.IncidentStores;
import dev.mcstatus.watchtower.core.ops.OpsStores;
import dev.mcstatus.watchtower.core.report.ReportStores;
import dev.mcstatus.watchtower.core.report.StateStores;
import dev.mcstatus.watchtower.core.collect.SnapshotStores;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.util.ServerThread;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/** The rule id migration at boot runs on the server thread on purpose. It must not trigger the ops save warning. */
class WatchtowerStorageRulebookServerThreadTest {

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
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> Runtime.version().feature());
        RulebookRuntime.clearForTest();
    }

    private static SqliteDriverLoader.ResourceSource realSource() throws Exception {
        byte[] jar = SqliteJarBytes.get();
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(jar)) {
            hex.append(String.format("%02x", b));
        }
        byte[] props = ("version=3.46.1.3\nsha256=" + hex + "\n").getBytes(StandardCharsets.UTF_8);
        return name -> {
            if (SqliteDriverLoader.BIN_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(jar);
            }
            if (SqliteDriverLoader.PROPERTIES_RESOURCE.equals(name)) {
                return new ByteArrayInputStream(props);
            }
            return null;
        };
    }

    @Test
    void ruleIdMigrationOnTheServerThreadDoesNotWarnAboutAnOpsSave() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "STORAGE_ENGINE=sqlite\n", StandardCharsets.UTF_8);
        dev.mcstatus.watchtower.core.storage.JavaFeature.override(() -> 21);
        WatchtowerStorage.open(server, Path.of(System.getProperty("watchtower.test.nativeDir")), realSource(),
                new WatchtowerStorageTest.RecordingLogger());
        assertNotNull(WatchtowerStorage.engine(), "SQLite is open");

        List<String> messages = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord r) {
                messages.add(r.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger sqliteLog = Logger.getLogger("dev.mcstatus.watchtower.core.ops.SqliteOpsStore");
        sqliteLog.addHandler(handler);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            Thread t = new Thread(() -> {
                ServerThread.bind(Thread.currentThread());
                try {
                    WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"));
                } catch (Throwable e) {
                    failure.set(e);
                } finally {
                    ServerThread.unbind();
                }
            }, "Server thread");
            t.start();
            t.join();
        } finally {
            sqliteLog.removeHandler(handler);
        }
        assertTrue(failure.get() == null, String.valueOf(failure.get()));
        assertTrue(messages.stream().noneMatch(m -> m != null && m.contains("ran on the server thread")),
                "unexpected warning: " + messages);
    }
}
