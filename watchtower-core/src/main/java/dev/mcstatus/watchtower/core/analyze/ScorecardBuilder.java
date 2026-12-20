package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.status.Status;
import dev.mcstatus.watchtower.core.status.StatusInputs;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.status.StatusProjection;
import dev.mcstatus.watchtower.core.util.Json;

import java.nio.file.Path;
import java.time.Instant;

/**
 * Builds trust scorecard from L1 rollups and the ops cache (old reports are not read, 21 Nov).
 */
public final class ScorecardBuilder {

    private ScorecardBuilder() {
    }

    /** The rollup summary, or an empty one when the world's storage has stopped (D34), as for no rollups. */
    private static JsonObject rollupSummary(Path rollupsPath, int hours) {
        try {
            return StorageHandles.rollupSource(rollupsPath).rollupSummary(hours);
        } catch (IllegalStateException stopped) {
            dev.mcstatus.watchtower.core.storage.StorageStoppedState.rethrowUnlessStopped(stopped);
            return new JsonObject();
        }
    }

    public static JsonObject build(
            JsonObject opsCache,
            Path rollupsPath,
            double tpsWarn,
            double msptWarn,
            int lowTpsMinutesThreshold24h
    ) {
        JsonObject out = new JsonObject();
        JsonObject perf24 = rollupSummary(rollupsPath, 24);
        JsonObject perf7d = rollupSummary(rollupsPath, 24 * 7);

        int lowTps24h = perf24.has("low_tps_minutes") ? perf24.get("low_tps_minutes").getAsInt() : 0;
        int lowTps7d = perf7d.has("low_tps_minutes") ? perf7d.get("low_tps_minutes").getAsInt() : 0;
        int savePulse24h = perf24.has("save_pulse_minutes") ? perf24.get("save_pulse_minutes").getAsInt() : 0;
        Double msptP95 = perf24.has("mspt_p95") ? perf24.get("mspt_p95").getAsDouble() : null;
        Double jitterMax = perf24.has("mspt_jitter_max_24h") ? perf24.get("mspt_jitter_max_24h").getAsDouble() : null;

        JsonObject performance = new JsonObject();
        performance.addProperty("low_tps_minutes_24h", lowTps24h);
        performance.addProperty("low_tps_minutes_7d", lowTps7d);
        performance.addProperty("save_pulse_minutes_24h", savePulse24h);
        if (msptP95 != null) {
            performance.addProperty("mspt_p95_24h", msptP95);
        }
        if (jitterMax != null) {
            performance.addProperty("mspt_jitter_max_24h", jitterMax);
        }
        performance.addProperty("subtitle", buildPerformanceSubtitle(lowTps24h, msptP95));
        out.add("performance", performance);

        JsonObject crashes = buildCrashesBlock(opsCache);
        out.add("crashes", crashes);

        boolean rollupEmpty = dev.mcstatus.watchtower.core.status.RollupHistory.isEmpty(
                sampleMinutes(perf24), sampleMinutes(perf7d));
        Status status = StatusProjection.of(new StatusInputs(
                java.util.List.of(),
                unreviewedFrom(crashes),
                null,
                rollupEmpty,
                lowTps24h,
                msptP95,
                new StatusLimits(msptWarn, lowTpsMinutesThreshold24h),
                java.time.Instant.EPOCH));
        out.addProperty("grade", status.grade());
        out.addProperty("grade_word", status.gradeWord());
        JsonArray reasons = new JsonArray();
        for (Status.Reason r : status.reasons()) {
            JsonObject ro = new JsonObject();
            ro.addProperty("code", r.code());
            ro.addProperty("severity", r.severity());
            ro.addProperty("message", r.message());
            ro.addProperty("tab", r.tab());
            reasons.add(ro);
        }
        out.add("grade_reasons", reasons);

        return out;
    }

    private static Integer sampleMinutes(JsonObject summary) {
        return summary.has("sample_minutes") && summary.get("sample_minutes").isJsonPrimitive()
                ? summary.get("sample_minutes").getAsInt() : null;
    }

    private static String buildPerformanceSubtitle(int lowTps24h, Double msptP95) {
        StringBuilder sb = new StringBuilder();
        if (lowTps24h > 0) {
            sb.append(lowTps24h).append(" low-TPS minute").append(lowTps24h == 1 ? "" : "s").append(" (24h)");
        }
        if (msptP95 != null) {
            if (!sb.isEmpty()) {
                sb.append(" · ");
            }
            sb.append("MSPT p95 ").append(Math.round(msptP95)).append("ms");
        }
        return sb.isEmpty() ? "Performance stable (24h)" : sb.toString();
    }

    private static JsonObject buildCrashesBlock(JsonObject opsCache) {
        JsonObject crashes = new JsonObject();
        int unreviewed = 0;
        String latestLabel = "";
        String latestFile = "";
        String latestAt = "";

        if (opsCache != null && opsCache.has(OpsCacheSchema.CRASHES)) {
            JsonObject block = opsCache.getAsJsonObject(OpsCacheSchema.CRASHES);
            if (block.has(OpsCacheSchema.CRASHES_UNREVIEWED)
                    && block.get(OpsCacheSchema.CRASHES_UNREVIEWED).isJsonPrimitive()
                    && block.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsJsonPrimitive().isNumber()) {
                unreviewed = block.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt();
            }
            if (block.has(OpsCacheSchema.CRASHES_LATEST)) {
                JsonObject latest = block.getAsJsonObject(OpsCacheSchema.CRASHES_LATEST);
                latestFile = Json.str(latest, OpsCacheSchema.ENTRY_FILE, "");
                latestLabel = firstNonBlank(
                        Json.str(latest, OpsCacheSchema.ENTRY_DISPLAY_LABEL, ""),
                        Json.str(latest, "display_label", ""),
                        Json.str(latest, "plain_english", ""),
                        Json.str(latest, "summary", ""),
                        Json.str(latest, "exception", ""));
                String latestMtimeIso = mtimeIso(latest);
                if (latestMtimeIso != null) {
                    latestAt = latestMtimeIso;
                } else if (latest.has("time")) {
                    latestAt = latest.get("time").getAsString();
                }
            }
            // Newest unreviewed entry time (latest may be acknowledged)
            String unreviewedAt = newestUnreviewedCrashAt(block);
            if (unreviewedAt != null && !unreviewedAt.isBlank()) {
                crashes.addProperty("latest_unreviewed_at", unreviewedAt);
            }
        }

        crashes.addProperty("unreviewed", unreviewed);
        if (!latestLabel.isBlank()) {
            crashes.addProperty("latest_label", latestLabel);
        }
        if (!latestFile.isBlank()) {
            crashes.addProperty("latest_file", latestFile);
        }
        if (!latestAt.isBlank()) {
            crashes.addProperty("latest_at", latestAt);
        }
        return crashes;
    }

    /** Newest crash entry that is not explicitly acknowledged (mtime → ISO). */
    static String newestUnreviewedCrashAt(JsonObject crashesBlock) {
        if (crashesBlock == null) {
            return null;
        }
        if (crashesBlock.has("latest_unreviewed") && crashesBlock.get("latest_unreviewed").isJsonObject()) {
            JsonObject u = crashesBlock.getAsJsonObject("latest_unreviewed");
            String uMtimeIso = mtimeIso(u);
            if (uMtimeIso != null) {
                return uMtimeIso;
            }
            if (u.has("time")) {
                return u.get("time").getAsString();
            }
        }
        if (!crashesBlock.has(OpsCacheSchema.CRASHES_ENTRIES)
                || !crashesBlock.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
            return null;
        }
        long best = 0;
        String bestIso = null;
        for (var el : crashesBlock.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (row.has("acknowledged") && row.get("acknowledged").getAsBoolean()) {
                continue;
            }
            // Skip rows with no ack flag only when we know some rows are stamped —
            // otherwise treat missing as unreviewed (scan path).
            long mt = mtimeOf(row);
            String iso = null;
            if (mt > 0) {
                iso = CrashMtimeScannerFormat.isoFromEpoch(mt);
            } else if (row.has("time")) {
                iso = row.get("time").getAsString();
                Instant t = dev.mcstatus.watchtower.core.util.TimeParse.parseTime(iso);
                mt = t != null ? t.getEpochSecond() : 0;
            }
            if (mt > best && iso != null) {
                best = mt;
                bestIso = iso;
            }
        }
        return bestIso;
    }

    private static int unreviewedFrom(JsonObject crashes) {
        if (crashes != null && crashes.has(OpsCacheSchema.CRASHES_UNREVIEWED)
                && crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).isJsonPrimitive()
                && crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsJsonPrimitive().isNumber()) {
            return crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt();
        }
        return 0;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    /** Avoid circular dependency with collect package in public API. */
    static final class CrashMtimeScannerFormat {
        private CrashMtimeScannerFormat() {
        }

        static String isoFromEpoch(long epochSec) {
            return dev.mcstatus.watchtower.core.collect.CrashMtimeScanner.formatMtimeIso(epochSec);
        }
    }

    /** The row's mtime as ISO time, or null when it is missing, not a number or not above 0 (a failed stat writes 0). */
    private static String mtimeIso(JsonObject row) {
        long mt = mtimeOf(row);
        return mt > 0 ? CrashMtimeScannerFormat.isoFromEpoch(mt) : null;
    }

    /**
     * The row's mtime in seconds, or 0 when it is missing or not a number. A value above
     * {@link dev.mcstatus.watchtower.core.util.TimeParse#MILLIS_FLOOR} is milliseconds and is divided by 1000,
     * the same rule as the overview meta and the crash route. Never throws.
     */
    private static long mtimeOf(JsonObject row) {
        try {
            long mt = row.has(OpsCacheSchema.ENTRY_MTIME) && !row.get(OpsCacheSchema.ENTRY_MTIME).isJsonNull()
                    ? row.get(OpsCacheSchema.ENTRY_MTIME).getAsLong() : 0L;
            return mt > dev.mcstatus.watchtower.core.util.TimeParse.MILLIS_FLOOR ? mt / 1000L : mt;
        } catch (RuntimeException e) {
            return 0L;
        }
    }
}
