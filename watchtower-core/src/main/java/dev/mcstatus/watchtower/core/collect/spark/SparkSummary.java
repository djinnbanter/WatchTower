package dev.mcstatus.watchtower.core.collect.spark;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SparkBytebinUrls;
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
import static dev.mcstatus.watchtower.core.collect.spark.SparkParser.*;
import static dev.mcstatus.watchtower.core.collect.spark.SparkReader.*;

/**
 * R53 T5: summary building. Turns a read Spark profile into the {@code optional.spark_profile} JSON: header, context,
 * system, capture, timeline, call tree, entity and datapack sections, then the verdict. Moved out of
 * {@code SparkParser} without a change of behaviour.
 */
final class SparkSummary {

    private SparkSummary() {
    }

    static JsonObject toFacts(SparkCollectResult result, ReportConfig config, LimitResolver limits) {
        if (result == null || result.data() == null) {
            return null;
        }
        SparkSamplerProtos.SamplerData data = result.data();
        SparkSamplerProtos.SamplerMetadata meta = data.hasMetadata() ? data.getMetadata() : null;

        JsonObject out = new JsonObject();
        out.addProperty("analysis_version", 2);
        out.addProperty("captured_at", SparkProfileFacts.formatCapturedAt(result.capturedAt()));
        out.addProperty("source_file", result.sourceFile());
        out.addProperty("source_kind", result.sourceKind());
        String sourcePath = result.relativeSourcePath();
        if (sourcePath == null || sourcePath.isBlank()) {
            sourcePath = result.sourcePath() != null
                    ? result.sourcePath().toString().replace('\\', '/')
                    : "";
        }
        out.addProperty("source_path", sourcePath);
        String viewerUrl = SparkBytebinUrls.viewerUrl(result.sourceFile());
        if (viewerUrl != null) {
            out.addProperty("spark_viewer_url", viewerUrl);
            String rawUrl = SparkBytebinUrls.rawJsonUrl(result.sourceFile());
            if (rawUrl != null) {
                out.addProperty("spark_raw_url", rawUrl);
            }
        }

        int freshHours = config.sparkFreshHours();
        boolean fresh = SparkProfileFacts.isFreshInstant(result.capturedAt(), freshHours);
        out.addProperty("fresh", fresh);

        boolean allocation = false;
        JsonObject modCatalog = new JsonObject();
        if (meta != null) {
            allocation = meta.getSamplerMode() == SparkSamplerProtos.SamplerMetadata.SamplerMode.ALLOCATION;
            modCatalog = buildModCatalog(meta);
            addSyntheticSources(modCatalog);
            if (!modCatalog.entrySet().isEmpty()) {
                out.add("mod_catalog", modCatalog);
            }
            out.add("window", buildWindow(meta));
            out.add("platform", buildPlatform(meta));
            out.add("context", buildContext(meta));
            out.add("system", buildSystem(meta));
            out.add("capture", buildCapture(meta));
            out.addProperty("engine", engineName(meta.getSamplerEngine()));
            out.addProperty("mode", meta.getSamplerMode() == SparkSamplerProtos.SamplerMetadata.SamplerMode.ALLOCATION
                    ? "allocation" : "execution");
        }

        JsonArray timeline = buildTimeline(data);
        out.add("timeline", timeline);
        if (meta != null && !timeline.isEmpty() && out.has("context")) {
            JsonObject lastWindow = timeline.get(timeline.size() - 1).getAsJsonObject();
            JsonObject ctx = out.getAsJsonObject("context");
            if (lastWindow.has("tile_entities")) {
                ctx.addProperty("tile_entities", lastWindow.get("tile_entities").getAsInt());
            }
        }

        SparkModel.ThreadScan scan = SparkReader.scanThreads(data);
        out.add("threads_analyzed", scan.threadNames());
        double normalizationWeight = scan.normalizationWeight();
        out.add("call_tree", buildCallTree(data, scan.threads(), normalizationWeight));

        JsonArray threadsOther = SparkModel.otherThreadsJson(scan.otherThreads(), scan.allThreadWeight());
        if (!threadsOther.isEmpty()) {
            out.add("threads_other", threadsOther);
        }

        List<MethodFrame> frames = SparkModel.sortFrames(scan.frames());
        out.add("top_methods", SparkModel.methodsJson(frames, normalizationWeight, TOP_METHODS));

        JsonObject deep = new JsonObject();
        deep.add("top_methods", SparkModel.methodsJson(frames, normalizationWeight, DEEP_METHODS));
        out.add("deep", deep);

        Map<String, ModRollup> modRollups = rollupMods(frames, normalizationWeight);
        JsonArray modRollupsJson = new JsonArray();
        JsonArray modHints = new JsonArray();
        int hintCount = 0;
        double waitHintPct = SparkCuts.of(limits).waitHintPct();
        for (ModRollup rollup : modRollups.values()) {
            modRollupsJson.add(rollup.toRollupJson(modCatalog));
            if (hintCount < MOD_HINTS
                    && !isPlatformOrInfrastructureMod(rollup.modId, limits)) {
                modHints.add(rollup.toHintJson(allocation, "client".equals(platformType(out)), modCatalog,
                        waitHintPct));
                hintCount++;
            }
        }
        out.add("mod_rollups", modRollupsJson);
        out.add("mod_hints", modHints);
        out.add("source_rollups", flagPlatformSources(sourceRollups(modRollups, modCatalog), limits));

        JsonObject verdict = verdictFor(out, modRollups, limits);
        out.add("verdict", verdict);

        return out;
    }

    static JsonObject buildWindow(SparkSamplerProtos.SamplerMetadata meta) {
        JsonObject w = new JsonObject();
        if (meta.getStartTime() >= 0) {
            w.addProperty("start_ms", meta.getStartTime());
        }
        if (meta.getEndTime() >= 0) {
            w.addProperty("end_ms", meta.getEndTime());
        }
        addNonnegative(w, "ticks", meta.getNumberOfTicks());
        addNonnegative(w, "sample_interval_us", meta.getInterval());
        if (meta.getEndTime() > meta.getStartTime()) {
            w.addProperty("duration_sec", (meta.getEndTime() - meta.getStartTime()) / 1000.0);
        }
        return w;
    }

    static String platformType(JsonObject facts) {
        JsonObject p = facts.has("platform") && facts.get("platform").isJsonObject() ? facts.getAsJsonObject("platform") : null;
        return p != null && p.has("type") && !p.get("type").isJsonNull() ? p.get("type").getAsString() : "";
    }

    static JsonObject buildPlatform(SparkSamplerProtos.SamplerMetadata meta) {
        JsonObject p = new JsonObject();
        if (meta.hasPlatformMetadata()) {
            SparkProtos.PlatformMetadata pm = meta.getPlatformMetadata();
            p.addProperty("type", pm.getType().name().toLowerCase(Locale.ROOT));
            p.addProperty("loader", pm.getName());
            p.addProperty("loader_version", pm.getVersion());
            p.addProperty("minecraft", pm.getMinecraftVersion());
            p.addProperty("spark_version", pm.getSparkVersion());
            if (!pm.getBrand().isBlank()) {
                p.addProperty("brand", pm.getBrand());
            }
        }
        if (!meta.getExtraPlatformMetadataMap().isEmpty()) {
            JsonObject extra = new JsonObject();
            meta.getExtraPlatformMetadataMap().forEach(extra::addProperty);
            p.add("extra", extra);
        }
        p.addProperty("engine", engineName(meta.getSamplerEngine()));
        p.addProperty("mode", meta.getSamplerMode() == SparkSamplerProtos.SamplerMetadata.SamplerMode.ALLOCATION
                ? "allocation" : "execution");
        return p;
    }

    static JsonObject buildContext(SparkSamplerProtos.SamplerMetadata meta) {
        JsonObject ctx = new JsonObject();
        if (!meta.hasPlatformStatistics()) {
            return ctx;
        }
        SparkProtos.PlatformStatistics stats = meta.getPlatformStatistics();
        if (stats.hasTps()) {
            addNonnegative(ctx, "tps_1m", round2(stats.getTps().getLast1M()));
            addNonnegative(ctx, "tps_5m", round2(stats.getTps().getLast5M()));
            addNonnegative(ctx, "tps_15m", round2(stats.getTps().getLast15M()));
            if (stats.getTps().getGameTargetTps() > 0) {
                ctx.addProperty("target_tps", stats.getTps().getGameTargetTps());
            }
        }
        if (stats.hasMspt()) {
            if (stats.getMspt().hasLast1M()) {
                SparkProtos.RollingAverageValues one = stats.getMspt().getLast1M();
                addNonnegative(ctx, "mspt_mean_1m", round2(one.getMean()));
                addNonnegative(ctx, "mspt_max_1m", round2(one.getMax()));
                addNonnegative(ctx, "mspt_median_1m", round2(one.getMedian()));
                addNonnegative(ctx, "mspt_p95_1m", round2(one.getPercentile95()));
            }
            if (stats.getMspt().hasLast5M()) {
                SparkProtos.RollingAverageValues five = stats.getMspt().getLast5M();
                addNonnegative(ctx, "mspt_mean_5m", round2(five.getMean()));
                addNonnegative(ctx, "mspt_max_5m", round2(five.getMax()));
                addNonnegative(ctx, "mspt_median_5m", round2(five.getMedian()));
                addNonnegative(ctx, "mspt_p95_5m", round2(five.getPercentile95()));
            }
            if (stats.getMspt().getGameMaxIdealMspt() > 0) {
                ctx.addProperty("target_mspt", stats.getMspt().getGameMaxIdealMspt());
            }
        }
        if (stats.hasMemory() && stats.getMemory().hasHeap()) {
            var heap = stats.getMemory().getHeap();
            JsonObject heapJson = new JsonObject();
            addBytesMb(heapJson, "used_mb", heap.getUsed());
            addBytesMb(heapJson, "committed_mb", heap.getCommitted());
            addBytesMb(heapJson, "init_mb", heap.getInit());
            if (heap.getMax() > 0) {
                heapJson.addProperty("max_mb", round2(heap.getMax() / (1024.0 * 1024.0)));
            }
            ctx.add("jvm_heap", heapJson);
        }
        if (stats.getPlayerCount() >= 0) {
            ctx.addProperty("players", stats.getPlayerCount());
        }
        if (stats.hasPing() && stats.getPing().hasLast15M()) {
            JsonObject ping = rollingAverageJson(stats.getPing().getLast15M());
            if (!ping.entrySet().isEmpty()) {
                ctx.add("ping_15m", ping);
            }
        }
        if (stats.hasWorld()) {
            SparkProtos.WorldStatistics world = stats.getWorld();
            if (world.getTotalEntities() >= 0) {
                ctx.addProperty("world_entities", world.getTotalEntities());
            }
            JsonArray topEntities = entityCountRows(world.getEntityCountsMap(), TOP_ENTITIES);
            if (!topEntities.isEmpty()) {
                ctx.add("top_entities", topEntities);
            }
            JsonObject composition = buildEntityComposition(world);
            if (!composition.entrySet().isEmpty()) {
                ctx.add("entity_composition", composition);
            }
            WorldScan scan = scanWorld(world);
            if (!scan.worlds.isEmpty()) {
                ctx.add("worlds", scan.worlds);
            }
            if (!scan.playerChunks.isEmpty()) {
                ctx.add("players_chunks", scan.playerChunks);
            }
            JsonObject concentration = buildEntityConcentration(scan.chunkTotals, world.getTotalEntities());
            if (!concentration.entrySet().isEmpty()) {
                ctx.add("entity_concentration", concentration);
            }
            JsonArray hotspots = buildEntityHotspots(scan.hotspots, scan.playerLocations);
            if (!hotspots.isEmpty()) {
                ctx.add("entity_hotspots", hotspots);
            }
            JsonObject gamerules = buildFlaggedGamerules(world);
            if (!gamerules.entrySet().isEmpty()) {
                ctx.add("gamerules", gamerules);
            }
        }
        JsonArray datapacks = buildDatapacks(meta);
        if (!datapacks.isEmpty()) {
            ctx.add("datapacks", datapacks);
        }
        JsonObject platformGc = buildPlatformGc(stats.getGcMap());
        if (!platformGc.entrySet().isEmpty()) {
            ctx.add("gc", platformGc);
        }
        if (stats.getUptime() >= 0) {
            ctx.addProperty("uptime_ms", stats.getUptime());
        }
        return ctx;
    }

    static JsonArray entityCountRows(Map<String, Integer> counts, int limit) {
        JsonArray out = new JsonArray();
        var stream = counts.entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue() >= 0)
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed());
        if (limit > 0) {
            stream = stream.limit(limit);
        }
        stream.forEach(e -> {
            JsonObject row = new JsonObject();
            row.addProperty("id", e.getKey());
            row.addProperty("count", e.getValue());
            out.add(row);
        });
        return out;
    }

    static JsonObject buildEntityComposition(SparkProtos.WorldStatistics world) {
        JsonObject out = new JsonObject();
        int total = world.getTotalEntities();
        if (total <= 0) {
            return out;
        }
        Map<String, Integer> counts = world.getEntityCountsMap();
        int xp = Math.max(0, counts.getOrDefault("minecraft:experience_orb", 0));
        int items = Math.max(0, counts.getOrDefault("minecraft:item", 0));
        int createGlue = Math.max(0, counts.getOrDefault("create:super_glue", 0));
        int honeyGlue = Math.max(0, counts.getOrDefault("simulated:honey_glue", 0));
        int markers = Math.max(0, counts.getOrDefault("minecraft:marker", 0));
        int glue = createGlue + honeyGlue;
        int xpItems = xp + items;
        int automation = xpItems + glue;
        out.addProperty("xp_orbs", xp);
        out.addProperty("items", items);
        out.addProperty("create_super_glue", createGlue);
        out.addProperty("simulated_honey_glue", honeyGlue);
        out.addProperty("glue_family", glue);
        out.addProperty("xp_items", xpItems);
        out.addProperty("automation_cluster", automation);
        out.addProperty("markers", markers);
        out.addProperty("xp_share_pct", round2(xp * 100.0 / total));
        out.addProperty("item_share_pct", round2(items * 100.0 / total));
        out.addProperty("glue_share_pct", round2(glue * 100.0 / total));
        out.addProperty("xp_items_share_pct", round2(xpItems * 100.0 / total));
        out.addProperty("automation_share_pct", round2(automation * 100.0 / total));
        out.addProperty("marker_share_pct", round2(markers * 100.0 / total));
        out.addProperty("total_entities", total);

        List<Map.Entry<String, Integer>> notable = counts.entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue() > 0)
                .filter(e -> isNotableCustomEntity(e.getKey()))
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(NOTABLE_ENTITIES)
                .toList();
        if (!notable.isEmpty()) {
            Map.Entry<String, Integer> dominant = notable.get(0);
            out.addProperty("dominant_custom_id", dominant.getKey());
            out.addProperty("dominant_custom_count", dominant.getValue());
            out.addProperty("dominant_custom_share_pct", round2(dominant.getValue() * 100.0 / total));
            JsonArray notableArr = new JsonArray();
            for (Map.Entry<String, Integer> entry : notable) {
                JsonObject row = new JsonObject();
                row.addProperty("id", entry.getKey());
                row.addProperty("count", entry.getValue());
                row.addProperty("share_pct", round2(entry.getValue() * 100.0 / total));
                notableArr.add(row);
            }
            out.add("notable_entities", notableArr);
        }
        return out;
    }

    static boolean isNotableCustomEntity(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        // The glue family is counted on its own in the composition, so counting it again here would double it.
        if ("create:super_glue".equals(id) || "simulated:honey_glue".equals(id)) {
            return false;
        }
        // Non-vanilla namespaces only (mushlings and other mod mobs, etc.).
        return !id.startsWith("minecraft:");
    }

    static boolean isInfrastructureMod(String modId, LimitResolver limits) {
        if (modId == null || modId.isBlank()) {
            return false;
        }
        String id = modId.toLowerCase(Locale.ROOT);
        if (limits.list("list.mods.hint_infrastructure").contains(id)) {
            return true;
        }
        // Fabric API modules and common config/port libs.
        return id.startsWith("fabric-") && (id.contains("-api") || id.endsWith("-v0") || id.endsWith("-v1")
                || id.endsWith("-v2") || id.endsWith("-v3"))
                || id.contains("forgeconfigapi")
                || id.startsWith("mixinextras");
    }

    /**
     * Marks each source row that is the game, a loader or a shared library. The Desk shows the top source that is
     * not one of those, so the server says which rows they are and the Desk keeps no list of its own.
     */
    static JsonArray flagPlatformSources(JsonArray sources, LimitResolver limits) {
        for (int i = 0; i < sources.size(); i++) {
            JsonObject row = sources.get(i).getAsJsonObject();
            row.addProperty("platform_or_infrastructure",
                    isPlatformOrInfrastructureMod(row.get("mod_id").getAsString(), limits));
        }
        return sources;
    }

    static boolean isPlatformOrInfrastructureMod(String modId, LimitResolver limits) {
        if (modId == null) {
            return true;
        }
        return limits.list("list.mods.non_mod_ids").contains(modId)
                || isInfrastructureMod(modId, limits);
    }

    static JsonArray buildDatapacks(SparkSamplerProtos.SamplerMetadata meta) {
        JsonArray out = new JsonArray();
        if (meta.getExtraPlatformMetadataMap().isEmpty()) {
            return out;
        }
        String raw = meta.getExtraPlatformMetadataMap().get("datapacks");
        if (raw == null || raw.isBlank()) {
            return out;
        }
        try {
            JsonElement parsed = com.google.gson.JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) {
                return out;
            }
            JsonObject map = parsed.getAsJsonObject();
            int count = 0;
            for (Map.Entry<String, JsonElement> entry : map.entrySet()) {
                if (count >= DATAPACKS_CAP) {
                    break;
                }
                if (!entry.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject pack = entry.getValue().getAsJsonObject();
                JsonObject row = new JsonObject();
                row.addProperty("id", entry.getKey());
                if (pack.has("name") && pack.get("name").isJsonPrimitive()) {
                    row.addProperty("name", pack.get("name").getAsString());
                }
                if (pack.has("source") && pack.get("source").isJsonPrimitive()) {
                    row.addProperty("source", pack.get("source").getAsString());
                }
                out.add(row);
                count++;
            }
            if (map.size() > DATAPACKS_CAP) {
                JsonObject more = new JsonObject();
                more.addProperty("id", "_truncated");
                more.addProperty("name", (map.size() - DATAPACKS_CAP) + " more datapacks");
                more.addProperty("source", "truncated");
                out.add(more);
            }
        } catch (Exception ignored) {
            return new JsonArray();
        }
        return out;
    }

    static WorldScan scanWorld(SparkProtos.WorldStatistics world) {
        JsonArray worlds = new JsonArray();
        JsonArray playerChunks = new JsonArray();
        List<PlayerChunk> playerLocations = new ArrayList<>();
        List<EntityHotspot> hotspots = new ArrayList<>();
        List<Integer> chunkTotals = new ArrayList<>();
        for (SparkProtos.WorldStatistics.World w : world.getWorldsList()) {
            String dimension = w.getName();
            Map<String, Integer> dimCounts = new HashMap<>();
            int dimTotal = 0;
            for (SparkProtos.WorldStatistics.Region region : w.getRegionsList()) {
                for (SparkProtos.WorldStatistics.Chunk chunk : region.getChunksList()) {
                    int total = chunk.getTotalEntities();
                    if (total <= 0) {
                        continue;
                    }
                    dimTotal += total;
                    chunkTotals.add(total);
                    String topType = null;
                    int topCount = 0;
                    Map<String, Integer> chunkCounts = new HashMap<>();
                    for (Map.Entry<String, Integer> ent : chunk.getEntityCountsMap().entrySet()) {
                        int count = ent.getValue() == null ? 0 : ent.getValue();
                        if (count < 0) {
                            continue;
                        }
                        chunkCounts.put(ent.getKey(), count);
                        dimCounts.merge(ent.getKey(), count, Integer::sum);
                        if (count > topCount) {
                            topCount = count;
                            topType = ent.getKey();
                        }
                        if ("minecraft:player".equals(ent.getKey()) && count > 0) {
                            playerLocations.add(new PlayerChunk(dimension, chunk.getX(), chunk.getZ(), count));
                            JsonObject player = new JsonObject();
                            player.addProperty("dimension", dimension);
                            player.addProperty("chunk_x", chunk.getX());
                            player.addProperty("chunk_z", chunk.getZ());
                            player.addProperty("count", count);
                            playerChunks.add(player);
                        }
                    }
                    hotspots.add(new EntityHotspot(
                            dimension, chunk.getX(), chunk.getZ(), total, topType, topCount, chunkCounts));
                }
            }
            JsonObject worldRow = new JsonObject();
            worldRow.addProperty("id", dimension);
            int reported = w.getTotalEntities() >= 0 ? w.getTotalEntities() : dimTotal;
            worldRow.addProperty("entities", reported);
            if (world.getTotalEntities() > 0 && reported >= 0) {
                worldRow.addProperty("share_pct", round2(reported * 100.0 / world.getTotalEntities()));
            }
            JsonArray top = entityCountRows(dimCounts, TOP_WORLD_ENTITIES);
            if (!top.isEmpty()) {
                worldRow.add("top_entities", top);
            }
            worlds.add(worldRow);
        }
        return new WorldScan(worlds, playerChunks, playerLocations, hotspots, chunkTotals);
    }

    static JsonObject buildEntityConcentration(List<Integer> chunkTotals, int totalEntities) {
        JsonObject out = new JsonObject();
        if (chunkTotals.isEmpty() || totalEntities <= 0) {
            return out;
        }
        List<Integer> sorted = new ArrayList<>(chunkTotals);
        sorted.sort(Comparator.reverseOrder());
        out.addProperty("chunks_with_entities", sorted.size());
        JsonObject topShare = new JsonObject();
        for (int n : CONCENTRATION_TOP_N) {
            int sum = 0;
            int cap = Math.min(n, sorted.size());
            for (int i = 0; i < cap; i++) {
                sum += sorted.get(i);
            }
            topShare.addProperty(String.valueOf(n), round2(sum * 100.0 / totalEntities));
        }
        out.add("top_n_share_pct", topShare);
        return out;
    }

    static JsonArray buildEntityHotspots(List<EntityHotspot> rows, List<PlayerChunk> players) {
        JsonArray out = new JsonArray();
        rows.sort(Comparator.comparingInt(EntityHotspot::totalEntities).reversed());
        int cap = Math.min(TOP_ENTITY_HOTSPOTS, rows.size());
        for (int i = 0; i < cap; i++) {
            out.add(rows.get(i).toJson(players));
        }
        return out;
    }

    static JsonObject buildFlaggedGamerules(SparkProtos.WorldStatistics world) {
        JsonObject out = new JsonObject();
        for (SparkProtos.WorldStatistics.GameRule rule : world.getGameRulesList()) {
            if (!FLAGGED_GAMERULES.contains(rule.getName().replace("_", "").toLowerCase(java.util.Locale.ROOT))) {
                continue;
            }
            JsonObject row = new JsonObject();
            addNonblank(row, "default", rule.getDefaultValue());
            JsonObject values = new JsonObject();
            rule.getWorldValuesMap().forEach(values::addProperty);
            if (!values.entrySet().isEmpty()) {
                row.add("world_values", values);
            }
            out.add(rule.getName(), row);
        }
        return out;
    }

    record WorldScan(
            JsonArray worlds,
            JsonArray playerChunks,
            List<PlayerChunk> playerLocations,
            List<EntityHotspot> hotspots,
            List<Integer> chunkTotals) {
    }

    record PlayerChunk(String dimension, int chunkX, int chunkZ, int count) {
    }

    record EntityHotspot(
            String dimension,
            int chunkX,
            int chunkZ,
            int totalEntities,
            String topType,
            int topCount,
            Map<String, Integer> entityCounts) {

        JsonObject toJson(List<PlayerChunk> players) {
            JsonObject o = new JsonObject();
            o.addProperty("dimension", dimension);
            o.addProperty("chunk_x", chunkX);
            o.addProperty("chunk_z", chunkZ);
            o.addProperty("block_x_min", chunkX * 16);
            o.addProperty("block_x_max", chunkX * 16 + 15);
            o.addProperty("block_z_min", chunkZ * 16);
            o.addProperty("block_z_max", chunkZ * 16 + 15);
            o.addProperty("total_entities", totalEntities);
            if (topType != null) {
                o.addProperty("top_type", topType);
                o.addProperty("top_count", topCount);
            }
            JsonArray counts = entityCountRows(entityCounts == null ? Map.of() : entityCounts, 0);
            if (!counts.isEmpty()) {
                o.add("entity_counts", counts);
            }
            int sameDimensionPlayers = 0;
            if (players != null) {
                for (PlayerChunk player : players) {
                    if (dimension.equals(player.dimension())) {
                        sameDimensionPlayers += Math.max(0, player.count());
                    }
                }
            }
            o.addProperty("same_dimension_players", sameDimensionPlayers);
            Integer nearest = nearestPlayerDistance(players);
            if (nearest != null) {
                o.addProperty("nearest_player_chunk_distance", nearest);
            }
            return o;
        }

        Integer nearestPlayerDistance(List<PlayerChunk> players) {
            if (players == null || players.isEmpty()) {
                return null;
            }
            int best = Integer.MAX_VALUE;
            boolean found = false;
            for (PlayerChunk player : players) {
                if (!dimension.equals(player.dimension())) {
                    continue;
                }
                int distance = Math.max(Math.abs(chunkX - player.chunkX()), Math.abs(chunkZ - player.chunkZ()));
                if (distance < best) {
                    best = distance;
                    found = true;
                }
            }
            return found ? best : null;
        }
    }

    static JsonObject rollingAverageJson(SparkProtos.RollingAverageValues values) {
        JsonObject out = new JsonObject();
        if (values == null) {
            return out;
        }
        addNonnegative(out, "mean", round2(values.getMean()));
        addNonnegative(out, "max", round2(values.getMax()));
        addNonnegative(out, "min", round2(values.getMin()));
        addNonnegative(out, "median", round2(values.getMedian()));
        addNonnegative(out, "p95", round2(values.getPercentile95()));
        return out;
    }

    static JsonObject buildSystem(SparkSamplerProtos.SamplerMetadata meta) {
        JsonObject sys = new JsonObject();
        if (!meta.hasSystemStatistics()) {
            return sys;
        }
        SparkProtos.SystemStatistics stats = meta.getSystemStatistics();
        if (stats.hasCpu()) {
            JsonObject cpu = new JsonObject();
            cpu.addProperty("usage_unit", "percent");
            if (stats.getCpu().hasProcessUsage()) {
                addNonnegative(cpu, "process_1m", usagePercent(stats.getCpu().getProcessUsage().getLast1M()));
                addNonnegative(cpu, "process_15m", usagePercent(stats.getCpu().getProcessUsage().getLast15M()));
            }
            if (stats.getCpu().hasSystemUsage()) {
                addNonnegative(cpu, "system_1m", usagePercent(stats.getCpu().getSystemUsage().getLast1M()));
                addNonnegative(cpu, "system_15m", usagePercent(stats.getCpu().getSystemUsage().getLast15M()));
            }
            if (stats.getCpu().getThreads() > 0) {
                cpu.addProperty("threads", stats.getCpu().getThreads());
            }
            if (!stats.getCpu().getModelName().isBlank()) {
                cpu.addProperty("model", stats.getCpu().getModelName());
            }
            sys.add("cpu", cpu);
        }
        if (stats.hasMemory()) {
            JsonObject mem = new JsonObject();
            if (stats.getMemory().hasPhysical()) {
                long used = stats.getMemory().getPhysical().getUsed();
                long total = stats.getMemory().getPhysical().getTotal();
                addBytesGb(mem, "physical_used_gb", used);
                addBytesGb(mem, "physical_total_gb", total);
            }
            if (stats.getMemory().hasSwap()) {
                addBytesGb(mem, "swap_used_gb", stats.getMemory().getSwap().getUsed());
                addBytesGb(mem, "swap_total_gb", stats.getMemory().getSwap().getTotal());
            }
            if (!mem.entrySet().isEmpty()) {
                sys.add("memory", mem);
            }
        }
        if (stats.hasDisk()) {
            JsonObject disk = new JsonObject();
            long total = stats.getDisk().getTotal();
            long used = stats.getDisk().getUsed();
            if (total > 0 && used >= 0) {
                disk.addProperty("used_pct", round2(used * 100.0 / total));
                disk.addProperty("used_bytes", used);
                disk.addProperty("total_bytes", total);
                addBytesGb(disk, "used_gb", used);
                addBytesGb(disk, "total_gb", total);
            }
            if (!disk.entrySet().isEmpty()) {
                sys.add("disk", disk);
            }
        }
        if (!stats.getNetMap().isEmpty()) {
            JsonObject network = new JsonObject();
            SparkProtos.SystemStatistics.NetInterface primary = null;
            String primaryName = null;
            for (Map.Entry<String, SparkProtos.SystemStatistics.NetInterface> entry
                    : new TreeMap<>(stats.getNetMap()).entrySet()) {
                if ("lo".equals(entry.getKey())) {
                    continue;
                }
                primary = entry.getValue();
                primaryName = entry.getKey();
                break;
            }
            if (primary == null) {
                Map.Entry<String, SparkProtos.SystemStatistics.NetInterface> first =
                        stats.getNetMap().entrySet().iterator().next();
                primary = first.getValue();
                primaryName = first.getKey();
            }
            if (primaryName != null) {
                network.addProperty("interface", primaryName);
            }
            if (primary.hasTxBytesPerSecond()) {
                JsonObject tx = rollingAverageJson(primary.getTxBytesPerSecond());
                if (!tx.entrySet().isEmpty()) {
                    network.add("tx_bytes_per_sec", tx);
                    if (tx.has("mean")) {
                        network.addProperty("tx_mb_per_sec_mean", round2(tx.get("mean").getAsDouble() / (1024.0 * 1024.0)));
                    }
                    if (tx.has("max")) {
                        network.addProperty("tx_mb_per_sec_max", round2(tx.get("max").getAsDouble() / (1024.0 * 1024.0)));
                    }
                }
            }
            if (primary.hasRxBytesPerSecond()) {
                JsonObject rx = rollingAverageJson(primary.getRxBytesPerSecond());
                if (!rx.entrySet().isEmpty()) {
                    network.add("rx_bytes_per_sec", rx);
                    if (rx.has("mean")) {
                        network.addProperty("rx_kb_per_sec_mean", round2(rx.get("mean").getAsDouble() / 1024.0));
                    }
                }
            }
            if (!network.entrySet().isEmpty()) {
                sys.add("network", network);
            }
        }
        if (!stats.getGcMap().isEmpty()) {
            JsonObject gc = buildSystemGc(stats.getGcMap());
            if (!gc.entrySet().isEmpty()) {
                sys.add("gc", gc);
            }
        }
        if (stats.hasOs()) {
            JsonObject os = new JsonObject();
            addNonblank(os, "name", stats.getOs().getName());
            addNonblank(os, "version", stats.getOs().getVersion());
            addNonblank(os, "arch", stats.getOs().getArch());
            if (!os.entrySet().isEmpty()) {
                sys.add("os", os);
            }
        }
        if (stats.hasJava()) {
            JsonObject java = new JsonObject();
            addNonblank(java, "vendor", stats.getJava().getVendor());
            addNonblank(java, "version", stats.getJava().getVersion());
            addNonblank(java, "vendor_version", stats.getJava().getVendorVersion());
            addNonblank(java, "vm_args", stats.getJava().getVmArgs());
            if (!java.entrySet().isEmpty()) {
                sys.add("java", java);
            }
        }
        if (stats.hasJvm()) {
            JsonObject jvm = new JsonObject();
            addNonblank(jvm, "name", stats.getJvm().getName());
            addNonblank(jvm, "vendor", stats.getJvm().getVendor());
            addNonblank(jvm, "version", stats.getJvm().getVersion());
            if (!jvm.entrySet().isEmpty()) {
                sys.add("jvm", jvm);
            }
        }
        if (stats.getUptime() >= 0) {
            sys.addProperty("uptime_ms", stats.getUptime());
        }
        return sys;
    }

    static JsonObject buildSystemGc(Map<String, SparkProtos.SystemStatistics.Gc> collectors) {
        JsonObject out = new JsonObject();
        JsonObject rows = new JsonObject();
        long totalCollections = 0;
        for (Map.Entry<String, SparkProtos.SystemStatistics.Gc> entry : new TreeMap<>(collectors).entrySet()) {
            SparkProtos.SystemStatistics.Gc value = entry.getValue();
            JsonObject row = new JsonObject();
            if (value.getTotal() >= 0) {
                row.addProperty("collections", value.getTotal());
                totalCollections += value.getTotal();
            }
            addNonnegative(row, "avg_time_ms", value.getAvgTime());
            addNonnegative(row, "avg_frequency_seconds", value.getAvgFrequency());
            if (!row.entrySet().isEmpty()) {
                rows.add(entry.getKey(), row);
            }
        }
        if (!rows.entrySet().isEmpty()) {
            out.addProperty("total_collections", totalCollections);
            out.add("collectors", rows);
        }
        return out;
    }

    static JsonObject buildPlatformGc(Map<String, SparkProtos.PlatformStatistics.Gc> collectors) {
        JsonObject out = new JsonObject();
        JsonObject rows = new JsonObject();
        long totalCollections = 0;
        for (Map.Entry<String, SparkProtos.PlatformStatistics.Gc> entry : new TreeMap<>(collectors).entrySet()) {
            SparkProtos.PlatformStatistics.Gc value = entry.getValue();
            JsonObject row = new JsonObject();
            if (value.getTotal() >= 0) {
                row.addProperty("collections", value.getTotal());
                totalCollections += value.getTotal();
            }
            addNonnegative(row, "avg_time_ms", value.getAvgTime());
            addNonnegative(row, "avg_frequency_seconds", value.getAvgFrequency());
            if (!row.entrySet().isEmpty()) {
                rows.add(entry.getKey(), row);
            }
        }
        if (!rows.entrySet().isEmpty()) {
            out.addProperty("total_collections", totalCollections);
            out.add("collectors", rows);
        }
        return out;
    }

    static JsonObject buildCapture(SparkSamplerProtos.SamplerMetadata meta) {
        JsonObject cap = new JsonObject();
        if (meta.hasCreator()) {
            cap.addProperty("creator", meta.getCreator().getName());
            cap.addProperty("creator_type", meta.getCreator().getType().name().toLowerCase(Locale.ROOT));
        }
        if (!meta.getComment().isBlank()) {
            cap.addProperty("comment", meta.getComment());
        }
        JsonObject settings = new JsonObject();
        addNonnegative(settings, "interval_us", meta.getInterval());
        settings.addProperty("engine", engineName(meta.getSamplerEngine()));
        settings.addProperty("async_engine",
                meta.getSamplerEngine() == SparkSamplerProtos.SamplerMetadata.SamplerEngine.ASYNC);
        if (!meta.getSamplerEngineVersion().isBlank()) {
            settings.addProperty("engine_version", meta.getSamplerEngineVersion());
        }
        if (meta.hasDataAggregator()) {
            SparkSamplerProtos.SamplerMetadata.DataAggregator agg = meta.getDataAggregator();
            settings.addProperty("aggregator",
                    agg.getType() == SparkSamplerProtos.SamplerMetadata.DataAggregator.Type.TICKED
                            ? "ticked" : "simple");
            settings.addProperty("thread_grouper", agg.getThreadGrouper().name().toLowerCase(Locale.ROOT));
            if (agg.getTickLengthThreshold() >= 0) {
                settings.addProperty("tick_length_threshold", agg.getTickLengthThreshold());
            }
            if (agg.getNumberOfIncludedTicks() >= 0) {
                settings.addProperty("included_ticks", agg.getNumberOfIncludedTicks());
            }
        }
        if (meta.hasThreadDumper()) {
            SparkSamplerProtos.SamplerMetadata.ThreadDumper dumper = meta.getThreadDumper();
            String filter = switch (dumper.getType()) {
                case SPECIFIC -> "specific";
                case REGEX -> "regex";
                default -> "all";
            };
            settings.addProperty("thread_filter", filter);
            if (dumper.getPatternsCount() > 0) {
                settings.addProperty("thread_pattern_count", dumper.getPatternsCount());
            }
            if (dumper.getIdsCount() > 0) {
                settings.addProperty("thread_id_count", dumper.getIdsCount());
            }
        }
        cap.add("profiler_settings", settings);
        if (!meta.getServerConfigurationsMap().isEmpty()) {
            JsonObject configs = new JsonObject();
            meta.getServerConfigurationsMap().forEach(configs::addProperty);
            cap.add("server_configurations", configs);
            String properties = meta.getServerConfigurationsMap().get("server.properties");
            JsonObject selected = selectedServerProperties(properties);
            if (!selected.entrySet().isEmpty()) {
                cap.add("selected_server_properties", selected);
            }
        }
        JsonArray datapacks = buildDatapacks(meta);
        if (!datapacks.isEmpty()) {
            cap.add("datapacks", datapacks);
        }
        return cap;
    }

    static JsonObject selectedServerProperties(String propertiesJson) {
        JsonObject out = new JsonObject();
        if (propertiesJson == null || propertiesJson.isBlank()) {
            return out;
        }
        try {
            JsonObject parsed = com.google.gson.JsonParser.parseString(propertiesJson).getAsJsonObject();
            for (String key : SELECTED_SERVER_PROPERTY_KEYS) {
                if (SECRET_SERVER_PROPERTY_KEYS.contains(key)) {
                    continue;
                }
                if (!parsed.has(key) || parsed.get(key).isJsonNull()) {
                    continue;
                }
                JsonElement value = parsed.get(key);
                if (value.isJsonPrimitive()) {
                    out.add(key, value);
                }
            }
        } catch (Exception ignored) {
            return out;
        }
        return out;
    }

    static JsonArray buildTimeline(SparkSamplerProtos.SamplerData data) {
        JsonArray timeline = new JsonArray();
        if (data.getTimeWindowStatisticsMap().isEmpty()) {
            return timeline;
        }
        TreeMap<Integer, SparkProtos.WindowStatistics> sorted = new TreeMap<>(data.getTimeWindowStatisticsMap());
        for (Map.Entry<Integer, SparkProtos.WindowStatistics> e : sorted.entrySet()) {
            SparkProtos.WindowStatistics w = e.getValue();
            JsonObject row = new JsonObject();
            row.addProperty("window", e.getKey());
            addNonnegative(row, "ticks", w.getTicks());
            addNonnegative(row, "tps", round2(w.getTps()));
            addNonnegative(row, "mspt_median", round2(w.getMsptMedian()));
            addNonnegative(row, "mspt_max", round2(w.getMsptMax()));
            addNonnegative(row, "players", w.getPlayers());
            addNonnegative(row, "entities", w.getEntities());
            addNonnegative(row, "tile_entities", w.getTileEntities());
            addNonnegative(row, "chunks", w.getChunks());
            if (w.getCpuProcess() >= 0) {
                row.addProperty("cpu_process", usagePercent(w.getCpuProcess()));
                row.addProperty("cpu_unit", "percent");
            }
            if (w.getStartTime() > 0) {
                row.addProperty("start_at", SparkProfileFacts.formatCapturedAt(Instant.ofEpochMilli(w.getStartTime())));
            }
            if (w.getEndTime() > 0) {
                row.addProperty("end_at", SparkProfileFacts.formatCapturedAt(Instant.ofEpochMilli(w.getEndTime())));
            }
            timeline.add(row);
        }
        return timeline;
    }

    static JsonObject buildCallTree(
            SparkSamplerProtos.SamplerData data,
            List<AnalyzedThread> threads,
            double normalizationWeight) {
        JsonObject out = new JsonObject();
        out.addProperty("bounded", false);
        out.addProperty("max_nodes", MAX_TREE_NODES);
        out.addProperty("max_depth", MAX_TREE_DEPTH);
        out.addProperty("max_children_per_node", MAX_TREE_CHILDREN);
        out.addProperty("normalization", "selected_server_thread_root");
        out.addProperty("normalization_value", round2(normalizationWeight));
        boolean allocation = data.hasMetadata()
                && data.getMetadata().getSamplerMode() == SparkSamplerProtos.SamplerMetadata.SamplerMode.ALLOCATION;
        out.addProperty("value_unit", allocation ? "bytes" : "ms");
        JsonArray windows = new JsonArray();
        data.getTimeWindowsList().forEach(windows::add);
        out.add("time_windows", windows);

        TreeBudget budget = new TreeBudget(MAX_TREE_NODES);
        JsonArray rows = new JsonArray();
        for (int threadIndex = 0; threadIndex < threads.size(); threadIndex++) {
            AnalyzedThread thread = threads.get(threadIndex);
            JsonObject row = new JsonObject();
            String threadId = "thread-" + threadIndex;
            row.addProperty("id", threadId);
            row.addProperty("name", thread.name());
            row.addProperty("selected", thread.selected);
            addWeights(row, thread.inclusive, thread.self, normalizationWeight);
            List<AnalyzedNode> rankedRoots = new ArrayList<>(thread.roots);
            rankedRoots.sort(Comparator.comparingDouble(AnalyzedNode::inclusiveTotal).reversed());
            JsonArray children = new JsonArray();
            for (int rootIndex = 0; rootIndex < rankedRoots.size(); rootIndex++) {
                AnalyzedNode root = rankedRoots.get(rootIndex);
                JsonObject child = treeNodeJson(root, normalizationWeight, budget, 0,
                        threadId + ":node-" + rootIndex, threadId);
                if (child != null) {
                    children.add(child);
                }
            }
            row.add("children", children);
            int omitted = Math.max(0, rankedRoots.size() - children.size());
            if (omitted > 0) {
                row.addProperty("truncated_children", omitted);
            }
            rows.add(row);
        }
        out.add("threads", rows);
        int emitted = MAX_TREE_NODES - budget.remaining;
        out.addProperty("nodes_emitted", emitted);
        out.addProperty("truncated", budget.truncated);
        if (budget.truncated) {
            out.addProperty("bounded", true);
        }
        return out;
    }

    static JsonObject treeNodeJson(
            AnalyzedNode node,
            double normalizationWeight,
            TreeBudget budget,
            int depth,
            String nodeId,
            String parentId) {
        if (depth >= MAX_TREE_DEPTH || budget.remaining <= 0) {
            budget.truncated = true;
            return null;
        }
        budget.remaining--;
        JsonObject out = new JsonObject();
        out.addProperty("id", nodeId);
        out.addProperty("parent_id", parentId);
        out.addProperty("class", node.className);
        out.addProperty("method", node.methodName);
        out.addProperty("mod_id", node.modId);
        if (node.methodDesc != null && !node.methodDesc.isBlank()) {
            out.addProperty("method_desc", node.methodDesc);
        }
        if (node.source != null) {
            out.addProperty("source", node.source);
        }
        if (node.line != null) {
            out.addProperty("line", node.line);
        }
        if (node.parentLine != null) {
            out.addProperty("parent_line", node.parentLine);
        }
        addWeights(out, node.inclusive, node.self, normalizationWeight);
        List<AnalyzedNode> rankedChildren = new ArrayList<>(node.children);
        rankedChildren.sort(Comparator.comparingDouble(AnalyzedNode::inclusiveTotal).reversed());
        JsonArray children = new JsonArray();
        int cap = Math.min(MAX_TREE_CHILDREN, rankedChildren.size());
        for (int i = 0; i < cap; i++) {
            JsonObject child = treeNodeJson(rankedChildren.get(i), normalizationWeight, budget, depth + 1,
                    nodeId + "." + i, nodeId);
            if (child == null) {
                break;
            }
            children.add(child);
        }
        out.add("children", children);
        int omitted = Math.max(0, rankedChildren.size() - children.size());
        if (omitted > 0) {
            out.addProperty("truncated_children", omitted);
            budget.truncated = true;
        }
        return out;
    }

    static void addWeights(
            JsonObject out,
            double[] inclusive,
            double[] self,
            double normalizationWeight) {
        double inclusiveTotal = sum(inclusive);
        double selfTotal = sum(self);
        out.addProperty("inclusive_weight", round2(inclusiveTotal));
        out.addProperty("self_weight", round2(selfTotal));
        out.addProperty("involvement_pct", round2(inclusiveTotal * 100.0 / normalizationWeight));
        out.addProperty("own_pct", round2(selfTotal * 100.0 / normalizationWeight));
        out.add("inclusive_by_window", valuesJson(inclusive));
        out.add("self_by_window", valuesJson(self));
    }

    static JsonArray valuesJson(double[] values) {
        JsonArray out = new JsonArray();
        for (double value : values) {
            out.add(round2(value));
        }
        return out;
    }

    /**
     * D11: for an execution profile, the header grade follows the {@code spark.tick.health} finding once the
     * findings are built, so the grade and the finding never disagree. Critical is critical, warn is degraded, info
     * is healthy. With no tick finding, or for an allocation profile, the grade the six tick limits gave stays.
     * When the grade moves between healthy and not, a headline that only said the old grade moves with it.
     */
    static void regrade(JsonObject profile) {
        if (profile == null || !profile.has("verdict") || !profile.get("verdict").isJsonObject()
                || SparkProfileFacts.isAllocation(profile)
                || !profile.has("key_findings") || !profile.get("key_findings").isJsonArray()) {
            return;
        }
        String severity = null;
        for (var row : profile.getAsJsonArray("key_findings")) {
            if (row.isJsonObject() && row.getAsJsonObject().has("id")
                    && "spark.tick.health".equals(row.getAsJsonObject().get("id").getAsString())
                    && row.getAsJsonObject().has("severity")) {
                severity = row.getAsJsonObject().get("severity").getAsString();
            }
        }
        if (severity == null) {
            return;
        }
        String grade = "critical".equals(severity) ? "critical" : "warn".equals(severity) ? "degraded" : "healthy";
        JsonObject verdict = profile.getAsJsonObject("verdict");
        String old = verdict.has("grade") ? verdict.get("grade").getAsString() : null;
        if (grade.equals(old)) {
            return;
        }
        verdict.addProperty("grade", grade);
        String healthy = RulebookText.say("text.spark.verdict_headline_healthy_cpu", RulebookText.values());
        boolean client = "client".equals(platformType(profile));
        String lagging = RulebookText.say(client ? "text.spark.verdict_headline_lagging_client"
                : "text.spark.verdict_headline_lagging_cpu", RulebookText.values());
        String headline = verdict.has("headline") ? verdict.get("headline").getAsString() : null;
        boolean wasHealthy = "healthy".equals(old);
        boolean nowHealthy = "healthy".equals(grade);
        if (wasHealthy != nowHealthy) {
            if (nowHealthy && lagging.equals(headline)) {
                verdict.addProperty("headline", healthy);
            } else if (!nowHealthy && healthy.equals(headline)) {
                verdict.addProperty("headline", lagging);
            }
        }
    }
}
