package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;

/**
 * New ack records store the time as {@code acked_at} and also as {@code ackedAt}, so a jar from before R42 that
 * is put back after a rollback still sees every review (R42 review M10). The reader prefers {@code acked_at}.
 * Remove the camelCase write and read when the maintainer says the old files are gone.
 */
public final class AckRecords {
    public static final String WRITTEN = "acked_at";
    public static final String LEGACY = "ackedAt";

    private AckRecords() {
    }

    public static void putTime(JsonObject record, String iso) {
        record.addProperty(WRITTEN, iso);
        record.addProperty(LEGACY, iso);
    }

    public static String readTime(JsonObject record) {
        if (record == null) {
            return null;
        }
        String written = text(record, WRITTEN);
        if (written != null) {
            return written;
        }
        return text(record, LEGACY);
    }

    private static String text(JsonObject record, String field) {
        if (!record.has(field) || record.get(field).isJsonNull() || !record.get(field).isJsonPrimitive()) {
            return null;
        }
        String value = record.get(field).getAsString();
        return value == null || value.isBlank() ? null : value;
    }
}
