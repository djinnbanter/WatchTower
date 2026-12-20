package dev.mcstatus.watchtower.neoforge;

import dev.mcstatus.watchtower.core.status.DerivedTps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import net.neoforged.neoforgespi.language.IModInfo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import dev.mcstatus.watchtower.LiveMetricsService;
import dev.mcstatus.watchtower.core.collect.ModJarMetadataCache;
import dev.mcstatus.watchtower.core.collect.mods.ModNesting;
import dev.mcstatus.watchtower.live.PileCounter;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class WatchtowerSampler {
    private static final Set<String> DEFAULT_DIMENSIONS = Set.of(
            "minecraft:overworld",
            "minecraft:the_nether",
            "minecraft:the_end"
    );
    private static final int MAX_CENSUS_DIMENSIONS = 24;

    private WatchtowerSampler() {
    }

    public static WatchtowerSample.Sample collect(MinecraftServer server) {
        double mspt = TickMetrics.smoothedMspt();
        double tps = DerivedTps.fromMspt(mspt);
        int players = server.getPlayerCount();
        LiveMetricsService.EntitySnapshot cached = LiveMetricsService.get().entitySnapshot();
        long entities;
        long chunks;
        List<WatchtowerSample.DimensionSample> dimensions;
        if (cached.census() == null) {
            entities = cached.entities();
            chunks = cached.chunks();
            dimensions = new ArrayList<>();
            // The light count's own rows, so the totals and the rows come from the same scan.
            for (WatchtowerSample.DimensionSample row : cached.lightDimensions()) {
                dimensions.add(new WatchtowerSample.DimensionSample(
                        row.id(), tps, mspt, row.entities(), row.chunks()));
            }
        } else {
            dimensions = dimensionsFromCensus(cached.census(), tps, mspt);
            entities = 0;
            chunks = 0;
            for (WatchtowerSample.DimensionSample row : dimensions) {
                entities += row.entities();
                chunks += row.chunks();
            }
        }

        dimensions.sort(Comparator.comparing(WatchtowerSample.DimensionSample::id));

        int modCount = countMods(server);
        List<WatchtowerSample.ModSample> mods = sampleMods(server.getServerDirectory());
        List<WatchtowerSample.PlayerSample> playerSamples = samplePlayers(server);
        WatchtowerSample.HeapMb heap = sampleHeap();

        return new WatchtowerSample.Sample(
                mspt,
                tps,
                players,
                entities,
                chunks,
                modCount,
                dimensions,
                TickMetrics.sessionMspt(),
                heap,
                playerSamples,
                mods
        );
    }

    /** Dimension rows from the cached census. Does not iterate entities. */
    private static List<WatchtowerSample.DimensionSample> dimensionsFromCensus(
            JsonObject census, double tps, double mspt) {
        List<WatchtowerSample.DimensionSample> dimensions = new ArrayList<>();
        if (census == null || !census.has("dimensions") || !census.get("dimensions").isJsonArray()) {
            return dimensions;
        }
        JsonArray rows = census.getAsJsonArray("dimensions");
        for (JsonElement el : rows) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (!row.has("id") || row.get("id").isJsonNull()) {
                continue;
            }
            // snapshot.json has always held the three vanilla dimensions. The census also walks mod
            // dimensions; leaving them in would make the totals step whenever the last scan changed kind.
            if (!DEFAULT_DIMENSIONS.contains(row.get("id").getAsString())) {
                continue;
            }
            long rowEntities = row.has("entities") && !row.get("entities").isJsonNull()
                    ? row.get("entities").getAsLong() : 0L;
            long rowChunks = row.has("loaded_chunks") && !row.get("loaded_chunks").isJsonNull()
                    ? row.get("loaded_chunks").getAsLong() : 0L;
            dimensions.add(new WatchtowerSample.DimensionSample(
                    row.get("id").getAsString(), tps, mspt, rowEntities, rowChunks));
        }
        return dimensions;
    }

    /**
     * Tick-safe sample for lag capture / live metrics — never walks mod jars.
     * Still walks entities. Live metrics calls this on the tick, about every 30s.
     */
    public static WatchtowerSample.Sample collectLight(MinecraftServer server) {
        double mspt = TickMetrics.smoothedMspt();
        double tps = DerivedTps.fromMspt(mspt);
        int players = server.getPlayerCount();
        long entities = -1;
        long chunks = -1;
        List<WatchtowerSample.DimensionSample> dimensions = new ArrayList<>();

        boolean countEntities = ModRuntime.config().countEntities();
        if (countEntities) {
            entities = 0;
            chunks = 0;
            for (ServerLevel level : server.getAllLevels()) {
                String dimId = level.dimension().location().toString();
                if (!DEFAULT_DIMENSIONS.contains(dimId)) {
                    continue;
                }
                long levelChunks = level.getChunkSource().getLoadedChunksCount();
                long levelEntities = 0;
                for (Entity ignored : level.getAllEntities()) {
                    levelEntities++;
                }
                chunks += levelChunks;
                entities += levelEntities;
                dimensions.add(new WatchtowerSample.DimensionSample(dimId, tps, mspt, levelEntities, levelChunks));
            }
        }

        dimensions.sort(Comparator.comparing(WatchtowerSample.DimensionSample::id));

        int modCount = countMods(server);
        List<WatchtowerSample.PlayerSample> playerSamples = samplePlayers(server);
        WatchtowerSample.HeapMb heap = sampleHeap();

        return new WatchtowerSample.Sample(
                mspt,
                tps,
                players,
                entities,
                chunks,
                modCount,
                dimensions,
                TickMetrics.sessionMspt(),
                heap,
                playerSamples,
                List.of()
        );
    }

    /**
     * Per-dimension world census for pressure analysis. Walks all loaded levels (including
     * mod dimensions). Must run on the server tick thread.
     */
    public static WatchtowerSample.WorldCensus collectWorldCensus(MinecraftServer server) {
        if (!ModRuntime.config().countEntities()) {
            return WatchtowerSample.WorldCensus.empty();
        }
        List<WatchtowerSample.DimensionCensus> rows = new ArrayList<>();
        // Null when WatchTower is over its own tick budget: this census then skips the item pile table.
        PileCounter piles = PileCounter.startIfAffordable();
        for (ServerLevel level : server.getAllLevels()) {
            String dimId = level.dimension().location().toString();
            long entities = 0;
            long items = 0;
            long living = 0;
            Map<String, Long> byType = new HashMap<>();
            for (Entity e : level.getAllEntities()) {
                entities++;
                if (e instanceof ItemEntity itemEntity) {
                    items++;
                    if (piles != null) {
                        piles.add(Mth.floor(itemEntity.getX()) >> 4, Mth.floor(itemEntity.getZ()) >> 4,
                                itemEntity.getX(), itemEntity.getY(), itemEntity.getZ(),
                                itemEntity.getItem().getItem());
                    }
                } else if (e instanceof LivingEntity) {
                    living++;
                }
                ResourceLocation rl = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
                String typeKey = rl != null ? rl.toString() : "unknown";
                byType.merge(typeKey, 1L, Long::sum);
            }
            if (piles != null) {
                piles.finishDimension(dimId, WatchtowerSampler::itemTypeName);
            }
            long loadedChunks = level.getChunkSource().getLoadedChunksCount();
            ChunkLoadBreakdown.Counts load = ChunkLoadBreakdown.collect(level);
            int players = level.players().size();
            rows.add(new WatchtowerSample.DimensionCensus(
                    dimId,
                    entities,
                    items,
                    living,
                    loadedChunks,
                    load.vanillaForced(),
                    load.spawnChunks(),
                    load.modForced(),
                    players,
                    topN(byType, 8)));
        }
        rows.sort(Comparator.comparingLong(WatchtowerSample.DimensionCensus::entities).reversed());
        if (rows.size() > MAX_CENSUS_DIMENSIONS) {
            // The three vanilla dimensions always stay: snapshot.json is built from them.
            List<WatchtowerSample.DimensionCensus> kept = new ArrayList<>();
            for (WatchtowerSample.DimensionCensus row : rows) {
                if (DEFAULT_DIMENSIONS.contains(row.id())) {
                    kept.add(row);
                }
            }
            for (WatchtowerSample.DimensionCensus row : rows) {
                if (kept.size() >= MAX_CENSUS_DIMENSIONS) {
                    break;
                }
                if (!DEFAULT_DIMENSIONS.contains(row.id())) {
                    kept.add(row);
                }
            }
            kept.sort(Comparator.comparingLong(WatchtowerSample.DimensionCensus::entities).reversed());
            rows = kept;
        }
        if (piles == null) {
            return new WatchtowerSample.WorldCensus(Instant.now(), List.copyOf(rows));
        }
        Set<String> keptDimensions = new HashSet<>();
        for (WatchtowerSample.DimensionCensus row : rows) {
            keptDimensions.add(row.id());
        }
        List<WatchtowerSample.Pile> top = piles.top().stream()
                .filter(p -> keptDimensions.contains(p.dimension()))
                .toList();
        return new WatchtowerSample.WorldCensus(Instant.now(), List.copyOf(rows), top, piles.truncated());
    }

    /** The registry name of an item, for the five rows that make the pile table. */
    private static String itemTypeName(Object item) {
        ResourceLocation rl = BuiltInRegistries.ITEM.getKey((Item) item);
        return rl != null ? rl.toString() : null;
    }

    private static List<WatchtowerSample.TypeCount> topN(Map<String, Long> byType, int n) {
        return byType.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(n)
                .map(e -> new WatchtowerSample.TypeCount(e.getKey(), e.getValue()))
                .toList();
    }

    public static WatchtowerSample.HeapMb sampleHeapOnly() {
        return WatchtowerSample.sampleHeapOnly();
    }

    private static WatchtowerSample.HeapMb sampleHeap() {
        return WatchtowerSample.sampleHeapOnly();
    }

    private static List<WatchtowerSample.PlayerSample> samplePlayers(MinecraftServer server) {
        List<WatchtowerSample.PlayerSample> out = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            String dim = player.level().dimension().location().toString();
            out.add(new WatchtowerSample.PlayerSample(
                    player.getGameProfile().getName(),
                    player.getUUID().toString(),
                    player.connection.latency(),
                    dim));
        }
        return out;
    }

    private static List<WatchtowerSample.ModSample> sampleMods(Path serverDir) {
        List<WatchtowerSample.ModSample> out = new ArrayList<>();
        Map<String, String> nestedToParent = ModJarMetadataCache.get().nestedIdToParentJar();
        Path modsDir = serverDir != null ? serverDir.resolve("mods") : null;
        try {
            for (IModInfo info : ModList.get().getMods()) {
                String id = info.getModId();
                if ("minecraft".equals(id) || "neoforge".equals(id)) {
                    continue;
                }
                String pathStr = owningFilePath(info);
                String jarFile = null;
                boolean nested = false;
                String parentJar = null;
                String nestedPath = null;

                if (pathStr != null && !pathStr.isBlank()) {
                    String normalized = pathStr.replace('\\', '/');
                    int bang = normalized.indexOf('!');
                    if (bang > 0) {
                        nested = true;
                        String outer = normalized.substring(0, bang);
                        int slash = Math.max(outer.lastIndexOf('/'), outer.lastIndexOf('\\'));
                        parentJar = slash >= 0 ? outer.substring(slash + 1) : outer;
                        nestedPath = normalized.substring(bang + 1);
                        if (nestedPath.startsWith("/")) {
                            nestedPath = nestedPath.substring(1);
                        }
                        jarFile = parentJar;
                    } else {
                        Path p = Path.of(pathStr);
                        jarFile = p.getFileName() != null ? p.getFileName().toString() : null;
                        if (modsDir != null && jarFile != null) {
                            // The loader gave us this path for a loaded mod, so the file exists.
                            // The name check covers a mods folder reached through a link or junction.
                            nested = !(ModNesting.isTopLevelModsFile(modsDir, p)
                                    || ModJarMetadataCache.get().hasTopLevelJar(jarFile))
                                    || normalized.toLowerCase(Locale.ROOT).contains("/jarjar/")
                                    || normalized.toLowerCase(Locale.ROOT).contains("META-INF/jars/".toLowerCase(Locale.ROOT));
                            if (nested) {
                                parentJar = nestedToParent.get(id.toLowerCase(Locale.ROOT));
                            }
                        }
                    }
                }

                if (!nested) {
                    String mappedParent = nestedToParent.get(id.toLowerCase(Locale.ROOT));
                    if (mappedParent != null) {
                        nested = true;
                        parentJar = mappedParent;
                        if (jarFile == null) {
                            jarFile = mappedParent;
                        }
                    }
                }

                out.add(new WatchtowerSample.ModSample(
                        id,
                        info.getVersion().toString(),
                        info.getDisplayName(),
                        jarFile,
                        nested,
                        parentJar,
                        nestedPath));
            }
        } catch (Exception e) {
            WatchtowerMod.LOGGER.debug("Mod list sample failed: {}", e.toString());
        }
        out.sort(Comparator.comparing(WatchtowerSample.ModSample::id));
        return out;
    }

    private static String owningFilePath(IModInfo info) {
        try {
            var owning = info.getOwningFile();
            if (owning == null) {
                return null;
            }
            var file = owning.getFile();
            if (file == null) {
                return null;
            }
            Path path = file.getFilePath();
            return path != null ? path.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** The count the off-thread jar cache published, or -1 until mods/ has been counted once. */
    private static int countMods(MinecraftServer server) {
        ModJarMetadataCache cache = ModJarMetadataCache.get();
        return cache.jarCountKnown() ? cache.topLevelJarCount() : -1;
    }

    public static WatchtowerSample.Sample currentSample() {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return new WatchtowerSample.Sample(0, 0, 0, -1, -1, 0, List.of(),
                    new WatchtowerSample.SessionMspt(0, 0, 0, 0, null),
                    new WatchtowerSample.HeapMb(0, 0, 0), List.of(), List.of());
        }
        return collect(server);
    }
}
