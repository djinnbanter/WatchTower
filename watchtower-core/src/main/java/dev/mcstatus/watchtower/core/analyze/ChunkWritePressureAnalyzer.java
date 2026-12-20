package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Chunk write / pregen pressure classifiers (1.1.23). Pure JSON — merges onto {@code world_pressure}.
 */
public final class ChunkWritePressureAnalyzer {

    public static final String KIND_SAVE_BACKLOG = "chunk_save_backlog";
    public static final String KIND_PREGEN_DISK = "pregen_outrunning_disk";
    public static final String KIND_HEAVY_GEN = "heavy_chunk_generation";
    public static final String CHUNK_WRITE_STREAKS = "chunk_write_streaks";
    /** The block the world rules read: the picked dimension and the facts of the scan. */
    public static final String CHUNK_WRITE = "chunk_write";

    /**
     * The headline of a classifier kind: the title of its world rule in the live book (the built-in book when none is
     * installed). The words live in the rule file. An unknown kind or a rule with no title answers the rule id.
     */
    public static String headline(String kind) {
        String ruleId = switch (kind) {
            case KIND_PREGEN_DISK -> "issue.world.pregen-outrunning-disk";
            case KIND_SAVE_BACKLOG -> "issue.world.chunk-save-backlog";
            case KIND_HEAVY_GEN -> "issue.world.heavy-chunk-generation";
            default -> null;
        };
        if (ruleId == null) {
            return kind;
        }
        Rulebook book = RulebookText.installedBook();
        if (book == null) {
            book = RulebookService.builtinBook();
        }
        for (Rule r : book.rules()) {
            if (ruleId.equals(r.id())) {
                Object title = r.textSpec().get("title");
                return title instanceof String t && !t.isBlank() ? t : ruleId;
            }
        }
        return ruleId;
    }

    private ChunkWritePressureAnalyzer() {
    }

    /**
     * Mutates {@code block} in place: appends classifiers, updates {@code chunk_write_streaks}, sets meters.
     *
     * @param signals {@code dh_pregen}, {@code chunky_pregen}, {@code write_await_ms}, {@code write_mb_s}, {@code census}
     */
    public static void enrich(JsonObject block, JsonObject signals, JsonObject prevOpsRoot, double diskWarnMs) {
        enrich(block, signals, prevOpsRoot, diskWarnMs, LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    /** The limit's number, or the shipped number when the book has no such limit (the read answers NaN). */
    static double limit(LimitResolver limits, String name, double shipped) {
        double v = limits.value(name);
        return Double.isNaN(v) ? shipped : v;
    }

    /** Same, and the growth line, the streak length and the latency multiples come from {@code limits}. */
    public static void enrich(
            JsonObject block,
            JsonObject signals,
            JsonObject prevOpsRoot,
            double diskWarnMs,
            LimitResolver limits
    ) {
        if (block == null) {
            return;
        }
        if (signals == null) {
            signals = new JsonObject();
        }
        double warn = diskWarnMs > 0 ? diskWarnMs : 50.0;
        long growthHot = Math.max(1, Math.round(limit(limits, "limit.world.growth_hot_chunks", 48)));
        int sustainedNeed = Math.max(1, (int) limit(limits, "limit.world.chunk_write_scans", 3));
        double hotLine = warn * limit(limits, "limit.world.write_latency_warn_multiple", 1);

        JsonObject prevWp = prevOpsRoot != null
                && prevOpsRoot.has("world_pressure")
                && prevOpsRoot.get("world_pressure").isJsonObject()
                ? prevOpsRoot.getAsJsonObject("world_pressure")
                : null;
        JsonObject prevStreaks = prevWp != null
                && prevWp.has(CHUNK_WRITE_STREAKS)
                && prevWp.get(CHUNK_WRITE_STREAKS).isJsonObject()
                ? prevWp.getAsJsonObject(CHUNK_WRITE_STREAKS).deepCopy()
                : new JsonObject();
        long prevLoaded = 0;
        if (prevWp != null && prevWp.has("meters") && prevWp.get("meters").isJsonObject()) {
            JsonObject pm = prevWp.getAsJsonObject("meters");
            if (pm.has("prev_loaded_chunks") && !pm.get("prev_loaded_chunks").isJsonNull()) {
                prevLoaded = Math.round(pm.get("prev_loaded_chunks").getAsDouble());
            }
        }

        stripOurClassifiers(block);

        JsonObject census = signals.has("census") && signals.get("census").isJsonObject()
                ? signals.getAsJsonObject("census")
                : new JsonObject();
        DimStats dim = pickDim(census);
        long totalLoaded = totalLoadedChunks(census);
        long totalPlayers = totalPlayers(census);
        long growthHotChunksThreshold = growthHot;
        long growth = prevLoaded > 0 ? totalLoaded - prevLoaded : 0;
        boolean growthIsHot = growth >= growthHotChunksThreshold;

        Double writeAwait = Json.numOrNull(signals, "write_await_ms");
        Double writeMbS = Json.numOrNull(signals, "write_mb_s");
        boolean latencyHot = writeAwait != null && writeAwait >= hotLine;

        PregenInfo pregen = readPregen(signals);

        JsonArray classifiers = block.has("classifiers") && block.get("classifiers").isJsonArray()
                ? block.getAsJsonArray("classifiers")
                : new JsonArray();
        if (!block.has("classifiers") || !block.get("classifiers").isJsonArray()) {
            block.add("classifiers", classifiers);
        }

        JsonObject streaks = prevStreaks;
        Set<String> active = new HashSet<>();
        String dimId = dim.id();
        String label = WorldPressureAnalyzer.dimensionLabel(dimId);

        // pregen_outrunning_disk
        boolean pregenHit = pregen.active && latencyHot;
        JsonObject pregenEvidence = new JsonObject();
        if (writeAwait != null) {
            pregenEvidence.addProperty("write_await_ms", round1(writeAwait));
        }
        pregenEvidence.addProperty("write_warn_ms", warn);
        pregenEvidence.addProperty("pregen_active", pregen.active);
        pregenEvidence.addProperty("pregen_label", pregen.label);
        if (pregen.rateLabel != null) {
            pregenEvidence.addProperty("pregen_rate", pregen.rateLabel);
        }
        if (writeMbS != null) {
            pregenEvidence.addProperty("write_mb_s", round1(writeMbS));
        }
        maybeEmit(classifiers, streaks, active, KIND_PREGEN_DISK, dimId, pregenHit, sustainedNeed,
                headline(KIND_PREGEN_DISK),
                pregenDetail(pregen.label, writeAwait),
                List.of(
                        "Pause pregen and let the disk catch up.",
                        "Wait for chunk saves to finish before making more world changes.",
                        "Do not restart mid-flush when write latency is this high."),
                pregenEvidence);

        // chunk_save_backlog — latency without needing pregen; skip if pregen classifier already covers it
        boolean saveHit = latencyHot && !pregen.active;
        JsonObject saveEvidence = new JsonObject();
        if (writeAwait != null) {
            saveEvidence.addProperty("write_await_ms", round1(writeAwait));
        }
        saveEvidence.addProperty("write_warn_ms", warn);
        if (writeMbS != null) {
            saveEvidence.addProperty("write_mb_s", round1(writeMbS));
        }
        maybeEmit(classifiers, streaks, active, KIND_SAVE_BACKLOG, dimId, saveHit, sustainedNeed,
                headline(KIND_SAVE_BACKLOG),
                saveDetail(writeAwait, writeMbS),
                List.of(
                        "Wait for world saves to finish before restarting.",
                        "Avoid restarting mid-flush when the disk is this busy.",
                        "If this keeps happening, pause heavy worldgen."),
                saveEvidence);

        // heavy_chunk_generation
        boolean heavyHit = totalPlayers > 0 && growthIsHot;
        JsonObject heavyEvidence = new JsonObject();
        heavyEvidence.addProperty("loaded_chunks", totalLoaded);
        heavyEvidence.addProperty("chunk_growth", Math.max(0, growth));
        heavyEvidence.addProperty("growth_hot_chunks", growthHotChunksThreshold);
        heavyEvidence.addProperty("players", totalPlayers);
        maybeEmit(classifiers, streaks, active, KIND_HEAVY_GEN, dimId, heavyHit, sustainedNeed,
                headline(KIND_HEAVY_GEN),
                heavyDetail(growth, label),
                List.of(
                        "Pause pregen or slow exploration bursts while players are on.",
                        "Check view distance and worldgen load — WatchTower will not name a mod without evidence.",
                        "Prefer waiting for chunk load to settle before restarting."),
                heavyEvidence);

        // Decay inactive chunk-write streaks only
        List<String> remove = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : streaks.entrySet()) {
            if (!active.contains(e.getKey())) {
                remove.add(e.getKey());
            }
        }
        for (String k : remove) {
            streaks.remove(k);
        }
        block.add(CHUNK_WRITE_STREAKS, streaks);

        JsonObject meters = new JsonObject();
        if (writeAwait != null) {
            meters.addProperty("write_await_ms", round1(writeAwait));
        } else {
            meters.add("write_await_ms", JsonNull.INSTANCE);
        }
        meters.addProperty("write_warn_ms", warn);
        meters.addProperty("pregen_active", pregen.active);
        if (pregen.active) {
            meters.addProperty("pregen_label", pregen.label);
            if (pregen.rateLabel != null) {
                meters.addProperty("pregen_rate", pregen.rateLabel);
            } else {
                meters.add("pregen_rate", JsonNull.INSTANCE);
            }
        } else {
            meters.addProperty("pregen_label", "Pregen");
            meters.add("pregen_rate", JsonNull.INSTANCE);
        }
        if (growthIsHot) {
            meters.addProperty("chunk_growth_label",
                    String.format(Locale.US, "+%d", Math.max(0, growth)));
        } else if (growth > 0) {
            meters.addProperty("chunk_growth_label", String.format(Locale.US, "+%d", growth));
        } else if (growth < 0) {
            meters.addProperty("chunk_growth_label", String.format(Locale.US, "%d", growth));
        } else {
            meters.addProperty("chunk_growth_label", "Steady");
        }
        meters.addProperty("growth_hot_chunks", growthHotChunksThreshold);
        meters.addProperty("prev_loaded_chunks", totalLoaded);
        block.add("meters", meters);

        JsonObject facts = new JsonObject();
        facts.addProperty("dimension", dimId);
        facts.addProperty("players", totalPlayers);
        facts.addProperty("growth", growth);
        facts.addProperty("pregen_active", pregen.active);
        facts.addProperty("pregen_label", pregen.label);
        if (writeAwait != null) {
            facts.addProperty("write_await_ms", writeAwait);
        }
        if (writeMbS != null) {
            facts.addProperty("write_mb_s", writeMbS);
        }
        facts.addProperty("write_warn_ms", warn);
        block.add(CHUNK_WRITE, facts);
    }

    /** The detail of a pregen-outrunning-the-disk row. */
    public static String pregenDetail(String pregenLabel, Double writeAwaitMs) {
        return String.format(Locale.US,
                "%s pregen is active while disk write latency is %s \u2014 the disk cannot keep up.",
                pregenLabel, formatMs(writeAwaitMs));
    }

    /** The detail of a chunk save backlog row. */
    public static String saveDetail(Double writeAwaitMs, Double writeMbS) {
        return String.format(Locale.US,
                "Disk write latency is %s%s \u2014 chunk saves look backed up.",
                formatMs(writeAwaitMs),
                writeMbS != null && writeMbS > 0
                        ? String.format(Locale.US, " (about %.1f MB/s)", writeMbS)
                        : "");
    }

    /** The detail of a heavy chunk generation row. */
    public static String heavyDetail(long growth, String dimensionLabel) {
        return String.format(Locale.US,
                "Loaded chunks grew by %,d in %s while players are online.",
                Math.max(0, growth), dimensionLabel);
    }

    private static void stripOurClassifiers(JsonObject block) {
        if (!block.has("classifiers") || !block.get("classifiers").isJsonArray()) {
            block.add("classifiers", new JsonArray());
            return;
        }
        JsonArray src = block.getAsJsonArray("classifiers");
        JsonArray kept = new JsonArray();
        for (JsonElement el : src) {
            if (!el.isJsonObject()) {
                continue;
            }
            String kind = Json.str(el.getAsJsonObject(), "kind", "");
            if (KIND_SAVE_BACKLOG.equals(kind)
                    || KIND_PREGEN_DISK.equals(kind)
                    || KIND_HEAVY_GEN.equals(kind)) {
                continue;
            }
            kept.add(el);
        }
        block.add("classifiers", kept);
    }

    private static void maybeEmit(
            JsonArray classifiers,
            JsonObject streaks,
            Set<String> active,
            String kind,
            String dimId,
            boolean hit,
            int sustainedNeed,
            String headline,
            String detail,
            List<String> nextSteps,
            JsonObject evidence
    ) {
        String key = kind + ":" + dimId;
        int streak = streaks.has(key) ? streaks.get(key).getAsInt() : 0;
        if (!hit) {
            return;
        }
        streak++;
        streaks.addProperty(key, streak);
        active.add(key);
        if (streak < sustainedNeed) {
            return;
        }
        JsonObject c = new JsonObject();
        c.addProperty("kind", kind);
        c.addProperty("dimension", dimId);
        c.addProperty("sustained_scans", streak);
        c.addProperty("headline", headline);
        c.addProperty("detail", detail);
        if (evidence != null) {
            c.add("evidence", evidence.deepCopy());
        }
        JsonArray steps = new JsonArray();
        for (String s : nextSteps) {
            steps.add(s);
        }
        c.add("next_steps", steps);
        classifiers.add(c);
    }

    private static PregenInfo readPregen(JsonObject signals) {
        JsonObject chunky = obj(signals, "chunky_pregen");
        JsonObject dh = obj(signals, "dh_pregen");
        boolean chunkyActive = Json.bool(chunky, "pregen_active", false);
        boolean dhActive = Json.bool(dh, "pregen_active", false);
        if (chunkyActive) {
            return new PregenInfo(true, "Chunky", rateFrom(chunky));
        }
        if (dhActive) {
            return new PregenInfo(true, "Distant Horizons", rateFrom(dh));
        }
        return new PregenInfo(false, "Pregen", null);
    }

    private static String rateFrom(JsonObject pregen) {
        if (pregen == null) {
            return null;
        }
        Double cps = Json.numOrNull(pregen, "cps_avg");
        if (cps == null && pregen.has("last") && pregen.get("last").isJsonObject()) {
            cps = Json.numOrNull(pregen.getAsJsonObject("last"), "cps");
            if (cps == null) {
                cps = Json.numOrNull(pregen.getAsJsonObject("last"), "rate");
            }
        }
        if (cps == null || cps <= 0) {
            return null;
        }
        if (cps == Math.rint(cps)) {
            return String.format(Locale.US, "%.0f/s", cps);
        }
        return String.format(Locale.US, "%.1f/s", cps);
    }

    private static DimStats pickDim(JsonObject census) {
        JsonArray dims = census.has("dimensions") && census.get("dimensions").isJsonArray()
                ? census.getAsJsonArray("dimensions") : new JsonArray();
        DimStats best = new DimStats("minecraft:overworld", 0, 0);
        long bestScore = -1;
        for (JsonElement el : dims) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject d = el.getAsJsonObject();
            String id = Json.str(d, "id", "");
            if (id.isBlank()) {
                id = "unknown";
            }
            long loaded = Math.round(Json.num(d, "loaded_chunks", 0));
            long players = Math.round(Json.num(d, "players", 0));
            long score = loaded + players * 1000;
            if (score > bestScore) {
                bestScore = score;
                best = new DimStats(id, loaded, players);
            }
        }
        return best;
    }

    private static long totalLoadedChunks(JsonObject census) {
        JsonArray dims = census.has("dimensions") && census.get("dimensions").isJsonArray()
                ? census.getAsJsonArray("dimensions") : new JsonArray();
        long sum = 0;
        for (JsonElement el : dims) {
            if (el.isJsonObject()) {
                sum += Math.round(Json.num(el.getAsJsonObject(), "loaded_chunks", 0));
            }
        }
        return sum;
    }

    private static long totalPlayers(JsonObject census) {
        JsonArray dims = census.has("dimensions") && census.get("dimensions").isJsonArray()
                ? census.getAsJsonArray("dimensions") : new JsonArray();
        long sum = 0;
        for (JsonElement el : dims) {
            if (el.isJsonObject()) {
                sum += Math.round(Json.num(el.getAsJsonObject(), "players", 0));
            }
        }
        return sum;
    }

    private static String formatMs(Double ms) {
        if (ms == null) {
            return "unknown";
        }
        return String.format(Locale.US, "%.0f ms", ms);
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static JsonObject obj(JsonObject o, String k) {
        if (o == null || !o.has(k) || !o.get(k).isJsonObject()) {
            return null;
        }
        return o.getAsJsonObject(k);
    }

    private record PregenInfo(boolean active, String label, String rateLabel) {
    }

    private record DimStats(String id, long loaded, long players) {
    }
}
