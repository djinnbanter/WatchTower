package dev.mcstatus.watchtower.core.report;

import java.util.List;

/**
 * Lets tests in other packages reuse the state store adapters of {@link StateStoreContractTest}
 * (json, in-memory, sqlite) without copying how they are built.
 */
public final class StateStoreTestAdapters {

    public record Named(String name, StateStore store) {
        @Override
        public String toString() {
            return name;
        }
    }

    private StateStoreTestAdapters() {
    }

    public static List<Named> all() throws Exception {
        return StateStoreContractTest.adapters()
                .map(a -> new Named(a.name(), a.store()))
                .toList();
    }

    /** Removes the temp folders and closes the sqlite fixtures the adapters opened. */
    public static void cleanUp() throws Exception {
        StateStoreContractTest.deleteTempDirs();
    }
}
