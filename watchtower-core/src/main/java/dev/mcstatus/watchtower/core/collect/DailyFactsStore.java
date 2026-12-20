package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * One row per local day with the world, backup and server folder sizes in GB, kept in the {@code daily_facts} state
 * section so it follows whichever storage engine is on. Written once a day, by the first scan after local midnight,
 * and kept 90 days. The digest reads it for world growth per day and the backup tile for backup growth per day. It
 * feeds no grade and no issue.
 */
public final class DailyFactsStore {

    public static final String SECTION = "daily_facts";
    public static final int RETENTION_DAYS = 90;

    private DailyFactsStore() {
    }

    /**
     * Adds today's row (today in {@code zone}) unless the section already has one. A reading with no world size is
     * skipped, so the next scan tries again instead of keeping an empty day. Returns true when a row was written.
     */
    public static boolean recordIfNewDay(Path statePath, ZoneId zone, java.time.Instant now,
                                         Double worldGb, Double backupsGb, Double serverDirGb) throws IOException {
        if (worldGb == null || worldGb.isNaN() || worldGb.isInfinite()) {
            return false;
        }
        LocalDate today = now.atZone(zone).toLocalDate();
        boolean[] wrote = {false};
        StateManager.batch(statePath, edit -> wrote[0] = apply(edit.document(), today, worldGb, backupsGb, serverDirGb));
        return wrote[0];
    }

    /** The edit itself, on a state document. Running it twice for the same day changes nothing the second time. */
    static boolean apply(JsonObject doc, LocalDate today, double worldGb, Double backupsGb, Double serverDirGb) {
        JsonObject section = doc.has(SECTION) && doc.get(SECTION).isJsonObject()
                ? doc.getAsJsonObject(SECTION).deepCopy() : new JsonObject();
        List<JsonObject> rows = rows(section);
        String id = today.toString();
        for (JsonObject r : rows) {
            if (id.equals(text(r, "date"))) {
                return false;
            }
        }
        JsonObject row = new JsonObject();
        row.addProperty("date", id);
        row.addProperty("world_gb", round2(worldGb));
        if (usable(backupsGb)) {
            row.addProperty("backups_gb", round2(backupsGb));
        }
        if (usable(serverDirGb)) {
            row.addProperty("server_dir_gb", round2(serverDirGb));
        }
        rows.add(row);
        LocalDate keepFrom = today.minusDays(RETENTION_DAYS);
        List<JsonObject> kept = new ArrayList<>();
        for (JsonObject r : rows) {
            LocalDate d = date(text(r, "date"));
            if (d != null && !d.isBefore(keepFrom)) {
                kept.add(r);
            }
        }
        doc.add(SECTION, sectionOf(kept));
        return true;
    }

    /** A section document for these rows (used by the store and by tests). */
    public static JsonObject sectionOf(List<JsonObject> rows) {
        JsonObject out = new JsonObject();
        out.addProperty("v", 1);
        JsonArray arr = new JsonArray();
        for (JsonObject r : rows) {
            arr.add(r);
        }
        out.add("days", arr);
        return out;
    }

    /** The rows of a stored section, oldest first. Empty for a missing or damaged section. */
    public static List<JsonObject> rows(JsonObject section) {
        List<JsonObject> out = new ArrayList<>();
        if (section == null || !section.has("days") || !section.get("days").isJsonArray()) {
            return out;
        }
        for (JsonElement el : section.getAsJsonArray("days")) {
            if (el.isJsonObject() && date(text(el.getAsJsonObject(), "date")) != null) {
                out.add(el.getAsJsonObject());
            }
        }
        out.sort(Comparator.comparing(r -> text(r, "date")));
        return out;
    }

    /**
     * World growth for {@code date} in GB. For a past day it is the next day's reading minus this day's, and only when
     * both rows exist. For today ({@code todayId}) it is {@code currentWorldGb} minus today's reading. Otherwise null.
     */
    public static Double worldGrowth(List<JsonObject> rows, String date, Double currentWorldGb, String todayId) {
        LocalDate d = date(date);
        if (d == null) {
            return null;
        }
        Double start = number(find(rows, date), "world_gb");
        if (start == null) {
            return null;
        }
        if (date.equals(todayId)) {
            return usable(currentWorldGb) ? round2(currentWorldGb - start) : null;
        }
        Double next = number(find(rows, d.plusDays(1).toString()), "world_gb");
        return next == null ? null : round2(next - start);
    }

    /**
     * Backup size growth in GB per day: the last two rows that carry a backup size, newest minus older, divided by the
     * days between them. Null with fewer than two such rows. A negative number means the backups got smaller.
     */
    public static Double backupGrowthPerDay(JsonObject section) {
        List<JsonObject> withBackups = new ArrayList<>();
        for (JsonObject r : rows(section)) {
            if (number(r, "backups_gb") != null) {
                withBackups.add(r);
            }
        }
        if (withBackups.size() < 2) {
            return null;
        }
        JsonObject a = withBackups.get(withBackups.size() - 2);
        JsonObject b = withBackups.get(withBackups.size() - 1);
        long days = java.time.temporal.ChronoUnit.DAYS.between(date(text(a, "date")), date(text(b, "date")));
        if (days < 1) {
            return null;
        }
        return round2((number(b, "backups_gb") - number(a, "backups_gb")) / days);
    }

    /** Adds {@code backups_live.growth_gb_per_day} to an ops-cache body when it has a backups block and growth is known. */
    public static void applyBackupGrowth(JsonObject opsCacheBody, JsonObject section) {
        if (opsCacheBody == null || !opsCacheBody.has("backups_live") || !opsCacheBody.get("backups_live").isJsonObject()) {
            return;
        }
        Double growth = backupGrowthPerDay(section);
        if (growth != null) {
            opsCacheBody.getAsJsonObject("backups_live").addProperty("growth_gb_per_day", growth);
        }
    }

    private static JsonObject find(List<JsonObject> rows, String date) {
        for (JsonObject r : rows) {
            if (date.equals(text(r, "date"))) {
                return r;
            }
        }
        return null;
    }

    private static boolean usable(Double v) {
        return v != null && !v.isNaN() && !v.isInfinite();
    }

    private static Double number(JsonObject o, String key) {
        if (o == null) {
            return null;
        }
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : null;
    }

    private static String text(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static LocalDate date(String s) {
        if (s == null) {
            return null;
        }
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
