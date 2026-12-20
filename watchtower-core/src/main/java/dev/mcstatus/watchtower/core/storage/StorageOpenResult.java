package dev.mcstatus.watchtower.core.storage;

/**
 * Outcome of {@link SqliteEngine#open}. On success {@code engine} is set and {@code reason} and
 * {@code message} and {@code cause} are null. On failure {@code engine} is null. {@code unknownFsType} is non-null
 * only when the disk type got a warning (empty text when the type could not be read); it can be
 * set on success or failure.
 */
public record StorageOpenResult(
        SqliteEngine engine,
        SqliteStartException.Reason reason,
        String message,
        boolean quickCheckRan,
        String unknownFsType,
        Throwable cause,
        long holderPid) {

    /** Without a holder PID ({@link SqliteLockFile#UNKNOWN_PID}). */
    public StorageOpenResult(SqliteEngine engine, SqliteStartException.Reason reason, String message,
            boolean quickCheckRan, String unknownFsType, Throwable cause) {
        this(engine, reason, message, quickCheckRan, unknownFsType, cause, SqliteLockFile.UNKNOWN_PID);
    }

    public boolean isOpen() {
        return engine != null;
    }

    static StorageOpenResult opened(SqliteEngine engine, boolean quickCheckRan, String unknownFsType) {
        return new StorageOpenResult(engine, null, null, quickCheckRan, unknownFsType, null,
                SqliteLockFile.UNKNOWN_PID);
    }

    static StorageOpenResult failed(SqliteStartException.Reason reason, String message, String unknownFsType,
            Throwable cause) {
        return failed(reason, message, unknownFsType, cause, SqliteLockFile.UNKNOWN_PID);
    }

    static StorageOpenResult failed(SqliteStartException.Reason reason, String message, String unknownFsType,
            Throwable cause, long holderPid) {
        return new StorageOpenResult(null, reason, message, false, unknownFsType, cause, holderPid);
    }
}
