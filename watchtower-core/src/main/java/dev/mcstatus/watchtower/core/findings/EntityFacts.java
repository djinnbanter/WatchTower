package dev.mcstatus.watchtower.core.findings;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;
import dev.mcstatus.watchtower.core.analyze.ChunkWritePressureAnalyzer;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.analyze.ModLogCause;
import dev.mcstatus.watchtower.core.analyze.WorldPressureAnalyzer;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The entity bags of the issue kind: one bag per world dimension, join group, mod problem, drifted jar, client
 * mod on the server, silent failure, external kill and disabled mod with world data. Each bag holds the facts of
 * one row; {@link FactSupply} puts them on a copy of the server bag, so a rule that reads both kinds sees both.
 * A producer puts nothing for a value that is absent or of the wrong kind.
 *
 * <p>{@link #names()} is also what {@link Findings} uses to tell the two kinds of rule apart: a rule that reads
 * any of these facts is an entity rule and runs on the entity bags that carry one; every other issue rule
 * runs once, on the server bag. A rule never needs a flag for it. The chunk write, pre-generation and save
 * facts of the world check (spec 3.13) sit on one more bag of their own, because they come from a block that is
 * not per dimension: it holds the busiest dimension and the players of every dimension.
 */
public final class EntityFacts {

    private static final Set<String> WORLD = Set.of(
            "world_pressure.dimension", "world_pressure.items", "world_pressure.living", "world_pressure.learning",
            "world.entities_over_p95_ratio", "world.item_share", "world.mspt_correlated", "world.item_streak",
            "world.mob_streak", "world.players", "world.item_summary", "world.item_steps", "world.mob_summary",
            "world.mob_steps");
    private static final Set<String> CHUNK = Set.of(
            "world_pressure.dimension", "world.players", "world.write_await_over_warn_ratio", "world.chunk_growth",
            "world.pregen_active", "world.pregen_streak", "world.save_streak", "world.heavy_streak",
            "world.pregen_summary", "world.save_summary", "world.heavy_summary");
    private static final Set<String> JOIN = Set.of(
            "join.group.kind", "join.group.missing_count", "join.group.wrong_version_count",
            "join.group.extra_count", "join.group.severity", "join.group.mods_hash", "join.group.summary",
            "join.group.players");
    private static final Set<String> MOD = Set.of(
            "mod.id", "mod.issue.severity", "mod.jar_file", "mod.side_bucket", "mod.side_confidence",
            "mod.world_risk", "mod.disabled", "mod.log.summary", "mod.log.step_1", "mod.log.step_2",
            "mod.log.step_3", "mod.jar_drifted", "mod.client.summary",
            "mod.client.advice", "mod.risk.summary", "mod.risk.evidence", "mod.jar_clash", "mod.loader_hint");
    private static final Set<String> SILENT = Set.of(
            "silent_fail.kind", "silent_fail.key", "silent_fail.path", "silent_fail.summary", "silent_fail.location",
            "silent_fail.severity", "silent_fail.mod", "silent_fail.count", "silent_fail.examples");
    private static final Set<String> DATA_FILES = Set.of(
            "data_files.count", "data_files.mods", "data_files.severity", "data_files.summary", "data_files.lines");
    private static final Set<String> KILL = Set.of(
            "external_kill.subtype", "external_kill.killed_at", "external_kill.confidence",
            "external_kill.kernel_log_readable", "external_kill.likely_cause", "external_kill.summary",
            "external_kill.steps", "external_kill.host_steps");

    /** The old raisers stop at these many rows, so the producers stop at the same number of bags. */
    private static final int ROW_CAP = 30;
    private static final int WORLD_RISK_CAP = 20;

    private static final Set<String> NAMES = names(WORLD, CHUNK, JOIN, MOD, SILENT, KILL, DATA_FILES);

    private EntityFacts() {
    }

    @SafeVarargs
    private static Set<String> names(Set<String>... groups) {
        Set<String> all = new LinkedHashSet<>();
        for (Set<String> g : groups) {
            all.addAll(g);
        }
        return Set.copyOf(all);
    }

    /** Every fact an entity bag can hold. */
    public static Set<String> names() {
        return NAMES;
    }

    /** One producer per entity found in the ops cache, in a stable order: world, join, mod, jar, client, silent, kill, risk. */
    public static List<FactProducer> forOpsCache(JsonObject ops) {
        return forOpsCache(ops, true);
    }

    /** Same, and {@code clientOnServer} false (the check is switched off) raises no client mod rows. */
    public static List<FactProducer> forOpsCache(JsonObject ops, boolean clientOnServer) {
        return forOpsCache(ops, new DetectorSettings(clientOnServer, true, true, true, true, true));
    }

    /** Same, and each switched-off check makes no bag, so its rows clear on the pass. */
    public static List<FactProducer> forOpsCache(JsonObject ops, DetectorSettings detectors) {
        DetectorSettings on = detectors == null ? DetectorSettings.allOn() : detectors;
        List<FactProducer> out = new ArrayList<>();
        if (ops == null) {
            return out;
        }
        if (on.worldPressure()) {
            world(ops, out);
            chunkWrite(ops, out);
        }
        if (on.joinClinic()) {
            joinGroups(ops, out);
        }
        modIssues(ops, out);
        jarDrift(ops, out);
        wrongLoader(ops, out);
        if (on.clientOnServer()) {
            clientOnServer(ops, out);
        }
        if (on.silentFail()) {
            silentFails(ops, out);
        }
        if (on.externalKill()) {
            externalKill(ops, out, on.hostMemoryStepsOrNone());
        }
        if (on.worldRisk()) {
            worldRisk(ops, out);
        }
        return out;
    }

    /** A producer for one entity: it fills one bag and ignores the rest of the inputs. */
    private record One(Set<String> produces, Consumer<Facts.Builder> fill) implements FactProducer {
        @Override
        public void produce(FactInputs in, Facts.Builder out) {
            fill.accept(out);
        }
    }

    // ---- world, one per dimension

    private static void world(JsonObject ops, List<FactProducer> out) {
        JsonObject wp = object(ops, OpsCacheSchema.WORLD_PRESSURE);
        int made = 0;
        for (JsonObject dim : objects(wp, OpsCacheSchema.WORLD_PRESSURE_DIMENSIONS)) {
            String id = Json.str(dim, "id", "");
            if (id.isBlank()) {
                continue;
            }
            if (made >= ROW_CAP) {
                break;
            }
            made++;
            out.add(new One(WORLD, b -> worldFacts(wp, dim, id, b)));
        }
    }

    private static void worldFacts(JsonObject wp, JsonObject dim, String id, Facts.Builder b) {
        b.put("world_pressure.dimension", id);
        Double entities = number(dim, "entities");
        Double items = number(dim, "items");
        putNumber(b, "world_pressure.items", items);
        putNumber(b, "world_pressure.living", number(dim, "living"));
        putNumber(b, "world.players", number(dim, "players"));
        Boolean learning = flag(wp, "learning");
        if (learning == null) {
            learning = flag(dim, "learning");
        }
        if (learning != null) {
            b.put("world_pressure.learning", learning);
        }
        Boolean correlated = flag(wp, "correlated_with_mspt");
        if (correlated != null) {
            b.put("world.mspt_correlated", correlated);
        }
        Double p95 = number(object(dim, "baseline"), "entities_p95");
        if (entities != null && p95 != null && p95 > 0) {
            putNumber(b, "world.entities_over_p95_ratio", entities / p95);
        }
        if (entities != null && items != null && entities > 0) {
            putNumber(b, "world.item_share", items / entities);
        }
        JsonObject streaks = object(wp, OpsCacheSchema.WORLD_PRESSURE_STREAKS);
        // A streak key exists only while the condition is on, so no key means 0.
        b.put("world.item_streak", streak(streaks, "item_storm:" + id));
        b.put("world.mob_streak", streak(streaks, "mob_spike:" + id));
        if (entities != null && items != null && number(dim, "living") != null) {
            long e = entities.longValue();
            String label = WorldPressureAnalyzer.dimensionLabel(id);
            double base = p95 == null ? 0 : p95;
            boolean learn = learning != null && learning;
            b.put("world.item_summary", WorldPressureAnalyzer.itemHeadline(label) + " \u2014 "
                    + WorldPressureAnalyzer.itemStormDetail(items.longValue(), e, label, base, learn));
            b.put("world.item_steps", String.join("\n", WorldPressureAnalyzer.itemSteps(label)));
            b.put("world.mob_summary", WorldPressureAnalyzer.mobHeadline(label) + " \u2014 "
                    + WorldPressureAnalyzer.mobDetail(number(dim, "living").longValue(), e, label, base));
            b.put("world.mob_steps", String.join("\n", WorldPressureAnalyzer.mobSteps(label)));
        }
    }

    // ---- world chunk writes, one bag for the whole server

    private static void chunkWrite(JsonObject ops, List<FactProducer> out) {
        JsonObject wp = object(ops, OpsCacheSchema.WORLD_PRESSURE);
        JsonObject cw = object(wp, ChunkWritePressureAnalyzer.CHUNK_WRITE);
        String id = Json.str(cw, "dimension", "");
        if (id.isBlank()) {
            return;
        }
        out.add(new One(CHUNK, b -> chunkFacts(wp, cw, id, b)));
    }

    private static void chunkFacts(JsonObject wp, JsonObject cw, String id, Facts.Builder b) {
        b.put("world_pressure.dimension", id);
        putNumber(b, "world.players", number(cw, "players"));
        Double await = number(cw, "write_await_ms");
        Double warn = number(cw, "write_warn_ms");
        if (await != null && warn != null && warn > 0) {
            putNumber(b, "world.write_await_over_warn_ratio", await / warn);
        }
        Double growth = number(cw, "growth");
        putNumber(b, "world.chunk_growth", growth);
        Boolean pregen = flag(cw, "pregen_active");
        if (pregen != null) {
            b.put("world.pregen_active", pregen);
        }
        JsonObject streaks = object(wp, "chunk_write_streaks");
        b.put("world.pregen_streak", streak(streaks, ChunkWritePressureAnalyzer.KIND_PREGEN_DISK + ":" + id));
        b.put("world.save_streak", streak(streaks, ChunkWritePressureAnalyzer.KIND_SAVE_BACKLOG + ":" + id));
        b.put("world.heavy_streak", streak(streaks, ChunkWritePressureAnalyzer.KIND_HEAVY_GEN + ":" + id));
        String label = Json.str(cw, "pregen_label", "");
        b.put("world.pregen_summary", ChunkWritePressureAnalyzer.headline(ChunkWritePressureAnalyzer.KIND_PREGEN_DISK) + " \u2014 "
                + ChunkWritePressureAnalyzer.pregenDetail(label.isBlank() ? "Pregen" : label, await));
        b.put("world.save_summary", ChunkWritePressureAnalyzer.headline(ChunkWritePressureAnalyzer.KIND_SAVE_BACKLOG) + " \u2014 "
                + ChunkWritePressureAnalyzer.saveDetail(await, number(cw, "write_mb_s")));
        b.put("world.heavy_summary", ChunkWritePressureAnalyzer.headline(ChunkWritePressureAnalyzer.KIND_HEAVY_GEN) + " \u2014 "
                + ChunkWritePressureAnalyzer.heavyDetail(growth == null ? 0 : growth.longValue(),
                WorldPressureAnalyzer.dimensionLabel(id)));
    }

    private static long streak(JsonObject streaks, String key) {
        Double n = number(streaks, key);
        return n == null ? 0 : n.longValue();
    }

    // ---- join problems, one per group (same kind and mod set, any number of players)

    private static final class Group {
        final String kind;
        final String id;
        /** The newest entry of the group speaks for it: the analyzer lists players newest first. */
        final JsonObject first;
        int missing;
        int wrong;
        int extra;
        final List<String> players = new ArrayList<>();
        /** Every distinct player of the group, counted before the list is capped. */
        final Set<String> everyone = new LinkedHashSet<>();

        Group(String kind, String id, JsonObject first) {
            this.kind = kind;
            this.id = id;
            this.first = first;
        }
    }

    private static void joinGroups(JsonObject ops, List<FactProducer> out) {
        Map<String, Group> groups = new LinkedHashMap<>();
        for (JsonObject e : objects(object(ops, OpsCacheSchema.JOIN_CLINIC), OpsCacheSchema.JOIN_CLINIC_ENTRIES)) {
            String key = Json.str(e, "key", "");
            int missing = size(e, "missing");
            int wrong = size(e, "wrong_version");
            int extra = size(e, "extra");
            String kind = Json.str(e, "kind", "").toLowerCase(Locale.ROOT);
            // An incompatible-client line names no mod: one id-less unknown_pack group at info keeps the player visible.
            boolean idLessUnknownPack = "unknown_pack".equals(kind) && missing + wrong + extra == 0;
            if (key.isBlank() || (missing + wrong + extra == 0 && !idLessUnknownPack)) {
                continue;
            }
            // An id-less unknown_pack entry always folds into the one id-less group, whatever its key says.
            String id = IssueKeyMoves.joinKey(kind,
                    idLessUnknownPack ? List.of() : IssueKeyMoves.modIdsOfEntryKey(key));
            Group g = groups.computeIfAbsent(id, k -> new Group(kind, id, e));
            g.missing = Math.max(g.missing, missing);
            g.wrong = Math.max(g.wrong, wrong);
            g.extra = Math.max(g.extra, extra);
            String player = Json.str(e, "player", "");
            if (!player.isBlank() && g.everyone.add(player) && g.players.size() < IssueKeyMoves.PLAYER_CAP) {
                g.players.add(player);
            }
        }
        int made = 0;
        for (Group g : groups.values()) {
            if (made++ >= ROW_CAP) {
                break;
            }
            String summary = joinSummary(g);
            out.add(new One(JOIN, b -> {
                if (!g.kind.isBlank()) {
                    b.put("join.group.kind", g.kind);
                }
                b.put("join.group.missing_count", g.missing);
                b.put("join.group.wrong_version_count", g.wrong);
                b.put("join.group.extra_count", g.extra);
                b.put("join.group.severity", g.missing > 0 || g.wrong > 0 ? "warning" : "info");
                b.put("join.group.mods_hash", g.id.substring(g.id.indexOf('|') + 1));
                b.put("join.group.summary", summary);
                b.put("join.group.players", String.join("\n", g.players));
            }));
        }
    }

    /** The row's words: who cannot join, which mods are named (four at most) and the kind of mismatch. */
    private static String joinSummary(Group g) {
        String kindLabel = switch (g.kind) {
            case "mismatched_channel" -> RulebookText.say("text.issue.join_kind_mismatched_channel", RulebookText.values());
            case "missing_mod" -> RulebookText.say("text.issue.join_kind_missing_mod", RulebookText.values());
            case "wrong_version" -> RulebookText.say("text.issue.join_kind_wrong_version", RulebookText.values());
            case "registry" -> RulebookText.say("text.issue.join_kind_registry", RulebookText.values());
            default -> RulebookText.say("text.issue.join_kind_default", RulebookText.values());
        };
        List<String> named = new ArrayList<>(modIdsOf(g.first, "missing"));
        named.addAll(modIdsOf(g.first, "wrong_version"));
        if (named.isEmpty()) {
            named.addAll(modIdsOf(g.first, "extra"));
        }
        if (named.isEmpty()) {
            // Nothing to name: the kind label would only repeat itself, so say it once.
            if (g.players.isEmpty()) {
                return RulebookText.say("text.issue.join_unnamed_rejected", RulebookText.values());
            }
            if (g.players.size() == 1) {
                return RulebookText.say("text.issue.join_unnamed_one", RulebookText.values("player", g.players.get(0)));
            }
            int more = g.everyone.size() - 1;
            if (more == 1) {
                return RulebookText.say("text.issue.join_unnamed_other", RulebookText.values("player", g.players.get(0)));
            }
            return RulebookText.say("text.issue.join_unnamed_others",
                    RulebookText.values("player", g.players.get(0), "count", more));
        }
        String names = String.join(", ", named.subList(0, Math.min(4, named.size())));
        if (g.players.isEmpty()) {
            return RulebookText.say("text.issue.join_rejected", RulebookText.values("names", names, "kind", kindLabel));
        }
        if (g.players.size() == 1) {
            return RulebookText.say("text.issue.join_one",
                    RulebookText.values("player", g.players.get(0), "names", names, "kind", kindLabel));
        }
        int others = g.everyone.size() - 1;
        if (others == 1) {
            return RulebookText.say("text.issue.join_other",
                    RulebookText.values("player", g.players.get(0), "names", names, "kind", kindLabel));
        }
        return RulebookText.say("text.issue.join_others",
                RulebookText.values("player", g.players.get(0), "count", others, "names", names, "kind", kindLabel));
    }

    private static List<String> modIdsOf(JsonObject o, String key) {
        List<String> ids = new ArrayList<>();
        for (JsonObject m : objects(o, key)) {
            String id = Json.str(m, "mod_id", "");
            if (!id.isBlank()) {
                ids.add(id);
            }
        }
        return ids;
    }

    // ---- mod problems, drifted jars, client mods on the server, disabled mods with world data

    private static void modIssues(JsonObject ops, List<FactProducer> out) {
        Set<String> seen = new LinkedHashSet<>();
        Instant cleanBoot = IssueLifecycle.cleanBootDone(object(ops, OpsCacheSchema.STARTUP_PROFILE));
        Map<String, Long> lastErrorEpoch = lastErrorEpochs(ops);
        boolean scannedSinceBoot = IssueLifecycle.scannedAfter(ops, cleanBoot);
        Map<String, JsonObject> dataOnly = dataFileMods(ops);
        List<DataFileMod> dataMods = new ArrayList<>();
        for (JsonObject e : objects(object(ops, OpsCacheSchema.MOD_ISSUES), OpsCacheSchema.MOD_ISSUES_ENTRIES)) {
            String mod = Json.str(e, "mod_id", "");
            if (mod.isBlank()) {
                String id = Json.str(e, "id", "");
                mod = id.startsWith(IssueKeyMoves.MOD_PREFIX) ? id.substring(IssueKeyMoves.MOD_PREFIX.length()) : "";
            }
            if (mod.isBlank() || !seen.add(mod)) {
                continue;
            }
            // A clean boot that finished after the mod's newest error line ends the problem: no row this pass,
            // so the lifecycle closes it. Without an error time there is nothing to compare, so the row stays.
            Long lastError = lastErrorEpoch.get(mod);
            if (scannedSinceBoot && lastError != null
                    && IssueLifecycle.errorBeforeBoot(object(ops, OpsCacheSchema.STARTUP_PROFILE), cleanBoot, lastError)) {
                continue;
            }
            String modId = mod;
            String severity = Json.str(e, "severity", "").isBlank() ? "warning" : Json.str(e, "severity", "");
            // A mod whose only trouble is files the game could not load joins the one grouped row below.
            JsonObject dataRow = dataOnly.get(mod);
            if (dataRow != null) {
                dataMods.add(DataFileMod.of(mod, severity, dataRow));
                continue;
            }
            String summary = Json.str(e, "message", "");
            if (summary.isBlank()) {
                summary = Json.str(e, "summary", "");
            }
            if (summary.isBlank()) {
                summary = RulebookText.say("text.issue.mod_issue_default", RulebookText.values());
            }
            String words = summary;
            List<String> steps = modLogSteps(e, modId);
            out.add(new One(MOD, b -> {
                b.put("mod.id", modId);
                b.put("mod.issue.severity", severity);
                b.put("mod.log.summary", words);
                b.put("mod.log.step_1", steps.get(0));
                b.put("mod.log.step_2", steps.get(1));
                b.put("mod.log.step_3", steps.get(2));
            }));
        }
        dataFilesGroup(dataMods, out);
    }

    /** One mod in the grouped row: its worst severity, its error lines of the latest boot and its first file. */
    private record DataFileMod(String mod, String severity, long lines, String kind, String file) {
        static DataFileMod of(String mod, String severity, JsonObject row) {
            Double total = number(row, "total");
            String kind = "";
            String file = "";
            for (JsonObject f : objects(row, "data_files")) {
                kind = Json.str(f, "kind", "");
                file = Json.str(f, "file", "");
                break;
            }
            return new DataFileMod(mod, severity, total == null ? 0 : total.longValue(), kind, file);
        }
    }

    /**
     * The mods whose log lines are all about recipes and loot tables the game could not load, with the log entry that
     * names the files. A mod with any other kind of error line is not here: it keeps its own row.
     */
    private static Map<String, JsonObject> dataFileMods(JsonObject ops) {
        Map<String, JsonObject> out = new LinkedHashMap<>();
        for (JsonObject e : objects(object(ops, OpsCacheSchema.MOD_LOG_ERRORS), OpsCacheSchema.MOD_LOG_ENTRIES)) {
            String mod = Json.str(e, "mod_id", "");
            JsonObject by = object(e, "by_category");
            if (mod.isBlank() || by == null || by.size() == 0 || objects(e, "data_files").isEmpty()) {
                continue;
            }
            boolean only = true;
            for (Map.Entry<String, JsonElement> c : by.entrySet()) {
                Double n = c.getValue().isJsonPrimitive() && c.getValue().getAsJsonPrimitive().isNumber()
                        ? c.getValue().getAsDouble() : null;
                if (n != null && n > 0 && !ModLogCause.isDataCategory(c.getKey())) {
                    only = false;
                    break;
                }
            }
            if (only) {
                out.putIfAbsent(mod, e);
            }
        }
        return out;
    }

    /** At most this many mods are named in the row text and listed in its evidence. */
    private static final int NAMED_MODS = 6;

    /** "a", "a and b", "a, b and c", and past the cap "a, b, c, d, e, f and 3 more". */
    private static String nameList(List<String> names) {
        if (names.size() <= 1) {
            return names.isEmpty() ? "" : names.get(0);
        }
        if (names.size() > NAMED_MODS) {
            // text-ids: text.issue.names_more
            return RulebookText.say("text.issue.names_more", RulebookText.values(
                    "names", String.join(", ", names.subList(0, NAMED_MODS)), "more", names.size() - NAMED_MODS));
        }
        // text-ids: text.issue.names_and
        return RulebookText.say("text.issue.names_and", RulebookText.values(
                "head", String.join(", ", names.subList(0, names.size() - 1)), "last", names.get(names.size() - 1)));
    }

    /** One row for every mod that has data files the game could not load, worst first. */
    private static void dataFilesGroup(List<DataFileMod> mods, List<FactProducer> out) {
        if (mods.isEmpty()) {
            return;
        }
        List<DataFileMod> sorted = new ArrayList<>(mods);
        sorted.sort((a, b) -> {
            int by = Boolean.compare("warning".equals(b.severity()) || "critical".equals(b.severity()),
                    "warning".equals(a.severity()) || "critical".equals(a.severity()));
            return by != 0 ? by : Long.compare(b.lines(), a.lines());
        });
        List<String> names = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        boolean worry = false;
        for (DataFileMod m : sorted) {
            names.add(m.mod());
            worry |= "warning".equals(m.severity()) || "critical".equals(m.severity());
            if (lines.size() < ROW_CAP) {
                lines.add(m.file().isBlank()
                        // text-ids: text.issue.data_files_line_bare
                        ? RulebookText.say("text.issue.data_files_line_bare",
                                RulebookText.values("mod", m.mod(), "count", m.lines()))
                        // text-ids: text.issue.data_files_line
                        : RulebookText.say("text.issue.data_files_line", RulebookText.values(
                                "mod", m.mod(), "count", m.lines(), "kind", m.kind(), "file", m.file())));
            }
        }
        String list = nameList(names);
        String summary = names.size() == 1
                // text-ids: text.issue.data_files_one
                ? RulebookText.say("text.issue.data_files_one", RulebookText.values("names", list))
                // text-ids: text.issue.data_files_many
                : RulebookText.say("text.issue.data_files_many", RulebookText.values("count", names.size(), "names", list));
        String severity = worry ? "warning" : "info";
        out.add(new One(DATA_FILES, b -> {
            b.put("data_files.count", (long) names.size());
            b.put("data_files.mods", list);
            b.put("data_files.severity", severity);
            b.put("data_files.summary", summary);
            b.put("data_files.lines", String.join("\n", lines));
        }));
    }

    /** The three steps of a mod-log entry. An entry without them (saved before LL4, or by another writer) gets the general ones. */
    private static List<String> modLogSteps(JsonObject entry, String modId) {
        List<String> steps = new ArrayList<>();
        if (entry.has("issue_steps") && entry.get("issue_steps").isJsonArray()) {
            for (JsonElement s : entry.getAsJsonArray("issue_steps")) {
                if (s.isJsonPrimitive() && !s.getAsString().isBlank()) {
                    steps.add(s.getAsString());
                }
            }
        }
        if (steps.size() == 3) {
            return steps;
        }
        boolean critical = "critical".equals(Json.str(entry, "severity", ""));
        for (ModErrorCategory c : ModErrorCategory.values()) {
            if (c.id().equals(Json.str(entry, "top_category", ""))) {
                boolean stated = ModLogCause.statesAFact(c) || c == ModErrorCategory.ENGINE_PACKAGING;
                return critical && !stated ? ModLogCause.criticalSteps()
                        : ModLogCause.issueSteps(modId, c, null, !critical);
            }
        }
        return critical ? ModLogCause.criticalSteps() : ModLogCause.issueSteps(modId, null, null, false);
    }

    /** The newest time each mod was seen in a log error line, from the mod log scan. */
    private static Map<String, Long> lastErrorEpochs(JsonObject ops) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (JsonObject e : objects(object(ops, OpsCacheSchema.MOD_LOG_ERRORS), OpsCacheSchema.MOD_LOG_ENTRIES)) {
            String mod = Json.str(e, "mod_id", "");
            Double epoch = number(e, "last_seen_epoch");
            if (!mod.isBlank() && epoch != null) {
                out.merge(mod, epoch.longValue(), Math::max);
            }
        }
        return out;
    }

    private static void jarDrift(JsonObject ops, List<FactProducer> out) {
        Set<String> seen = new LinkedHashSet<>();
        JsonObject diff = object(object(ops, OpsCacheSchema.MODS_INVENTORY), "diff");
        for (JsonObject d : objects(diff, "drift")) {
            String jar = Json.str(d, "jar", "");
            if (!jar.isBlank()) {
                seen.add(jar);
            }
        }
        // Two different jar names can clean up to one key segment. Those rows get a short hash so they stay two rows.
        Map<String, Integer> perSegment = new LinkedHashMap<>();
        for (String jar : seen) {
            perSegment.merge(IssueIdMoves.segment(jar), 1, Integer::sum);
        }
        for (String jar : seen) {
            boolean clash = perSegment.get(IssueIdMoves.segment(jar)) > 1;
            out.add(new One(MOD, b -> {
                b.put("mod.jar_file", jar);
                b.put("mod.jar_drifted", true);
                if (clash) {
                    b.put("mod.jar_clash", IssueIdMoves.clashHash(jar));
                }
            }));
        }
    }

    /**
     * One bag per jar whose metadata is Fabric or Quilt only, or Forge only. A jar that also ships NeoForge metadata
     * has no hint. Sinytra Connector hides only the Fabric hint: it bridges Fabric jars, not Forge jars.
     * The hint is written only by the NeoForge build's jar reader, so the rule can say "NeoForge will not load it";
     * a Fabric build of WatchTower must not write it. It comes from mods_inventory because that block is written on
     * every scan and lists every jar on disk, unlike mods_light.
     */
    private static void wrongLoader(JsonObject ops, List<FactProducer> out) {
        Set<String> seen = new LinkedHashSet<>();
        JsonObject inventory = object(ops, OpsCacheSchema.MODS_INVENTORY);
        // With Sinytra Connector installed, a Fabric jar is meant to be there: nothing is wrong.
        boolean bridged = Json.bool(inventory, "fabric_bridge", false) || hasConnectorMod(object(ops, "mods_light"));
        for (JsonObject row : objects(inventory, "loader_hints")) {
            String hint = Json.str(row, "loader_hint", "");
            String jar = Json.str(row, "jar", "");
            boolean fabric = "fabric_in_neoforge_jar".equals(hint);
            boolean forge = "forge_in_neoforge_jar".equals(hint);
            if ((!fabric && !forge) || (fabric && bridged) || jar.isBlank() || !seen.add(jar)) {
                continue;
            }
            out.add(new One(MOD, b -> {
                b.put("mod.jar_file", jar);
                b.put("mod.loader_hint", hint);
            }));
        }
    }

    private static boolean hasConnectorMod(JsonObject light) {
        for (JsonObject m : objects(light, "mods")) {
            if ("connectormod".equals(Json.str(m, "id", "")) && !Json.bool(m, "disabled", false)) {
                return true;
            }
        }
        return false;
    }

    private static void clientOnServer(JsonObject ops, List<FactProducer> out) {
        JsonObject light = object(ops, "mods_light");
        Set<String> ignored = ignoredClientMods(ops, light);
        Set<String> failed = modsWithAProvenFailure(ops);
        Set<String> seen = new LinkedHashSet<>();
        for (JsonObject e : clientOnlyEntries(ops, light)) {
            String bucket = Json.str(e, "bucket", "");
            if (bucket.isBlank()) {
                bucket = Json.str(e, "side_score", "");
            }
            String confidence = Json.str(e, "confidence", "");
            String mod = Json.str(e, "mod_id", "");
            if (mod.isBlank()) {
                mod = Json.str(e, "id", "");
            }
            if (!"likely_removable".equals(bucket) || !"high".equalsIgnoreCase(confidence) || mod.isBlank()
                    || ignored.contains(mod.toLowerCase(Locale.ROOT)) || failed.contains(mod.toLowerCase(Locale.ROOT))
                    || hasSignal(e, "log_client_refs") || !seen.add(mod)) {
                continue;
            }
            String modId = mod;
            String conf = confidence.toLowerCase(Locale.ROOT);
            String display = Json.str(e, "display_name", "");
            String label = display.isBlank() ? modId : display;
            String reason = Json.str(e, "reason", "");
            String summary = reason.isBlank()
                    ? RulebookText.say("text.issue.client_on_server_default", RulebookText.values("label", label))
                    : RulebookText.say("text.issue.client_on_server_reason",
                            RulebookText.values("label", label, "reason", reason));
            // Not the saved removal_advice: an older scan may have saved a step that says to remove the mod.
            String adviceStep = RulebookText.say("text.issue.client_on_server_advice", RulebookText.values());
            out.add(new One(MOD, b -> {
                b.put("mod.id", modId);
                b.put("mod.side_bucket", "likely_removable");
                b.put("mod.side_confidence", conf);
                b.put("mod.client.summary", summary);
                b.put("mod.client.advice", adviceStep);
            }));
        }
    }

    /**
     * The mods (lower case) with a proven failure: a client class the log says they loaded, a crash or failed load of
     * theirs, or a warning of their log lines. The rows of that failure tell it, so the row that says nothing failed
     * must not stand beside them.
     */
    private static Set<String> modsWithAProvenFailure(JsonObject ops) {
        Set<String> out = new LinkedHashSet<>();
        for (JsonObject e : objects(object(ops, OpsCacheSchema.SILENT_FAILS), OpsCacheSchema.SILENT_FAILS_ENTRIES)) {
            if ("known.client-on-server".equalsIgnoreCase(Json.str(e, "kind", "").trim())) {
                addLower(out, Json.str(e, "mod_id", ""));
            }
        }
        for (JsonObject e : objects(object(ops, "mod_issues"), "entries")) {
            if (!"info".equalsIgnoreCase(Json.str(e, "severity", "warning"))) {
                addLower(out, Json.str(e, "mod_id", ""));
            }
        }
        for (JsonObject e : objects(object(ops, OpsCacheSchema.CRASHES), OpsCacheSchema.CRASHES_ENTRIES)) {
            for (String key : dev.mcstatus.watchtower.core.ops.CrashRowCarry.MOD_KEYS) {
                addLower(out, Json.str(e, key, ""));
            }
            // A row of a failed load with two or more mods keeps their ids in its sentences only.
            String kind = Json.str(e, "failure_kind", "");
            if (kind.startsWith("mod_load") || kind.equals("mod_client_on_server")) {
                StringBuilder words = new StringBuilder();
                for (String key : List.of("summary", "plain_english", "display_label", "exception")) {
                    words.append(' ').append(Json.str(e, key, ""));
                }
                if (e.has("fix_hints") && e.get("fix_hints").isJsonArray()) {
                    e.getAsJsonArray("fix_hints").forEach(h -> words.append(' ').append(h));
                }
                for (String word : words.toString().split("[^A-Za-z0-9_.-]+")) {
                    addLower(out, word.replaceAll("[.-]+$", ""));
                }
            }
        }
        return out;
    }

    private static void addLower(Set<String> out, String mod) {
        if (!mod.isBlank()) {
            out.add(mod.trim().toLowerCase(Locale.ROOT));
        }
    }

    private static boolean hasSignal(JsonObject e, String signal) {
        if (e.has("signals") && e.get("signals").isJsonArray()) {
            for (JsonElement s : e.getAsJsonArray("signals")) {
                if (s.isJsonPrimitive() && signal.equals(s.getAsString())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The same source order as the old raiser: mods_light, else the Modrinth scan list, else its removable mods. */
    private static List<JsonObject> clientOnlyEntries(JsonObject ops, JsonObject light) {
        if (light != null && light.has("client_only_mods") && light.get("client_only_mods").isJsonArray()) {
            return objects(light, "client_only_mods");
        }
        JsonObject scan = object(ops, OpsCacheSchema.MODRINTH_SCAN);
        if (scan != null && scan.has("client_only_mods") && scan.get("client_only_mods").isJsonArray()) {
            return objects(scan, "client_only_mods");
        }
        List<JsonObject> out = new ArrayList<>();
        for (JsonObject m : objects(scan, "mods")) {
            if ("likely_removable".equals(Json.str(m, "side_score", ""))) {
                out.add(m);
            }
        }
        return out;
    }

    private static Set<String> ignoredClientMods(JsonObject ops, JsonObject light) {
        JsonObject map = object(light, "ignored_client_mods");
        if (map == null) {
            map = object(ops, "ignored_client_mods");
        }
        Set<String> ignored = new LinkedHashSet<>();
        if (map != null) {
            for (String key : map.keySet()) {
                if (Boolean.TRUE.equals(flag(map, key))) {
                    ignored.add(key.toLowerCase(Locale.ROOT));
                }
            }
        }
        return ignored;
    }

    private static void worldRisk(JsonObject ops, List<FactProducer> out) {
        Set<String> seen = new LinkedHashSet<>();
        int made = 0;
        for (JsonObject mod : objects(object(ops, "mods_light"), "mods")) {
            if (!Boolean.TRUE.equals(flag(mod, "disabled"))
                    || !"high".equalsIgnoreCase(Json.str(object(mod, "world_risk"), "level", ""))) {
                continue;
            }
            String id = Json.str(mod, "id", "");
            if (id.isBlank()) {
                id = Json.str(mod, "mod_id", "");
            }
            if (id.isBlank() || !seen.add(id)) {
                continue;
            }
            if (made++ >= WORLD_RISK_CAP) {
                break;
            }
            String jar = Json.str(mod, "jar_file", "");
            if (jar.isBlank()) {
                jar = Json.str(mod, "jar", "");
            }
            String modId = id;
            String jarFile = jar;
            String summary = jar.isBlank()
                    ? RulebookText.say("text.issue.world_risk_disabled", RulebookText.values("mod", modId))
                    : RulebookText.say("text.issue.world_risk_disabled_jar",
                            RulebookText.values("mod", modId, "jar", jarFile));
            List<String> evidence = new ArrayList<>();
            JsonObject risk = object(mod, "world_risk");
            if (risk != null && risk.has("reasons") && risk.get("reasons").isJsonArray()) {
                for (JsonElement r : risk.getAsJsonArray("reasons")) {
                    if (r.isJsonPrimitive()) {
                        evidence.add(RulebookText.say("text.issue.world_risk_evidence",
                                RulebookText.values("reason", r.getAsString())));
                    }
                }
            }
            String evidenceLines = String.join("\n", evidence);
            out.add(new One(MOD, b -> {
                b.put("mod.id", modId);
                b.put("mod.world_risk", "high");
                b.put("mod.disabled", true);
                if (!jarFile.isBlank()) {
                    b.put("mod.jar_file", jarFile);
                }
                b.put("mod.risk.summary", summary);
                b.put("mod.risk.evidence", evidenceLines);
            }));
        }
    }

    // ---- silent failures and the external kill

    private static void silentFails(JsonObject ops, List<FactProducer> out) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> clientCode = new ArrayList<>();
        int made = 0;
        for (JsonObject e : objects(object(ops, OpsCacheSchema.SILENT_FAILS), OpsCacheSchema.SILENT_FAILS_ENTRIES)) {
            // Kinds are matched in lower case, the same as an `in` list. An entry with no kind matches no rule: no row.
            String kind = Json.str(e, "kind", "").trim().toLowerCase(Locale.ROOT);
            if (kind.isBlank()) {
                continue;
            }
            // The same log lines are counted per mod and shown in the one data-files row, so this kind adds no row.
            if (kind.equals("datapack_registry")) {
                continue;
            }
            String path = Json.str(e, "path", "");
            String key = Json.str(e, "key", "");
            int line = lineOf(e);
            if (key.isBlank() && !path.isBlank()) {
                // The same key the old Java raiser built (it was deleted in R11).
                key = kind + "|" + path + (line >= 0 ? ":" + line : "");
            }
            if (key.isBlank() || !seen.add(key)) {
                continue;
            }
            if (made++ >= ROW_CAP) {
                break;
            }
            // A crash row tells this error. The saved row goes with the next save.
            if (dev.mcstatus.watchtower.core.collect.ToldErrors.toldBy(e, object(ops, OpsCacheSchema.CRASHES))) {
                continue;
            }
            String silentKey = key;
            String title = Json.str(e, "title", "");
            if (title.isBlank()) {
                title = RulebookText.say("text.issue.script_default_title", RulebookText.values());
            }
            String pathRef = path;
            if (!path.isBlank() && line >= 0) {
                pathRef = path + ":" + line;
            }
            String summary = path.isBlank() ? title
                    : RulebookText.say("text.issue.script_with_path", RulebookText.values("title", title, "path", pathRef));
            int bar = silentKey.indexOf('|');
            String location = bar >= 0 ? silentKey.substring(bar + 1) : pathRef;
            String severity = Json.str(e, "severity", "").isBlank() ? "warning" : Json.str(e, "severity", "");
            String modId = Json.str(e, "mod_id", "");
            if (kind.equals("known.client-class-skipped")) {
                String who = modId.isBlank() && bar >= 0 ? silentKey.substring(bar + 1) : modId;
                if (!who.isBlank() && !clientCode.contains(who)) {
                    clientCode.add(who);
                }
                continue;
            }
            int groupCount = e.has("count") && e.get("count").isJsonPrimitive() && e.get("count").getAsJsonPrimitive().isNumber()
                    ? e.get("count").getAsInt() : 0;
            String examples = joinExamples(e);
            out.add(new One(SILENT, b -> {
                putText(b, "silent_fail.kind", kind);
                b.put("silent_fail.key", silentKey);
                putText(b, "silent_fail.path", path);
                b.put("silent_fail.summary", summary);
                putText(b, "silent_fail.location", location);
                b.put("silent_fail.severity", severity);
                putText(b, "silent_fail.mod", modId);
                if (groupCount > 0) {
                    b.put("silent_fail.count", (long) groupCount);
                }
                putText(b, "silent_fail.examples", examples);
            }));
        }
        if (!clientCode.isEmpty()) {
            // One row names every mod whose client-only code the server skipped.
            String who = nameList(clientCode);
            out.add(new One(SILENT, b -> {
                b.put("silent_fail.kind", "known.client-class-skipped");
                b.put("silent_fail.mod", who);
                b.put("silent_fail.severity", "info");
                b.put("silent_fail.count", (long) clientCode.size());
            }));
        }
    }

    /** The example ids a grouped row kept, joined with commas. Empty when it kept none. */
    private static String joinExamples(JsonObject e) {
        if (!e.has("examples") || !e.get("examples").isJsonArray()) {
            return "";
        }
        List<String> parts = new java.util.ArrayList<>();
        for (var el : e.getAsJsonArray("examples")) {
            if (el.isJsonPrimitive() && !el.getAsString().isBlank()) {
                parts.add(el.getAsString());
            }
        }
        return String.join(", ", parts);
    }

    /** The line of a silent-fail entry: a number, or a string of digits. -1 when there is none. */
    private static int lineOf(JsonObject e) {
        if (e == null || !e.has("line") || !e.get("line").isJsonPrimitive()) {
            return -1;
        }
        JsonPrimitive p = e.get("line").getAsJsonPrimitive();
        if (p.isNumber()) {
            return p.getAsInt();
        }
        String t = p.getAsString().trim();
        return t.matches("[0-9]{1,9}") ? Integer.parseInt(t) : -1;
    }

    private static void externalKill(JsonObject ops, List<FactProducer> out, String hostSteps) {
        JsonObject ek = object(ops, OpsCacheSchema.EXTERNAL_KILL);
        String subtype = Json.str(ek, OpsCacheSchema.EXTERNAL_KILL_SUBTYPE, "").trim().toLowerCase(Locale.ROOT);
        if (subtype.isBlank()) {
            return;
        }
        String label = Json.str(ek, "display_label", "");
        if (label.isBlank()) {
            if ("oom".equals(subtype)) {
                label = RulebookText.say("text.issue.external_kill_oom", RulebookText.values());
            } else if ("panel_watchdog".equals(subtype)) {
                label = RulebookText.say("text.issue.external_kill_panel", RulebookText.values());
            } else {
                label = RulebookText.say("text.issue.external_kill_other", RulebookText.values("subtype", subtype));
            }
        }
        String summary = label;
        List<String> hints = new ArrayList<>();
        if (ek != null && ek.has("fix_hints") && ek.get("fix_hints").isJsonArray()) {
            for (JsonElement h : ek.getAsJsonArray("fix_hints")) {
                if (h.isJsonPrimitive() && !h.getAsString().isBlank()) {
                    hints.add(h.getAsString());
                }
            }
        }
        String steps = hints.isEmpty()
                ? RulebookText.say("text.issue.external_kill_fix", RulebookText.values())
                : String.join("\n", hints);
        // The host lines for the setup come from the conf of this pass (read at evaluation time). A copy baked into an
        // older verdict ("host_memory_steps") is ignored. A line the verdict's own steps already say is left out.
        List<String> ownSteps = steps.lines().toList();
        List<String> withHost = dev.mcstatus.watchtower.core.panel.HostMemorySteps.appendTo(ownSteps, hostSteps.lines().toList());
        String hostLines = String.join("\n", withHost.subList(ownSteps.size(), withHost.size()));
        out.add(new One(KILL, b -> {
            b.put("external_kill.subtype", subtype);
            b.put("external_kill.host_steps", hostLines);
            b.put("external_kill.summary", summary);
            b.put("external_kill.steps", steps);
            putText(b, "external_kill.killed_at", Json.str(ek, OpsCacheSchema.EXTERNAL_KILL_KILLED_AT, ""));
            putText(b, "external_kill.confidence", Json.str(ek, "confidence", ""));
            Boolean readable = flag(ek, "kernel_log_readable");
            if (readable != null) {
                b.put("external_kill.kernel_log_readable", readable);
            }
            putText(b, "external_kill.likely_cause", Json.str(ek, "likely_cause", ""));
        }));
    }

    // ---- JSON reading

    private static JsonObject object(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonObject()) {
            return null;
        }
        return o.getAsJsonObject(key);
    }

    private static List<JsonObject> objects(JsonObject o, String key) {
        List<JsonObject> out = new ArrayList<>();
        if (o == null || !o.has(key) || !o.get(key).isJsonArray()) {
            return out;
        }
        JsonArray arr = o.getAsJsonArray(key);
        for (JsonElement el : arr) {
            if (el.isJsonObject()) {
                out.add(el.getAsJsonObject());
            }
        }
        return out;
    }

    private static int size(JsonObject o, String key) {
        return o != null && o.has(key) && o.get(key).isJsonArray() ? o.getAsJsonArray(key).size() : 0;
    }

    private static Double number(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = o.getAsJsonPrimitive(key);
        if (!p.isNumber()) {
            return null;
        }
        double d = p.getAsDouble();
        return Double.isFinite(d) ? d : null;
    }

    private static Boolean flag(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonPrimitive() || !o.getAsJsonPrimitive(key).isBoolean()) {
            return null;
        }
        return o.get(key).getAsBoolean();
    }

    private static void putText(Facts.Builder b, String name, String value) {
        if (value != null && !value.isBlank()) {
            b.put(name, value);
        }
    }

    /** A whole value goes in as a long, so a count reads as a count. */
    private static void putNumber(Facts.Builder b, String name, Double value) {
        if (value == null) {
            return;
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            b.put(name, value.longValue());
        } else {
            b.put(name, value);
        }
    }
}
