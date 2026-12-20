package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/** Persists state through {@link StateFile}. */
public final class JsonStateStore implements StateStore {

    private final Path statePath;

    public JsonStateStore(Path statePath) {
        this.statePath = Objects.requireNonNull(statePath, "statePath");
    }

    @Override
    public JsonObject read() throws IOException {
        return StateFile.load(statePath).deepCopy();
    }

    @Override
    public void write(JsonObject state) throws IOException {
        StateFile.write(statePath, state);
    }

    /**
     * Writes the document while the caller already holds the cross-process lock for this file (see
     * {@link StateManager#batch}): the lock is not reentrant, so {@link #write} cannot be used there.
     */
    public void writeWhileLocked(JsonObject state) throws IOException {
        StateFile.writeUnlocked(statePath, state);
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }
}
