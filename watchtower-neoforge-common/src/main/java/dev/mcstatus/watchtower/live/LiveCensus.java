package dev.mcstatus.watchtower.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.WatchtowerSelfCost;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;

import java.util.List;

/**
 * The entity and chunk counts the live charts show: the full world census every minute or so, and the cheap
 * 30 second light count in between. Readers see memory only; the walk of the world happens in {@link #refresh},
 * which the live tick calls. Results are published as one object so a reader never mixes two scans.
 */
public final class LiveCensus {
    /**
     * The last finished entity scan, published as one object so a reader on another thread never
     * pairs one scan's entity total with another scan's chunks or rows. {@code census} is null when
     * it was the 30s light count; then {@code lightDimensions} holds that count's three vanilla rows.
     */
    public record Scan(JsonObject census, long entities, long chunks,
                       List<WatchtowerSample.DimensionSample> lightDimensions) {
    }

    private volatile long lastWorldCensusEpoch;
    private volatile long lastEntityScanEpoch;
    private volatile long entities = -1;
    private volatile long chunks = -1;
    private volatile long unattendedChunks = -1;
    private volatile Scan lastScan;
    private volatile JsonObject cachedWorldCensus;

    public long entities() {
        return entities;
    }

    public long chunks() {
        return chunks;
    }

    public long unattendedChunks() {
        return unattendedChunks;
    }

    /** Epoch seconds the last scan started (for the census, when it finished), or 0 before the first. */
    public long scannedAt() {
        return lastEntityScanEpoch;
    }

    public Scan scan() {
        return lastScan;
    }

    /** Latest world-pressure census JSON, or null if none yet. */
    public JsonObject latest() {
        JsonObject c = cachedWorldCensus;
        return c != null ? c.deepCopy() : null;
    }

    /** World caches go when the world stops. The next world scans at once, as a fresh boot does. */
    public void clear() {
        cachedWorldCensus = null;
        lastScan = null;
        entities = -1;
        chunks = -1;
        unattendedChunks = -1;
        lastWorldCensusEpoch = 0;
        lastEntityScanEpoch = 0;
    }

    /** Takes the census when it is due, otherwise the light count when that is. Runs on the live tick. */
    public void refresh(ServerContext server, long now) {
        int censusInterval = LiveConfig.configInt(60, () -> ModRuntime.config().liveWorldCensusIntervalSeconds());
        long censusAge = now - lastWorldCensusEpoch;
        // Back off the full world census while Watchtower is over its own tick budget, but never
        // starve it for more than four intervals.
        boolean censusDue = ModRuntime.config().countEntities()
                && censusAge >= censusInterval
                && (!WatchtowerSelfCost.get().isOverBudget() || censusAge >= censusInterval * 4L);
        if (censusDue) {
            lastWorldCensusEpoch = now;
            try {
                WatchtowerSample.WorldCensus census = server.collectWorldCensus();
                cachedWorldCensus = worldCensusToJson(census);
                long entitySum = 0;
                long chunkSum = 0;
                long unattended = 0;
                for (WatchtowerSample.DimensionCensus d : census.dimensions()) {
                    entitySum += d.entities();
                    chunkSum += d.loadedChunks();
                    if (d.players() == 0) {
                        unattended += d.loadedChunks();
                    }
                }
                entities = entitySum;
                chunks = chunkSum;
                unattendedChunks = unattended;
                lastScan = new Scan(cachedWorldCensus, entitySum, chunkSum, List.of());
                lastEntityScanEpoch = now; // supersede plain entity scan, only once the census has finished
            } catch (Exception e) {
                ModRuntime.logger().debug("Live world census failed: {}", e.toString());
            }
        } else {
            int entityInterval = LiveConfig.configInt(30, () -> ModRuntime.config().liveCountEntitiesIntervalSeconds());
            if (now - lastEntityScanEpoch >= entityInterval && ModRuntime.config().countEntities()) {
                lastEntityScanEpoch = now;
                try {
                    WatchtowerSample.Sample sample = server.collectSampleLight();
                    entities = sample.entities();
                    chunks = sample.chunks();
                    lastScan = new Scan(null, sample.entities(), sample.chunks(),
                            sample.dimensions() == null ? List.of() : List.copyOf(sample.dimensions()));
                } catch (Exception e) {
                    ModRuntime.logger().debug("Live entity scan failed: {}", e.toString());
                }
            }
        }
    }

    /** Test only. Records a finished 30s light count with its own dimension rows. */
    public void publishLight(long entityTotal, long chunkTotal, List<WatchtowerSample.DimensionSample> rows) {
        this.entities = entityTotal;
        this.chunks = chunkTotal;
        this.lastScan = new Scan(null, entityTotal, chunkTotal, List.copyOf(rows));
        if (lastEntityScanEpoch <= 0) {
            lastEntityScanEpoch = 1;
        }
    }

    /** Test only. Records a finished entity scan without walking the world. */
    public void publishScan(long entityTotal, long chunkTotal, JsonObject census, boolean fromCensus) {
        this.entities = entityTotal;
        this.chunks = chunkTotal;
        if (census != null) {
            this.cachedWorldCensus = census;
        }
        this.lastScan = new Scan(fromCensus ? this.cachedWorldCensus : null, entityTotal, chunkTotal, List.of());
        if (lastEntityScanEpoch <= 0) {
            lastEntityScanEpoch = 1;
        }
    }

    /** Map glue census DTO to JSON for ops-cache and analyzer (no Minecraft types). */
    static JsonObject worldCensusToJson(WatchtowerSample.WorldCensus census) {
        JsonObject out = new JsonObject();
        if (census == null) {
            out.add("dimensions", new JsonArray());
            return out;
        }
        if (census.takenAt() != null) {
            out.addProperty("census_at", census.takenAt().toString());
        }
        JsonArray dims = new JsonArray();
        for (WatchtowerSample.DimensionCensus d : census.dimensions()) {
            JsonObject row = new JsonObject();
            row.addProperty("id", d.id());
            row.addProperty("entities", d.entities());
            row.addProperty("items", d.items());
            row.addProperty("living", d.living());
            row.addProperty("loaded_chunks", d.loadedChunks());
            row.addProperty("forced_chunks", d.forcedChunks());
            row.addProperty("spawn_chunks", d.spawnChunks());
            row.addProperty("mod_forced_chunks", d.modForcedChunks());
            row.addProperty("players", d.players());
            row.addProperty("unattended", d.players() == 0 && d.loadedChunks() > 0);
            JsonArray top = new JsonArray();
            if (d.topTypes() != null) {
                for (WatchtowerSample.TypeCount tc : d.topTypes()) {
                    JsonObject t = new JsonObject();
                    t.addProperty("type", tc.type());
                    t.addProperty("count", tc.count());
                    top.add(t);
                }
            }
            row.add("top_types", top);
            dims.add(row);
        }
        out.add("dimensions", dims);
        // piles is null when the census skipped the table; then the three fields are left out.
        if (census.piles() != null) {
            JsonArray piles = new JsonArray();
            for (WatchtowerSample.Pile p : census.piles()) {
                JsonObject row = new JsonObject();
                row.addProperty("dimension", p.dimension());
                row.addProperty("kind", p.kind());
                row.addProperty("type", p.type());
                row.addProperty("chunk_x", p.chunkX());
                row.addProperty("chunk_z", p.chunkZ());
                row.addProperty("x", p.x());
                row.addProperty("y", p.y());
                row.addProperty("z", p.z());
                row.addProperty("count", p.count());
                piles.add(row);
            }
            out.add("piles", piles);
            if (census.takenAt() != null) {
                out.addProperty("piles_at", census.takenAt().toString());
            }
            out.addProperty("piles_truncated", census.pilesTruncated());
        }
        return out;
    }
}
