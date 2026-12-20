package dev.mcstatus.watchtower.core.storage;

/** A move between the JSON files and the database stopped. {@link #getMessage()} is one plain sentence. */
public final class StorageMoveException extends Exception {

    private static final long serialVersionUID = 1L;

    public StorageMoveException(String reason, Throwable cause) {
        super(reason, cause);
    }
}
