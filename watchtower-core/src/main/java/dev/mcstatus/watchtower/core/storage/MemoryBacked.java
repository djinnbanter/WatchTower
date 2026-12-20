package dev.mcstatus.watchtower.core.storage;

/**
 * Marks a store that lives in memory only. A rebind to memory keeps such a store as it is instead of copying it
 * (see {@link StorageHandle#rebindToMemory}). Every {@code InMemory*Store} implements it.
 */
public interface MemoryBacked {
}
