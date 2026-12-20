package dev.mcstatus.watchtower.core.analyze;

import java.util.Locale;
import com.google.gson.JsonObject;

import java.time.Instant;

/**
 * Detects significant disk usage jumps vs the stored disk baseline.
 */
public final class DiskJumpEvaluator {

    private DiskJumpEvaluator() {
    }

    public static JsonObject evaluate(
            JsonObject currentSystem,
            JsonObject baseline,
            double jumpPctThreshold,
            double jumpGbThreshold
    ) {
        return evaluate(currentSystem, baseline, jumpPctThreshold, jumpGbThreshold, Instant.now());
    }

    public static JsonObject evaluate(
            JsonObject currentSystem,
            JsonObject baseline,
            double jumpPctThreshold,
            double jumpGbThreshold,
            Instant now
    ) {
        JsonObject out = new JsonObject();
        out.addProperty("active", false);
        if (baseline == null || baseline.isEmpty() || currentSystem == null) {
            return out;
        }
        if (isStale(baseline, now)) {
            return out;
        }
        Double curPct = jsonDouble(currentSystem, "disk_use_pct");
        Double curFree = jsonDouble(currentSystem, "disk_free_gb");
        Double basePct = jsonDouble(baseline, "disk_use_pct");
        Double baseFree = jsonDouble(baseline, "disk_free_gb");
        if (curPct == null || basePct == null) {
            return out;
        }
        double pctDelta = curPct - basePct;
        double freeDelta = (curFree != null && baseFree != null) ? baseFree - curFree : 0;
        boolean pctJump = pctDelta >= jumpPctThreshold;
        boolean freeJump = jumpGbThreshold > 0 && freeDelta >= jumpGbThreshold;
        if (!pctJump && !freeJump) {
            out.addProperty("disk_use_pct", curPct);
            out.addProperty("baseline_disk_use_pct", basePct);
            out.addProperty("delta_pct", Math.round(pctDelta * 10.0) / 10.0);
            return out;
        }
        out.addProperty("active", true);
        out.addProperty("disk_use_pct", curPct);
        out.addProperty("baseline_disk_use_pct", basePct);
        out.addProperty("delta_pct", Math.round(pctDelta * 10.0) / 10.0);
        if (curFree != null) {
            out.addProperty("disk_free_gb", curFree);
        }
        if (baseFree != null) {
            out.addProperty("baseline_disk_free_gb", baseFree);
        }
        if (freeDelta > 0) {
            out.addProperty("delta_free_gb", Math.round(freeDelta * 10.0) / 10.0);
        }
        StringBuilder msg = new StringBuilder("Disk use rose ");
        msg.append(String.format(Locale.ROOT, "%.1f", pctDelta)).append("% since last check");
        if (freeDelta > 0) {
            msg.append(" (").append(String.format(Locale.ROOT, "%.1f", freeDelta)).append(" GB less free)");
        }
        out.addProperty("message", msg.toString());
        return out;
    }

    /** A baseline older than this means the server was off; it is not compared. */
    public static final long STALE_BASELINE_SECONDS = 7L * 86400L;

    private static boolean isStale(JsonObject baseline, Instant now) {
        if (!baseline.has("sampled_at") || baseline.get("sampled_at").isJsonNull()) {
            return false;
        }
        long sampled;
        try {
            sampled = baseline.get("sampled_at").getAsLong();
        } catch (RuntimeException e) {
            // A hand-edited or damaged value: treat the baseline as stale so the next report replaces it.
            return true;
        }
        return now.getEpochSecond() - sampled > STALE_BASELINE_SECONDS;
    }

    public static JsonObject baselineFromSystem(JsonObject system) {
        return baselineFromSystem(system, null);
    }

    public static JsonObject baselineFromSystem(JsonObject system, Instant sampledAt) {
        if (system == null) {
            return new JsonObject();
        }
        JsonObject baseline = new JsonObject();
        if (sampledAt != null) {
            baseline.addProperty("sampled_at", sampledAt.getEpochSecond());
        }
        if (system.has("disk_use_pct")) {
            baseline.add("disk_use_pct", system.get("disk_use_pct"));
        }
        if (system.has("disk_free_gb")) {
            baseline.add("disk_free_gb", system.get("disk_free_gb"));
        }
        if (system.has("disk_total_gb")) {
            baseline.add("disk_total_gb", system.get("disk_total_gb"));
        }
        return baseline;
    }

    private static Double jsonDouble(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        return o.get(key).getAsDouble();
    }
}
