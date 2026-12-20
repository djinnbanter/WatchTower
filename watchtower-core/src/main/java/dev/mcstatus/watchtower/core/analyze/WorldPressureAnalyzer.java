package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * World-pressure census analysis (1.1.9). Pure JSON — no Minecraft types.
 *
 * <p>Classifies sustained entity/chunk pressure against quiet-hours baselines and
 * MSPT correlation. Never kills entities or unloads chunks.
 */
public final class WorldPressureAnalyzer {

    /** Minutes of rollups before the quiet-hours baseline counts as learned: a sample floor, not a verdict. */
    public static final int LEARNING_MIN_MINUTES = 360;
    /** Minutes of rollups a correlation needs: a sample floor, not a verdict. */
    public static final int CORRELATION_MIN_MINUTES = 60;

    private WorldPressureAnalyzer() {
    }

    /**
     * Assemble a full {@code world_pressure} ops-cache block.
     *
     * @param census   JSON from {@code LiveMetricsService.latestWorldCensus()} (dimensions[])
     * @param rows     L1 rollup rows (prefer last 7d for quiet learning / correlation)
     * @param prev     previous ops-cache root (for streak / first_seen carry-forward)
     * @param msptWarn MSPT warn threshold from config
     */
    public static JsonObject analyze(JsonObject census, List<JsonObject> rows, JsonObject prev, double msptWarn) {
        return analyze(census, rows, prev, msptWarn, builtinLimits());
    }

    /** Same, and the streak lengths and gates come from {@code limits} (the {@code limit.world.*} entries). */
    public static JsonObject analyze(
            JsonObject census, List<JsonObject> rows, JsonObject prev, double msptWarn, LimitResolver limits) {
        if (census == null) {
            census = new JsonObject();
        }
        JsonObject baseline = quietBaseline(rows);
        JsonObject corr = correlation(rows, msptWarn);
        boolean correlated = corr.has("correlated") && corr.get("correlated").getAsBoolean();
        boolean learning = baseline.has("sample_minutes")
                && baseline.get("sample_minutes").getAsInt() < LEARNING_MIN_MINUTES;

        JsonObject prevStreaks = new JsonObject();
        JsonObject prevBlock = prev != null && prev.has("world_pressure")
                && prev.get("world_pressure").isJsonObject()
                ? prev.getAsJsonObject("world_pressure") : null;
        if (prevBlock != null && prevBlock.has("streaks") && prevBlock.get("streaks").isJsonObject()) {
            prevStreaks = prevBlock.getAsJsonObject("streaks").deepCopy();
        }

        ClassifyResult classified = classify(census, baseline, prevStreaks, learning, correlated, limits);

        JsonObject out = new JsonObject();
        if (census.has("census_at")) {
            out.add("census_at", census.get("census_at"));
        }
        out.addProperty("learning", learning);
        out.addProperty("correlated_with_mspt", correlated);
        out.add("correlation", corr);
        out.add("dimensions", enrichDimensions(census, baseline, prevBlock,
                ChunkWritePressureAnalyzer.limit(limits, "limit.world.item_storm_min_items", 1200)));
        // The pile table comes from the census as it is. A census that skipped it sends no pile fields.
        if (census.has("piles") && census.get("piles").isJsonArray()) {
            out.add("piles", census.getAsJsonArray("piles").deepCopy());
            if (census.has("piles_at")) {
                out.add("piles_at", census.get("piles_at"));
            }
            out.addProperty("piles_truncated",
                    census.has("piles_truncated") && census.get("piles_truncated").getAsBoolean());
        }
        out.add("classifiers", classified.classifiers);
        out.add("streaks", classified.streaks);
        return out;
    }

    /** Quiet-hour percentiles of entities_max / chunks_max from L1 rows (classifier baseline). */
    public static JsonObject quietBaseline(List<JsonObject> rows) {
        JsonObject busyQuiet = rows == null || rows.isEmpty()
                ? new JsonObject()
                : PerformanceInsightEngine.buildBusyQuiet(rows);
        Set<Integer> quietHours = hourSet(busyQuiet, "quiet_hours");
        JsonObject out = hourFilteredBaseline(rows, quietHours, true);
        JsonArray hoursUtc = new JsonArray();
        for (int h : quietHours) {
            hoursUtc.add(h);
        }
        out.add("hours_utc", hoursUtc);
        return out;
    }

    /** Busy-hour percentiles of entities_max / chunks_max (UI comparison bar). */
    public static JsonObject busyBaseline(List<JsonObject> rows) {
        JsonObject busyQuiet = rows == null || rows.isEmpty()
                ? new JsonObject()
                : PerformanceInsightEngine.buildBusyQuiet(rows);
        Set<Integer> busyHours = hourSet(busyQuiet, "busy_hours");
        JsonObject out = hourFilteredBaseline(rows, busyHours, true);
        JsonArray hoursUtc = new JsonArray();
        for (int h : busyHours) {
            hoursUtc.add(h);
        }
        out.add("hours_utc", hoursUtc);
        return out;
    }

    /**
     * Highest single-minute entities_max / chunks_max in the row window.
     * Includes {@code entities_at} / {@code chunks_at} ISO timestamps when present.
     */
    public static JsonObject windowPeak(List<JsonObject> rows) {
        JsonObject out = new JsonObject();
        out.addProperty("entities_max", 0);
        out.addProperty("chunks_max", 0);
        if (rows == null || rows.isEmpty()) {
            return out;
        }
        double peakEntities = 0;
        double peakChunks = 0;
        String entitiesAt = null;
        String chunksAt = null;
        for (JsonObject row : rows) {
            if (row.has("entities_max") && !row.get("entities_max").isJsonNull()) {
                double v = row.get("entities_max").getAsDouble();
                if (v >= peakEntities) {
                    peakEntities = v;
                    entitiesAt = row.has("ts") && !row.get("ts").isJsonNull()
                            ? row.get("ts").getAsString() : null;
                }
            }
            if (row.has("chunks_max") && !row.get("chunks_max").isJsonNull()) {
                double v = row.get("chunks_max").getAsDouble();
                if (v >= peakChunks) {
                    peakChunks = v;
                    chunksAt = row.has("ts") && !row.get("ts").isJsonNull()
                            ? row.get("ts").getAsString() : null;
                }
            }
        }
        out.addProperty("entities_max", round1(peakEntities));
        out.addProperty("chunks_max", round1(peakChunks));
        if (entitiesAt != null) {
            out.addProperty("entities_at", entitiesAt);
        }
        if (chunksAt != null) {
            out.addProperty("chunks_at", chunksAt);
        }
        return out;
    }

    /**
     * Dashboard comparison payload: quiet-hours p95, busy-hours p95, and window peak
     * for the selected Insights window.
     */
    public static JsonObject compareBaselines(List<JsonObject> rows, String windowLabel) {
        String win = windowLabel != null && !windowLabel.isBlank() ? windowLabel : "7d";
        JsonObject out = new JsonObject();
        out.addProperty("window", win);
        out.add("quiet", quietBaseline(rows));
        out.add("busy", busyBaseline(rows));
        out.add("peak", windowPeak(rows));
        out.addProperty("method", RulebookText.say("text.issue.world.method", RulebookText.values()));
        return out;
    }

    /**
     * Percentiles of entities_max / chunks_max, optionally filtered to a set of UTC hours.
     * When {@code fallbackAll} is true and the hour filter yields nothing, uses all entity rows.
     */
    static JsonObject hourFilteredBaseline(List<JsonObject> rows, Set<Integer> hours, boolean fallbackAll) {
        JsonObject out = new JsonObject();
        List<Double> entities = new ArrayList<>();
        List<Double> chunks = new ArrayList<>();
        if (rows == null || rows.isEmpty()) {
            out.addProperty("entities_p50", 0);
            out.addProperty("entities_p95", 0);
            out.addProperty("chunks_p95", 0);
            out.addProperty("sample_minutes", 0);
            return out;
        }

        for (JsonObject row : rows) {
            if (!row.has("ts") || !row.has("entities_max")) {
                continue;
            }
            int hour;
            try {
                hour = Instant.parse(row.get("ts").getAsString()).atZone(ZoneOffset.UTC).getHour();
            } catch (Exception e) {
                continue;
            }
            if (hours != null && !hours.isEmpty() && !hours.contains(hour)) {
                continue;
            }
            entities.add(row.get("entities_max").getAsDouble());
            if (row.has("chunks_max")) {
                chunks.add(row.get("chunks_max").getAsDouble());
            }
        }

        if (entities.isEmpty() && fallbackAll) {
            for (JsonObject row : rows) {
                if (!row.has("entities_max")) {
                    continue;
                }
                entities.add(row.get("entities_max").getAsDouble());
                if (row.has("chunks_max")) {
                    chunks.add(row.get("chunks_max").getAsDouble());
                }
            }
        }

        out.addProperty("entities_p50", round1(PerformanceRollupAccumulator.percentile(entities, 0.50)));
        out.addProperty("entities_p95", round1(PerformanceRollupAccumulator.percentile(entities, 0.95)));
        out.addProperty("chunks_p95", round1(PerformanceRollupAccumulator.percentile(chunks, 0.95)));
        out.addProperty("sample_minutes", entities.size());
        return out;
    }

    private static Set<Integer> hourSet(JsonObject busyQuiet, String arrayKey) {
        Set<Integer> hours = new HashSet<>();
        if (busyQuiet == null || !busyQuiet.has(arrayKey) || !busyQuiet.get(arrayKey).isJsonArray()) {
            return hours;
        }
        for (JsonElement el : busyQuiet.getAsJsonArray(arrayKey)) {
            if (el.isJsonObject() && el.getAsJsonObject().has("hour_utc")) {
                hours.add(el.getAsJsonObject().get("hour_utc").getAsInt());
            }
        }
        return hours;
    }

    /**
     * Top vs bottom quartile of entities_max vs mspt_p95 over the last window.
     */
    public static JsonObject correlation(List<JsonObject> rows, double msptWarn) {
        JsonObject out = new JsonObject();
        out.addProperty("correlated", false);
        out.addProperty("minutes", 0);
        if (rows == null || rows.isEmpty()) {
            return out;
        }
        List<JsonObject> withEntities = new ArrayList<>();
        for (JsonObject row : rows) {
            if (row.has("entities_max") && row.has("mspt_p95")) {
                withEntities.add(row);
            } else if (row.has("entities_max") && row.has("mspt_avg")) {
                withEntities.add(row);
            }
        }
        if (withEntities.size() < CORRELATION_MIN_MINUTES * 2) {
            out.addProperty("minutes", withEntities.size());
            return out;
        }
        withEntities.sort((a, b) -> Double.compare(
                a.get("entities_max").getAsDouble(), b.get("entities_max").getAsDouble()));
        int q = withEntities.size() / 4;
        if (q < CORRELATION_MIN_MINUTES) {
            out.addProperty("minutes", withEntities.size());
            return out;
        }
        List<Double> lowMspt = new ArrayList<>();
        List<Double> highMspt = new ArrayList<>();
        for (int i = 0; i < q; i++) {
            lowMspt.add(msptOf(withEntities.get(i)));
        }
        for (int i = withEntities.size() - q; i < withEntities.size(); i++) {
            highMspt.add(msptOf(withEntities.get(i)));
        }
        double lowP95 = PerformanceRollupAccumulator.percentile(lowMspt, 0.95);
        double highP95 = PerformanceRollupAccumulator.percentile(highMspt, 0.95);
        double ratio = lowP95 > 0.01 ? highP95 / lowP95 : (highP95 > 0 ? 99.0 : 1.0);
        boolean correlated = highP95 >= Math.max(lowP95 * 1.5, msptWarn);
        out.addProperty("correlated", correlated);
        out.addProperty("high_entity_mspt_p95", round1(highP95));
        out.addProperty("low_entity_mspt_p95", round1(lowP95));
        out.addProperty("ratio", round1(ratio));
        out.addProperty("minutes", withEntities.size());
        return out;
    }

    /**
     * Apply sustained classifiers. Returns classifiers + updated streaks.
     */
    public static ClassifyResult classify(
            JsonObject census,
            JsonObject baseline,
            JsonObject prevStreaks,
            boolean learning,
            boolean correlatedWithMspt) {
        return classify(census, baseline, prevStreaks, learning, correlatedWithMspt, builtinLimits());
    }

    /** Same, with the gates read from {@code limits}. */
    public static ClassifyResult classify(
            JsonObject census,
            JsonObject baseline,
            JsonObject prevStreaks,
            boolean learning,
            boolean correlatedWithMspt,
            LimitResolver limits) {
        double minItems = ChunkWritePressureAnalyzer.limit(limits, "limit.world.item_storm_min_items", 1200);
        double itemShare = ChunkWritePressureAnalyzer.limit(limits, "limit.world.item_storm_share", 0.40);
        int itemScans = (int) ChunkWritePressureAnalyzer.limit(limits, "limit.world.item_storm_scans", 3);
        double minLiving = ChunkWritePressureAnalyzer.limit(limits, "limit.world.mob_spike_min_living", 900);
        int mobScans = (int) ChunkWritePressureAnalyzer.limit(limits, "limit.world.mob_spike_scans", 3);
        double ratio = ChunkWritePressureAnalyzer.limit(limits, "limit.world.entities_over_p95_ratio", 2);
        JsonArray classifiers = new JsonArray();
        JsonObject streaks = prevStreaks != null ? prevStreaks.deepCopy() : new JsonObject();
        Set<String> activeKeys = new HashSet<>();

        double entitiesP95 = Json.num(baseline, "entities_p95", 0);

        JsonArray dims = census.has("dimensions") && census.get("dimensions").isJsonArray()
                ? census.getAsJsonArray("dimensions") : new JsonArray();
        for (JsonElement el : dims) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject d = el.getAsJsonObject();
            String dimId = Json.str(d, "id", "unknown");
            String label = dimensionLabel(dimId);
            long entities = (long) Json.num(d, "entities", 0);
            long items = (long) Json.num(d, "items", 0);
            long living = (long) Json.num(d, "living", 0);
            long loadedChunks = (long) Json.num(d, "loaded_chunks", 0);
            long forcedChunks = (long) Json.num(d, "forced_chunks", 0);

            // item_storm
            boolean itemAbs = items >= minItems
                    && (entities > 0 && (double) items / entities >= itemShare
                    || (!learning && entitiesP95 > 0 && entities >= entitiesP95 * ratio));
            // Absolute share path also works while learning
            if (!itemAbs && items >= minItems && entities > 0
                    && (double) items / entities >= itemShare) {
                itemAbs = true;
            }
            maybeEmit(classifiers, streaks, activeKeys, "item_storm", dimId, label, itemAbs,
                    itemScans,
                    itemHeadline(label),
                    itemStormDetail(items, entities, label, entitiesP95, learning)
                            + itemPileSentence(census, dimId),
                    items, entities, loadedChunks, forcedChunks,
                    itemSteps(label));

            // mob_spike — baseline-gated; silent while learning
            boolean mobAbs = !learning
                    && living >= minLiving
                    && entitiesP95 > 0
                    && entities >= entitiesP95 * ratio;
            maybeEmit(classifiers, streaks, activeKeys, "mob_spike", dimId, label, mobAbs,
                    mobScans,
                    mobHeadline(label),
                    mobDetail(living, entities, label, entitiesP95),
                    items, entities, loadedChunks, forcedChunks,
                    mobSteps(label));
        }

        // Decay streaks not active this scan
        List<String> toRemove = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : streaks.entrySet()) {
            if (!activeKeys.contains(e.getKey())) {
                toRemove.add(e.getKey());
            }
        }
        for (String k : toRemove) {
            streaks.remove(k);
        }

        return new ClassifyResult(classifiers, streaks);
    }

    public static String dimensionLabel(String id) {
        if (id == null || id.isBlank()) {
            return "Unknown";
        }
        return switch (id) {
            case "minecraft:overworld" -> "Overworld";
            case "minecraft:the_nether" -> "Nether";
            case "minecraft:the_end" -> "The End";
            default -> {
                String leaf = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
                String[] parts = leaf.replace('_', ' ').replace('-', ' ').split("\\s+");
                StringBuilder sb = new StringBuilder();
                for (String p : parts) {
                    if (p.isEmpty()) {
                        continue;
                    }
                    if (sb.length() > 0) {
                        sb.append(' ');
                    }
                    sb.append(Character.toUpperCase(p.charAt(0)));
                    if (p.length() > 1) {
                        sb.append(p.substring(1));
                    }
                }
                yield sb.length() > 0 ? sb.toString() : id;
            }
        };
    }

    public record ClassifyResult(JsonArray classifiers, JsonObject streaks) {
    }

    /** How far one calm scan pulls the item baseline toward the current count (about an hour at one scan a minute). */
    static final double ITEMS_BASELINE_WEIGHT = 0.05;

    private static JsonArray enrichDimensions(
            JsonObject census, JsonObject baseline, JsonObject prevBlock, double minItems) {
        JsonArray out = new JsonArray();
        JsonArray dims = census.has("dimensions") && census.get("dimensions").isJsonArray()
                ? census.getAsJsonArray("dimensions") : new JsonArray();
        for (JsonElement el : dims) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject d = el.getAsJsonObject().deepCopy();
            String id = Json.str(d, "id", "unknown");
            d.addProperty("label", dimensionLabel(id));
            if (!d.has("unattended")) {
                d.addProperty("unattended",
                        (int) Json.num(d, "players", 0) == 0 && Json.num(d, "loaded_chunks", 0) > 0);
            }
            JsonObject b = new JsonObject();
            b.addProperty("entities_p50", Json.num(baseline, "entities_p50", 0));
            b.addProperty("entities_p95", Json.num(baseline, "entities_p95", 0));
            b.addProperty("chunks_p95", Json.num(baseline, "chunks_p95", 0));
            b.addProperty("sample_minutes", (int) Json.num(baseline, "sample_minutes", 0));
            d.add("baseline", b);
            d.add("items_baseline", nextItemsBaseline(
                    prevItemsBaseline(prevBlock, id), Json.num(d, "items", 0), minItems));
            out.add(d);
        }
        return out;
    }

    /** The item baseline the previous scan stored for this dimension, or null when it had none. */
    private static Double prevItemsBaseline(JsonObject prevBlock, String dimId) {
        if (prevBlock == null || !prevBlock.has("dimensions") || !prevBlock.get("dimensions").isJsonArray()) {
            return null;
        }
        for (JsonElement el : prevBlock.getAsJsonArray("dimensions")) {
            if (el.isJsonObject() && dimId.equals(Json.str(el.getAsJsonObject(), "id", ""))) {
                JsonElement v = el.getAsJsonObject().get("items_baseline");
                return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber() ? v.getAsDouble() : null;
            }
        }
        return null;
    }

    /**
     * A slow average of loose items per dimension, learned only from calm scans (below the item storm
     * floor). A storm leaves it as it was, so a pile never teaches WatchTower that piles are normal.
     * Null until the first calm scan.
     */
    private static JsonElement nextItemsBaseline(Double prev, double items, double minItems) {
        if (items >= minItems) {
            return prev == null ? JsonNull.INSTANCE : new JsonPrimitive(round1(prev));
        }
        double next = prev == null ? items : prev + (items - prev) * ITEMS_BASELINE_WEIGHT;
        return new JsonPrimitive(round1(next));
    }

    private static void maybeEmit(
            JsonArray classifiers,
            JsonObject streaks,
            Set<String> activeKeys,
            String kind,
            String dimId,
            String label,
            boolean absoluteHit,
            int sustainedNeed,
            String headline,
            String detail,
            long items,
            long entities,
            long loadedChunks,
            long forcedChunks,
            List<String> nextSteps) {
        String key = kind + ":" + dimId;
        int streak = streaks.has(key) ? streaks.get(key).getAsInt() : 0;
        if (absoluteHit) {
            streak++;
            streaks.addProperty(key, streak);
            activeKeys.add(key);
        } else {
            return;
        }
        if (streak < sustainedNeed) {
            return;
        }
        JsonObject c = new JsonObject();
        c.addProperty("kind", kind);
        c.addProperty("dimension", dimId);
        c.addProperty("sustained_scans", streak);
        c.addProperty("headline", headline);
        c.addProperty("detail", detail);
        JsonObject evidence = new JsonObject();
        evidence.addProperty("items", items);
        evidence.addProperty("entities", entities);
        evidence.addProperty("loaded_chunks", loadedChunks);
        evidence.addProperty("forced_chunks", forcedChunks);
        c.add("evidence", evidence);
        JsonArray steps = new JsonArray();
        for (String s : nextSteps) {
            steps.add(s);
        }
        c.add("next_steps", steps);
        classifiers.add(c);
    }

    private static LimitResolver builtinLimits() {
        return LimitResolver.bookOnly(RulebookService.builtinBook());
    }

    /** The headline of an item storm row. */
    public static String itemHeadline(String label) {
        return RulebookText.say("text.issue.world.item_storm_headline", RulebookText.values("label", label));
    }

    /** The fix steps of an item storm row, in order. */
    public static List<String> itemSteps(String label) {
        return List.of(
                RulebookText.say("text.issue.world.item_storm_step_1", RulebookText.values("label", label)),
                RulebookText.say("text.issue.world.item_storm_step_2", RulebookText.values()),
                RulebookText.say("text.issue.world.item_storm_step_3", RulebookText.values()));
    }

    /** The headline of a mob spike row. */
    public static String mobHeadline(String label) {
        return RulebookText.say("text.issue.world.mob_spike_headline", RulebookText.values("label", label));
    }

    /** The detail of a mob spike row. */
    public static String mobDetail(long living, long entities, String label, double entitiesP95) {
        return RulebookText.say("text.issue.world.mob_spike_detail", RulebookText.values(
                "living", String.format(Locale.US, "%,d", living),
                "label", label,
                "load", String.format(Locale.US, "%.1f", entitiesP95 > 0 ? entities / entitiesP95 : 0)));
    }

    /** The fix steps of a mob spike row, in order. */
    public static List<String> mobSteps(String label) {
        return List.of(
                RulebookText.say("text.issue.world.mob_spike_step_1", RulebookText.values("label", label)),
                RulebookText.say("text.issue.world.mob_spike_step_2", RulebookText.values()),
                RulebookText.say("text.issue.world.mob_spike_step_3", RulebookText.values()));
    }

    /**
     * One more sentence for an item storm row: the biggest item pile in that dimension, by chunk and block
     * position. Empty when the census has no pile table or no item pile there.
     */
    static String itemPileSentence(JsonObject census, String dimId) {
        if (census == null || !census.has("piles") || !census.get("piles").isJsonArray()) {
            return "";
        }
        JsonObject best = null;
        for (JsonElement el : census.getAsJsonArray("piles")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject p = el.getAsJsonObject();
            if (!dimId.equals(Json.str(p, "dimension", "")) || !"items".equals(Json.str(p, "kind", ""))) {
                continue;
            }
            if (best == null || Json.num(p, "count", 0) > Json.num(best, "count", 0)) {
                best = p;
            }
        }
        if (best == null) {
            return "";
        }
        return " " + RulebookText.say("text.issue.world.item_storm_pile", RulebookText.values(
                "count", String.format(Locale.US, "%,d", (long) Json.num(best, "count", 0)),
                "chunk_x", String.valueOf((long) Json.num(best, "chunk_x", 0)),
                "chunk_z", String.valueOf((long) Json.num(best, "chunk_z", 0)),
                "x", String.valueOf((long) Json.num(best, "x", 0)),
                "y", String.valueOf((long) Json.num(best, "y", 0)),
                "z", String.valueOf((long) Json.num(best, "z", 0))));
    }

    /** The detail of an item storm row. */
    public static String itemStormDetail(long items, long entities, String label, double entitiesP95, boolean learning) {
        double share = entities > 0 ? (100.0 * items / entities) : 0;
        if (learning || entitiesP95 <= 0) {
            return RulebookText.say("text.issue.world.item_storm_detail_learning", RulebookText.values(
                    "items", String.format(Locale.US, "%,d", items),
                    "label", label,
                    "share", String.format(Locale.US, "%.0f", share)));
        }
        return RulebookText.say("text.issue.world.item_storm_detail", RulebookText.values(
                "items", String.format(Locale.US, "%,d", items),
                "label", label,
                "share", String.format(Locale.US, "%.0f", share),
                "load", String.format(Locale.US, "%.1f", entities / entitiesP95)));
    }

    private static double msptOf(JsonObject row) {
        if (row.has("mspt_p95") && !row.get("mspt_p95").isJsonNull()) {
            return row.get("mspt_p95").getAsDouble();
        }
        if (row.has("mspt_avg") && !row.get("mspt_avg").isJsonNull()) {
            return row.get("mspt_avg").getAsDouble();
        }
        return 0;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
