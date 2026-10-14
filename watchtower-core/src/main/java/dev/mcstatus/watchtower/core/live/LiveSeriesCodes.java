package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonObject;

import java.util.List;
import java.util.Optional;

/**
 * Fixed numeric codes for the live series, in the order {@link LiveHistoryStore} writes them.
 * The codes are part of the on-disk format: never renumber, only append.
 */
public final class LiveSeriesCodes {

    /** Series names; the code of a name is its index plus one. */
    public static final List<String> NAMES = List.of(
            "mspt", "tps", "host_cpu", "cpu_cores", "players", "heap_mb", "gc_pause_pct",
            "mem_available_gb", "mem_used_gb", "mem_total_gb", "disk_use_pct",
            "net_rx_mbps", "net_tx_mbps", "disk_read_mb_s", "disk_write_mb_s",
            "thermal_package", "thermal_ambient");

    private LiveSeriesCodes() {
    }

    /** Code (1 to 17) for a series name. */
    public static int code(String name) {
        int idx = NAMES.indexOf(name);
        if (idx < 0) {
            throw new IllegalArgumentException("Unknown live series: " + name);
        }
        return idx + 1;
    }

    /** Name for a code, or empty when the code is not known. */
    public static Optional<String> name(int code) {
        if (code < 1 || code > NAMES.size()) {
            return Optional.empty();
        }
        return Optional.of(NAMES.get(code - 1));
    }

    /** {@code {"1":"mspt", ... ,"17":"thermal_ambient"}} */
    public static JsonObject seriesMapJson() {
        JsonObject map = new JsonObject();
        for (int i = 0; i < NAMES.size(); i++) {
            map.addProperty(Integer.toString(i + 1), NAMES.get(i));
        }
        return map;
    }
}
