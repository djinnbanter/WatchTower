package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ModJarSideScanner;
import dev.mcstatus.watchtower.core.collect.ModrinthScanProgress;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.util.Json;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Scores mods for client-only likelihood using TOML, logs, heuristics, dependencies,
 * optional jar scan, and optional Modrinth Layer-2 signals.
 */
public final class ModSideScorer {

    public enum Bucket {
        LIKELY_REMOVABLE("likely_removable"),
        CLIENT_LIBRARY("client_library"),
        UNCERTAIN("uncertain"),
        TEST_REMOVE("test_remove"),
        SERVER_REQUIRED("server_required");

        private final String id;

        Bucket(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    public enum Confidence {
        HIGH("high"),
        MEDIUM("medium"),
        LOW("low");

        private final String id;

        Confidence(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    private static final int PROTECTION_DEPTH = 6;
    private static final String TEST_REMOVE_ADVICE =
            "WatchTower is not sure about this mod, and it can stay. Optional: back up the server first, then try without it, restart and watch for errors.";
    private static final String HYBRID_REASON =
            "Client map UI — some packs sync waypoints via an optional server component. Verify before removing.";

    private ModSideScorer() {
    }

    public static void apply(
            JsonObject optional, ReportConfig config, String serverDir, LimitResolver limits) {
        if (optional == null || !optional.has("mods")) {
            return;
        }
        JsonArray mods = optional.getAsJsonArray("mods");
        Map<String, Integer> logWarnings = logWarningsByMod(optional);
        ModDependencyGraph graph = ModDependencyGraph.fromMods(mods);
        Set<String> ignored = ignoredIds(optional);
        Set<String> protectedIds = protectedIds(mods, graph, limits);
        int scanBudget = config.modSideScanMaxJars();
        int scanned = 0;

        Map<String, Score> layer1Scores = new HashMap<>();
        Set<String> candidateIds = new HashSet<>();

        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null || id.isBlank() || isExcluded(id, limits)) {
                continue;
            }
            if (protectedIds.contains(id)) {
                continue;
            }
            Score score = scoreMod(id, mod, logWarnings, graph, null, limits);
            if (score.bucket() != null) {
                candidateIds.add(id);
                layer1Scores.put(id, score);
            }
        }

        Map<String, ModrinthLookupService.SideInfo> modrinthById = Map.of();
        if (config.modrinthLookup() && !config.disasterRecovery()) {
            List<ModrinthLookupService.Candidate> candidates = ModrinthScanJob.buildCandidates(optional, serverDir);
            Path cacheFile = serverDir != null && !serverDir.isBlank()
                    ? WatchtowerFiles.modrinthCache(Path.of(serverDir))
                    : null;
            Map<Path, String> hashByPath = new HashMap<>();
            ModrinthLookupService.hashCandidates(candidates, hashByPath, ModrinthScanProgress.NOOP);
            Map<String, ModrinthLookupService.SideInfo> byHash =
                    ModrinthLookupService.lookupCacheOnly(candidates, cacheFile, hashByPath);
            Map<String, ModrinthLookupService.SideInfo> byId = new HashMap<>();
            for (ModrinthLookupService.Candidate c : candidates) {
                String hash = hashByPath.get(c.jarPath());
                if (hash == null) {
                    continue;
                }
                ModrinthLookupService.SideInfo info = byHash.get(hash);
                if (info != null && !info.miss()) {
                    byId.put(c.modId(), info);
                }
            }
            ModrinthLookupService.applyIdentityToMods(mods, byId, config.loader());
            JsonArray updates = ModrinthLookupService.buildUpdatesSummary(mods);
            Map<String, ModVersionRequirementsCache.Entry> reqCache =
                    (serverDir != null && !serverDir.isBlank())
                            ? ModVersionRequirementsCache.load(WatchtowerFiles.root(Path.of(serverDir)))
                            : Map.of();
            updates = ModUpdateImpactAnalyzer.enrich(mods, updates, byId, reqCache);
            if (updates.size() > 0) {
                optional.add("modrinth_updates", updates);
            } else {
                optional.remove("modrinth_updates");
            }
            modrinthById = byId;
        }

        List<JsonObject> detected = new ArrayList<>();

        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            String id = Json.str(mod, "id", null);
            if (id == null || id.isBlank() || isExcluded(id, limits)) {
                continue;
            }

            // Re-scoring stored facts: a mod that left the keep list loses the flag, and a kept mod keeps no old side.
            mod.remove("keep_on_server");
            if (protectedIds.contains(id)) {
                mod.remove("side_score");
                List<String> signals = new ArrayList<>();
                if (limits.list("list.mods.server_required").contains(id)) {
                    signals.add("SERVER_REQUIRED_IDS");
                } else if (limits.list("list.mods.create_ecosystem").contains(id) && modPresent(mods, "create")) {
                    signals.add("ecosystem:create");
                } else {
                    signals.add("dependent_of:create");
                }
                // Beta.5: "keep on the server" is a protection flag, not a side. The side comes from Modrinth's
                // client and server fields; with none, it stays unknown. A kept mod is never offered for removal.
                mod.addProperty("keep_on_server", true);
                String side = keptSide(modrinthById.get(id));
                if (side != null) {
                    mod.addProperty("side_score", side);
                }
                writeModFields(mod, null, signals, graph.dependentsCount(id));
                continue;
            }

            ModJarSideScanner.ScanResult scan = null;
            if (config.modSideScan() && scanned < scanBudget) {
                Score prelim = layer1Scores.get(id);
                if (prelim == null || prelim.confidence() == Confidence.LOW
                        || prelim.bucket() == Bucket.UNCERTAIN || prelim.bucket() == Bucket.TEST_REMOVE) {
                    Path jar = ModJarSideScanner.modJarPath(serverDir, id);
                    if (jar != null) {
                        try {
                            scan = ModJarSideScanner.scan(jar);
                            scanned++;
                        } catch (Exception ex) {
                            // optional scan — never block report
                        }
                    }
                }
            }
            Score score = scoreMod(id, mod, logWarnings, graph, scan, limits);
            ModrinthLookupService.SideInfo mr = modrinthById.get(id);
            if (score.bucket() == null) {
                if (mr != null && !mr.miss()) {
                    score = mergeModrinth(score, mr);
                }
                if (score.bucket() == null) {
                    writeModFields(mod, null, List.of(), graph.dependentsCount(id));
                    continue;
                }
            } else if (mr != null) {
                score = mergeModrinth(score, mr);
            }
            if (score.bucket() == Bucket.LIKELY_REMOVABLE
                    && graph.hasServerDependents(id, candidateIds)) {
                score = score.withBucket(Bucket.UNCERTAIN, Confidence.MEDIUM,
                        "Other mods depend on this jar — review dependents before removing.");
            }

            if (score.bucket() == Bucket.LIKELY_REMOVABLE && registersContent(mods, id, serverDir)) {
                score = capForContent(score);
                mod.addProperty("registers_content", true);
            }

            writeModFields(mod, score.bucket(), score.signals(), graph.dependentsCount(id));

            if (ignored.contains(id)) {
                continue;
            }
            if (score.bucket() == Bucket.SERVER_REQUIRED) {
                continue;
            }
            detected.add(toEntry(id, mod, score, graph));
        }

        if (!detected.isEmpty()) {
            detected.sort(Comparator.comparing(o -> o.get("mod_id").getAsString()));
            JsonArray arr = new JsonArray();
            detected.forEach(arr::add);
            optional.add("client_only_mods", arr);

            int removable = 0;
            int testRemove = 0;
            for (JsonObject d : detected) {
                if (Bucket.LIKELY_REMOVABLE.id().equals(Json.str(d, "bucket", null))) {
                    removable++;
                } else if (Bucket.TEST_REMOVE.id().equals(Json.str(d, "bucket", null))) {
                    testRemove++;
                }
            }
            int clientWarnings = clientWarningCount(optional);
            JsonObject summary = new JsonObject();
            summary.addProperty("detected", detected.size());
            summary.addProperty("likely_removable_count", removable);
            summary.addProperty("test_remove_count", testRemove);
            summary.addProperty("client_warning_count", clientWarnings);
            optional.add("client_only_mods_summary", summary);
        }
    }

    private static final String CONTENT_REASON =
            "Adds blocks or items to the world — removing it deletes them. Review before removing.";

    /** A mod that adds blocks or items is never above uncertain: the jar check, whatever the other signals say. */
    static Score capForContent(Score score) {
        List<String> signals = new ArrayList<>(score.signals());
        signals.add("registers_content");
        return new Score(Bucket.UNCERTAIN, Confidence.MEDIUM, signals, CONTENT_REASON,
                removalAdviceFor(Bucket.UNCERTAIN));
    }

    private static boolean registersContent(JsonArray mods, String id, String serverDir) {
        if (serverDir == null || serverDir.isBlank()) {
            return false;
        }
        try {
            return ModJarSideScanner.registersContent(resolveModJar(mods, id, serverDir));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Side id written for a kept mod with this Modrinth info: server_required, both, uncertain or null (unknown). */
    static String keptSide(ModrinthLookupService.SideInfo info) {
        if (info == null || info.miss()) {
            return null;
        }
        String server = normalizeSide(info.serverSide());
        String client = normalizeSide(info.clientSide());
        if ("unsupported".equals(client)) {
            return "unsupported".equals(server) ? null : Bucket.SERVER_REQUIRED.id();
        }
        if ("unsupported".equals(server)) {
            // Modrinth says client only, yet the mod is on the keep list: say it may run on both.
            return Bucket.UNCERTAIN.id();
        }
        if ("unknown".equals(server) && "unknown".equals(client)) {
            return null;
        }
        return "both";
    }

    /** Pure Layer-1 + Modrinth merge for unit tests. */
    public static Score mergeModrinth(Score layer1, ModrinthLookupService.SideInfo info) {
        if (layer1 == null || info == null || info.miss()) {
            return layer1;
        }
        String server = normalizeSide(info.serverSide());
        String client = normalizeSide(info.clientSide());
        List<String> signals = new ArrayList<>(layer1.signals());

        if ("required".equals(server) && "unsupported".equals(client)) {
            signals.add("modrinth:server_required");
            return new Score(Bucket.SERVER_REQUIRED, Confidence.HIGH, signals,
                    "Modrinth marks this mod as server-required",
                    "Do not remove — required on dedicated servers.");
        }
        if ("required".equals(client) && "unsupported".equals(server)) {
            if (layer1.bucket() == Bucket.SERVER_REQUIRED) {
                return layer1;
            }
            signals.add("modrinth:client_only");
            String reason = layer1.reason() != null && !layer1.reason().isBlank()
                    ? layer1.reason()
                    : "Modrinth marks this mod as client-only";
            return new Score(Bucket.LIKELY_REMOVABLE, Confidence.HIGH, signals,
                    reason,
                    removalAdviceFor(Bucket.LIKELY_REMOVABLE));
        }
        if ("optional".equals(server) && "optional".equals(client)) {
            signals.add("modrinth:optional_both");
            if (layer1.bucket() == null) {
                return new Score(Bucket.UNCERTAIN, Confidence.MEDIUM, signals,
                        "Modrinth lists both client and server as optional",
                        removalAdviceFor(Bucket.UNCERTAIN));
            }
            return new Score(layer1.bucket(), layer1.confidence(), signals, layer1.reason(), layer1.removalAdvice());
        }
        return layer1;
    }

    public record Score(Bucket bucket, Confidence confidence, List<String> signals, String reason,
                        String removalAdvice) {
        Score withBucket(Bucket bucket, Confidence confidence, String reason) {
            return new Score(bucket, confidence, signals, reason, removalAdvice);
        }
    }

    static Set<String> protectedIds(JsonArray mods, ModDependencyGraph graph, LimitResolver limits) {
        Set<String> seeds = new HashSet<>();
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            String id = Json.str(el.getAsJsonObject(), "id", null);
            if (id == null) {
                continue;
            }
            if (limits.list("list.mods.server_required").contains(id)) {
                seeds.add(id);
            }
        }
        if (modPresent(mods, "create")) {
            for (JsonElement el : mods) {
                if (!el.isJsonObject()) {
                    continue;
                }
                String id = Json.str(el.getAsJsonObject(), "id", null);
                if (id != null && limits.list("list.mods.create_ecosystem").contains(id)) {
                    seeds.add(id);
                }
            }
        }
        return graph.expandProtected(seeds, PROTECTION_DEPTH);
    }

    private static Score scoreMod(
            String id,
            JsonObject mod,
            Map<String, Integer> logWarnings,
            ModDependencyGraph graph,
            ModJarSideScanner.ScanResult scan,
            LimitResolver limits) {
        List<String> signals = new ArrayList<>();
        int points = 0;

        if (limits.list("list.mods.hybrid").contains(id)) {
            signals.add("heuristic");
            return new Score(Bucket.UNCERTAIN, Confidence.MEDIUM, signals, HYBRID_REASON,
                    removalAdviceFor(Bucket.UNCERTAIN));
        }

        Bucket heuristicBucket = heuristicBucket(id, mod, limits);
        if (heuristicBucket != null) {
            signals.add("heuristic");
            points += heuristicBucket == Bucket.LIKELY_REMOVABLE ? 3 : 2;
        }

        String displayName = Json.str(mod, "display_name", null);
        String description = Json.str(mod, "description", null);
        if (mentionsClient(displayName) || mentionsClient(description)) {
            signals.add("toml");
            points += 2;
        }
        if ("LIBRARY".equalsIgnoreCase(Json.str(mod, "mod_type", null))) {
            signals.add("toml");
            points += 1;
        }

        int warnCount = logWarnings.getOrDefault(id, 0);
        if (warnCount > 0) {
            signals.add("log_client_refs");
            points += warnCount >= 5 ? 4 : 2;
        }

        if (scan != null && scan.totalClasses() > 0) {
            signals.add("bytecode_scan");
            if (scan.clientRatio() >= limits.value("limit.mods.client_bytecode_ratio")) {
                points += 4;
            } else if (scan.clientRatio() > 0) {
                points += 1;
            }
        }

        Bucket bucket = heuristicBucket;
        Confidence confidence;
        String reason;
        String advice;

        if (points == 0 && bucket == null) {
            return new Score(null, Confidence.LOW, signals, null, null);
        }

        if (bucket == null) {
            if (points >= 5) {
                bucket = Bucket.LIKELY_REMOVABLE;
            } else if (points >= 3) {
                bucket = Bucket.UNCERTAIN;
            } else {
                bucket = Bucket.TEST_REMOVE;
            }
        }

        if (points >= 6 && !signals.isEmpty()) {
            confidence = Confidence.HIGH;
        } else if (points >= 3) {
            confidence = Confidence.MEDIUM;
        } else {
            confidence = Confidence.LOW;
        }

        // Known uncertain / library heuristics should not collapse into test_remove.
        if (confidence == Confidence.LOW
                && heuristicBucket != Bucket.UNCERTAIN
                && heuristicBucket != Bucket.CLIENT_LIBRARY) {
            bucket = Bucket.TEST_REMOVE;
            advice = TEST_REMOVE_ADVICE;
        } else {
            if (confidence == Confidence.LOW && heuristicBucket != null) {
                bucket = heuristicBucket;
                confidence = Confidence.MEDIUM;
            }
            advice = removalAdviceFor(bucket);
        }

        reason = reasonFor(id, bucket, mod, warnCount, limits);
        return new Score(bucket, confidence, signals, reason, advice);
    }

    private static Path resolveModJar(JsonArray mods, String id, String serverDir) {
        if (id == null || serverDir == null || serverDir.isBlank()) {
            return ModJarSideScanner.modJarPath(serverDir, id);
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            if (!id.equals(Json.str(mod, "id", null))) {
                continue;
            }
            String jarFile = Json.str(mod, "jar_file", null);
            if (jarFile != null && !jarFile.isBlank()) {
                Path jar = Path.of(serverDir, "mods", jarFile);
                if (java.nio.file.Files.isRegularFile(jar)) {
                    return jar;
                }
            }
            break;
        }
        return ModJarSideScanner.modJarPath(serverDir, id);
    }

    private static Set<String> crashSuspectModIds(JsonObject optional) {
        Set<String> ids = new HashSet<>();
        if (optional == null || !optional.has("crash_summaries") || !optional.get("crash_summaries").isJsonArray()) {
            return ids;
        }
        for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            for (String key : List.of("primary_mod_id", "stall_mod_id", "suspect_mod_id", "linked_mod_id")) {
                String v = Json.str(row, key, null);
                if (v != null && !v.isBlank()) {
                    ids.add(v.toLowerCase(Locale.ROOT));
                }
            }
        }
        return ids;
    }

    private static void writeModFields(JsonObject mod, Bucket bucket, List<String> signals, int dependentsCount) {
        if (bucket != null) {
            mod.addProperty("side_score", bucket.id());
        }
        if (signals != null && !signals.isEmpty()) {
            JsonArray arr = new JsonArray();
            signals.forEach(arr::add);
            mod.add("side_signals", arr);
        }
        mod.addProperty("dependents_count", dependentsCount);
    }

    private static JsonObject toEntry(String id, JsonObject mod, Score score, ModDependencyGraph graph) {
        JsonObject entry = new JsonObject();
        entry.addProperty("mod_id", id);
        entry.addProperty("version", strOr(mod, "version", "?"));
        entry.addProperty("bucket", score.bucket().id());
        entry.addProperty("confidence", score.confidence().id());
        entry.addProperty("reason", score.reason());
        entry.addProperty("removal_advice", score.removalAdvice());
        String display = Json.str(mod, "display_name", null);
        if (display != null && !display.isBlank()) {
            entry.addProperty("display_name", display);
        }
        JsonArray signals = new JsonArray();
        score.signals().forEach(signals::add);
        entry.add("signals", signals);
        if (mod.has("registers_content") && mod.get("registers_content").getAsBoolean()) {
            entry.addProperty("registers_content", true);
        }
        List<String> dependents = graph.dependentsOf(id);
        if (!dependents.isEmpty()) {
            JsonArray depArr = new JsonArray();
            dependents.forEach(depArr::add);
            entry.add("dependents", depArr);
        }
        return entry;
    }

    private static Set<String> ignoredIds(JsonObject optional) {
        Set<String> ignored = new HashSet<>();
        if (!optional.has("ignored_client_mods") || !optional.get("ignored_client_mods").isJsonObject()) {
            return ignored;
        }
        JsonObject map = optional.getAsJsonObject("ignored_client_mods");
        for (String key : map.keySet()) {
            JsonElement el = map.get(key);
            if (el != null && !el.isJsonNull() && el.getAsBoolean()) {
                ignored.add(key);
            }
        }
        return ignored;
    }

    private static Map<String, Integer> logWarningsByMod(JsonObject optional) {
        Map<String, Integer> map = new HashMap<>();
        if (!optional.has("client_class_warnings_by_mod")) {
            return map;
        }
        for (JsonElement el : optional.getAsJsonArray("client_class_warnings_by_mod")) {
            JsonObject row = el.getAsJsonObject();
            String modId = Json.str(row, "mod_id", null);
            if (modId != null) {
                map.put(modId, row.has("count") ? row.get("count").getAsInt() : 0);
            }
        }
        return map;
    }

    private static int clientWarningCount(JsonObject optional) {
        if (!optional.has("mod_log_errors")) {
            return 0;
        }
        int sum = 0;
        for (JsonElement el : optional.getAsJsonArray("mod_log_errors")) {
            JsonObject row = el.getAsJsonObject();
            if (dev.mcstatus.watchtower.core.analyze.ModErrorCategory.isClientOnlyRow(row)) {
                sum += row.has("total") ? row.get("total").getAsInt() : 0;
            }
        }
        return sum;
    }

    private static Bucket heuristicBucket(String id, JsonObject mod, LimitResolver limits) {
        if (mod.has("client_only") && mod.get("client_only").getAsBoolean()) {
            return bucketForKnown(id, limits);
        }
        if (limits.list("list.mods.client_only").contains(id)) {
            return Bucket.LIKELY_REMOVABLE;
        }
        // Only list.mods.library: the server libraries (list.mods.server_library) are for blame, not for this scorer.
        if (limits.list("list.mods.library").contains(id)) {
            return Bucket.CLIENT_LIBRARY;
        }
        if (limits.list("list.mods.client_uncertain").contains(id) || "ponder".equals(id)) {
            return Bucket.UNCERTAIN;
        }
        String low = id.toLowerCase(Locale.ROOT);
        if (low.startsWith("fabric_") || low.startsWith("connectorextras_")) {
            if (low.contains("energy_bridge")) {
                return null;
            }
            if (low.contains("_bridge") || low.contains("modmenu") || low.contains("jei")
                    || low.contains("rei") || low.contains("emi")) {
                return Bucket.LIKELY_REMOVABLE;
            }
            return Bucket.CLIENT_LIBRARY;
        }
        if (low.contains("minimap") || low.contains("worldmap") || low.contains("dynlights")
                || low.contains("modmenu")) {
            return Bucket.LIKELY_REMOVABLE;
        }
        if (low.endsWith("_client") || low.contains("client_")) {
            return Bucket.CLIENT_LIBRARY;
        }
        return null;
    }

    private static Bucket bucketForKnown(String id, LimitResolver limits) {
        if (limits.list("list.mods.library").contains(id)) {
            return Bucket.CLIENT_LIBRARY;
        }
        if (limits.list("list.mods.client_uncertain").contains(id) || limits.list("list.mods.hybrid").contains(id) || "ponder".equals(id)) {
            return Bucket.UNCERTAIN;
        }
        return Bucket.LIKELY_REMOVABLE;
    }

    private static boolean mentionsClient(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String low = text.toLowerCase(Locale.ROOT);
        return low.contains("client") || low.contains("hud") || low.contains("minimap")
                || low.contains("world map") || low.contains("worldmap") || low.contains("rendering")
                || low.contains("shader");
    }

    private static String reasonFor(
            String id, Bucket bucket, JsonObject mod, int warnCount, LimitResolver limits) {
        if (bucket == Bucket.UNCERTAIN && limits.list("list.mods.hybrid").contains(id)) {
            return HYBRID_REASON;
        }
        String desc = Json.str(mod, "description", null);
        if (desc != null && !desc.isBlank() && desc.length() <= 120) {
            return desc;
        }
        return switch (bucket) {
            case LIKELY_REMOVABLE -> switch (id) {
                case "modmenu" -> "Mod list menu — client UI only";
                case "lambdynlights" -> "Dynamic lights — client rendering";
                default -> warnCount > 0
                        ? "Client classes referenced in logs (" + warnCount + " warnings)"
                        : "Typically client-only on a dedicated server";
            };
            case CLIENT_LIBRARY -> "Client-oriented library — may be required by other mods";
            case UNCERTAIN -> "May provide server features — review before removing";
            case TEST_REMOVE -> "Insufficient signals — test removal one mod at a time";
            case SERVER_REQUIRED -> "Server-required gameplay or library mod";
        };
    }

    private static String removalAdviceFor(Bucket bucket) {
        return switch (bucket) {
            case LIKELY_REMOVABLE -> "A client-only mod that loads fine can stay. Optional: if no other mod needs it, back up the server first, "
                    + "then remove its jar from the server mods/ folder.";
            case CLIENT_LIBRARY -> "Do not remove unless you know no other mods need it.";
            case UNCERTAIN -> "Check mod documentation; some features may run on dedicated servers.";
            case TEST_REMOVE -> TEST_REMOVE_ADVICE;
            case SERVER_REQUIRED -> "Do not remove — required on dedicated servers.";
        };
    }

    private static boolean isExcluded(String id, LimitResolver limits) {
        if (limits.list("list.mods.excluded").contains(id)) {
            return true;
        }
        String low = id.toLowerCase(Locale.ROOT);
        return low.startsWith("fabric_") && !low.contains("bridge");
    }

    private static boolean modPresent(JsonArray mods, String id) {
        for (JsonElement el : mods) {
            if (el.isJsonObject() && id.equals(Json.str(el.getAsJsonObject(), "id", null))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeSide(String side) {
        return side == null ? "unknown" : side.strip().toLowerCase(Locale.ROOT);
    }

    private static String strOr(JsonObject o, String key, String def) {
        String v = Json.str(o, key, null);
        return v != null ? v : def;
    }
}
