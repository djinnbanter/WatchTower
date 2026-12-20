package dev.mcstatus.watchtower.core.storage;

/** The SQLite engine could not start. {@link #getMessage()} is the short reason used in the log line. */
public final class SqliteStartException extends Exception {

    public enum Reason {
        LIBRARY_MISSING,
        LIBRARY_BAD,
        NETWORK_FS,
        LOCK_HELD,
        /** The lock file could not be opened and no other process holds it (permissions, disk space). */
        LOCK_FILE_ERROR,
        NEWER_DATABASE,
        UNKNOWN_DATABASE,
        /** A -wal or -shm file sits beside a missing watchtower.db; a fresh database would adopt it. */
        ORPHAN_WAL,
        PRAGMA_MISMATCH,
        WAL_NOT_ENABLED,
        INTEGRITY_FAILED,
        CHECK_COULD_NOT_RUN,
        /** The pre-migrate backup could not be written or moved into place (D17). Nothing was migrated. */
        BACKUP_FAILED,
        /** Free space is under twice the database size, so no pre-migrate backup was made and nothing was migrated. */
        NO_SPACE_FOR_BACKUP,
        /** A migration step threw. The step rolled back; the original file and the backup both stay. */
        MIGRATION_FAILED,
        OTHER
    }

    private static final long serialVersionUID = 1L;

    private final Reason reason;

    private final long holderPid;

    public SqliteStartException(Reason reason, String message, Throwable cause) {
        this(reason, message, cause, SqliteLockFile.UNKNOWN_PID);
    }

    /** {@code holderPid} is the process that holds the lock for {@link Reason#LOCK_HELD}; -1 when unknown. */
    public SqliteStartException(Reason reason, String message, Throwable cause, long holderPid) {
        super(message, cause);
        this.reason = reason;
        this.holderPid = holderPid;
    }

    public long holderPid() {
        return holderPid;
    }

    public Reason reason() {
        return reason;
    }
}
