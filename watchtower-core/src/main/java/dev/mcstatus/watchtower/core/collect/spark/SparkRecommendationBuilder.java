package dev.mcstatus.watchtower.core.collect.spark;

import dev.mcstatus.watchtower.core.status.SeverityOrder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ServerPropertiesAdvisor;
import dev.mcstatus.watchtower.core.collect.SparkCuts;
import dev.mcstatus.watchtower.core.collect.SparkProfileFacts;
import dev.mcstatus.watchtower.core.collect.SparkProfileRules;
import dev.mcstatus.watchtower.core.collect.SparkRecRules;
import dev.mcstatus.watchtower.core.collect.SparkSourceRules;
import dev.mcstatus.watchtower.core.collect.SparkWorldRules;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.TextFormatter;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Rule-based recommendations and key findings for Spark profiler reports.
 *
 * <p>User-facing copy targets casual Minecraft server owners: lead with what was seen,
 * what to check next, and what the profile cannot prove. Avoid profiler jargon
 * (exclusive own share, selected root, involvement) in titles and primary details.
 * Never claim a single root cause or promise a percent improvement.
 */
public final class SparkRecommendationBuilder {

    private SparkRecommendationBuilder() {
    }

    public static void enrich(JsonObject profile, LimitResolver limits) {
        enrich(profile, limits, null);
    }

    /**
     * Same, and each rule answer is also put in {@code sink} when it is not null: a source family under
     * (family, ":", mod id), a capture, tick, quality, timeline or capacity family under its family name.
     */
    static void enrich(JsonObject profile, LimitResolver limits, Map<String, AdviceDecision> sink) {
        if (profile == null) {
            return;
        }
        boolean allocation = SparkProfileFacts.isAllocation(profile);
        SparkCuts cuts = SparkCuts.of(limits);
        List<JsonObject> findings = new ArrayList<>();
        List<JsonObject> recommendations = new ArrayList<>();

        JsonObject ctx = profile.has("context") ? profile.getAsJsonObject("context") : new JsonObject();
        Double tps = number(ctx, "tps_1m");
        Double mspt = number(ctx, "mspt_p95_1m");
        Integer players = integer(ctx, "players");
        Integer entities = integer(ctx, "world_entities");

        Double msptMax5m = number(ctx, "mspt_max_5m");
        Map<String, AdviceDecision> said = SparkProfileRules.decide(
                profileInputs(profile, allocation, tps, mspt, msptMax5m, cuts), limits, sink);
        SparkWorldRules.Inputs wi = worldInputs(profile, limits);
        Map<String, AdviceDecision> world = SparkWorldRules.decide(wi, limits, sink);
        Map<String, AdviceDecision> recs = SparkRecRules.decide(recInputs(profile, wi, allocation, limits), limits, sink);

        findings.add(richFinding(
                "spark.capture.mode",
                "capture_mode",
                SparkProfileRules.severity(said.get(SparkProfileRules.CAPTURE_MODE)),
                "observed",
                allocation ? RulebookText.say("text.spark.capture_mode_title_allocation", RulebookText.values()) : RulebookText.say("text.spark.capture_mode_title_execution", RulebookText.values()),
                allocation
                        ? RulebookText.say("text.spark.capture_mode_detail_allocation", RulebookText.values())
                        : isClientCapture(profile)
                        ? RulebookText.say("text.spark.client_capture", RulebookText.values())
                        : RulebookText.say("text.spark.capture_mode_detail_execution", RulebookText.values()),
                List.of(evidence("mode", allocation ? "allocation" : "execution", null, "sampler_metadata")),
                List.of(RulebookText.say("text.spark.capture_mode_limit", RulebookText.values()))));

        AdviceDecision tick = said.get(SparkProfileRules.TICK_HEALTH);
        if (!allocation && SparkProfileRules.fires(tick)) {
            Double msptMean = number(ctx, "mspt_mean_1m");
            Double msptMax1m = number(ctx, "mspt_max_1m");
            String severity = SparkProfileRules.severity(tick);
            List<JsonObject> evidence = new ArrayList<>();
            if (tps != null) {
                evidence.add(evidence("tps_1m", tps, "ticks_per_second", "platform_statistics"));
            }
            if (msptMean != null) {
                evidence.add(evidence("mspt_mean_1m", msptMean, "milliseconds", "platform_statistics"));
            }
            if (mspt != null) {
                evidence.add(evidence("mspt_p95_1m", mspt, "milliseconds", "platform_statistics"));
            }
            if (msptMax1m != null) {
                evidence.add(evidence("mspt_max_1m", msptMax1m, "milliseconds", "platform_statistics"));
            }
            if (msptMax5m != null) {
                evidence.add(evidence("mspt_max_5m", msptMax5m, "milliseconds", "platform_statistics"));
            }
            // text-ids: text.spark.tick_title_critical, text.spark.tick_title_critical_client
            // text-ids: text.spark.tick_title_warn, text.spark.tick_title_warn_client
            String tickTitle = "info".equals(severity)
                    ? RulebookText.say("text.spark.tick_title_info", RulebookText.values())
                    : "critical".equals(severity)
                    ? RulebookText.say(isClientCapture(profile) ? "text.spark.tick_title_critical_client" : "text.spark.tick_title_critical", RulebookText.values())
                    : RulebookText.say(isClientCapture(profile) ? "text.spark.tick_title_warn_client" : "text.spark.tick_title_warn", RulebookText.values());
            findings.add(richFinding(
                    "spark.tick.health",
                    "tick_health",
                    severity,
                    "observed",
                    tickTitle,
                    stallOrPlain(tick, tps, msptMean, mspt, msptMax1m, msptMax5m, cuts),
                    evidence,
                    List.of(RulebookText.say("text.spark.tick_limit", RulebookText.values()))));
            // No blanket “change a setting” recommendation here — config advice is evidence-driven below.
        }

        addHighInvolvementFinding(profile, findings, limits, sink);

        // Entity composition / hotspots replace the old world_entities > 5000 gate.
        addEntityEvidence(profile, findings, recommendations, world, wi, recs);
        addCreatePresenceFinding(profile, findings, limits, sink);
        addDatapackContext(findings, world, wi);
        addSmartModRecommendation(profile, findings, recommendations, limits, sink);
        addOtherOwnShareFindings(profile, findings, limits, sink);

        AdviceDecision playerRow = world.get(SparkWorldRules.PLAYERS);
        if (SparkWorldRules.fires(playerRow) && players != null) {
            findings.add(richFinding(
                    "spark.context.players",
                    "player_context",
                    SparkWorldRules.severity(playerRow),
                    "contextual",
                    RulebookText.say("text.spark.players_title", RulebookText.values()),
                    RulebookText.say("text.spark.players_detail", RulebookText.values("count", String.valueOf(players))),
                    List.of(evidence("players", players, "players", "platform_statistics")),
                    List.of(RulebookText.say("text.spark.players_limit", RulebookText.values()))));
        }

        addCaptureQuality(profile, findings, said);
        addTimelineEvidence(profile, findings, said, cuts);
        addIdleCapacity(profile, findings, said);
        addUnresolvedAttribution(findings, world, wi);
        addSystemEvidence(findings, recommendations, world, wi, recs);
        addConfigContext(findings, world, wi);
        addSmartConfigRecommendation(findings, recommendations, recs, wi, entities);

        AdviceDecision repeatRow = recs.get(SparkRecRules.CAPTURE_REPEAT);
        if (SparkRecRules.fires(repeatRow)) {
        recommendations.add(prioritizedRecommendation(
                "spark.capture.repeat",
                SparkRecRules.severity(repeatRow),
                "workflow",
                "observed",
                10,
                allocation ? RulebookText.say("text.spark.repeat_title_allocation", RulebookText.values()) : RulebookText.say("text.spark.repeat_title_execution", RulebookText.values()),
                allocation
                        ? RulebookText.say("text.spark.repeat_detail_allocation", RulebookText.values())
                        : RulebookText.say("text.spark.repeat_detail_execution", RulebookText.values()),
                RulebookText.say("text.spark.repeat_why", RulebookText.values()),
                List.of(evidence("mode", allocation ? "allocation" : "execution", null, "sampler_metadata")),
                List.of(RulebookText.say("text.spark.repeat_limit", RulebookText.values())),
                List.of(
                        RulebookText.say("text.spark.repeat_step_start", RulebookText.values()),
                        RulebookText.say("text.spark.repeat_step_wait", RulebookText.values()),
                        RulebookText.say("text.spark.repeat_step_stop", RulebookText.values())),
                null,
                null));
        }

        List<JsonObject> ranked = finalizeRecommendations(recommendations);
        JsonArray findingsArr = new JsonArray();
        findings.forEach(findingsArr::add);
        JsonArray recsArr = new JsonArray();
        ranked.forEach(recsArr::add);
        profile.add("key_findings", findingsArr);
        profile.add("recommendations", recsArr);
        SparkParser.regrade(profile);
        profile.add("evidence_summary", evidenceSummary(profile, findings, ranked));
        ServerPropertiesAdvisor.attachToProfile(profile, limits);
    }

    private static void addCaptureQuality(JsonObject profile, List<JsonObject> findings,
                                          Map<String, AdviceDecision> said) {
        JsonObject window = object(profile, "window");
        Double duration = number(window, "duration_sec");
        AdviceDecision shortCapture = said.get(SparkProfileRules.SHORT_CAPTURE);
        if (duration != null && SparkProfileRules.fires(shortCapture)) {
            findings.add(richFinding(
                    "spark.quality.short-capture",
                    "capture_quality",
                    SparkProfileRules.severity(shortCapture),
                    "observed",
                    RulebookText.say("text.spark.short_capture_title", RulebookText.values()),
                    RulebookText.say("text.spark.short_capture_detail", RulebookText.values("seconds", String.format(Locale.US, "%.1f", duration))),
                    List.of(evidence("duration_sec", duration, "seconds", "window")),
                    List.of(RulebookText.say("text.spark.short_capture_limit", RulebookText.values()))));
        }
        AdviceDecision stale = said.get(SparkProfileRules.STALE_CAPTURE);
        if (SparkProfileRules.fires(stale)) {
            findings.add(richFinding(
                    "spark.quality.stale-capture",
                    "capture_quality",
                    SparkProfileRules.severity(stale),
                    "observed",
                    RulebookText.say("text.spark.stale_capture_title", RulebookText.values()),
                    RulebookText.say("text.spark.stale_capture_detail", RulebookText.values()),
                    List.of(evidence("fresh", false, null, "profile")),
                    List.of(RulebookText.say("text.spark.stale_capture_limit", RulebookText.values()))));
        }
        JsonObject settings = object(object(profile, "capture"), "profiler_settings");
        Double threshold = number(settings, "tick_length_threshold");
        Integer includedTicks = integer(settings, "included_ticks");
        AdviceDecision filtered = said.get(SparkProfileRules.TICK_FILTERED);
        if (threshold != null && SparkProfileRules.fires(filtered)) {
            List<JsonObject> evidence = new ArrayList<>();
            evidence.add(evidence("tick_length_threshold", threshold, "milliseconds", "capture.profiler_settings"));
            if (includedTicks != null) {
                evidence.add(evidence("included_ticks", includedTicks, "ticks", "capture.profiler_settings"));
            }
            findings.add(richFinding(
                    "spark.quality.tick-filtered",
                    "capture_quality",
                    SparkProfileRules.severity(filtered),
                    "observed",
                    RulebookText.say("text.spark.tick_filtered_title", RulebookText.values()),
                    RulebookText.say("text.spark.tick_filtered_detail", RulebookText.values()),
                    evidence,
                    List.of(RulebookText.say("text.spark.tick_filtered_limit", RulebookText.values()))));
        }
    }

    /** The profile numbers the capture, tick, quality, timeline and capacity rules read. */
    private static SparkProfileRules.Inputs profileInputs(JsonObject profile, boolean allocation, Double tps,
                                                          Double mspt, Double msptMax5m, SparkCuts cuts) {
        Boolean fresh = profile.has("fresh") && !profile.get("fresh").isJsonNull()
                ? profile.get("fresh").getAsBoolean() : null;
        JsonObject settings = object(object(profile, "capture"), "profiler_settings");
        Double idle = profile.has("source_rollups") && profile.get("source_rollups").isJsonArray()
                ? Double.valueOf(idleOwnPct(profile)) : null;
        return new SparkProfileRules.Inputs(allocation, tps, mspt, msptMax5m,
                number(object(profile, "window"), "duration_sec"), fresh,
                number(settings, "tick_length_threshold"), timelineStats(profile, cuts), idle);
    }

    /** Null when the profile has no timeline, or an empty one. */
    private static SparkProfileRules.Timeline timelineStats(JsonObject profile, SparkCuts cuts) {
        if (!profile.has("timeline") || !profile.get("timeline").isJsonArray()) {
            return null;
        }
        JsonArray timeline = profile.getAsJsonArray("timeline");
        if (timeline.isEmpty()) {
            return null;
        }
        int breached = 0;
        int worstIndex = -1;
        double worstMspt = -1;
        double minEntities = Double.POSITIVE_INFINITY;
        double maxEntities = Double.NEGATIVE_INFINITY;
        int maxEntitiesIndex = -1;
        double minChunks = Double.POSITIVE_INFINITY;
        double maxChunks = Double.NEGATIVE_INFINITY;
        int maxChunksIndex = -1;
        for (int i = 0; i < timeline.size(); i++) {
            JsonObject row = timeline.get(i).getAsJsonObject();
            Double tps = number(row, "tps");
            Double mspt = number(row, "mspt_max");
            // A minute counts only when it missed the rulebook warn limits, not the 20 TPS target. The tick side
            // uses the minute's median: one spike makes the max high but is not a minute of lag. Older summaries
            // without a median fall back to the max.
            Double median = number(row, "mspt_median");
            Double typical = median != null ? median : mspt;
            if ((tps != null && tps < cuts.tpsWarn()) || (typical != null && typical > cuts.msptWarn())) {
                breached++;
            }
            if (mspt != null && mspt > worstMspt) {
                worstMspt = mspt;
                worstIndex = i;
            }
            Double entities = number(row, "entities");
            if (entities != null) {
                minEntities = Math.min(minEntities, entities);
                if (entities > maxEntities) {
                    maxEntities = entities;
                    maxEntitiesIndex = i;
                }
            }
            Double chunks = number(row, "chunks");
            if (chunks != null) {
                minChunks = Math.min(minChunks, chunks);
                if (chunks > maxChunks) {
                    maxChunks = chunks;
                    maxChunksIndex = i;
                }
            }
        }
        return new SparkProfileRules.Timeline(timeline.size(), breached, worstIndex, worstMspt, minEntities,
                maxEntities, maxEntitiesIndex, minChunks, maxChunks, maxChunksIndex);
    }

    private static void addTimelineEvidence(JsonObject profile, List<JsonObject> findings,
                                            Map<String, AdviceDecision> said, SparkCuts cuts) {
        SparkProfileRules.Timeline t = timelineStats(profile, cuts);
        if (t == null) {
            return;
        }
        AdviceDecision lag = said.get(SparkProfileRules.LAG);
        if (SparkProfileRules.fires(lag)) {
            boolean sustained = "sustained_lag".equals(lag.verdict());
            findings.add(richFinding(
                    sustained ? "spark.timeline.sustained-lag" : "spark.timeline.isolated-lag",
                    "timeline",
                    SparkProfileRules.severity(lag),
                    "observed",
                    sustained ? RulebookText.say("text.spark.lag_sustained_title", RulebookText.values()) : RulebookText.say("text.spark.lag_isolated_title", RulebookText.values()),
                    RulebookText.say("text.spark.lag_detail", RulebookText.values("breached", String.valueOf(t.breached()), "total", String.valueOf(t.size()))),
                    List.of(
                            evidence("breached_windows", t.breached(), "windows", "timeline"),
                            evidence("total_windows", t.size(), "windows", "timeline")),
                    List.of(RulebookText.say("text.spark.lag_limit", RulebookText.values()))));
        }
        AdviceDecision entities = said.get(SparkProfileRules.ENTITIES_ALIGNED);
        if (t.alignedPossible() && t.maxEntitiesIndex() >= 0 && SparkProfileRules.fires(entities)) {
            findings.add(alignedWorkloadFinding("entities", t.worstIndex(), t.maxEntities(), t.worstMspt(),
                    SparkProfileRules.severity(entities)));
        }
        AdviceDecision chunks = said.get(SparkProfileRules.CHUNKS_ALIGNED);
        if (t.alignedPossible() && t.maxChunksIndex() >= 0 && SparkProfileRules.fires(chunks)) {
            findings.add(alignedWorkloadFinding("chunks", t.worstIndex(), t.maxChunks(), t.worstMspt(),
                    SparkProfileRules.severity(chunks)));
        }
    }

    private static JsonObject alignedWorkloadFinding(
            String metric, int windowIndex, double value, double mspt, String severity) {
        return richFinding(
                "spark.timeline." + metric + "-aligned",
                "workload_alignment",
                severity,
                "correlated",
                "entities".equals(metric) ? RulebookText.say("text.spark.aligned_title_entities", RulebookText.values()) : RulebookText.say("text.spark.aligned_title_chunks", RulebookText.values()),
                RulebookText.say("text.spark.aligned_detail", RulebookText.values("minute", String.valueOf(windowIndex + 1), "value", String.format(Locale.US, "%.0f", value), "metric", metric, "mspt", String.format(Locale.US, "%.1f", mspt))),
                List.of(
                        evidence(metric, value, metric, "timeline[" + windowIndex + "]"),
                        evidence("mspt_max", mspt, "milliseconds", "timeline[" + windowIndex + "]")),
                List.of(RulebookText.say("text.spark.aligned_limit", RulebookText.values())));
    }

    private static void addIdleCapacity(JsonObject profile, List<JsonObject> findings,
                                        Map<String, AdviceDecision> said) {
        AdviceDecision idle = said.get(SparkProfileRules.IDLE_SHARE);
        if (!profile.has("source_rollups") || !profile.get("source_rollups").isJsonArray()
                || !SparkProfileRules.fires(idle)) {
            return;
        }
        double idleOwn = idleOwnPct(profile);
        findings.add(richFinding(
                "spark.capacity.idle-share",
                "idle_capacity",
                SparkProfileRules.severity(idle),
                "observed",
                RulebookText.say("text.spark.idle_share_title", RulebookText.values()),
                RulebookText.say("text.spark.idle_share_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", idleOwn))),
                List.of(evidence("own_pct", idleOwn, "percent", "source_rollups.jvm")),
                List.of(RulebookText.say("text.spark.idle_share_limit", RulebookText.values()))));
    }

    /** The own share of the idle (jvm) rollups, summed. */
    private static double idleOwnPct(JsonObject profile) {
        double idleOwn = 0;
        for (JsonElement element : profile.getAsJsonArray("source_rollups")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject row = element.getAsJsonObject();
            if ("jvm".equals(Json.str(row, "mod_id", null))) {
                idleOwn += ownPct(row);
            }
        }
        return idleOwn;
    }

    private static void addEntityEvidence(
            JsonObject profile,
            List<JsonObject> findings,
            List<JsonObject> recommendations,
            Map<String, AdviceDecision> world,
            SparkWorldRules.Inputs wi,
            Map<String, AdviceDecision> recs) {
        JsonObject context = object(profile, "context");
        JsonObject composition = object(context, "entity_composition");
        Double xpItemsShare = number(composition, "xp_items_share_pct");
        Double glueShare = number(composition, "glue_share_pct");
        Double automationShare = number(composition, "automation_share_pct");
        Double markerShare = number(composition, "marker_share_pct");
        Double dominantShare = number(composition, "dominant_custom_share_pct");
        Integer xp = integer(composition, "xp_orbs");
        Integer items = integer(composition, "items");
        Integer glue = integer(composition, "glue_family");
        Integer markers = integer(composition, "markers");
        Integer dominantCount = integer(composition, "dominant_custom_count");
        Integer total = integer(composition, "total_entities");
        String dominantId = Json.str(composition, "dominant_custom_id", null);
        AdviceDecision compositionRow = world.get(SparkWorldRules.COMPOSITION);
        String compositionVariant = SparkWorldRules.variant(compositionRow);
        if (SparkWorldRules.fires(compositionRow) && wi.anyShare()) {
            List<JsonObject> evidence = new ArrayList<>();
            if (total != null) {
                evidence.add(evidence("total_entities", total, "entities", "context.entity_composition"));
            }
            if (xp != null) {
                evidence.add(evidence("xp_orbs", xp, "entities", "context.entity_composition"));
            }
            if (items != null) {
                evidence.add(evidence("items", items, "entities", "context.entity_composition"));
            }
            if (glue != null) {
                evidence.add(evidence("glue_family", glue, "entities", "context.entity_composition"));
            }
            if (markers != null && markers > 0) {
                evidence.add(evidence("markers", markers, "entities", "context.entity_composition"));
            }
            if (dominantId != null && dominantCount != null) {
                evidence.add(evidence("dominant_custom_id", dominantId, null, "context.entity_composition"));
                evidence.add(evidence("dominant_custom_count", dominantCount, "entities", "context.entity_composition"));
            }
            if (xpItemsShare != null) {
                evidence.add(evidence("xp_items_share_pct", xpItemsShare, "percent", "context.entity_composition"));
            }
            if (glueShare != null) {
                evidence.add(evidence("glue_share_pct", glueShare, "percent", "context.entity_composition"));
            }
            if (automationShare != null) {
                evidence.add(evidence("automation_share_pct", automationShare, "percent", "context.entity_composition"));
            }
            if (markerShare != null && markerShare > 0) {
                evidence.add(evidence("marker_share_pct", markerShare, "percent", "context.entity_composition"));
            }
            if (dominantShare != null) {
                evidence.add(evidence("dominant_custom_share_pct", dominantShare, "percent", "context.entity_composition"));
            }
            String compositionTitle;
            String compositionDetail;
            if ("custom".equals(compositionVariant)) {
                compositionTitle = RulebookText.say("text.spark.composition_custom_title", RulebookText.values());
                compositionDetail = RulebookText.say("text.spark.composition_custom_detail", RulebookText.values("total", String.valueOf(total != null ? total : 0), "leader", shortEntityId(dominantId), "share", String.format(Locale.US, "%.0f", dominantShare != null ? dominantShare : 0), "count", String.valueOf(dominantCount != null ? dominantCount : 0), "markers", String.format(Locale.US, "%.0f", markerShare != null ? markerShare : 0), "xp_items", String.format(Locale.US, "%.0f", xpItemsShare != null ? xpItemsShare : 0), "glue", String.format(Locale.US, "%.0f", glueShare != null ? glueShare : 0)));
            } else if ("marker".equals(compositionVariant)) {
                compositionTitle = RulebookText.say("text.spark.composition_marker_title", RulebookText.values());
                compositionDetail = RulebookText.say("text.spark.composition_marker_detail", RulebookText.values("total", String.valueOf(total != null ? total : 0), "share", String.format(Locale.US, "%.0f", markerShare != null ? markerShare : 0), "count", String.valueOf(markers != null ? markers : 0), "leader", dominantId != null ? shortEntityId(dominantId) : "none"));
            } else if ("xp".equals(compositionVariant)) {
                compositionTitle = RulebookText.say("text.spark.composition_xp_title", RulebookText.values());
                compositionDetail = RulebookText.say("text.spark.composition_xp_detail", RulebookText.values("total", String.valueOf(total != null ? total : 0), "xp_items", String.format(Locale.US, "%.0f", xpItemsShare != null ? xpItemsShare : 0), "glue", String.format(Locale.US, "%.0f", glueShare != null ? glueShare : 0), "combined", String.format(Locale.US, "%.0f", automationShare != null ? automationShare : 0), "top", dominantId != null
                                ? RulebookText.say("text.spark.composition_xp_top", RulebookText.values("leader", shortEntityId(dominantId), "share", String.format(Locale.US, "%.0f", dominantShare != null ? dominantShare : 0)))
                                : ""));
            } else {
                compositionTitle = RulebookText.say("text.spark.composition_glue_title", RulebookText.values());
                compositionDetail = RulebookText.say("text.spark.composition_glue_detail", RulebookText.values("total", String.valueOf(total != null ? total : 0), "xp_items", String.format(Locale.US, "%.0f", xpItemsShare != null ? xpItemsShare : 0), "glue", String.format(Locale.US, "%.0f", glueShare != null ? glueShare : 0), "combined", String.format(Locale.US, "%.0f", automationShare != null ? automationShare : 0)));
            }
            findings.add(richFinding(
                    "spark.entity.composition",
                    "entity_composition",
                    SparkWorldRules.severity(compositionRow),
                    "observed",
                    compositionTitle,
                    compositionDetail,
                    evidence,
                    List.of(
                            RulebookText.say("text.spark.composition_limit_counts", RulebookText.values()),
                            RulebookText.say("text.spark.composition_limit_suspects", RulebookText.values()))));
        }

        JsonObject concentration = object(context, "entity_concentration");
        JsonObject topShare = object(concentration, "top_n_share_pct");
        Double top20 = number(topShare, "20");
        Integer chunksWithEntities = integer(concentration, "chunks_with_entities");
        AdviceDecision concentrationRow = world.get(SparkWorldRules.CONCENTRATION);
        if (SparkWorldRules.fires(concentrationRow) && top20 != null) {
            boolean quietConcentration = "quiet".equals(SparkWorldRules.variant(concentrationRow));
            String concTitle = quietConcentration
                    ? RulebookText.say("text.spark.concentration_title_quiet", RulebookText.values())
                    : RulebookText.say("text.spark.concentration_title", RulebookText.values());
            String concDetail = quietConcentration
                    ? RulebookText.say("text.spark.concentration_detail_quiet", RulebookText.values("share", String.format(Locale.US, "%.0f", top20), "chunks", String.valueOf(chunksWithEntities != null ? chunksWithEntities : 0)))
                    : RulebookText.say("text.spark.concentration_detail", RulebookText.values("share", String.format(Locale.US, "%.0f", top20), "chunks", String.valueOf(chunksWithEntities != null ? chunksWithEntities : 0)));
            findings.add(richFinding(
                    "spark.entity.concentration",
                    "entity_concentration",
                    SparkWorldRules.severity(concentrationRow),
                    "observed",
                    concTitle,
                    concDetail,
                    List.of(
                            evidence("top_20_share_pct", top20, "percent", "context.entity_concentration"),
                            evidence("chunks_with_entities",
                                    chunksWithEntities != null ? chunksWithEntities : 0,
                                    "chunks",
                                    "context.entity_concentration")),
                    List.of(RulebookText.say("text.spark.concentration_limit", RulebookText.values()))));
        }

        if (!context.has("entity_hotspots") || !context.get("entity_hotspots").isJsonArray()) {
            return;
        }
        JsonArray hotspots = context.getAsJsonArray("entity_hotspots");
        if (hotspots.isEmpty()) {
            return;
        }
        JsonObject top = hotspots.get(0).getAsJsonObject();
        Integer topTotal = integer(top, "total_entities");
        String topType = Json.str(top, "top_type", null);
        AdviceDecision hotspotRow = world.get(SparkWorldRules.HOTSPOTS);
        String hotspotVariant = SparkWorldRules.variant(hotspotRow);
        boolean quietHealthy = "quiet_plain".equals(hotspotVariant) || "quiet_marker".equals(hotspotVariant);
        if (SparkWorldRules.fires(hotspotRow)) {
            List<JsonObject> evidence = new ArrayList<>();
            evidence.add(evidence("dimension", strOr(top, "dimension", "unknown"), null, "context.entity_hotspots[0]"));
            evidence.add(evidence("chunk_x", integer(top, "chunk_x") != null ? integer(top, "chunk_x") : 0,
                    "chunk", "context.entity_hotspots[0]"));
            evidence.add(evidence("chunk_z", integer(top, "chunk_z") != null ? integer(top, "chunk_z") : 0,
                    "chunk", "context.entity_hotspots[0]"));
            if (top.has("block_x_min")) {
                evidence.add(evidence("block_x_min", integer(top, "block_x_min"), "block", "context.entity_hotspots[0]"));
                evidence.add(evidence("block_z_min", integer(top, "block_z_min"), "block", "context.entity_hotspots[0]"));
            }
            if (topTotal != null) {
                evidence.add(evidence("total_entities", topTotal, "entities", "context.entity_hotspots[0]"));
            }
            if (topType != null) {
                evidence.add(evidence("top_type", topType, null, "context.entity_hotspots[0]"));
            }
            boolean markerTop = "marker".equals(hotspotVariant) || "quiet_marker".equals(hotspotVariant);
            String hotspotTitle;
            String hotspotDetail;
            if (quietHealthy && markerTop) {
                hotspotTitle = RulebookText.say("text.spark.hotspot_title_quiet_marker", RulebookText.values());
                hotspotDetail = RulebookText.say("text.spark.hotspot_detail_quiet_marker", RulebookText.values("dimension", strOr(top, "dimension", "world"), "x", String.valueOf(integer(top, "chunk_x") != null ? integer(top, "chunk_x") : 0), "z", String.valueOf(integer(top, "chunk_z") != null ? integer(top, "chunk_z") : 0), "total", String.valueOf(topTotal != null ? topTotal : 0)));
            } else if (markerTop) {
                hotspotTitle = RulebookText.say("text.spark.hotspot_title_marker", RulebookText.values());
                hotspotDetail = RulebookText.say("text.spark.hotspot_detail_marker", RulebookText.values("dimension", strOr(top, "dimension", "world"), "x", String.valueOf(integer(top, "chunk_x") != null ? integer(top, "chunk_x") : 0), "z", String.valueOf(integer(top, "chunk_z") != null ? integer(top, "chunk_z") : 0), "total", String.valueOf(topTotal != null ? topTotal : 0)));
            } else {
                hotspotTitle = RulebookText.say("text.spark.hotspot_title", RulebookText.values());
                hotspotDetail = RulebookText.say("text.spark.hotspot_detail", RulebookText.values("dimension", strOr(top, "dimension", "world"), "x", String.valueOf(integer(top, "chunk_x") != null ? integer(top, "chunk_x") : 0), "z", String.valueOf(integer(top, "chunk_z") != null ? integer(top, "chunk_z") : 0), "total", String.valueOf(topTotal != null ? topTotal : 0), "type", topType != null ? topType : "unknown"));
            }
            findings.add(richFinding(
                    "spark.entity.hotspots",
                    "entity_hotspots",
                    SparkWorldRules.severity(hotspotRow),
                    "observed",
                    hotspotTitle,
                    hotspotDetail,
                    evidence,
                    List.of(RulebookText.say("text.spark.hotspot_limit", RulebookText.values()))));

            AdviceDecision inspectRow = recs.get(SparkRecRules.INSPECT);
            if (SparkRecRules.fires(inspectRow)) {
                Integer chunkX = integer(top, "chunk_x");
                Integer chunkZ = integer(top, "chunk_z");
                String dimension = strOr(top, "dimension", "world");
                String typeLabel = entityFriendly(topType != null ? topType : "entities");
                String title = chunkX != null && chunkZ != null
                        ? RulebookText.say("text.spark.inspect_title", RulebookText.values("world", worldShort(dimension), "x", String.valueOf(chunkX), "z", String.valueOf(chunkZ)))
                        : RulebookText.say("text.spark.inspect_title_unplaced", RulebookText.values());
                List<String> steps = new ArrayList<>();
                if (top.has("block_x_min") && top.has("block_z_min")) {
                    steps.add(RulebookText.say("text.spark.inspect_step_blocks", RulebookText.values("x", String.valueOf(integer(top, "block_x_min")), "z", String.valueOf(integer(top, "block_z_min")), "world", worldShort(dimension))));
                } else if (chunkX != null && chunkZ != null) {
                    steps.add(RulebookText.say("text.spark.inspect_step_open", RulebookText.values("world", worldShort(dimension), "x", String.valueOf(chunkX), "z", String.valueOf(chunkZ))));
                }
                steps.add(RulebookText.say("text.spark.inspect_step_note", RulebookText.values("label", typeLabel)));
                steps.add(RulebookText.say("text.spark.inspect_step_fix", RulebookText.values()));
                recommendations.add(prioritizedRecommendation(
                        "spark.inspect.entity-hotspots",
                        SparkRecRules.severity(inspectRow),
                        "entities",
                        "observed",
                        90,
                        title,
                        hotspotDetail + RulebookText.say("text.spark.inspect_detail_suffix", RulebookText.values()),
                        RulebookText.say("text.spark.inspect_why", RulebookText.values()),
                        evidence,
                        List.of(RulebookText.say("text.spark.inspect_limit", RulebookText.values())),
                        steps,
                        null,
                        "spark.entity.hotspots"));
            }
        }

        SparkWorldRules.Scan scan = wi.scan();
        int distantThreshold = scan.threshold();
        int distant = scan.distant();
        int unattended = scan.unattended();
        Integer worstDistance = scan.worstDistance();
        Set<String> unattendedDimensions = scan.unattendedDimensions();
        AdviceDecision distantRow = world.get(SparkWorldRules.DISTANT);
        AdviceDecision unattendedRow = world.get(SparkWorldRules.UNATTENDED);
        if (SparkWorldRules.fires(distantRow) && distant > 0 && worstDistance != null) {
            findings.add(richFinding(
                    "spark.entity.distant-hotspots",
                    "entity_distance",
                    SparkWorldRules.severity(distantRow),
                    "correlated",
                    RulebookText.say("text.spark.distant_title", RulebookText.values()),
                    RulebookText.say("text.spark.distant_detail", RulebookText.values("count", String.valueOf(distant), "threshold", String.valueOf(distantThreshold), "farthest", String.valueOf(worstDistance))),
                    List.of(
                            evidence("distant_hotspot_count", distant, "hotspots", "context.entity_hotspots"),
                            evidence("farthest_player_chunk_distance", worstDistance, "chunks", "context.entity_hotspots"),
                            evidence("distance_threshold_chunks", distantThreshold, "chunks", "context")),
                    List.of(
                            RulebookText.say("text.spark.distant_limit", RulebookText.values()),
                            RulebookText.say("text.spark.hotspot_no_tickets_limit", RulebookText.values()))));
        }
        if (SparkWorldRules.fires(unattendedRow) && unattended > 0) {
            findings.add(richFinding(
                    "spark.entity.unattended-hotspots",
                    "entity_distance",
                    SparkWorldRules.severity(unattendedRow),
                    "correlated",
                    RulebookText.say("text.spark.unattended_title", RulebookText.values()),
                    unattendedDimensions.isEmpty()
                            ? RulebookText.say("text.spark.unattended_detail", RulebookText.values("count", String.valueOf(unattended)))
                            : RulebookText.say("text.spark.unattended_detail_dimensions", RulebookText.values("count", String.valueOf(unattended), "dimensions", String.join(", ", unattendedDimensions))),
                    List.of(
                            evidence("unattended_hotspot_count", unattended, "hotspots", "context.entity_hotspots"),
                            evidence("unattended_dimensions",
                                    String.join(", ", unattendedDimensions),
                                    null,
                                    "context.entity_hotspots")),
                    List.of(
                            RulebookText.say("text.spark.unattended_limit", RulebookText.values()),
                            RulebookText.say("text.spark.hotspot_no_tickets_limit", RulebookText.values()))));
        }
    }

    private static void addCreatePresenceFinding(JsonObject profile, List<JsonObject> findings,
            LimitResolver limits, Map<String, AdviceDecision> sink) {
        JsonObject create = firstCreateRollup(profile, limits);
        if (create == null) {
            return;
        }
        String modId = Json.str(create, "mod_id", null);
        double pct = ownPct(create);
        if (pct <= 0) {
            return;
        }
        AdviceDecision d = SparkSourceRules.decide(
                SparkSourceRules.Mod.of(modId, pct, number(create, "involvement_pct")),
                Set.of(SparkSourceRules.CREATE_PRESENCE), limits, sink).get(SparkSourceRules.CREATE_PRESENCE);
        if (d.verdict().isEmpty()) {
            return;
        }
        findings.add(modRow(richFinding(
                "spark.create.present",
                "source_presence",
                severityOf(d),
                "observed",
                RulebookText.say("text.spark.create_present_title", RulebookText.values()),
                RulebookText.say("text.spark.create_present_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", pct))),
                List.of(evidence("own_pct", pct, "percent", "source_rollups")),
                List.of(RulebookText.say("text.spark.create_present_limit", RulebookText.values()))),
                "spark.create.present", modId));
    }

    /** The row's severity word from a decision that passed the usable check. */
    private static String severityOf(AdviceDecision d) {
        return String.valueOf(d.data().get("severity"));
    }

    /** The first rollup whose mod is on {@code list.spark.create_mods} (only create). Never another mod's share. */
    private static JsonObject firstCreateRollup(JsonObject profile, LimitResolver limits) {
        JsonArray rollups = rollupsOf(profile);
        if (rollups == null) {
            return null;
        }
        for (JsonElement element : rollups) {
            if (element.isJsonObject()
                    && SparkSourceRules.isCreateMod(Json.str(element.getAsJsonObject(), "mod_id", null), limits)) {
                return element.getAsJsonObject();
            }
        }
        return null;
    }

    private static JsonArray rollupsOf(JsonObject profile) {
        if (profile.has("source_rollups") && profile.get("source_rollups").isJsonArray()) {
            return profile.getAsJsonArray("source_rollups");
        }
        if (profile.has("mod_rollups") && profile.get("mod_rollups").isJsonArray()) {
            return profile.getAsJsonArray("mod_rollups");
        }
        return null;
    }

    private static void addDatapackContext(
            List<JsonObject> findings, Map<String, AdviceDecision> world, SparkWorldRules.Inputs wi) {
        AdviceDecision row = world.get(SparkWorldRules.DATAPACKS);
        if (!SparkWorldRules.fires(row) || wi.datapackTotal() == null || wi.datapackTotal() <= 0
                || wi.datapackWorldOrUnknown() == null) {
            return;
        }
        int total = wi.datapackTotal();
        int worldOrUnknown = wi.datapackWorldOrUnknown();
        findings.add(richFinding(
                "spark.context.datapacks",
                "datapack_context",
                SparkWorldRules.severity(row),
                "contextual",
                RulebookText.say("text.spark.datapacks_title", RulebookText.values()),
                RulebookText.say("text.spark.datapacks_detail", RulebookText.values("total", String.valueOf(total), "unknown", String.valueOf(worldOrUnknown))),
                List.of(
                        evidence("datapack_count", total, "datapacks", "context.datapacks"),
                        evidence("world_or_unknown_datapacks", worldOrUnknown, "datapacks", "context.datapacks")),
                List.of(RulebookText.say("text.spark.datapacks_limit", RulebookText.values()))));
    }

    private static boolean hasFindingId(List<JsonObject> findings, String id) {
        for (JsonObject finding : findings) {
            if (id.equals(Json.str(finding, "id", null))) {
                return true;
            }
        }
        return false;
    }

    private static String shortEntityId(String id) {
        if (id == null) {
            return "unknown";
        }
        int colon = id.indexOf(':');
        return colon >= 0 && colon + 1 < id.length() ? id.substring(colon + 1) : id;
    }

    private static void addUnresolvedAttribution(
            List<JsonObject> findings, Map<String, AdviceDecision> world, SparkWorldRules.Inputs wi) {
        AdviceDecision row = world.get(SparkWorldRules.UNRESOLVED);
        if (!SparkWorldRules.fires(row) || wi.unresolvedPct() == null) {
            return;
        }
        double unresolved = wi.unresolvedPct();
        findings.add(richFinding(
                "spark.attribution.unresolved",
                "attribution",
                SparkWorldRules.severity(row),
                "observed",
                RulebookText.say("text.spark.unresolved_title", RulebookText.values()),
                RulebookText.say("text.spark.unresolved_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", unresolved))),
                List.of(evidence("own_pct", unresolved, "percent", "source_rollups.unknown_native")),
                List.of(
                        RulebookText.say("text.spark.unresolved_limit_native", RulebookText.values()),
                        RulebookText.say("text.spark.unresolved_limit_names", RulebookText.values()))));
    }

    private static void addSystemEvidence(
            List<JsonObject> findings,
            List<JsonObject> recommendations,
            Map<String, AdviceDecision> world,
            SparkWorldRules.Inputs wi,
            Map<String, AdviceDecision> recs) {
        Double process = wi.cpuProcess();
        Double host = wi.cpuHost();
        Double tps = wi.tps();
        Double mspt = wi.msptP95OfContext();
        AdviceDecision cpuRow = world.get(SparkWorldRules.CPU);
        if (SparkWorldRules.fires(cpuRow) && process != null && host != null) {
            boolean hostMore = "host_more".equals(SparkWorldRules.variant(cpuRow));
            findings.add(richFinding(
                    "spark.system.cpu-pressure",
                    "cpu_pressure",
                    SparkWorldRules.severity(cpuRow),
                    hostMore ? "contextual" : "observed",
                    hostMore
                            ? RulebookText.say("text.spark.cpu_title_host_more", RulebookText.values())
                            : RulebookText.say("text.spark.cpu_title_high", RulebookText.values()),
                    RulebookText.say("text.spark.cpu_detail", RulebookText.values("process", String.format(Locale.US, "%.0f", process), "host", String.format(Locale.US, "%.0f", host))),
                    List.of(
                            evidence("process_1m", process, "percent", "system.cpu"),
                            evidence("system_1m", host, "percent", "system.cpu")),
                    List.of(RulebookText.say("text.spark.cpu_limit", RulebookText.values()))));
        }
        AdviceDecision tickRow = world.get(SparkWorldRules.TICK_VS_CPU);
        if (SparkWorldRules.fires(tickRow) && process != null) {
            findings.add(richFinding(
                    "spark.system.tick-vs-cpu",
                    "tick_vs_cpu",
                    SparkWorldRules.severity(tickRow),
                    "correlated",
                    RulebookText.say("text.spark.tick_vs_cpu_title", RulebookText.values()),
                    RulebookText.say("text.spark.tick_vs_cpu_detail", RulebookText.values("process", String.format(Locale.US, "%.0f", process))),
                    List.of(
                            evidence("process_1m", process, "percent", "system.cpu"),
                            evidence("tps_1m", tps != null ? tps : 0, "ticks_per_second", "context"),
                            evidence("mspt_p95_1m", mspt != null ? mspt : 0, "milliseconds", "context")),
                    List.of(
                            RulebookText.say("text.spark.tick_vs_cpu_limit_thread", RulebookText.values()),
                            RulebookText.say("text.spark.tick_vs_cpu_limit_cause", RulebookText.values()))));
        }
        Double swapUsed = wi.swapUsed();
        Double swapTotal = wi.swapTotal();
        AdviceDecision swapRow = world.get(SparkWorldRules.SWAP);
        if (SparkWorldRules.fires(swapRow) && swapUsed != null) {
            findings.add(richFinding(
                    "spark.system.swap-pressure",
                    "swap_pressure",
                    SparkWorldRules.severity(swapRow),
                    "contextual",
                    RulebookText.say("text.spark.swap_title", RulebookText.values()),
                    RulebookText.say("text.spark.swap_detail", RulebookText.values("used", String.format(Locale.US, "%.2f", swapUsed), "total", swapTotal != null
                                    ? RulebookText.say("text.spark.swap_total", RulebookText.values("total", String.format(Locale.US, "%.2f", swapTotal)))
                                    : "")),
                    List.of(
                            evidence("swap_used_gb", swapUsed, "gib", "system.memory"),
                            evidence("swap_total_gb", swapTotal != null ? swapTotal : 0, "gib", "system.memory")),
                    List.of(
                            RulebookText.say("text.spark.swap_limit_owner", RulebookText.values()),
                            RulebookText.say("text.spark.swap_limit_snapshot", RulebookText.values()))));
            AdviceDecision swapRec = recs.get(SparkRecRules.SWAP);
            if (SparkRecRules.fires(swapRec)) {
                recommendations.add(prioritizedRecommendation(
                    "spark.host.check-swap",
                    SparkRecRules.severity(swapRec),
                    "host",
                    "contextual",
                    55,
                    RulebookText.say("text.spark.swap_rec_title", RulebookText.values()),
                    RulebookText.say("text.spark.swap_rec_detail", RulebookText.values("used", String.format(Locale.US, "%.1f", swapUsed))),
                    RulebookText.say("text.spark.swap_rec_why", RulebookText.values()),
                    List.of(evidence("swap_used_gb", swapUsed, "gib", "system.memory")),
                    List.of(RulebookText.say("text.spark.swap_rec_limit", RulebookText.values())),
                    List.of(
                            RulebookText.say("text.spark.swap_rec_step_check", RulebookText.values()),
                            RulebookText.say("text.spark.swap_rec_step_others", RulebookText.values()),
                            RulebookText.say("text.spark.swap_rec_step_room", RulebookText.values())),
                    null,
                    "spark.system.swap-pressure"));
            }
        }
        Double collections = wi.gcCollections();
        AdviceDecision gcRow = world.get(SparkWorldRules.GC);
        if (SparkWorldRules.fires(gcRow) && collections != null) {
            findings.add(richFinding(
                    "spark.system.gc-context",
                    "gc_context",
                    SparkWorldRules.severity(gcRow),
                    "observed",
                    RulebookText.say("text.spark.gc_title", RulebookText.values()),
                    RulebookText.say("text.spark.gc_detail", RulebookText.values("count", String.format(Locale.US, "%.0f", collections))),
                    List.of(evidence("total_collections", collections, "collections", "system.gc")),
                    List.of(RulebookText.say("text.spark.gc_limit", RulebookText.values()))));
        }
    }

    private static void addConfigContext(
            List<JsonObject> findings, Map<String, AdviceDecision> world, SparkWorldRules.Inputs wi) {
        Integer view = wi.view();
        Integer simulation = wi.simulation();
        Integer idle = wi.idle();
        Integer broadcast = wi.broadcast();
        Integer chained = wi.chained();

        AdviceDecision distanceRow = world.get(SparkWorldRules.DISTANCE);
        if (SparkWorldRules.fires(distanceRow) && (view != null || simulation != null)) {
            List<JsonObject> evidence = new ArrayList<>();
            if (view != null) {
                evidence.add(evidence("view-distance", view, "chunks", "capture.selected_server_properties"));
            }
            if (simulation != null) {
                evidence.add(evidence("simulation-distance", simulation, "chunks", "capture.selected_server_properties"));
            }
            findings.add(richFinding(
                    "spark.context.distance-settings",
                    "config_context",
                    SparkWorldRules.severity(distanceRow),
                    "contextual",
                    RulebookText.say("text.spark.distance_title", RulebookText.values()),
                    RulebookText.say("text.spark.distance_detail", RulebookText.values()),
                    evidence,
                    List.of(RulebookText.say("text.spark.distance_limit", RulebookText.values()))));
        }
        AdviceDecision idleRow = world.get(SparkWorldRules.IDLE);
        if (SparkWorldRules.fires(idleRow) && idle != null) {
            findings.add(richFinding(
                    "spark.context.idle-timeout",
                    "config_context",
                    SparkWorldRules.severity(idleRow),
                    "contextual",
                    RulebookText.say("text.spark.idle_timeout_title", RulebookText.values()),
                    RulebookText.say("text.spark.idle_timeout_detail", RulebookText.values()),
                    List.of(evidence("player-idle-timeout", idle, "minutes", "capture.selected_server_properties")),
                    List.of(RulebookText.say("text.spark.idle_timeout_limit", RulebookText.values()))));
        }
        AdviceDecision broadcastRow = world.get(SparkWorldRules.BROADCAST);
        if (SparkWorldRules.fires(broadcastRow) && broadcast != null && view != null) {
            findings.add(richFinding(
                    "spark.context.entity-broadcast",
                    "config_context",
                    SparkWorldRules.severity(broadcastRow),
                    "contextual",
                    RulebookText.say("text.spark.broadcast_title", RulebookText.values()),
                    RulebookText.say("text.spark.broadcast_detail", RulebookText.values("view", String.valueOf(view))),
                    List.of(
                            evidence("entity-broadcast-range-percentage", broadcast, "percent",
                                    "capture.selected_server_properties"),
                            evidence("view-distance", view, "chunks", "capture.selected_server_properties")),
                    List.of(RulebookText.say("text.spark.broadcast_limit", RulebookText.values()))));
        }
        AdviceDecision chainedRow = world.get(SparkWorldRules.CHAINED);
        if (SparkWorldRules.fires(chainedRow) && chained != null) {
            findings.add(richFinding(
                    "spark.context.chained-neighbor-updates",
                    "config_context",
                    SparkWorldRules.severity(chainedRow),
                    "contextual",
                    RulebookText.say("text.spark.chained_title", RulebookText.values()),
                    RulebookText.say("text.spark.chained_detail", RulebookText.values("value", String.valueOf(chained))),
                    List.of(evidence("max-chained-neighbor-updates", chained, "updates",
                            "capture.selected_server_properties")),
                    List.of(RulebookText.say("text.spark.chained_limit", RulebookText.values()))));
        }
        AdviceDecision spectatorsRow = world.get(SparkWorldRules.SPECTATORS);
        if (SparkWorldRules.fires(spectatorsRow) && Boolean.TRUE.equals(wi.spectatorsEnabled())) {
            findings.add(richFinding(
                    "spark.context.spectators-generate-chunks",
                    "config_context",
                    SparkWorldRules.severity(spectatorsRow),
                    "contextual",
                    RulebookText.say("text.spark.spectators_title", RulebookText.values()),
                    RulebookText.say("text.spark.spectators_detail", RulebookText.values()),
                    List.of(evidence("spectatorsGenerateChunks", true, null, "context.gamerules")),
                    List.of(RulebookText.say("text.spark.spectators_limit", RulebookText.values()))));
        }
    }

    /** What the recommendation families read: the world inputs plus the capture mode, entity count and Create. */
    static SparkRecRules.Inputs recInputs(JsonObject profile, SparkWorldRules.Inputs wi, boolean allocation,
                                          LimitResolver limits) {
        return new SparkRecRules.Inputs(wi, integer(object(profile, "context"), "world_entities"),
                firstCreateRollup(profile, limits) != null, allocation);
    }

    /** What the entity, system, context, attribution and datapack families read from one profile. */
    static SparkWorldRules.Inputs worldInputs(JsonObject profile, LimitResolver limits) {
        JsonObject context = object(profile, "context");
        JsonObject composition = object(context, "entity_composition");
        Double mspt = number(context, "mspt_p95_1m");
        Double msptMean = number(context, "mspt_mean_1m");
        Double typical = msptMean != null ? msptMean : mspt;
        Double p95 = mspt != null ? mspt : typical;
        JsonObject topShare = object(object(context, "entity_concentration"), "top_n_share_pct");

        boolean hotspotsPresent = context.has("entity_hotspots") && context.get("entity_hotspots").isJsonArray()
                && !context.getAsJsonArray("entity_hotspots").isEmpty();
        Integer topCount = null;
        Integer topTotal = null;
        Boolean topIsMarker = null;
        SparkWorldRules.Scan scan = null;
        if (hotspotsPresent) {
            JsonArray hotspots = context.getAsJsonArray("entity_hotspots");
            JsonObject top = hotspots.get(0).getAsJsonObject();
            topCount = integer(top, "top_count");
            topTotal = integer(top, "total_entities");
            topIsMarker = "minecraft:marker".equals(Json.str(top, "top_type", null));
            scan = scanHotspots(profile, hotspots, SparkWorldRules.ScanCuts.of(limits));
        }

        JsonObject capture = object(profile, "capture");
        JsonObject selected = object(capture, "selected_server_properties");
        // The file name has a dot, so it is a literal key, not a Json path.
        JsonElement propertiesFile = object(capture, "server_configurations").get("server.properties");
        String properties = propertiesFile != null && propertiesFile.isJsonPrimitive()
                ? propertiesFile.getAsString() : null;
        Integer view = selected.has("view-distance")
                ? integer(selected, "view-distance")
                : jsonInteger(properties, "view-distance");
        Integer simulation = selected.has("simulation-distance")
                ? integer(selected, "simulation-distance")
                : jsonInteger(properties, "simulation-distance");
        Integer idle = selected.has("player-idle-timeout")
                ? integer(selected, "player-idle-timeout")
                : jsonInteger(properties, "player-idle-timeout");
        Integer broadcast = selected.has("entity-broadcast-range-percentage")
                ? integer(selected, "entity-broadcast-range-percentage")
                : jsonInteger(properties, "entity-broadcast-range-percentage");
        Integer chained = selected.has("max-chained-neighbor-updates")
                ? integer(selected, "max-chained-neighbor-updates")
                : jsonInteger(properties, "max-chained-neighbor-updates");

        JsonObject system = object(profile, "system");
        JsonObject cpu = object(system, "cpu");
        JsonObject memory = object(system, "memory");

        Boolean spectators = null;
        JsonObject spectatorRule = spectatorGamerule(object(context, "gamerules"));
        if (!spectatorRule.entrySet().isEmpty()) {
            boolean enabled = "true".equalsIgnoreCase(Json.str(spectatorRule, "default", null));
            for (Map.Entry<String, JsonElement> entry : object(spectatorRule, "world_values").entrySet()) {
                if (entry.getValue().isJsonPrimitive() && "true".equalsIgnoreCase(entry.getValue().getAsString())) {
                    enabled = true;
                    break;
                }
            }
            spectators = enabled;
        }

        return new SparkWorldRules.Inputs(
                number(composition, "xp_items_share_pct"),
                number(composition, "glue_share_pct"),
                number(composition, "automation_share_pct"),
                number(composition, "marker_share_pct"),
                number(composition, "dominant_custom_share_pct"),
                integer(composition, "dominant_custom_count"),
                Json.str(object(profile, "verdict"), "grade", null),
                integer(context, "players"),
                typical,
                p95,
                number(topShare, "20"),
                hotspotsPresent, topCount, topTotal, topIsMarker,
                scan,
                datapackCount(profile, false),
                datapackCount(profile, true),
                unresolvedShare(profile),
                number(cpu, "process_1m"),
                number(cpu, "system_1m"),
                number(context, "tps_1m"),
                mspt,
                number(memory, "swap_used_gb"),
                number(memory, "swap_total_gb"),
                number(object(system, "gc"), "total_collections"),
                view, simulation, idle, broadcast, chained,
                spectators,
                profile.has("source_rollups") && profile.get("source_rollups").isJsonArray()
                        ? Double.valueOf(idleOwnPct(profile)) : null,
                ramUsedPct(memory),
                integer(context, "world_entities"));
    }

    /** Physical RAM in use as a percent of the RAM there is, or null when the profile does not say. */
    private static Double ramUsedPct(JsonObject memory) {
        Double used = number(memory, "physical_used_gb");
        Double total = number(memory, "physical_total_gb");
        return used != null && total != null && total > 0 ? used / total * 100.0 : null;
    }

    /** The spectators gamerule entry under either spelling (camelCase or snake_case). */
    private static JsonObject spectatorGamerule(JsonObject gamerules) {
        for (Map.Entry<String, JsonElement> entry : gamerules.entrySet()) {
            if ("spectatorsgeneratechunks".equals(entry.getKey().replace("_", "").toLowerCase(java.util.Locale.ROOT))
                    && entry.getValue().isJsonObject()) {
                return entry.getValue().getAsJsonObject();
            }
        }
        return new JsonObject();
    }

    /** Busy chunks far from every player, and busy chunks in a dimension with no player. */
    private static SparkWorldRules.Scan scanHotspots(JsonObject profile, JsonArray hotspots,
                                                     SparkWorldRules.ScanCuts cuts) {
        Integer viewDistance = null;
        JsonObject selected = object(object(profile, "capture"), "selected_server_properties");
        if (selected.has("view-distance")) {
            viewDistance = integer(selected, "view-distance");
        }
        int threshold = cuts.threshold(viewDistance);
        int distant = 0;
        int unattended = 0;
        Integer worstDistance = null;
        Set<String> unattendedDimensions = new LinkedHashSet<>();
        for (JsonElement element : hotspots) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject hotspot = element.getAsJsonObject();
            Integer distance = integer(hotspot, "nearest_player_chunk_distance");
            Integer entitiesAt = integer(hotspot, "total_entities");
            Integer sameDimPlayers = integer(hotspot, "same_dimension_players");
            if (entitiesAt == null || entitiesAt < cuts.floorEntities()) {
                continue;
            }
            boolean noPlayersInDimension = sameDimPlayers != null
                    ? sameDimPlayers == 0
                    : distance == null;
            if (noPlayersInDimension) {
                unattended++;
                String dimension = Json.str(hotspot, "dimension", null);
                if (dimension != null) {
                    unattendedDimensions.add(dimension);
                }
            } else if (distance != null && distance >= threshold) {
                distant++;
                if (worstDistance == null || distance > worstDistance) {
                    worstDistance = distance;
                }
            }
        }
        return new SparkWorldRules.Scan(distant, unattended, worstDistance, threshold, unattendedDimensions);
    }

    /** The datapack rows (not the truncation marker), or the ones from the world or of unknown source. Null if none. */
    private static Integer datapackCount(JsonObject profile, boolean worldOrUnknownOnly) {
        JsonArray datapacks = null;
        JsonObject context = object(profile, "context");
        if (context.has("datapacks") && context.get("datapacks").isJsonArray()) {
            datapacks = context.getAsJsonArray("datapacks");
        } else {
            JsonObject capture = object(profile, "capture");
            if (capture.has("datapacks") && capture.get("datapacks").isJsonArray()) {
                datapacks = capture.getAsJsonArray("datapacks");
            }
        }
        if (datapacks == null || datapacks.isEmpty()) {
            return null;
        }
        int total = 0;
        int worldOrUnknown = 0;
        for (JsonElement element : datapacks) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject row = element.getAsJsonObject();
            if ("_truncated".equals(Json.str(row, "id", null))) {
                continue;
            }
            total++;
            String source = strOr(row, "source", "unknown");
            if ("world".equalsIgnoreCase(source) || "unknown".equalsIgnoreCase(source)) {
                worldOrUnknown++;
            }
        }
        return worldOrUnknownOnly ? worldOrUnknown : total;
    }

    /** Own share of the sources nobody could name (unknown, native); null when the profile has no source rollups. */
    private static Double unresolvedShare(JsonObject profile) {
        if (!profile.has("source_rollups") || !profile.get("source_rollups").isJsonArray()) {
            return null;
        }
        double unresolved = 0;
        for (JsonElement element : profile.getAsJsonArray("source_rollups")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject row = element.getAsJsonObject();
            String id = Json.str(row, "mod_id", null);
            if ("unknown".equals(id) || "native".equals(id)) {
                unresolved += ownPct(row);
            }
        }
        return unresolved;
    }

    private static JsonObject evidenceSummary(
            JsonObject profile, List<JsonObject> findings, List<JsonObject> recommendations) {
        JsonObject out = new JsonObject();
        JsonObject verdict = object(profile, "verdict");
        String happened = Json.str(verdict, "headline", null);
        out.addProperty("what_happened", happened != null ? happened : RulebookText.say("text.spark.evidence_summary_what_fallback", RulebookText.values()));
        JsonObject whyFinding = preferredFinding(findings);
        out.addProperty("why_watchtower_says_this",
                whyFinding == null
                        ? RulebookText.say("text.spark.evidence_summary_why_none", RulebookText.values())
                        : strOr(whyFinding, "detail", RulebookText.say("text.spark.evidence_summary_why_fallback", RulebookText.values())));
        JsonObject nextRec = preferredRecommendation(recommendations);
        out.addProperty("do_this_next",
                nextRec == null
                        ? RulebookText.say("text.spark.evidence_summary_next_none", RulebookText.values())
                        : strOr(nextRec, "title", RulebookText.say("text.spark.evidence_summary_next_fallback", RulebookText.values())));
        out.addProperty("what_this_cannot_prove",
                RulebookText.say("text.spark.evidence_summary_cannot_prove", RulebookText.values()));
        return out;
    }

    private static JsonObject preferredFinding(List<JsonObject> findings) {
        JsonObject best = null;
        int bestRank = Integer.MIN_VALUE;
        for (JsonObject finding : findings) {
            String id = Json.str(finding, "id", null);
            if ("spark.capture.mode".equals(id)) {
                continue;
            }
            int rank = severityRank(Json.str(finding, "severity", null)) * 10 + confidenceRank(Json.str(finding, "confidence", null));
            if (rank > bestRank) {
                bestRank = rank;
                best = finding;
            }
        }
        return best != null ? best : (findings.isEmpty() ? null : findings.get(0));
    }

    private static JsonObject preferredRecommendation(List<JsonObject> recommendations) {
        JsonObject best = null;
        int bestRank = Integer.MIN_VALUE;
        for (JsonObject recommendation : recommendations) {
            Integer priority = integer(recommendation, "priority");
            String category = strOr(recommendation, "category", "");
            int categoryBoost = switch (category) {
                case "entities" -> 30;
                case "mod" -> 25;
                case "host" -> 20;
                case "config" -> 15;
                default -> 0;
            };
            int rank = (priority != null ? priority : 0)
                    + severityRank(Json.str(recommendation, "severity", null)) * 10
                    + confidenceRank(Json.str(recommendation, "confidence", null))
                    + categoryBoost;
            if (rank > bestRank) {
                bestRank = rank;
                best = recommendation;
            }
        }
        return best;
    }

    /** 4 critical, 3 warning, 2 info, 1 unknown or null. Unknown stays below info here, as before. */
    static int severityRank(String severity) {
        return SeverityOrder.rank(severity) + 1;
    }

    private static int confidenceRank(String confidence) {
        if ("observed".equals(confidence)) {
            return 3;
        }
        if ("correlated".equals(confidence)) {
            return 2;
        }
        return 1;
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent != null && parent.has(key) && parent.get(key).isJsonObject()
                ? parent.getAsJsonObject(key) : new JsonObject();
    }

    private static Integer jsonInteger(String json, String key) {
        try {
            JsonObject parsed = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            return integer(parsed, key);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String capitalize(String value) {
        return value == null || value.isBlank()
                ? ""
                : Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    /**
     * Merges log-based {@code mod_recommendations} into an enriched spark profile (facts-time second pass).
     */
    public static void mergeModRecommendations(JsonObject profile, JsonArray modRecs,
            LimitResolver limits) {
        mergeModRecommendations(profile, modRecs, limits, null);
    }

    /** Same, and each log-row answer is also put in {@code sink} (family, ":", mod id) when it is not null. */
    static void mergeModRecommendations(JsonObject profile, JsonArray modRecs,
            LimitResolver limits, Map<String, AdviceDecision> sink) {
        if (profile == null || modRecs == null || modRecs.isEmpty()) {
            return;
        }
        if (!profile.has("recommendations")) {
            return;
        }
        Set<String> suspectMods = collectSuspectMods(profile, limits);
        if (suspectMods.isEmpty()) {
            return;
        }

        JsonArray recommendations = profile.getAsJsonArray("recommendations");
        JsonArray findings = profile.has("key_findings")
                ? profile.getAsJsonArray("key_findings")
                : new JsonArray();

        for (String modId : suspectMods) {
            JsonObject modRec = findModRec(modRecs, modId);
            if (modRec == null) {
                continue;
            }
            JsonObject sparkRec = findSparkModRec(recommendations, modId);
            if (sparkRec != null) {
                mergeIntoRecommendation(sparkRec, modRec);
            } else if (logReviewDecided(modRec, limits, sink)) {
                recommendations.add(buildFromModRec(modRec));
            }
            addLogFinding(findings, modRec, limits, sink);
        }

        profile.add("key_findings", findings);
        profile.add("recommendations", recommendations);
    }

    private static Set<String> collectSuspectMods(JsonObject profile, LimitResolver limits) {
        Set<String> mods = new LinkedHashSet<>();
        double ownShareCut = SparkCuts.of(limits).ownShare();
        if (profile.has("mod_hints")) {
            for (JsonElement el : profile.getAsJsonArray("mod_hints")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("mod_id")) {
                    String modId = el.getAsJsonObject().get("mod_id").getAsString();
                    if (!isPlatformSource(modId, limits)) {
                        mods.add(modId);
                    }
                }
            }
        }
        if (profile.has("mod_rollups")) {
            for (JsonElement el : profile.getAsJsonArray("mod_rollups")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                String modId = row.has("mod_id") ? row.get("mod_id").getAsString() : null;
                double pct = row.has("pct") ? row.get("pct").getAsDouble() : 0;
                if (modId != null && pct >= ownShareCut && !isPlatformSource(modId, limits)) {
                    mods.add(modId);
                }
            }
        }
        return mods;
    }

    private static JsonObject findModRec(JsonArray modRecs, String modId) {
        for (JsonElement el : modRecs) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject rec = el.getAsJsonObject();
            if (modId.equals(Json.str(rec, "mod_id", null))) {
                return rec;
            }
        }
        return null;
    }

    private static JsonObject findSparkModRec(JsonArray recommendations, String modId) {
        for (JsonElement el : recommendations) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject rec = el.getAsJsonObject();
            if ("mod".equals(Json.str(rec, "category", null)) && modId.equals(Json.str(rec, "mod_id", null))) {
                return rec;
            }
        }
        return null;
    }

    private static void mergeIntoRecommendation(JsonObject sparkRec, JsonObject modRec) {
        sparkRec.addProperty("linked_mod_rec", true);
        sparkRec.addProperty("confidence", "correlated");
        String fix = Json.str(modRec, "fix", null);
        String why = Json.str(modRec, "why", null);
        String detail = Json.str(sparkRec, "detail", null);
        StringBuilder detailBuilder = new StringBuilder(detail != null ? detail : "");
        if (why != null && !why.isBlank() && (detail == null || !detail.contains(why))) {
            if (detailBuilder.length() > 0) {
                detailBuilder.append(" ");
            }
            detailBuilder.append(why);
        }
        if (fix != null && !fix.isBlank() && (detail == null || !detail.contains(fix))) {
            if (detailBuilder.length() > 0) {
                detailBuilder.append(" ");
            }
            detailBuilder.append(fix);
        }
        if (detailBuilder.length() > 0) {
            sparkRec.addProperty("detail", detailBuilder.toString().trim());
        }
        JsonArray actions = sparkRec.has("actions") ? sparkRec.getAsJsonArray("actions") : new JsonArray();
        Set<String> seen = new HashSet<>();
        for (JsonElement el : actions) {
            seen.add(el.getAsString());
        }
        if (modRec.has("fix_steps") && modRec.get("fix_steps").isJsonArray()) {
            for (JsonElement step : modRec.getAsJsonArray("fix_steps")) {
                String s = step.getAsString();
                if (seen.add(s)) {
                    actions.add(s);
                }
            }
        }
        sparkRec.add("actions", actions);
        if (!sparkRec.has("reversible_actions")) {
            sparkRec.add("reversible_actions", strings(List.of(
                    RulebookText.say("text.spark.logrec_backup_step", RulebookText.values()),
                    RulebookText.say("text.spark.logrec_restore_step", RulebookText.values()))));
        }
        JsonArray evidence = sparkRec.has("evidence") ? sparkRec.getAsJsonArray("evidence") : new JsonArray();
        if (!hasEvidence(evidence, "log_hits", "watchtower_log_scan")) {
            JsonObject logEvidence = evidence("log_hits",
                    modRec.has("count") ? modRec.get("count").getAsInt() : 0,
                    "events", "watchtower_log_scan");
            evidence.add(logEvidence);
        }
        sparkRec.add("evidence", evidence);
    }

    private static boolean isSevereModRec(JsonObject modRec) {
        String severity = Json.str(modRec, "severity", null);
        return "warning".equals(severity) || "critical".equals(severity);
    }

    /** The rule family spark.logs-review decides whether a log rec with no Spark card gets a review card. */
    private static boolean logReviewDecided(JsonObject modRec, LimitResolver limits, Map<String, AdviceDecision> sink) {
        SparkSourceRules.Mod mod = new SparkSourceRules.Mod(Json.str(modRec, "mod_id", null), 0, null, 0, isSevereModRec(modRec));
        return !SparkSourceRules.decide(mod, Set.of(SparkSourceRules.LOGS_REVIEW), limits, sink)
                .get(SparkSourceRules.LOGS_REVIEW).verdict().isEmpty();
    }

    private static JsonObject buildFromModRec(JsonObject modRec) {
        String modId = Json.str(modRec, "mod_id", null);
        String title = Json.str(modRec, "fix", null);
        if (title == null || title.isBlank()) {
            title = RulebookText.say("text.spark.logrec_title_default", RulebookText.values("mod", modId));
        }
        List<String> actions = new ArrayList<>();
        if (modRec.has("fix_steps") && modRec.get("fix_steps").isJsonArray()) {
            for (JsonElement step : modRec.getAsJsonArray("fix_steps")) {
                actions.add(step.getAsString());
            }
        }
        String severity = Json.str(modRec, "severity", null);
        if ("warning".equals(severity)) {
            severity = "warn";
        }
        if (severity == null) {
            severity = "warn";
        }
        JsonObject rec = rec(severity, "mod", title, strOr(modRec, "why", title), actions, modId);
        rec.addProperty("id", modRowId("spark.logs.review", modId));
        rec.addProperty("rule_id", "spark.logs.review");
        rec.addProperty("confidence", "correlated");
        JsonArray evidence = new JsonArray();
        evidence.add(evidence("log_hits", modRec.has("count") ? modRec.get("count").getAsInt() : 0,
                "events", "watchtower_log_scan"));
        rec.add("evidence", evidence);
        JsonArray limitations = new JsonArray();
        limitations.add(RulebookText.say("text.spark.logrec_limit", RulebookText.values()));
        rec.add("limitations", limitations);
        rec.add("reversible_actions", strings(List.of(
                RulebookText.say("text.spark.logrec_backup_step", RulebookText.values()),
                RulebookText.say("text.spark.logrec_restore_step", RulebookText.values()))));
        rec.addProperty("linked_mod_rec", true);
        return rec;
    }

    private static void addLogFinding(JsonArray findings, JsonObject modRec, LimitResolver limits,
            Map<String, AdviceDecision> sink) {
        int count = modRec.has("count") ? modRec.get("count").getAsInt() : 0;
        String modId = Json.str(modRec, "mod_id", null);
        String category = Json.str(modRec, "category", null);
        if (modId == null) {
            return;
        }
        AdviceDecision said = SparkSourceRules.decide(new SparkSourceRules.Mod(modId, 0, null, Math.max(count, 0), false),
                Set.of(SparkSourceRules.LOGS_OBSERVED), limits, sink).get(SparkSourceRules.LOGS_OBSERVED);
        if (said.verdict().isEmpty()) {
            return;
        }
        String title = RulebookText.say("text.spark.logs_title", RulebookText.values("mod", modId));
        String detail = category != null
                ? RulebookText.say("text.spark.logs_detail_category", RulebookText.values("category", category.replace('_', ' '), "count", String.valueOf(count)))
                : RulebookText.say("text.spark.logs_detail_count", RulebookText.values("count", String.valueOf(count)));
        for (JsonElement el : findings) {
            if (el.isJsonObject() && title.equals(Json.str(el.getAsJsonObject(), "title", null))) {
                return;
            }
        }
        findings.add(modRow(richFinding(
                modRowId("spark.logs.observed", modId),
                "mod_logs",
                severityOf(said),
                "correlated",
                title,
                detail,
                List.of(evidence("log_hits", count, "events", "watchtower_log_scan")),
                List.of(RulebookText.say("text.spark.logs_limit", RulebookText.values()))),
                "spark.logs.observed", modId));
    }

    private static JsonObject richFinding(
            String id,
            String kind,
            String severity,
            String confidence,
            String title,
            String detail,
            List<JsonObject> evidence,
            List<String> limitations) {
        JsonObject out = finding(kind, severity, title, detail);
        out.addProperty("id", id);
        out.addProperty("rule_id", id);
        out.addProperty("confidence", confidence);
        out.add("evidence", jsonObjects(evidence));
        out.add("limitations", strings(limitations));
        return out;
    }

    private static void addSmartModRecommendation(
            JsonObject profile,
            List<JsonObject> findings,
            List<JsonObject> recommendations,
            LimitResolver limits,
            Map<String, AdviceDecision> sink) {
        JsonObject topMod = firstNonPlatformRollup(profile, limits);
        if (topMod == null) {
            return;
        }
        String modId = Json.str(topMod, "mod_id", null);
        if (modId == null) {
            return;
        }
        double pct = ownPct(topMod);
        double involvement = topMod.has("involvement_pct") ? topMod.get("involvement_pct").getAsDouble() : 0;
        String topMethod = strOr(topMod, "top_label", "unavailable");
        List<JsonObject> evidence = new ArrayList<>();
        evidence.add(evidence("own_pct", pct, "percent", "source_rollups"));
        evidence.add(evidence("top_method", topMethod, null, "source_rollups"));
        if (involvement > 0) {
            evidence.add(evidence("involvement_pct", involvement, "percent", "source_rollups"));
        }

        SparkCuts cuts = SparkCuts.of(limits);
        Map<String, AdviceDecision> said = SparkSourceRules.decide(
                SparkSourceRules.Mod.of(modId, pct, topMod.has("involvement_pct") ? involvement : null),
                Set.of(SparkSourceRules.OWN_SHARE, SparkSourceRules.COMPARE), limits, sink);
        AdviceDecision share = said.get(SparkSourceRules.OWN_SHARE);
        AdviceDecision compare = said.get(SparkSourceRules.COMPARE);
        boolean createFamily = SparkSourceRules.isCreateMod(modId, limits);
        String ownShareRowId = null;
        if (!share.verdict().isEmpty()) {
            ownShareRowId = modRowId("spark.source.own-share", modId);
            findings.add(ownShareFinding(ownShareRowId, modId, pct, topMethod, evidence, severityOf(share)));
        }
        if (compare.verdict().isEmpty()) {
            return;
        }

        JsonObject composition = object(object(profile, "context"), "entity_composition");
        Double automationShare = number(composition, "automation_share_pct");
        Double itemShare = number(composition, "item_share_pct");
        Double glueShare = number(composition, "glue_share_pct");
        boolean worldCrowded = (automationShare != null && automationShare >= 35)
                || (itemShare != null && itemShare >= 30)
                || (glueShare != null && glueShare >= 12);

        String title;
        String detail;
        String why;
        List<String> steps = new ArrayList<>();
        int priority;
        String severity = severityOf(compare);

        if (createFamily) {
            String methodHint = createMethodHint(topMethod);
            if (worldCrowded) {
                title = RulebookText.say("text.spark.create_farms_title", RulebookText.values());
                detail = involvement >= 25
                        ? RulebookText.say("text.spark.create_farms_detail_involved", RulebookText.values("pct", String.format(Locale.US, "%.1f", pct), "involvement", String.format(Locale.US, "%.0f", involvement)))
                        : RulebookText.say("text.spark.create_farms_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", pct)));
                why = RulebookText.say("text.spark.create_farms_why", RulebookText.values());
                priority = 70;
                steps.add(RulebookText.say("text.spark.create_farms_step_visit", RulebookText.values()));
                steps.add(itemShare != null && itemShare >= 30
                        ? RulebookText.say("text.spark.create_farms_step_pause_items", RulebookText.values())
                        : RulebookText.say("text.spark.create_farms_step_pause_mixed", RulebookText.values()));
                steps.add(RulebookText.say("text.spark.create_farms_step_profile", RulebookText.values()));
            } else if (methodHint != null) {
                title = RulebookText.say("text.spark.create_hot_title", RulebookText.values("method", shortMethod(topMethod)));
                detail = RulebookText.say("text.spark.create_hot_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", pct), "method", topMethod, "hint", methodHint));
                why = RulebookText.say("text.spark.create_hot_why", RulebookText.values());
                priority = 75;
                steps.add(RulebookText.say("text.spark.create_hot_step_find", RulebookText.values("method", shortMethod(topMethod))));
                steps.add(methodHint);
                steps.add(RulebookText.say("text.spark.create_hot_step_capture", RulebookText.values()));
            } else {
                title = RulebookText.say("text.spark.create_inspect_title", RulebookText.values());
                detail = RulebookText.say("text.spark.create_inspect_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", pct), "method", topMethod));
                why = RulebookText.say("text.spark.create_inspect_why", RulebookText.values());
                priority = 65;
                steps.add(RulebookText.say("text.spark.create_inspect_step_jump", RulebookText.values()));
                steps.add(RulebookText.say("text.spark.create_inspect_step_find", RulebookText.values()));
                steps.add(RulebookText.say("text.spark.create_inspect_step_disable", RulebookText.values()));
            }
        } else if (SparkSourceRules.isSableMod(modId, limits)) {
            title = RulebookText.say("text.spark.sable_title", RulebookText.values());
            detail = RulebookText.say("text.spark.sable_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", pct), "method", topMethod));
            why = RulebookText.say("text.spark.sable_why", RulebookText.values());
            priority = 80;
            steps.add(RulebookText.say("text.spark.sable_step_note", RulebookText.values("method", shortMethod(topMethod))));
            steps.add(RulebookText.say("text.spark.sable_step_check", RulebookText.values()));
            steps.add(RulebookText.say("text.spark.sable_step_change", RulebookText.values()));
        } else {
            title = RulebookText.say("text.spark.mod_test_title", RulebookText.values("mod", modId, "method", shortMethod(topMethod)));
            detail = RulebookText.say("text.spark.mod_test_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", pct), "mod", modId, "method", topMethod));
            why = RulebookText.say("text.spark.mod_test_why", RulebookText.values("mod", modId));
            priority = pct >= cuts.ownShareWarn() ? 80 : 60;
            steps.add(RulebookText.say("text.spark.mod_test_step_note", RulebookText.values("mod", modId)));
            steps.add(RulebookText.say("text.spark.mod_test_step_change", RulebookText.values("method", shortMethod(topMethod), "mod", modId)));
            steps.add(RulebookText.say("text.spark.mod_test_step_restore", RulebookText.values()));
        }

        recommendations.add(modRow(prioritizedRecommendation(
                modRowId("spark.compare.mod", modId),
                severity,
                "mod",
                "observed",
                priority,
                title,
                detail,
                why,
                evidence,
                List.of(RulebookText.say("text.spark.compare_limit", RulebookText.values())),
                steps,
                modId,
                ownShareRowId), "spark.compare.mod", modId));
    }

    private static JsonObject ownShareFinding(String rowId, String modId, double pct, String topMethod,
            List<JsonObject> evidence, String severity) {
        return modRow(richFinding(
                rowId,
                "source_share",
                severity,
                "observed",
                RulebookText.say("text.spark.source_share_title", RulebookText.values("mod", modId)),
                RulebookText.say("text.spark.source_share_detail", RulebookText.values("pct", String.format(Locale.US, "%.1f", pct), "mod", modId, "method", topMethod)),
                evidence,
                List.of(
                        RulebookText.say("text.spark.source_share_limit_proof", RulebookText.values()),
                        RulebookText.say("text.spark.source_share_limit_sampling", RulebookText.values()))),
                "spark.source.own-share", modId);
    }

    /**
     * Q1: every other platform-free mod at the large-share cut or above gets its own-share row too. The top mod's
     * row, and its compare card, are added by {@link #addSmartModRecommendation}.
     */
    private static void addOtherOwnShareFindings(JsonObject profile, List<JsonObject> findings,
            LimitResolver limits, Map<String, AdviceDecision> sink) {
        JsonObject topMod = firstNonPlatformRollup(profile, limits);
        JsonArray rollups = rollupsOf(profile);
        if (topMod == null || rollups == null) {
            return;
        }
        Set<String> seen = new HashSet<>();
        seen.add(Json.str(topMod, "mod_id", null));
        for (JsonElement element : rollups) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject row = element.getAsJsonObject();
            String modId = Json.str(row, "mod_id", null);
            if (modId == null || isPlatformSource(modId, limits) || !seen.add(modId)) {
                continue;
            }
            double pct = ownPct(row);
            AdviceDecision d = SparkSourceRules.decide(SparkSourceRules.Mod.of(modId, pct, number(row, "involvement_pct")),
                    Set.of(SparkSourceRules.OWN_SHARE), limits, sink).get(SparkSourceRules.OWN_SHARE);
            if (d.verdict().isEmpty()) {
                continue;
            }
            String topMethod = strOr(row, "top_label", "unavailable");
            List<JsonObject> evidence = new ArrayList<>();
            evidence.add(evidence("own_pct", pct, "percent", "source_rollups"));
            evidence.add(evidence("top_method", topMethod, null, "source_rollups"));
            if (row.has("involvement_pct") && row.get("involvement_pct").getAsDouble() > 0) {
                evidence.add(evidence("involvement_pct", row.get("involvement_pct").getAsDouble(), "percent", "source_rollups"));
            }
            findings.add(ownShareFinding(modRowId("spark.source.own-share", modId), modId, pct, topMethod, evidence,
                    severityOf(d)));
        }
    }

    private static void addSmartConfigRecommendation(
            List<JsonObject> findings,
            List<JsonObject> recommendations,
            Map<String, AdviceDecision> recs,
            SparkWorldRules.Inputs wi,
            Integer entities) {
        // Prefer world/mod next steps when they already exist at high priority.
        boolean hasStrongWorldOrMod = false;
        for (JsonObject rec : recommendations) {
            Integer priority = integer(rec, "priority");
            String category = Json.str(rec, "category", null);
            if (priority != null && priority >= 70
                    && ("entities".equals(category) || "mod".equals(category))) {
                hasStrongWorldOrMod = true;
                break;
            }
        }

        Integer view = wi.view();
        Integer simulation = wi.simulation();
        Integer idle = wi.idle();
        Integer broadcast = wi.broadcast();
        Integer chained = wi.chained();

        boolean unattended = hasFindingId(findings, "spark.entity.unattended-hotspots");

        record ConfigCandidate(int score, String id, String severity, String title, String detail, String why,
                               List<JsonObject> evidence, List<String> steps, String relatedFinding) {
        }

        List<ConfigCandidate> candidates = new ArrayList<>();
        AdviceDecision viewRow = recs.get(SparkRecRules.VIEW);
        if (SparkRecRules.fires(viewRow) && view != null) {
            int suggested = Math.max(8, view - 2);
            candidates.add(new ConfigCandidate(
                    40 + (view - 16) * 3,
                    "spark.compare.view-distance",
                    SparkRecRules.severity(viewRow),
                    RulebookText.say("text.spark.config_view_title", RulebookText.values("view", String.valueOf(view))),
                    RulebookText.say("text.spark.config_view_detail", RulebookText.values("view", String.valueOf(view), "suggested", String.valueOf(suggested))),
                    RulebookText.say("text.spark.config_view_why", RulebookText.values()),
                    List.of(evidence("view-distance", view, "chunks", "capture.selected_server_properties")),
                    List.of(
                            RulebookText.say("text.spark.config_backup_step", RulebookText.values()),
                            RulebookText.say("text.spark.config_view_step_set", RulebookText.values("suggested", String.valueOf(suggested))),
                            RulebookText.say("text.spark.config_view_step_restore", RulebookText.values("view", String.valueOf(view)))),
                    hasFindingId(findings, "spark.context.distance-settings")
                            ? "spark.context.distance-settings" : null));
        }
        AdviceDecision simulationRow = recs.get(SparkRecRules.SIMULATION);
        if (SparkRecRules.fires(simulationRow) && simulation != null) {
            int suggested = Math.max(6, simulation - 2);
            candidates.add(new ConfigCandidate(
                    35 + (simulation - 12) * 3,
                    "spark.compare.simulation-distance",
                    SparkRecRules.severity(simulationRow),
                    RulebookText.say("text.spark.config_simulation_title", RulebookText.values("simulation", String.valueOf(simulation))),
                    RulebookText.say("text.spark.config_simulation_detail", RulebookText.values("simulation", String.valueOf(simulation), "suggested", String.valueOf(suggested))),
                    RulebookText.say("text.spark.config_simulation_why", RulebookText.values()),
                    List.of(evidence("simulation-distance", simulation, "chunks", "capture.selected_server_properties")),
                    List.of(
                            RulebookText.say("text.spark.config_backup_step", RulebookText.values()),
                            RulebookText.say("text.spark.config_simulation_step_set", RulebookText.values("suggested", String.valueOf(suggested))),
                            RulebookText.say("text.spark.config_simulation_step_restore", RulebookText.values("simulation", String.valueOf(simulation)))),
                    hasFindingId(findings, "spark.context.distance-settings")
                            ? "spark.context.distance-settings" : null));
        }
        AdviceDecision idleRow = recs.get(SparkRecRules.IDLE);
        if (SparkRecRules.fires(idleRow) && idle != null && unattended) {
            candidates.add(new ConfigCandidate(
                    50,
                    "spark.compare.idle-timeout",
                    SparkRecRules.severity(idleRow),
                    RulebookText.say("text.spark.config_idle_title", RulebookText.values()),
                    RulebookText.say("text.spark.config_idle_detail", RulebookText.values()),
                    RulebookText.say("text.spark.config_idle_why", RulebookText.values()),
                    List.of(
                            evidence("player-idle-timeout", idle, "minutes", "capture.selected_server_properties"),
                            evidence("unattended_hotspots", true, null, "context.entity_hotspots")),
                    List.of(
                            RulebookText.say("text.spark.config_backup_step", RulebookText.values()),
                            RulebookText.say("text.spark.config_idle_step_set", RulebookText.values()),
                            RulebookText.say("text.spark.config_idle_step_restore", RulebookText.values())),
                    "spark.entity.unattended-hotspots"));
        }
        AdviceDecision broadcastRow = recs.get(SparkRecRules.BROADCAST);
        if (SparkRecRules.fires(broadcastRow) && broadcast != null && view != null && entities != null) {
            candidates.add(new ConfigCandidate(
                    32,
                    "spark.compare.entity-broadcast",
                    SparkRecRules.severity(broadcastRow),
                    RulebookText.say("text.spark.config_broadcast_title", RulebookText.values()),
                    RulebookText.say("text.spark.config_broadcast_detail", RulebookText.values("view", String.valueOf(view), "entities", String.valueOf(entities))),
                    RulebookText.say("text.spark.config_broadcast_why", RulebookText.values()),
                    List.of(
                            evidence("entity-broadcast-range-percentage", broadcast, "percent",
                                    "capture.selected_server_properties"),
                            evidence("world_entities", entities, "entities", "context")),
                    List.of(
                            RulebookText.say("text.spark.config_backup_step", RulebookText.values()),
                            RulebookText.say("text.spark.config_broadcast_step_try", RulebookText.values()),
                            RulebookText.say("text.spark.config_broadcast_step_restore", RulebookText.values())),
                    hasFindingId(findings, "spark.context.entity-broadcast")
                            ? "spark.context.entity-broadcast" : null));
        }
        AdviceDecision chainedRow = recs.get(SparkRecRules.CHAINED);
        if (SparkRecRules.fires(chainedRow) && chained != null) {
            candidates.add(new ConfigCandidate(
                    28,
                    "spark.compare.chained-neighbor-updates",
                    SparkRecRules.severity(chainedRow),
                    RulebookText.say("text.spark.config_chained_title", RulebookText.values("chained", String.valueOf(chained))),
                    RulebookText.say("text.spark.config_chained_detail", RulebookText.values()),
                    RulebookText.say("text.spark.config_chained_why", RulebookText.values()),
                    List.of(evidence("max-chained-neighbor-updates", chained, "updates",
                            "capture.selected_server_properties")),
                    List.of(
                            RulebookText.say("text.spark.config_backup_step", RulebookText.values()),
                            RulebookText.say("text.spark.config_chained_step_try", RulebookText.values()),
                            RulebookText.say("text.spark.config_chained_step_profile", RulebookText.values())),
                    hasFindingId(findings, "spark.context.chained-neighbor-updates")
                            ? "spark.context.chained-neighbor-updates" : null));
        }

        if (candidates.isEmpty()) {
            return;
        }
        candidates.sort((a, b) -> Integer.compare(b.score, a.score));
        ConfigCandidate best = candidates.get(0);
        // When world/mod already give a strong next step, only keep config if it is clearly specific.
        int priority = hasStrongWorldOrMod ? Math.min(45, best.score) : Math.min(60, best.score + 10);
        recommendations.add(prioritizedRecommendation(
                best.id,
                best.severity,
                "config",
                "contextual",
                priority,
                best.title,
                best.detail,
                best.why,
                best.evidence,
                List.of(RulebookText.say("text.spark.config_limit", RulebookText.values())),
                best.steps,
                null,
                best.relatedFinding));
    }

    private static List<JsonObject> finalizeRecommendations(List<JsonObject> recommendations) {
        List<JsonObject> copy = new ArrayList<>(recommendations);
        copy.sort((a, b) -> {
            int pa = integer(a, "priority") != null ? integer(a, "priority") : 0;
            int pb = integer(b, "priority") != null ? integer(b, "priority") : 0;
            if (pa != pb) {
                return Integer.compare(pb, pa);
            }
            return Integer.compare(
                    severityRank(Json.str(b, "severity", null)),
                    severityRank(Json.str(a, "severity", null)));
        });
        List<JsonObject> out = new ArrayList<>();
        Set<String> categories = new HashSet<>();
        for (JsonObject rec : copy) {
            if (out.size() >= 4) {
                break;
            }
            String category = strOr(rec, "category", "");
            // Keep at most one workflow card, and prefer concrete categories first.
            if ("workflow".equals(category) && out.size() >= 2) {
                continue;
            }
            if (!category.isEmpty() && categories.contains(category) && !"mod".equals(category)) {
                continue;
            }
            categories.add(category);
            out.add(rec);
        }
        if (out.isEmpty() && !copy.isEmpty()) {
            out.add(copy.get(0));
        }
        return out;
    }

    private static String createMethodHint(String topMethod) {
        if (topMethod == null) {
            return null;
        }
        String lower = topMethod.toLowerCase(Locale.ROOT);
        if (lower.contains("collide") || lower.contains("obb")) {
            return RulebookText.say("text.spark.create_hint_collide", RulebookText.values());
        }
        if (lower.contains("smartblock") || lower.contains("ticker") || lower.contains(".tick")) {
            return RulebookText.say("text.spark.create_hint_ticker", RulebookText.values());
        }
        if (lower.contains("contraption")) {
            return RulebookText.say("text.spark.create_hint_contraption", RulebookText.values());
        }
        return null;
    }

    private static String shortMethod(String label) {
        if (label == null || label.isBlank()) {
            return RulebookText.say("text.spark.method_fallback", RulebookText.values());
        }
        int dot = label.lastIndexOf('.');
        return dot >= 0 && dot + 1 < label.length() ? label.substring(dot + 1) : label;
    }

    private static String worldShort(String dimension) {
        if (dimension == null || dimension.isBlank()) {
            return RulebookText.say("text.spark.world_default", RulebookText.values());
        }
        int slash = dimension.lastIndexOf('/');
        String leaf = slash >= 0 ? dimension.substring(slash + 1) : dimension;
        return switch (leaf) {
            case "overworld" -> RulebookText.say("text.spark.world_overworld", RulebookText.values());
            case "the_nether", "nether" -> RulebookText.say("text.spark.world_nether", RulebookText.values());
            case "the_end", "end" -> RulebookText.say("text.spark.world_end", RulebookText.values());
            default -> leaf.replace('_', ' ');
        };
    }

    private static String entityFriendly(String id) {
        if (id == null) {
            return RulebookText.say("text.spark.entity_default", RulebookText.values());
        }
        return switch (id) {
            case "minecraft:item" -> RulebookText.say("text.spark.entity_dropped_items", RulebookText.values());
            case "minecraft:experience_orb" -> RulebookText.say("text.spark.entity_xp_orbs", RulebookText.values());
            case "minecraft:marker" -> RulebookText.say("text.spark.entity_markers", RulebookText.values());
            case "create:super_glue" -> RulebookText.say("text.spark.entity_create_glue", RulebookText.values());
            case "simulated:honey_glue" -> RulebookText.say("text.spark.entity_honey_glue", RulebookText.values());
            default -> shortEntityId(id).replace('_', ' ');
        };
    }

    private static JsonObject prioritizedRecommendation(
            String id,
            String severity,
            String category,
            String confidence,
            int priority,
            String title,
            String detail,
            String why,
            List<JsonObject> evidence,
            List<String> limitations,
            List<String> reversibleActions,
            String modId,
            String relatedFindingId) {
        JsonObject out = richRecommendation(
                id, severity, category, confidence, title, detail, evidence, limitations, reversibleActions, modId);
        out.addProperty("priority", priority);
        if (why != null && !why.isBlank()) {
            out.addProperty("why", why);
        }
        if (relatedFindingId != null && !relatedFindingId.isBlank()) {
            out.addProperty("related_finding_id", relatedFindingId);
        }
        return out;
    }

    private static JsonObject richRecommendation(
            String id,
            String severity,
            String category,
            String confidence,
            String title,
            String detail,
            List<JsonObject> evidence,
            List<String> limitations,
            List<String> reversibleActions,
            String modId) {
        JsonObject out = rec(severity, category, title, detail, reversibleActions, modId);
        out.addProperty("id", id);
        out.addProperty("confidence", confidence);
        out.add("evidence", jsonObjects(evidence));
        out.add("limitations", strings(limitations));
        out.add("reversible_actions", strings(reversibleActions));
        return out;
    }

    private static JsonObject evidence(String metric, Object value, String unit, String source) {
        JsonObject out = new JsonObject();
        out.addProperty("metric", metric);
        if (value instanceof Number number) {
            out.addProperty("value", number);
        } else if (value instanceof Boolean bool) {
            out.addProperty("value", bool);
        } else if (value != null) {
            out.addProperty("value", value.toString());
        }
        if (unit != null) {
            out.addProperty("unit", unit);
        }
        out.addProperty("source", source);
        out.addProperty("path", source + "." + metric);
        return out;
    }

    private static JsonArray jsonObjects(List<JsonObject> values) {
        JsonArray out = new JsonArray();
        values.forEach(out::add);
        return out;
    }

    private static boolean hasEvidence(JsonArray evidence, String metric, String source) {
        for (JsonElement element : evidence) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject row = element.getAsJsonObject();
            if (metric.equals(Json.str(row, "metric", null)) && source.equals(Json.str(row, "source", null))) {
                return true;
            }
        }
        return false;
    }

    private static JsonArray strings(List<String> values) {
        JsonArray out = new JsonArray();
        values.forEach(out::add);
        return out;
    }

    private static boolean isClientCapture(JsonObject profile) {
        JsonObject platform = profile.has("platform") && profile.get("platform").isJsonObject()
                ? profile.getAsJsonObject("platform") : null;
        return platform != null && platform.has("type") && !platform.get("type").isJsonNull()
                && "client".equals(platform.get("type").getAsString());
    }

    /** The single-stall rule's sentence when that rule won and has words; otherwise the plain tick summary. */
    private static String stallOrPlain(AdviceDecision tick, Double tps, Double msptMean, Double mspt,
            Double msptMax1m, Double msptMax5m, SparkCuts cuts) {
        if ("spark.tick.single-stall".equals(tick.ruleId()) && !STALL_TEMPLATE.isEmpty()) {
            Map<String, Object> values = new java.util.HashMap<>();
            values.put("spark.tick.mspt_max_5m", msptMax5m);
            values.put("spark.tick.mspt_p95_1m", mspt);
            return TextFormatter.format(STALL_TEMPLATE, values, Locale.ROOT);
        }
        return plainTickSummary(tps, msptMean, mspt, msptMax1m, msptMax5m, cuts);
    }

    /** Words of the single-stall rule in the built-in book, read once; empty when the book has none. */
    private static final String STALL_TEMPLATE = RulebookService.builtinBook().rules().stream()
            .filter(r -> r.id().equals("spark.tick.single-stall"))
            .map(r -> String.valueOf(r.textSpec().getOrDefault("summary", "")))
            .findFirst().orElse("");

    private static String plainTickSummary(
            Double tps,
            Double msptMean,
            Double msptP95,
            Double msptMax1m,
            Double msptMax5m,
            SparkCuts cuts) {
        List<String> parts = new ArrayList<>();
        if (tps != null) {
            String tpsText = String.format(Locale.US, "%.1f", tps);
            parts.add(tps < cuts.tpsCritical()
                    ? RulebookText.say("text.spark.tick_summary_tps_half", RulebookText.values("tps", tpsText))
                    : tps < cuts.tpsWarn()
                    ? RulebookText.say("text.spark.tick_summary_tps_slow", RulebookText.values("tps", tpsText))
                    : RulebookText.say("text.spark.tick_summary_tps", RulebookText.values("tps", tpsText)));
        }
        if (msptMean != null) {
            parts.add(RulebookText.say("text.spark.tick_summary_typical", RulebookText.values("ms", String.format(Locale.US, "%.0f", msptMean))));
        }
        if (msptP95 != null) {
            parts.add(RulebookText.say("text.spark.tick_summary_p95", RulebookText.values("ms", String.format(Locale.US, "%.0f", msptP95))));
        }
        if (msptMax1m != null) {
            parts.add(RulebookText.say("text.spark.tick_summary_max_1m", RulebookText.values("ms", String.format(Locale.US, "%.0f", msptMax1m))));
        }
        if (msptMax5m != null) {
            if (msptMax5m >= cuts.hitchCriticalMs()) {
                parts.add(RulebookText.say("text.spark.tick_summary_hitch", RulebookText.values("seconds", String.format(Locale.US, "%.1f", msptMax5m / 1000.0))));
            } else {
                parts.add(RulebookText.say("text.spark.tick_summary_max_5m", RulebookText.values("ms", String.format(Locale.US, "%.0f", msptMax5m))));
            }
        }
        if (parts.isEmpty()) {
            return RulebookText.say("text.spark.tick_summary_none", RulebookText.values());
        }
        return String.join("; ", parts) + ".";
    }

    private static Double number(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsDouble() : null;
    }

    private static Integer integer(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsInt() : null;
    }

    private static double ownPct(JsonObject rollup) {
        Double own = number(rollup, "own_pct");
        if (own != null) {
            return own;
        }
        Double legacy = number(rollup, "pct");
        return legacy != null ? legacy : 0;
    }

    /** Row key for a mod-bearing rule: the rule id plus the sanitized mod segment (the rule sink's own sanitizer). */
    private static String modRowId(String ruleId, String modId) {
        String segment = IssueIdMoves.segment(modId);
        return ruleId + "." + (segment.isEmpty() ? "unknown" : segment);
    }

    /** Mod-bearing rows carry the rule id and the unsanitized mod id next to the row key. */
    private static JsonObject modRow(JsonObject row, String ruleId, String modId) {
        row.addProperty("rule_id", ruleId);
        row.addProperty("mod_id", modId);
        return row;
    }

    private static void addHighInvolvementFinding(JsonObject profile, List<JsonObject> findings,
            LimitResolver limits, Map<String, AdviceDecision> sink) {
        JsonArray rollups = profile.has("source_rollups") && profile.get("source_rollups").isJsonArray()
                ? profile.getAsJsonArray("source_rollups")
                : profile.has("mod_rollups") && profile.get("mod_rollups").isJsonArray()
                ? profile.getAsJsonArray("mod_rollups")
                : null;
        if (rollups == null) {
            return;
        }
        // The candidate is the platform-free rollup with the most involvement that the rule family would let
        // through at all; the rule then decides whether the row is shown (the 40 and own-share cuts live there).
        JsonObject best = null;
        double bestInvolvement = 0;
        String bestSeverity = "info";
        for (JsonElement element : rollups) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject row = element.getAsJsonObject();
            String modId = Json.str(row, "mod_id", null);
            if (modId == null || isPlatformSource(modId, limits)) {
                continue;
            }
            double own = ownPct(row);
            Double involvement = number(row, "involvement_pct");
            if (involvement == null) {
                involvement = number(row, "pct");
            }
            if (involvement == null) {
                continue;
            }
            AdviceDecision d = SparkSourceRules.decide(SparkSourceRules.Mod.of(modId, own, involvement),
                    Set.of(SparkSourceRules.INVOLVEMENT), limits, sink).get(SparkSourceRules.INVOLVEMENT);
            if (d.verdict().isEmpty()) {
                continue;
            }
            if (involvement > bestInvolvement) {
                bestInvolvement = involvement;
                best = row;
                bestSeverity = severityOf(d);
            }
        }
        if (best == null) {
            return;
        }
        String modId = Json.str(best, "mod_id", null);
        findings.add(modRow(richFinding(
                modRowId("spark.source.involvement", modId),
                "source_involvement",
                bestSeverity,
                "correlated",
                RulebookText.say("text.spark.involvement_title", RulebookText.values("mod", modId)),
                RulebookText.say("text.spark.involvement_detail", RulebookText.values("mod", modId, "involvement", String.format(Locale.US, "%.0f", bestInvolvement), "own", String.format(Locale.US, "%.1f", ownPct(best)))),
                List.of(
                        evidence("involvement_pct", bestInvolvement, "percent", "source_rollups"),
                        evidence("own_pct", ownPct(best), "percent", "source_rollups")),
                List.of(
                        RulebookText.say("text.spark.involvement_limit_path", RulebookText.values()),
                        RulebookText.say("text.spark.involvement_limit_proof", RulebookText.values()))),
                "spark.source.involvement", modId));
    }

    private static JsonObject firstNonPlatformRollup(JsonObject profile, LimitResolver limits) {
        JsonArray rollups = null;
        if (profile.has("source_rollups") && profile.get("source_rollups").isJsonArray()) {
            rollups = profile.getAsJsonArray("source_rollups");
        } else if (profile.has("mod_rollups") && profile.get("mod_rollups").isJsonArray()) {
            rollups = profile.getAsJsonArray("mod_rollups");
        }
        if (rollups == null || rollups.isEmpty()) {
            return null;
        }
        for (JsonElement element : rollups) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject row = element.getAsJsonObject();
            String modId = Json.str(row, "mod_id", null);
            if (modId != null && !isPlatformSource(modId, limits)) {
                return row;
            }
        }
        return null;
    }

    private static boolean isPlatformSource(String modId, LimitResolver limits) {
        return SparkParser.isPlatformOrInfrastructureMod(modId, limits);
    }

    private static JsonObject finding(String kind, String severity, String title, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("kind", kind);
        o.addProperty("severity", severity);
        o.addProperty("title", title);
        o.addProperty("detail", detail);
        return o;
    }

    private static JsonObject rec(String severity, String category, String title, String detail,
                                  List<String> actions, String modId) {
        JsonObject o = new JsonObject();
        o.addProperty("severity", severity);
        o.addProperty("category", category);
        o.addProperty("title", title);
        o.addProperty("detail", detail);
        JsonArray arr = new JsonArray();
        actions.forEach(arr::add);
        o.add("actions", arr);
        if (modId != null) {
            o.addProperty("mod_id", modId);
        }
        return o;
    }

    private static String strOr(JsonObject o, String key, String def) {
        String s = Json.str(o, key, null);
        return s != null ? s : def;
    }
}
