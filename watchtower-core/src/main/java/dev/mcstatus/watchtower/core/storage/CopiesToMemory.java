package dev.mcstatus.watchtower.core.storage;

/**
 * A store that can hand {@link StorageHandle#rebindToMemory} an in-memory copy of what it holds. Nothing is
 * written. The SQLite record stores implement it, so the handle copies them without naming either engine (the
 * no-hybrid rule: only import and export read both engines).
 */
public interface CopiesToMemory {

    /** A memory store seeded with what reads return now. */
    MemoryBacked toMemory();
}
