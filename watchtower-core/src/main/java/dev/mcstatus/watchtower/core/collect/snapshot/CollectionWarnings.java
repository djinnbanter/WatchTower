package dev.mcstatus.watchtower.core.collect.snapshot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Soft-fail messages from staging collectors.
 */
public final class CollectionWarnings {

    /** Warnings raised where no staging document is at hand (a state file read); the next collection takes them. */
    private static final java.util.concurrent.ConcurrentLinkedQueue<String> PENDING =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final int MAX_PENDING = 20;

    private CollectionWarnings() {
    }

    /** Holds a warning for the next collection. Bounded, and the same text is not held twice. */
    public static void raise(String message) {
        if (message == null || message.isBlank() || PENDING.size() >= MAX_PENDING || PENDING.contains(message)) {
            return;
        }
        PENDING.add(message);
    }

    /** Moves every held warning into {@code staging}. */
    public static void drainInto(JsonObject staging) {
        String m;
        while ((m = PENDING.poll()) != null) {
            add(staging, m);
        }
    }

    public static JsonArray getOrCreate(JsonObject staging) {
        if (staging.has("collection_warnings") && staging.get("collection_warnings").isJsonArray()) {
            return staging.getAsJsonArray("collection_warnings");
        }
        JsonArray arr = new JsonArray();
        staging.add("collection_warnings", arr);
        return arr;
    }

    public static void add(JsonObject staging, String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        getOrCreate(staging).add(message);
    }
}
