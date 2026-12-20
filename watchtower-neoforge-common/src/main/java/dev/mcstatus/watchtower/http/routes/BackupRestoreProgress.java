package dev.mcstatus.watchtower.http.routes;

import java.util.function.IntConsumer;
import java.util.function.LongSupplier;

/**
 * Passes a test restore's progress on to the state file at most once a second. The extract loop reports far more
 * often than that, and each report is a state write. The first report always goes through.
 */
public final class BackupRestoreProgress {

    static final long MIN_GAP_MS = 1_000;

    private final LongSupplier clockMs;
    private final IntConsumer stateWriter;
    private long lastWriteMs;
    private boolean wrote;

    public BackupRestoreProgress(LongSupplier clockMs, IntConsumer stateWriter) {
        this.clockMs = clockMs;
        this.stateWriter = stateWriter;
    }

    public synchronized void update(int pct) {
        long now = clockMs.getAsLong();
        if (wrote && now - lastWriteMs < MIN_GAP_MS) {
            return;
        }
        wrote = true;
        lastWriteMs = now;
        stateWriter.accept(pct);
    }
}
