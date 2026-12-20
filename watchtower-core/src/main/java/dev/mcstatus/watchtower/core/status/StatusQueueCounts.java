package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Lays the counts of the issue queue over a status block, so the rail, status and Overview "Needs you" count the same
 * rows. The queue is the in_queue rows of issues_list: ledger rows, startup rows, lag peek rows, the stale-log row and
 * the one crash pointer card. The crash card counts toward needs_you_count and not toward the badge or open count.
 */
public final class StatusQueueCounts {

    private static final String CRASH_KEY = "crash:unreviewed";

    private StatusQueueCounts() {
    }

    /** A copy of the status with queue counts; the status unchanged when there is no list. */
    public static JsonObject overlay(JsonObject status, JsonArray issuesList) {
        return overlay(status, issuesList, java.util.Set.of());
    }

    /** As above; a row the owner marked reviewed (acked) leaves the count unless a ledger row holds it open. */
    public static JsonObject overlay(JsonObject status, JsonArray issuesList, java.util.Set<String> acked) {
        if (status == null || issuesList == null) {
            return status;
        }
        int rows = 0;
        int needs = 0;
        for (JsonElement el : issuesList) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject r = el.getAsJsonObject();
            if (!r.has("in_queue") || !r.get("in_queue").isJsonPrimitive() || !r.get("in_queue").getAsBoolean()) {
                continue;
            }
            boolean ledger = r.has("ledger") && r.get("ledger").isJsonPrimitive() && r.get("ledger").getAsBoolean();
            if (!ledger && r.has("key") && acked.contains(r.get("key").getAsString())) {
                continue;
            }
            boolean isCrash = r.has("key") && CRASH_KEY.equals(r.get("key").getAsString());
            String sev = r.has("severity") && !r.get("severity").isJsonNull()
                    ? r.get("severity").getAsString().toLowerCase(java.util.Locale.ROOT) : "";
            if (!isCrash) {
                rows++;
            }
            if ("critical".equals(sev) || "warning".equals(sev)) {
                needs++;
            }
        }
        JsonObject out = status.deepCopy();
        out.addProperty("open_issue_count", rows);
        out.addProperty("needs_you_count", needs);
        out.addProperty("issues_badge_count", rows);
        return out;
    }
}
