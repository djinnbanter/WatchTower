package dev.mcstatus.watchtower.core.fs;

/**
 * How hard {@link SafeFiles} pushes a write to disk. {@link #SYNC} is the default: the temp file is fsynced before
 * the move and the parent folder after it. Use it for state, config, logins, the key, the audit log and the ops
 * cache. {@link #NO_SYNC} keeps the temp-and-move (a reader never sees half a file) but skips the fsync; use it
 * only for caches WatchTower can rebuild.
 */
public enum Durability {
    SYNC,
    NO_SYNC
}
