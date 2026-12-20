package dev.mcstatus.watchtower.core.storage;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/** Memory-only record of why the SQLite engine is degraded. Never written to disk. */
public final class StorageHealth {

    public enum Cause { DAMAGED, STOPPED_SAVING }

    public record Snapshot(Cause cause, Instant since, String detail) {}

    private final AtomicReference<Snapshot> state = new AtomicReference<>();

    /** Returns true only for the first call; later calls keep the original cause. */
    public boolean enter(Cause cause, String detail, Instant now) {
        return state.compareAndSet(null, new Snapshot(cause, now, detail));
    }

    public Optional<Snapshot> current() {
        return Optional.ofNullable(state.get());
    }

    /** A cause for a log line or a stopped-save detail: simple class name and message, cut to 200 characters. */
    public static String describe(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        String message = t.getMessage();
        String text = message == null || message.isBlank()
                ? t.getClass().getSimpleName()
                : t.getClass().getSimpleName() + ": " + message;
        return text.length() > 200 ? text.substring(0, 200) : text;
    }

    void resetCounters() {
        state.set(null);
    }
}
