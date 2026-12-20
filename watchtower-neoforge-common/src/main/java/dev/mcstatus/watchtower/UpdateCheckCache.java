package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import java.nio.file.Path;

public final class UpdateCheckCache {
    public record Answer(JsonObject body, boolean refreshing) {
    }

    @FunctionalInterface
    public interface Checker {
        JsonObject check() throws Exception;
    }

    private static final StaleWhileRefresh<JsonObject> CACHE =
            new StaleWhileRefresh<>("watchtower-update-check", JsonObject::deepCopy);

    private UpdateCheckCache() {
    }

    public static Answer get(String serverDirectory, String version, Checker supplier) throws Exception {
        StaleWhileRefresh.Result<JsonObject> result =
                CACHE.get(key(serverDirectory, version), null, supplier::check);
        return new Answer(result.value(), result.refreshing());
    }

    static void resetForTests() {
        CACHE.reset();
    }

    static JsonObject storedForTests(String serverDirectory, String version) {
        return CACHE.stored(key(serverDirectory, version));
    }

    static boolean checkRunningForTests(String serverDirectory, String version) {
        return CACHE.running(key(serverDirectory, version));
    }

    private static String key(String serverDirectory, String version) {
        return Path.of(serverDirectory).toAbsolutePath().normalize().toString()
                + "\n"
                + version
                + "\n"
                + true;
    }
}
