package dev.mcstatus.watchtower.live;

import com.google.gson.JsonObject;

import java.util.List;

/** Small row-building helpers the live snapshot uses; moved out of the service so it keeps headroom (R65 task 19). */
public final class LiveRows {
    private LiveRows() {
    }

    public static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    public static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** Copies the host fields the live row carries from a system-basics reading, skipping missing and null ones. */
    public static void copySystemFields(JsonObject target, JsonObject sys) {
        for (String key : List.of(
                "mem_available_gb", "disk_use_pct", "disk_free_gb", "disk_total_gb", "disk_mount", "disk_available",
                "load_avg", "cpu_count", "load_1m_per_core", "mem_used_gb", "mem_total_gb",
                "cpu_limit_cores", "ram_source", "cpu_source", "java_uptime_sec", "java_xmx_gb")) {
            if (sys.has(key) && !sys.get(key).isJsonNull()) {
                target.add(key, sys.get(key));
            }
        }
    }

    /** Adds the census counts and the cached storage figures, in the order the wire has always had them. */
    public static void addWorldFields(JsonObject o, LiveCensus census, LiveEnvironmentScans environment, long now) {
        long entities = census.entities();
        long chunks = census.chunks();
        if (entities >= 0) {
            o.addProperty("entities", entities);
            o.addProperty("entities_age_sec", Math.max(0, now - census.scannedAt()));
        }
        if (chunks >= 0) {
            o.addProperty("chunks", chunks);
        }

        JsonObject storage = environment.storageCache();
        if (storage.has("world_gb")) {
            o.add("world_gb", storage.get("world_gb"));
        }
        if (storage.has("server_dir_gb")) {
            o.add("server_dir_gb", storage.get("server_dir_gb"));
        }
        if (storage.has("by_dimension")) {
            o.add("by_dimension", storage.getAsJsonArray("by_dimension").deepCopy());
        }
        if (storage.has("by_mods")) {
            o.add("by_mods", storage.getAsJsonArray("by_mods").deepCopy());
        }
        if (storage.has("mods_gb")) {
            o.add("mods_gb", storage.get("mods_gb"));
        }
        if (environment.storageScannedAt() > 0) {
            o.addProperty("storage_age_sec", Math.max(0, now - environment.storageScannedAt()));
        }
    }
}
