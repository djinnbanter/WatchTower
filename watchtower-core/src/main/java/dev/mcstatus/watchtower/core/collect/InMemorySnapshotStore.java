package dev.mcstatus.watchtower.core.collect;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** In-memory snapshot store for tests and bound adapters. */
public final class InMemorySnapshotStore implements SnapshotStore, dev.mcstatus.watchtower.core.storage.MemoryBacked {

    private final Map<String, String> texts = new HashMap<>();
    private final Map<String, Long> savedAt = new HashMap<>();

    /** Keeps each name's saved time instead of stamping the seed time. */
    public static InMemorySnapshotStore seeded(Map<String, String> texts, Map<String, Long> savedAtMs) {
        InMemorySnapshotStore store = new InMemorySnapshotStore();
        store.texts.putAll(texts);
        store.savedAt.putAll(savedAtMs);
        return store;
    }

    @Override
    public synchronized void write(String name, String text) throws IOException {
        requireKnownName(name);
        texts.put(name, text);
        savedAt.put(name, System.currentTimeMillis());
    }

    @Override
    public synchronized long savedAtMs(String name) throws IOException {
        requireKnownName(name);
        return savedAt.getOrDefault(name, -1L);
    }

    @Override
    public String read(String name) throws IOException {
        requireKnownName(name);
        return texts.get(name);
    }

    @Override
    public void flush() throws IOException {
    }

    @Override
    public void close() throws IOException {
    }

    private static void requireKnownName(String name) {
        if (!"snapshot".equals(name) && !"platform".equals(name)) {
            throw new IllegalArgumentException("unknown snapshot name: " + name);
        }
    }
}
