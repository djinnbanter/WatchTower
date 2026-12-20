package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R51 T5e-3 (T5b m2): only the stopped-storage refusal counts as "stopped". */
class StorageStoppedStateTest {

    @Test
    void theClosedHandleRefusalIsStopped() {
        assertTrue(StorageStoppedState.isStopped(new IllegalStateException(SwappableStores.STOPPED_MESSAGE)));
    }

    @Test
    void anyOtherErrorIsNot() {
        assertFalse(StorageStoppedState.isStopped(new IllegalStateException("something else")));
        assertFalse(StorageStoppedState.isStopped(new IllegalStateException()));
        assertFalse(StorageStoppedState.isStopped(new IllegalArgumentException(SwappableStores.STOPPED_MESSAGE)));
        assertFalse(StorageStoppedState.isStopped(null));
    }

    @Test
    void rethrowUnlessStoppedKeepsTheStoppedOneQuietAndRethrowsTheRest() {
        assertDoesNotThrow(() -> StorageStoppedState.rethrowUnlessStopped(
                new IllegalStateException(SwappableStores.STOPPED_MESSAGE)));
        IllegalStateException other = new IllegalStateException("not the stop");
        assertSame(other, assertThrows(IllegalStateException.class,
                () -> StorageStoppedState.rethrowUnlessStopped(other)));
    }
}
