package dev.mcstatus.watchtower.core.fs;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditLog;
import dev.mcstatus.watchtower.core.auth.AuthKeyStore;
import dev.mcstatus.watchtower.core.auth.FirstPassword;
import dev.mcstatus.watchtower.core.live.PerformanceRollupWriter;
import dev.mcstatus.watchtower.core.ops.JsonOpsStore;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R50 T4a: the core state writes go through {@link SafeFiles}, and the three shared files take the lock (D15). */
class T4aStateWritesTest {

    @TempDir
    Path dir;

    private static void assertNoStrayTemps(Path folder) throws Exception {
        try (Stream<Path> files = Files.list(folder)) {
            List<String> temps = files.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".tmp")).toList();
            assertTrue(temps.isEmpty(), "stray temp files: " + temps);
        }
    }

    @Test
    void authKeyIsWrittenWholeAndReadBack() throws Exception {
        Path key = dir.resolve("sub").resolve(".auth-key");
        AuthKeyStore first = new AuthKeyStore(key);
        assertEquals(32, Files.size(key));
        AuthKeyStore again = new AuthKeyStore(key);
        assertEquals(first.signSessionId("s"), again.signSessionId("s"));
        assertNoStrayTemps(key.getParent());
    }

    @Test
    void firstPasswordFileKeepsItsFormat() throws Exception {
        Path written = FirstPassword.write(dir, "Abc123");
        assertEquals(FirstPassword.FILE_HEADER + System.lineSeparator() + "Abc123" + System.lineSeparator(),
                Files.readString(written, StandardCharsets.UTF_8));
        FirstPassword.write(dir, "Second1");
        assertTrue(Files.readString(written).contains("Second1"));
        assertNoStrayTemps(dir);
    }

    @Test
    void auditAppendAddsExactlyOneLinePerEvent() throws Exception {
        Path log = dir.resolve("audit-log.jsonl");
        AuditLog.append(log, new AuditEvent("2099-01-01T00:00:00Z", "test.one", "u", "id", "owner", "t", "d", "ip", "ok"));
        AuditLog.append(log, new AuditEvent("2099-01-01T00:00:01Z", "test.two", "u", "id", "owner", "t", "d", "ip", "ok"));
        List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        assertTrue(Files.readString(log).endsWith(System.lineSeparator()));
        assertNoStrayTemps(dir);
    }

    @Test
    void auditPruneRewritesWholeFile() throws Exception {
        Path log = dir.resolve("audit-log.jsonl");
        AuditLog.append(log, new AuditEvent("2000-01-01T00:00:00Z", "old", "u", "id", "owner", "t", "d", "ip", "ok"));
        AuditLog.append(log, new AuditEvent("2099-01-01T00:00:00Z", "new", "u", "id", "owner", "t", "d", "ip", "ok"));
        List<AuditEvent> kept = AuditLog.read(log, 0);
        assertEquals(1, kept.size());
        assertEquals("new", kept.get(0).event());
        assertNoStrayTemps(dir);
    }

    @Test
    void opsSaveWaitsForTheCrossProcessLock() throws Exception {
        Path cache = dir.resolve("ops-cache.json");
        JsonOpsStore store = new JsonOpsStore(cache, null);
        CompletableFuture<Void> save;
        try (SafeFiles.Lock held = SafeFiles.lock(cache, Duration.ofSeconds(1))) {
            save = CompletableFuture.runAsync(() -> {
                try {
                    store.save(s -> s.document().addProperty("k", 1));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            assertThrows(TimeoutException.class, () -> save.get(700, TimeUnit.MILLISECONDS));
            assertFalse(Files.exists(cache), "saved while another holder had the lock");
        }
        save.get(5, TimeUnit.SECONDS);
        assertTrue(Files.readString(cache).contains("\"k\": 1"));
        assertNoStrayTemps(dir);
    }

    @Test
    void stateWriteWaitsForTheCrossProcessLock() throws Exception {
        Path state = dir.resolve(".watchtower-state.json");
        JsonObject doc = new JsonObject();
        doc.addProperty("a", 1);
        CompletableFuture<Void> write;
        try (SafeFiles.Lock held = SafeFiles.lock(state, Duration.ofSeconds(1))) {
            write = CompletableFuture.runAsync(() -> {
                try {
                    StateFile.write(state, doc);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            assertThrows(TimeoutException.class, () -> write.get(700, TimeUnit.MILLISECONDS));
            assertFalse(Files.exists(state));
        }
        write.get(5, TimeUnit.SECONDS);
        assertEquals(doc, StateFile.load(state));
        assertNoStrayTemps(dir);
    }

    @Test
    void rollupFlushWaitsForTheCrossProcessLock() throws Exception {
        Path file = dir.resolve("performance-rollups.json");
        PerformanceRollupWriter writer = new PerformanceRollupWriter();
        writer.configure(file, 7, true);
        CompletableFuture<Void> flush;
        try (SafeFiles.Lock held = SafeFiles.lock(file, Duration.ofSeconds(1))) {
            flush = CompletableFuture.runAsync(() -> {
                try {
                    writer.flushToDisk();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            assertThrows(TimeoutException.class, () -> flush.get(700, TimeUnit.MILLISECONDS));
            assertFalse(Files.exists(file));
        }
        flush.get(5, TimeUnit.SECONDS);
        assertTrue(Files.isRegularFile(file));
        assertNoStrayTemps(dir);
    }
}
