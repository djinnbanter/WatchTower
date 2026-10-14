package dev.mcstatus.watchtower.core.storage;

/** The SQLite engine could not start. {@link #getMessage()} is the short reason used in the log line. */
public final class SqliteStartException extends Exception {

    public enum Reason {
        LIBRARY_MISSING,
        LIBRARY_BAD,
        NETWORK_FS,
        LOCK_HELD,
        NEWER_DATABASE,
        UNKNOWN_DATABASE,
        PRAGMA_MISMATCH,
        WAL_NOT_ENABLED,
        INTEGRITY_FAILED,
        OTHER
    }

    private static final long serialVersionUID = 1L;

    private final Reason reason;

    public SqliteStartException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
