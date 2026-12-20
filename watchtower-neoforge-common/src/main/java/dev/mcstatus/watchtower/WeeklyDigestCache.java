package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;

public final class WeeklyDigestCache {
    public record Answer(JsonObject digest, boolean refreshing) {
    }

    @FunctionalInterface
    public interface Builder {
        JsonObject build() throws Exception;
    }

    private static final StaleWhileRefresh<JsonObject> CACHE =
            new StaleWhileRefresh<>("watchtower-weekly-digest", JsonObject::deepCopy);

    private WeeklyDigestCache() {
    }

    /** A builder that returns null (no digest yet) is not stored. */
    public static Answer get(String serverDirectory, Builder supplier) throws Exception {
        StaleWhileRefresh.Result<JsonObject> result =
                CACHE.get(StaleWhileRefresh.key(serverDirectory), null, supplier::build);
        return new Answer(result.value(), result.refreshing());
    }

    /** Build on this request and store it. */
    public static JsonObject generateNow(String serverDirectory, Builder supplier) throws Exception {
        return CACHE.scanNow(StaleWhileRefresh.key(serverDirectory), null, supplier::build);
    }

    public static Answer generateAnswer(String serverDirectory, Builder supplier) throws Exception {
        return new Answer(generateNow(serverDirectory, supplier), false);
    }

    static void resetForTests() {
        CACHE.reset();
    }

    static JsonObject storedForTests(String serverDirectory) {
        return CACHE.stored(StaleWhileRefresh.key(serverDirectory));
    }

    static boolean buildRunningForTests(String serverDirectory) {
        return CACHE.running(StaleWhileRefresh.key(serverDirectory));
    }
}
