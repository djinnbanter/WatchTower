package dev.mcstatus.watchtower.core.storage;

import java.util.Optional;

/**
 * One in-memory message about a storage move or open that did not go as asked. Boot sets it, the Issues
 * evaluation turns it into a row, and the next boot starts without it.
 */
public final class StorageNotices {

    private static volatile String current;

    private StorageNotices() {
    }

    public static void set(String message) {
        current = message;
    }

    public static void clear() {
        current = null;
    }

    public static Optional<String> current() {
        String c = current;
        return c == null || c.isBlank() ? Optional.empty() : Optional.of(c);
    }
}
