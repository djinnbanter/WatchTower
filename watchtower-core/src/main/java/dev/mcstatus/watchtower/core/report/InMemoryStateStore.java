package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;

/**
 * Holds one state document in memory. What it keeps after a write is exactly what {@link JsonStateStore} would read
 * back from its file. For tests and for degraded mode.
 */
public final class InMemoryStateStore implements StateStore, dev.mcstatus.watchtower.core.storage.MemoryBacked {

    /** Only ever replaced by {@link #write}, never edited after it is published, so reads need no lock. */
    private volatile JsonObject document = new JsonObject();

    public InMemoryStateStore() {
    }

    /** A store that already holds a deep copy of {@code state}, key order kept. */
    public static InMemoryStateStore seeded(JsonObject state) {
        InMemoryStateStore store = new InMemoryStateStore();
        store.document = JsonParser.parseString(state.toString()).getAsJsonObject();
        return store;
    }

    @Override
    public JsonObject read() throws IOException {
        return document.deepCopy();
    }

    @Override
    public synchronized void write(JsonObject state) throws IOException {
        document = JsonParser.parseString(state.toString()).getAsJsonObject().deepCopy();
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }
}
