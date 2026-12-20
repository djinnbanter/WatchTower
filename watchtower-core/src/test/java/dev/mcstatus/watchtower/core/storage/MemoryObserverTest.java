package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * R51 T5e-3 part 2: the live charts follow a move to memory through an observer the handle holds, not through a
 * static hop to the live metrics service.
 */
class MemoryObserverTest {

    @TempDir
    Path dir;

    @AfterEach
    void close() {
        StorageHandles.find(dir).ifPresent(StorageHandle::close);
    }

    private static final class Recorder implements StorageHandle.MemoryObserver {
        final List<Boolean> calls = new ArrayList<>();

        @Override
        public void movedToMemory(boolean copy) {
            calls.add(copy);
        }
    }

    @Test
    void aRebindToMemoryTellsTheObserverToCopy() {
        StorageHandle handle = StorageHandles.of(dir);
        Recorder seen = new Recorder();
        handle.memoryObserver(seen);

        handle.rebindToMemory(new StorageHandle.RebindListener() {
        });

        assertEquals(List.of(true), seen.calls);
    }

    @Test
    void anEmptyMemoryBindTellsTheObserverToo() {
        StorageHandle handle = StorageHandles.of(dir);
        Recorder seen = new Recorder();
        handle.memoryObserver(seen);

        handle.bindEmptyMemory();

        assertEquals(List.of(true), seen.calls);
        assertEquals(StorageHandle.Engine.MEMORY, handle.engine());
    }

    @Test
    void aFailedCopyFallsBackToEmptyAndIsReportedAsTheLiveCharts() {
        StorageHandle handle = StorageHandles.of(dir);
        List<String> failed = new ArrayList<>();
        List<Boolean> calls = new ArrayList<>();
        handle.memoryObserver(copy -> {
            calls.add(copy);
            if (copy) {
                throw new IllegalStateException("copy broke");
            }
        });

        handle.rebindToMemory(new StorageHandle.RebindListener() {
            @Override
            public void copyFailed(String name, Throwable cause) {
                failed.add(name + ":" + cause.getMessage());
            }
        });

        assertEquals(List.of(true, false), calls);
        assertEquals(List.of("live charts:copy broke"), failed);
    }

    @Test
    void theListenerSeesTheCopyOfTheLiveChartsBeforeItHappens() {
        StorageHandle handle = StorageHandles.of(dir);
        List<String> before = new ArrayList<>();
        handle.memoryObserver(copy -> {
        });

        handle.rebindToMemory(new StorageHandle.RebindListener() {
            @Override
            public void beforeCopy(String name) {
                before.add(name);
            }
        });

        assertEquals(List.of("live charts"), before);
    }

    @Test
    void aListenerThatMovesRollupsItselfLeavesTheChartsAlone() {
        StorageHandle handle = StorageHandles.of(dir);
        Recorder seen = new Recorder();
        handle.memoryObserver(seen);

        handle.rebindToMemory(new StorageHandle.RebindListener() {
            @Override
            public boolean movesRollups() {
                return true;
            }
        });

        assertEquals(List.of(), seen.calls);
    }

    @Test
    void theLatestObserverWinsAndNullClearsIt() {
        StorageHandle handle = StorageHandles.of(dir);
        Recorder first = new Recorder();
        Recorder second = new Recorder();
        handle.memoryObserver(first);
        handle.memoryObserver(second);
        handle.rebindToMemory(new StorageHandle.RebindListener() {
        });
        assertEquals(List.of(), first.calls);
        assertEquals(List.of(true), second.calls);

        handle.memoryObserver(null);
        handle.rebindToMemory(new StorageHandle.RebindListener() {
        });
        assertEquals(List.of(true), second.calls);
        assertSame(handle, StorageHandles.of(dir));
    }
}
