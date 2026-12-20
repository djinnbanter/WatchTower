package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.live.MetricsStores;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.nio.file.Path;

/**
 * Overview's grade rule exactly as {@code ScorecardBuilder.computeGrade} had it before R46 replaced it with
 * {@link StatusProjection#of}, frozen here with its English words. It is the fixed point the new rule is held to,
 * so the comparison cannot pass by the two sides being the same code. Do not "fix" it: if the shipped rule is meant
 * to change, change this copy in the same commit and say why. 21 Nov: the last report's health word left the rule
 * (maintainer: old reports are not used), so this copy no longer reads it either.
 *
 * <p>The crashes block still comes from the live builder, which this sprint did not touch.
 */
final class FrozenOverviewRule {

    private FrozenOverviewRule() {
    }

    /** {@code grade}, {@code grade_word} and {@code grade_reasons}, as the scorecard carried them. */
    static JsonObject grade(JsonObject facts, JsonObject opsCache, Path rollupsPath, double tpsWarn, double msptWarn,
                            int lowTpsThreshold) {
        JsonObject perf24 = MetricsStores.rollupsAt(rollupsPath).rollupSummary(24);
        int lowTps24h = perf24.has("low_tps_minutes") ? perf24.get("low_tps_minutes").getAsInt() : 0;
        Double msptP95 = perf24.has("mspt_p95") ? perf24.get("mspt_p95").getAsDouble() : null;
        JsonObject crashes = ScorecardBuilder.build(opsCache, rollupsPath, tpsWarn, msptWarn, lowTpsThreshold)
                .getAsJsonObject("crashes");
        boolean rollupEmpty = !perf24.has("sample_minutes") || perf24.get("sample_minutes").getAsInt() == 0;

        JsonArray reasons = new JsonArray();
        String grade = compute(facts, lowTps24h, lowTpsThreshold, msptWarn, msptP95, crashes, rollupEmpty, reasons);
        JsonObject out = new JsonObject();
        out.addProperty("grade", grade);
        out.addProperty("grade_word", switch (grade) {
            case "critical" -> "Critical";
            case "degraded" -> "Degraded";
            default -> "Healthy";
        });
        out.add("grade_reasons", reasons);
        return out;
    }

    private static String compute(JsonObject facts, int lowTps24h, int lowTpsThreshold, double msptWarn, Double msptP95,
                                  JsonObject crashes, boolean rollupEmpty, JsonArray reasons) {
        int unreviewed = 0;
        if (crashes != null && crashes.has(OpsCacheSchema.CRASHES_UNREVIEWED)
                && crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).isJsonPrimitive()
                && crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsJsonPrimitive().isNumber()) {
            unreviewed = crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED).getAsInt();
        }
        if (unreviewed > 0) {
            JsonObject r = new JsonObject();
            r.addProperty("code", "unreviewed_crashes");
            r.addProperty("severity", "critical");
            r.addProperty("message", unreviewed + " unreviewed crash report" + (unreviewed == 1 ? "" : "s"));
            r.addProperty("tab", "crashes");
            reasons.add(r);
            return "critical";
        }

        if (rollupEmpty) {
            // G5-3 (maintainer ruling, 14 Nov): the empty rollup now says why the grade is degraded.
            JsonObject r = new JsonObject();
            r.addProperty("code", "no_rollup_history");
            r.addProperty("severity", "warning");
            r.addProperty("message", "No performance history yet. The grade settles after the server has run for a while.");
            r.addProperty("tab", "insights");
            reasons.add(r);
            return "degraded";
        }

        boolean lowTps = lowTps24h >= lowTpsThreshold;
        boolean msptHigh = msptP95 != null && msptP95 > msptWarn;
        if (lowTps) {
            JsonObject r = new JsonObject();
            r.addProperty("code", "low_tps_24h");
            r.addProperty("severity", "warning");
            r.addProperty("message", lowTps24h + " low-TPS minute" + (lowTps24h == 1 ? "" : "s") + " in the last 24h");
            r.addProperty("tab", "insights");
            reasons.add(r);
        }
        if (msptHigh) {
            JsonObject r = new JsonObject();
            r.addProperty("code", "mspt_p95_24h");
            r.addProperty("severity", "warning");
            r.addProperty("message", "MSPT p95 " + Math.round(msptP95) + "ms exceeds warn threshold");
            r.addProperty("tab", "insights");
            reasons.add(r);
        }
        return lowTps || msptHigh ? "degraded" : "healthy";
    }
}
