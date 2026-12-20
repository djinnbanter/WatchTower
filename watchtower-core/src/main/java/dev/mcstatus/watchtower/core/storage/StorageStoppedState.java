package dev.mcstatus.watchtower.core.storage;

/** Tells the "storage has stopped" refusal apart from any other {@link IllegalStateException}. */
public final class StorageStoppedState {

    private StorageStoppedState() {
    }

    /** True only for the refusal a closed handle gives: an ISE whose message is the stopped sentence. */
    public static boolean isStopped(Throwable t) {
        return t instanceof IllegalStateException && SwappableStores.STOPPED_MESSAGE.equals(t.getMessage());
    }

    /** Rethrows {@code e} unless it is the stopped refusal. Use in a catch that degrades a stopped world. */
    public static void rethrowUnlessStopped(IllegalStateException e) {
        if (!isStopped(e)) {
            throw e;
        }
    }
}
