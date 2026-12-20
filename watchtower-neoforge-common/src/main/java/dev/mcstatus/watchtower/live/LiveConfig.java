package dev.mcstatus.watchtower.live;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Reads a runtime setting, falling back when the runtime is not up yet. */
public final class LiveConfig {
    private LiveConfig() {
    }

    public static int configInt(int fallback, Supplier<Integer> supplier) {
        try {
            return supplier.get();
        } catch (IllegalStateException e) {
            return fallback;
        }
    }

    public static boolean configBool(boolean fallback, BooleanSupplier value) {
        try {
            return value.getAsBoolean();
        } catch (Exception e) {
            return fallback;
        }
    }
}
