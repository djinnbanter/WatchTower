package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkCollectResult;
import dev.mcstatus.watchtower.core.collect.SparkCuts;
import dev.mcstatus.watchtower.core.collect.SparkProfileFacts;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.spark.proto.SparkProtos;
import dev.mcstatus.watchtower.core.spark.proto.SparkSamplerProtos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.time.Instant;

import static dev.mcstatus.watchtower.core.collect.spark.SparkModel.*;
import static dev.mcstatus.watchtower.core.collect.spark.SparkReader.*;
import static dev.mcstatus.watchtower.core.collect.spark.SparkSummary.*;

/**
 * Parses Spark {@link SparkSamplerProtos.SamplerData} into {@code optional.spark_profile} JSON.
 *
 * <p>R53 T5 (D-102): a thin wrapper. The work is in {@link SparkReader} (read and decode), {@link SparkModel} (the
 * parsed model) and {@link SparkSummary} (summary building). The list caps and key lists stay here, so the
 * limit pins still find them under {@code SparkParser}. {@code ModRollup} and {@code buildVerdict} stay here too,
 * because the verdict tests reach both by name.
 */
public final class SparkParser {

    static final int TOP_METHODS = 10;
    static final int DEEP_METHODS = 30;
    static final int MOD_HINTS = 5;
    static final int TOP_ENTITIES = 8;
    static final int TOP_ENTITY_HOTSPOTS = 12;
    static final int TOP_WORLD_ENTITIES = 6;
    static final int NOTABLE_ENTITIES = 3;
    static final int DATAPACKS_CAP = 25;
    static final int[] CONCENTRATION_TOP_N = {1, 2, 5, 10, 20, 50};
    /** A List, not a Set: the order here is the order of capture.selected_server_properties on the wire. */
    static final List<String> SELECTED_SERVER_PROPERTY_KEYS = List.of(
            "view-distance",
            "simulation-distance",
            "player-idle-timeout",
            "sync-chunk-writes",
            "region-file-compression",
            "entity-broadcast-range-percentage",
            "max-chained-neighbor-updates",
            "network-compression-threshold",
            "max-tick-time",
            "use-native-transport",
            "spawn-protection",
            "pause-when-empty-seconds",
            "rate-limit");
    static final Set<String> SECRET_SERVER_PROPERTY_KEYS = Set.of(
            "rcon.password",
            "management-server-secret",
            "management-server-tls-keystore-password",
            "resource-pack-sha1");
    static final Set<String> FLAGGED_GAMERULES = Set.of("spectatorsgeneratechunks");
    static final int MAX_SOURCE_LEN = 120;
    static final double OTHER_THREAD_MIN_PCT = 2.0;
    /** Safety ceiling only — real profiles are emitted in full below this. */
    static final int MAX_TREE_NODES = 250_000;
    static final int MAX_TREE_DEPTH = 512;
    /** No per-node child fan-out cap; budget/depth are the only limits. */
    static final int MAX_TREE_CHILDREN = Integer.MAX_VALUE;

    private SparkParser() {
    }

    public static JsonObject toFacts(SparkCollectResult result, ReportConfig config, LimitResolver limits) {
        return SparkSummary.toFacts(result, config, limits);
    }

    static void regrade(JsonObject profile) {
        SparkSummary.regrade(profile);
    }

    static boolean isInfrastructureMod(String modId, LimitResolver limits) {
        return SparkSummary.isInfrastructureMod(modId, limits);
    }

    static boolean isPlatformOrInfrastructureMod(String modId, LimitResolver limits) {
        return SparkSummary.isPlatformOrInfrastructureMod(modId, limits);
    }

    /** The summary writes the verdict last; it is built here. */
    static JsonObject verdictFor(JsonObject profile, Map<String, ModRollup> modRollups, LimitResolver limits) {
        return buildVerdict(profile, modRollups, limits);
    }

    /** The summary names the engine in two places; the label is kept here. */
    static String engineName(SparkSamplerProtos.SamplerMetadata.SamplerEngine engine) {
        return engineLabel(engine);
    }

    private static JsonObject buildVerdict(JsonObject profile, Map<String, ModRollup> modRollups,
            LimitResolver limits) {
        JsonObject verdict = new JsonObject();
        JsonObject ctx = profile.has("context") ? profile.getAsJsonObject("context") : new JsonObject();
        double tps = ctx.has("tps_1m") ? ctx.get("tps_1m").getAsDouble() : 20;
        double mspt = ctx.has("mspt_p95_1m") ? ctx.get("mspt_p95_1m").getAsDouble() : 0;
        double msptMean = ctx.has("mspt_mean_1m") ? ctx.get("mspt_mean_1m").getAsDouble() : 0;
        double msptMax5m = ctx.has("mspt_max_5m") ? ctx.get("mspt_max_5m").getAsDouble() : 0;

        // One long tick grades on the capture's own worst tick (the timeline). The platform 5 minute figure may be
        // from before the capture started, so it only goes in the wording.
        double worstTick = 0;
        if (profile.has("timeline") && profile.get("timeline").isJsonArray()) {
            for (var row : profile.getAsJsonArray("timeline")) {
                if (row.isJsonObject() && row.getAsJsonObject().has("mspt_max")
                        && row.getAsJsonObject().get("mspt_max").isJsonPrimitive()) {
                    worstTick = Math.max(worstTick, row.getAsJsonObject().get("mspt_max").getAsDouble());
                }
            }
        }

        SparkCuts cuts = SparkCuts.of(limits);
        String grade;
        if (tps < cuts.tpsCritical() || mspt > cuts.msptCritical() || worstTick >= cuts.hitchCriticalMs()) {
            grade = "critical";
        } else if (tps < cuts.tpsWarn() || mspt > cuts.msptWarn() || worstTick >= cuts.hitchWarnMs()) {
            grade = "degraded";
        } else {
            grade = "healthy";
        }
        verdict.addProperty("grade", grade);

        ModRollup topMod = modRollups.isEmpty() ? null : modRollups.values().iterator().next();
        boolean allocation = SparkProfileFacts.isAllocation(profile);
        String headline;
        if (topMod != null && topMod.pct >= cuts.ownShare()
                && !limits.list("list.mods.non_mod_ids").contains(topMod.modId)) {
            if (allocation) {
                headline = RulebookText.say("text.spark.verdict_headline_alloc_top", RulebookText.values("mod", topMod.modId));
            } else {
                headline = RulebookText.say("text.spark.verdict_headline_cpu_top", RulebookText.values("mod", topMod.modId));
            }
        } else if (grade.equals("healthy")) {
            headline = allocation
                    ? RulebookText.say("text.spark.verdict_headline_healthy_alloc", RulebookText.values())
                    : RulebookText.say("text.spark.verdict_headline_healthy_cpu", RulebookText.values());
        } else {
            // text-ids: text.spark.verdict_headline_lagging_client, text.spark.verdict_headline_lagging_cpu
            headline = allocation
                    ? RulebookText.say("text.spark.verdict_headline_heavy_alloc", RulebookText.values())
                    : RulebookText.say("client".equals(platformType(profile)) ? "text.spark.verdict_headline_lagging_client"
                            : "text.spark.verdict_headline_lagging_cpu", RulebookText.values());
        }
        verdict.addProperty("headline", headline);

        String summary;
        if (msptMean > 0) {
            summary = RulebookText.say("text.spark.verdict_summary_with_mean", RulebookText.values("tps", String.format(Locale.US, "%.1f", tps), "mean", String.format(Locale.US, "%.0f", msptMean), "p95", String.format(Locale.US, "%.0f", mspt)));
        } else {
            summary = RulebookText.say("text.spark.verdict_summary_no_mean", RulebookText.values("tps", String.format(Locale.US, "%.1f", tps), "p95", String.format(Locale.US, "%.0f", mspt)));
        }
        if (msptMax5m >= cuts.hitchCriticalMs()) {
            summary += RulebookText.say("text.spark.verdict_summary_hitch", RulebookText.values("s", String.format(Locale.US, "%.1f", msptMax5m / 1000.0)));
        } else if (msptMax5m >= cuts.hitchWarnMs()) {
            summary += RulebookText.say("text.spark.verdict_summary_recent_tick", RulebookText.values("ms", String.format(Locale.US, "%.0f", msptMax5m)));
        }
        if (ctx.has("players")) {
            summary += RulebookText.say("text.spark.verdict_summary_players", RulebookText.values("n", String.valueOf(ctx.get("players").getAsInt())));
        }
        if (ctx.has("world_entities")) {
            summary += RulebookText.say("text.spark.verdict_summary_entities", RulebookText.values("n", String.valueOf(ctx.get("world_entities").getAsInt())));
        }
        verdict.addProperty("summary", summary);
        return verdict;
    }

    private static String engineLabel(SparkSamplerProtos.SamplerMetadata.SamplerEngine engine) {
        return engine == SparkSamplerProtos.SamplerMetadata.SamplerEngine.ASYNC ? "async" : "java";
    }

    static final class ModRollup {
        final String modId;
        double weightSum;
        double waitWeightSum;
        double involvementWeightSum;
        double pct;
        double waitPct;
        double involvementPct;
        int methodCount;
        String topLabel = "";
        double topWeight = -1;

        ModRollup(String modId) {
            this.modId = modId;
        }

        void add(MethodFrame frame, double totalWeight) {
            weightSum += frame.selfWeight;
            waitWeightSum += frame.waitWeight;
            if (frame.involvementRoot) {
                involvementWeightSum += frame.inclusiveWeight;
            }
            methodCount++;
            pct = totalWeight > 0 ? (weightSum / totalWeight) * 100.0 : 0;
            waitPct = totalWeight > 0 ? (waitWeightSum / totalWeight) * 100.0 : 0;
            involvementPct = totalWeight > 0
                    ? Math.min(100.0, (involvementWeightSum / totalWeight) * 100.0)
                    : 0;
            if (frame.selfWeight > topWeight) {
                String simple = frame.className.contains(".")
                        ? frame.className.substring(frame.className.lastIndexOf('.') + 1)
                        : frame.className;
                topLabel = simple + "." + frame.methodName;
                topWeight = frame.selfWeight;
            }
        }

        double pct() {
            return pct;
        }

        JsonObject toRollupJson(JsonObject modCatalog) {
            JsonObject o = new JsonObject();
            o.addProperty("mod_id", modId);
            o.addProperty("pct", round2(pct));
            o.addProperty("own_pct", round2(pct));
            o.addProperty("involvement_pct", round2(involvementPct));
            o.addProperty("method_count", methodCount);
            o.addProperty("top_label", topLabel);
            if (round2(waitPct) > 0) {
                o.addProperty("wait_pct", round2(waitPct));
            }
            o.addProperty("attribution",
                    "unknown".equals(modId) || "native".equals(modId)
                            ? "unattributed"
                            : modCatalog != null && modCatalog.has(modId)
                            && modCatalog.getAsJsonObject(modId).has("attribution")
                            ? modCatalog.getAsJsonObject(modId).get("attribution").getAsString()
                            : "spark_class_sources");
            String dn = displayName(modId, modCatalog);
            if (dn != null) {
                o.addProperty("display_name", dn);
            }
            return o;
        }

        JsonObject toHintJson(boolean allocation, boolean client, JsonObject modCatalog) {
            return toHintJson(allocation, client, modCatalog, Double.POSITIVE_INFINITY);
        }

        JsonObject toHintJson(boolean allocation, boolean client, JsonObject modCatalog, double waitHintPct) {
            JsonObject o = new JsonObject();
            o.addProperty("mod_id", modId);
            o.addProperty("pct", round2(pct));
            // text-ids: text.spark.hint_top_allocation, text.spark.hint_top_client, text.spark.hint_top_server, text.spark.hint_wait
            String key = allocation ? "text.spark.hint_top_allocation"
                    : client ? "text.spark.hint_top_client" : "text.spark.hint_top_server";
            String summary = RulebookText.say(key, RulebookText.values("label", topLabel));
            String dn = displayName(modId, modCatalog);
            String name = modName(modId, modCatalog);
            // Compare the number the owner reads: 4.996 is shown as 5, so it counts as the 5 limit.
            if (round2(waitPct) >= waitHintPct) {
                String shown = String.valueOf(round2(waitPct));
                if (shown.endsWith(".0")) {
                    shown = shown.substring(0, shown.length() - 2);
                }
                summary = summary + (summary.endsWith(".") ? " " : ". ") + RulebookText.say("text.spark.hint_wait",
                        RulebookText.values("mod", name != null ? name : modId, "pct", shown));
            }
            o.addProperty("summary", summary);
            if (dn != null) {
                o.addProperty("display_name", dn);
            }
            return o;
        }
    }
}
