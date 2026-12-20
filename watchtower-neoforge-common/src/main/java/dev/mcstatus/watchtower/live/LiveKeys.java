package dev.mcstatus.watchtower.live;

/**
 * Names of the live-row keys that more than one reader spells out. The core writers of the same keys
 * ({@code JvmHealthCollector}, {@code GcAdvisor}) are in another module and keep their own text.
 */
public final class LiveKeys {
    public static final String HEAP_MB = "heap_mb";
    public static final String PRESSURE_PCT = "pressure_pct";
    public static final String JVM_GC = "jvm_gc";
    public static final String PAUSE_PCT_OF_WALL = "pause_pct_of_wall";

    private LiveKeys() {
    }
}
