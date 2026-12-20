package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.audit.AuditEvent;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R65 T10 fix (I2): {@code StorageHandle.bindEmptyMemory} says MEMORY before it fills any slot. An empty slot in a
 * MEMORY world refuses, so a reader that arrives while the slots fill gets the stopped answer and never builds a
 * JSON store. This replaces the R51 T5e-3 rule (slots first, then MEMORY), which left a window where an empty slot
 * of a JSON-kind handle built a JSON file. The order is the whole point, so the first test reads the method and
 * pins it: no slot swap may come before the engine is set.
 */
class BindEmptyMemoryOrderTest {

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("settings.gradle"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new AssertionError("no settings.gradle above the working folder");
        }
        return dir;
    }

    @Test
    void theEngineKindIsSetBeforeAnySlotIsSwapped() throws Exception {
        String src = Files.readString(repoRoot().resolve(
                "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/storage/StorageHandle.java")).replace("\r\n", "\n");
        int start = src.indexOf("public void bindEmptyMemory(RebindListener listener)");
        assertTrue(start > 0, "bindEmptyMemory not found");
        int end = src.indexOf("\n    }\n", start);
        String body = src.substring(start, end);
        int engineSet = body.indexOf("engine = Engine.MEMORY");
        int firstSwap = body.indexOf("stores.swap(");
        assertTrue(engineSet > 0, "the method must set the engine kind to MEMORY");
        assertTrue(firstSwap > 0, "the method must swap slots");
        assertTrue(engineSet < firstSwap, "a slot swap comes before the engine kind is set");
    }

    @Test
    void aReaderThatWritesWhileTheSlotsFillNeverMakesAJsonFile() throws Exception {
        for (int i = 0; i < 200; i++) {
            Path dir = Files.createTempDirectory("t10t-order");
            StorageHandle h = StorageHandles.of(dir);
            try {
                AtomicBoolean done = new AtomicBoolean();
                AtomicReference<Throwable> failure = new AtomicReference<>();
                Thread writer = new Thread(() -> {
                    try {
                        while (!done.get()) {
                            if (h.engine() == StorageHandle.Engine.MEMORY) {
                                try {
                                    // Writes, not reads: a JSON store would create its file here.
                                    h.state().write(new JsonObject());
                                    h.audit().append(AuditEvent.of("t10t.probe", "probe", null, null, null, null, null, null));
                                } catch (IllegalStateException stopped) {
                                    assertEquals(SwappableStores.STOPPED_MESSAGE, stopped.getMessage());
                                }
                            }
                        }
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    }
                });
                writer.start();
                h.bindEmptyMemory();
                done.set(true);
                writer.join();
                assertNull(failure.get(), "the writer thread failed in round " + i + ": " + failure.get());
                try (var files = Files.walk(dir)) {
                    assertEquals(java.util.List.of(), files.filter(Files::isRegularFile).toList(),
                            "a memory world got a JSON file (round " + i + ")");
                }
            } finally {
                h.close();
                try (var files = Files.walk(dir)) {
                    files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                }
            }
        }
    }
}
