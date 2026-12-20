package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R51 T5e-3 part 2: the per-world facts that used to be statics on {@code WatchtowerStorage} (last move, skipped
 * files, availability) live on the handle and go with it.
 */
class StorageFactsTest {

    @TempDir
    Path dir;

    @AfterEach
    void close() {
        StorageHandles.find(dir).ifPresent(StorageHandle::close);
    }

    @Test
    void aHandleOwnsOneFactsObject() {
        StorageHandle handle = StorageHandles.of(dir);
        assertSame(handle.facts(), handle.facts());
        assertSame(handle.facts(), StorageHandles.of(dir).facts());
    }

    @Test
    void withNoEngineTheLastMoveIsTheExportThisSessionMade() {
        StorageFacts facts = StorageHandles.of(dir).facts();
        assertTrue(facts.lastMove().isEmpty());
        StorageFacts.LastMove export = new StorageFacts.LastMove("export", Instant.parse("2026-11-15T10:00:00Z"),
                true, "done");
        facts.lastExport(export);
        assertEquals(export, facts.lastMove().orElseThrow());
        assertEquals(export, facts.lastExport());
        facts.lastExport(null);
        assertTrue(facts.lastMove().isEmpty());
        assertNull(facts.lastExport());
    }

    @Test
    void withNoEngineNothingWasSkipped() {
        assertEquals(List.of(), StorageHandles.of(dir).facts().importSkipped());
    }

    @Test
    void availabilityRunsTheProbeOnceAndKeepsTheAnswer() {
        StorageFacts facts = StorageHandles.of(dir).facts();
        AtomicInteger asked = new AtomicInteger();
        facts.probe(conf -> {
            asked.incrementAndGet();
            return new StorageFacts.Availability(false, "no driver");
        });
        assertEquals("no driver", facts.availability(null).reason());
        assertFalse(facts.availability(null).available());
        assertEquals(1, asked.get());
        facts.clearAvailability();
        facts.availability(null);
        assertEquals(2, asked.get());
    }

    @Test
    void aNewProbeDropsTheOldAnswer() {
        StorageFacts facts = StorageHandles.of(dir).facts();
        facts.probe(conf -> new StorageFacts.Availability(false, "first"));
        assertEquals("first", facts.availability(null).reason());
        facts.probe(conf -> new StorageFacts.Availability(true, null));
        assertTrue(facts.availability(null).available());
    }

    @Test
    void theProbeGetsTheConfTheCallerParsed() {
        StorageFacts facts = StorageHandles.of(dir).facts();
        WatchtowerConf conf = WatchtowerConf.parse("STORAGE_ENGINE=sqlite\n");
        java.util.concurrent.atomic.AtomicReference<WatchtowerConf> seen = new java.util.concurrent.atomic.AtomicReference<>();
        facts.probe(given -> {
            seen.set(given);
            return new StorageFacts.Availability(true, null);
        });
        facts.availability(conf);
        assertSame(conf, seen.get());
    }

    @Test
    void withNoProbeTheAnswerIsPlainAndNotAvailable() {
        StorageFacts.Availability a = StorageHandles.of(dir).facts().availability(null);
        assertFalse(a.available());
        assertEquals("WatchTower could not check whether the database can run here.", a.reason());
    }

    @Test
    void pendingReadsTheConfKeyIgnoringCaseAndSpaces() {
        assertTrue(StoragePending.isPending(Map.of("STORAGE_IMPORT", " Pending "), ConfKeys.STORAGE_IMPORT));
        assertFalse(StoragePending.isPending(Map.of("STORAGE_IMPORT", "done"), ConfKeys.STORAGE_IMPORT));
        assertFalse(StoragePending.isPending(Map.of(), ConfKeys.STORAGE_IMPORT));
        assertNull(StoragePending.of(null));
        assertEquals("import", StoragePending.of(WatchtowerConf.parse("STORAGE_IMPORT=pending\n")));
        assertEquals("export", StoragePending.of(WatchtowerConf.parse("STORAGE_EXPORT=pending\n")));
        assertNull(StoragePending.of(WatchtowerConf.parse("STORAGE_EXPORT=done\n")));
    }

    @Test
    void theJavaFeatureCanBeOverriddenAndPutBack() {
        int real = Runtime.version().feature();
        try {
            JavaFeature.override(() -> 21);
            assertEquals(21, JavaFeature.current());
        } finally {
            JavaFeature.reset();
        }
        assertEquals(real, JavaFeature.current());
    }

    /**
     * R51 T5e-3 part 2 fix: a closed handle is kept as a tombstone so late callers get the stopped refusal. It must not
     * keep what the open handed its probe (the SQLite driver bytes in the tests, 13 MB each), or a long run of worlds
     * fills the heap.
     */
    @Test
    void aClosedHandleLetsGoOfWhatItsProbeCaptured() throws Exception {
        StorageHandle handle = StorageHandles.of(dir);
        java.lang.ref.WeakReference<byte[]> seen = arm(handle);
        handle.close();
        for (int i = 0; i < 20 && seen.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(seen.get(), "the closed handle still holds the probe");
        assertTrue(StorageHandles.find(dir).isEmpty() || StorageHandles.find(dir).get() != handle);
    }

    /** A closed tombstone also lets go of the engine and the memory observer it was handed. */
    @Test
    void aClosedHandleLetsGoOfItsEngineAndObserver() throws Exception {
        StorageHandle handle = StorageHandles.of(dir);
        java.lang.ref.WeakReference<byte[]> seen = armObserver(handle);
        handle.close();
        for (int i = 0; i < 20 && seen.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(seen.get(), "the closed handle still holds the memory observer");
        assertNull(handle.sqliteEngine());
    }

    private static java.lang.ref.WeakReference<byte[]> armObserver(StorageHandle handle) {
        byte[] heavy = new byte[1024];
        handle.memoryObserver(copy -> heavy[0] = 1);
        return new java.lang.ref.WeakReference<>(heavy);
    }

    private static java.lang.ref.WeakReference<byte[]> arm(StorageHandle handle) {
        byte[] heavy = new byte[1024];
        handle.facts().probe(conf -> {
            heavy[0] = 1;
            return null;
        });
        return new java.lang.ref.WeakReference<>(heavy);
    }
}
