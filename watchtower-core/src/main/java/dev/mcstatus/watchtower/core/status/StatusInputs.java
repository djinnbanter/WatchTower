package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything {@link StatusProjection#of} reads, gathered in one place. Both factories count the same way:
 * <ul>
 *   <li>open issues: {@code issues_live} rows that {@link IssueLifecycle#isOpenStatus} accepts (reviewed rows are not open);</li>
 *   <li>unreviewed crashes: the ops {@code crashes.unreviewed} file count, which the writer builds with
 *       {@link CrashReviewProjection}; with no stored count it is 0 (the live crash scan fills it; the last report
 *       is not read, 21 Nov);</li>
 *   <li>performance: the stored ops {@code scorecard} block, so no rollup file is read here.</li>
 * </ul>
 *
 * @param openIssues            the open {@code issues_live} rows, as stored
 * @param unreviewedCrashes     unreviewed crash files
 * @param unreviewedCrashGroups unreviewed crash groups, or null when not stored
 * @param rollupEmpty           true when the stored performance block holds no rollup minutes
 * @param lowTpsMinutes24h      low-TPS minutes in the last 24 hours
 * @param msptP95h24            MSPT p95 over 24 hours, or null
 */
public record StatusInputs(
        List<JsonObject> openIssues,
        int unreviewedCrashes,
        Integer unreviewedCrashGroups,
        boolean rollupEmpty,
        int lowTpsMinutes24h,
        Double msptP95h24,
        StatusLimits limits,
        Instant now) {

    public StatusInputs {
        openIssues = openIssues == null ? List.of() : List.copyOf(openIssues);
        now = now == null ? Instant.EPOCH : now;
    }

    /** Reads the ops document from the store, then counts as {@link #from}. Call it outside any store lock. */
    public static StatusInputs read(OpsStore ops, JsonObject facts, StatusLimits limits, Clock clock) throws IOException {
        JsonObject doc = ops == null ? null : ops.readDocument();
        return from(doc, facts, limits, clock.instant());
    }

    /** Counts from documents the caller already holds. Either document may be null. */
    public static StatusInputs from(JsonObject opsCache, JsonObject facts, StatusLimits limits, Instant now) {
        List<JsonObject> open = new ArrayList<>();
        if (opsCache != null && opsCache.has(OpsCacheSchema.ISSUES_LIVE)
                && opsCache.get(OpsCacheSchema.ISSUES_LIVE).isJsonArray()) {
            for (JsonElement el : opsCache.getAsJsonArray(OpsCacheSchema.ISSUES_LIVE)) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                if (IssueLifecycle.isOpenStatus(text(row, "status"))) {
                    open.add(row);
                }
            }
        }

        int unreviewed = 0;
        Integer groups = null;
        JsonObject crashes = obj(opsCache, OpsCacheSchema.CRASHES);
        if (crashes != null) {
            JsonElement n = crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED);
            if (n != null && n.isJsonPrimitive() && n.getAsJsonPrimitive().isNumber()) {
                unreviewed = n.getAsInt();
            }
            JsonElement g = crashes.get("unreviewed_groups");
            if (g != null && g.isJsonPrimitive() && g.getAsJsonPrimitive().isNumber()) {
                groups = g.getAsInt();
            }
        }
        JsonObject perf = obj(opsCache, OpsCacheSchema.SCORECARD);
        int lowTps = 0;
        Double mspt = null;
        boolean rollupEmpty = true;
        if (perf != null) {
            if (perf.has("low_tps_minutes_24h") && perf.get("low_tps_minutes_24h").isJsonPrimitive()) {
                lowTps = perf.get("low_tps_minutes_24h").getAsInt();
                rollupEmpty = false;
            }
            if (perf.has("mspt_p95_24h") && perf.get("mspt_p95_24h").isJsonPrimitive()) {
                mspt = perf.get("mspt_p95_24h").getAsDouble();
            }
            // A writer that stores the sample count says so directly; it wins over the key test above.
            Integer s24 = sampleCount(perf, "sample_minutes_24h");
            // low_tps_minutes_7d is stored only when the 7-day window holds samples (the summary of an empty window
            // has no such key), so its presence says "history exists" without a second stored count.
            Integer s7d = perf.has("low_tps_minutes_7d") && perf.get("low_tps_minutes_7d").isJsonPrimitive() ? 1 : null;
            if (s24 != null || s7d != null) {
                rollupEmpty = RollupHistory.isEmpty(s24, s7d);
            } else if (perf.has(OpsCacheSchema.ROLLUPS_PENDING)) {
                // The writer could not read the rollups yet (cold cache) and says so: not "no history".
                rollupEmpty = false;
            }
        }
        return new StatusInputs(open, unreviewed, groups, rollupEmpty, lowTps, mspt, limits, now);
    }

    private static Integer sampleCount(JsonObject perf, String key) {
        return perf.has(key) && perf.get(key).isJsonPrimitive() ? perf.get(key).getAsInt() : null;
    }

    private static JsonObject obj(JsonObject parent, String key) {
        if (parent == null || !parent.has(key) || !parent.get(key).isJsonObject()) {
            return null;
        }
        return parent.getAsJsonObject(key);
    }

    private static String text(JsonObject row, String key) {
        if (row == null || !row.has(key) || row.get(key).isJsonNull() || !row.get(key).isJsonPrimitive()) {
            return "";
        }
        return row.get(key).getAsString();
    }
}
