package dev.mcstatus.watchtower;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupDiskFacts;
import dev.mcstatus.watchtower.core.collect.DailyFactsStore;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * B13: once a local day, the first scan after midnight keeps the world, backup and server folder sizes. The sizes are
 * read from what is already measured (the live storage block and the stored backup total); nothing is scanned here.
 */
final class DailyFactsScan {

    private static volatile LocalDate doneFor;
    private static volatile Path doneState;

    private DailyFactsScan() {
    }

    /** Writes today's row when there is none. True when a row was written. A failed write is tried again next scan. */
    static boolean run(Path statePath, ZoneId zone, Instant now, JsonObject live, JsonObject opsCache) throws IOException {
        LocalDate today = now.atZone(zone).toLocalDate();
        if (today.equals(doneFor) && statePath.equals(doneState)) {
            return false;
        }
        Double world = worldGbNow(live);
        if (world == null) {
            return false;
        }
        JsonObject backupsLive = opsCache != null && opsCache.has("backups_live") && opsCache.get("backups_live").isJsonObject()
                ? opsCache.getAsJsonObject("backups_live") : null;
        boolean wrote = DailyFactsStore.recordIfNewDay(statePath, zone, now, world,
                BackupDiskFacts.backupsGb(backupsLive), number(storage(live), "server_dir_gb"));
        // A row that already existed also ends the day's work, so the check stays one comparison.
        doneFor = today;
        doneState = statePath;
        return wrote;
    }

    /** The world size in GB from the live body, or null when it is not measured yet. */
    static Double worldGbNow(JsonObject live) {
        return number(storage(live), "world_gb");
    }

    static void resetForTests() {
        doneFor = null;
        doneState = null;
    }

    private static JsonObject storage(JsonObject live) {
        return live != null && live.has("storage") && live.get("storage").isJsonObject() ? live.getAsJsonObject("storage") : null;
    }

    private static Double number(JsonObject o, String key) {
        if (o == null) {
            return null;
        }
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : null;
    }
}
