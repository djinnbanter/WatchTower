package dev.mcstatus.watchtower.core.ops;

import java.util.List;

/**
 * Lets tests in other packages reuse the ops store adapters of {@link OpsStoreContractTest}
 * (json, in-memory, sqlite) without copying how they are built.
 */
public final class OpsStoreTestAdapters {

    public record Named(String name, OpsStore store) {
        @Override
        public String toString() {
            return name;
        }
    }

    private OpsStoreTestAdapters() {
    }

    public static List<Named> all() throws Exception {
        return OpsStoreContractTest.adapters()
                .map(a -> new Named(a.name(), a.store()))
                .toList();
    }

    /** Closes the sqlite writers and removes the temp folders the adapters opened. */
    public static void cleanUp() throws Exception {
        OpsStoreContractTest.closeWriters();
        OpsStoreContractTest.deleteTempDirs();
    }
}
