package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R51 T4b (carry M-C): a crash scan saves the crash index to the state store. That write can wait on the storage
 * writer, so it must not run while the ops lock is held, or every other ops writer waits behind it.
 */
class ApplyScanResultLockTest {

    @TempDir
    Path tmp;

    @Test
    void stateWriteRunsOutsideTheOpsLock() throws Exception {
        Path state = tmp.resolve("state.json");
        InMemoryOpsStore ops = new InMemoryOpsStore();
        AtomicBoolean probed = new AtomicBoolean();
        AtomicBoolean opsFreeDuringStateWrite = new AtomicBoolean();
        InMemoryStateStore inner = new InMemoryStateStore();
        StateStore probe = new StateStore() {
            @Override
            public JsonObject read() throws IOException {
                return inner.read();
            }

            @Override
            public void write(JsonObject s) throws IOException {
                if (probed.compareAndSet(false, true)) {
                    // Another ops writer, started while this state write runs, must not queue behind us.
                    CompletableFuture<Void> other = CompletableFuture.runAsync(() -> {
                        try {
                            OpsCacheWriter.mutate(ops, doc -> doc.addProperty("probe", 1));
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    });
                    try {
                        other.get(750, TimeUnit.MILLISECONDS);
                        opsFreeDuringStateWrite.set(true);
                    } catch (Exception e) {
                        opsFreeDuringStateWrite.set(false);
                    }
                }
                inner.write(s);
            }

            @Override
            public void flush() throws IOException {
                inner.flush();
            }

            @Override
            public void close() throws IOException {
                inner.close();
            }
        };
        StateStores.bind(state, probe);
        try {
            CrashMtimeScanner.ScanResult scan =
                    new CrashMtimeScanner.ScanResult(Instant.now(), 0, 0, List.of(), Map.of("crash-a.txt", 1L));
            OpsCacheWriter.applyScanResult(ops, state, tmp.resolve("no-rollups.json"), scan, OpsCacheSchema.SOURCE_SCAN);
        } finally {
            StateStores.unbind(state);
        }
        assertTrue(probed.get(), "the crash index should have been written to the state store");
        assertTrue(opsFreeDuringStateWrite.get(),
                "another ops writer was blocked while the crash scan wrote state, so the ops lock was held");
    }
}
