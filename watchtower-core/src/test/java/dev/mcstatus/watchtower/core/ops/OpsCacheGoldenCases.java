package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.incident.IncidentWriter;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Golden files for every ops-cache save path: the exact text of ops-cache.json and the state file.
 * A change that alters what is written must re-record only the cases it affects, by deleting those
 * files under src/test/resources/ops-golden/, and the reviewer reads the diff of the new files.
 * Do not widen mask() to make a case pass.
 * A hidden time is labelled by where it came from: {@code <TS-SEED>} / {@code <EPOCH-SEED>} is exactly a
 * value seed() rendered (carried forward from the starting file), {@code <TS-IN>} / {@code <EPOCH-IN>} is
 * exactly a value the case passed in via isoAgo() / epochAgo(), and plain {@code <TS>} / {@code <EPOCH>}
 * is anything else (normally the writer's own clock).
 */
abstract class OpsCacheGoldenCases {

    private static final String ABSENT = "<ABSENT>";
    private static final Pattern EPOCH_TOKEN = Pattern.compile("@EPOCH-(\\d+)@");
    private static final Pattern ISO_TOKEN = Pattern.compile("@ISO-(\\d+)@");
    private static final Pattern NARRATIVE_LINE = Pattern.compile("(?m)^\\s*\"narrative\":.*$");
    private static final Pattern ISO_VALUE =
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2})?(\\.\\d+)?(Z|[+-]\\d{2}:\\d{2})");
    private static final Pattern EPOCH_VALUE = Pattern.compile("(\"[a-z_]*_epoch\":\\s*)(-?\\d+)");

    @TempDir
    Path temp;
    Path ops;
    Path state;

    /** Exact values seed() rendered from @ISO-n@ / @EPOCH-n@ tokens. */
    final Set<String> seedIso = new HashSet<>();
    final Set<Long> seedEpoch = new HashSet<>();
    /** Exact values the case passed in through isoAgo() / epochAgo(). */
    final Set<String> inputIso = new HashSet<>();
    final Set<Long> inputEpoch = new HashSet<>();

    /** The store this case saves through; a null state path gives a store with no counter. */
    protected abstract OpsStore store(Path statePath) throws IOException;

    protected abstract void seedOps(String renderedOpsText) throws IOException;

    /** Masked ops text, or {@code <ABSENT>}. */
    protected abstract String actualOpsText() throws IOException;

    /** Puts the rendered seed state where this run's store reads it. */
    protected void seedState(String renderedStateText) throws IOException {
        Files.writeString(state, renderedStateText, StandardCharsets.UTF_8);
    }

    /** Masked state text, or {@code <ABSENT>}. */
    protected String actualStateText() throws IOException {
        return actualText(state);
    }

    @BeforeEach
    void paths() {
        ops = temp.resolve(WatchtowerFiles.OPS_CACHE_FILENAME);
        state = temp.resolve(WatchtowerFiles.STATE_FILENAME);
    }

    /**
     * Timestamps and *_epoch numbers only, labelled by origin (see the class comment). Nothing else is
     * masked, except two values that IncidentStoryBuilder derives from the clock: the story id
     * ("story-" + event time) and the HH:mm clock labels inside "narrative" lines.
     */
    String mask(String text) {
        String normalized = text.replace("\r\n", "\n");
        Matcher iso = ISO_VALUE.matcher(normalized);
        StringBuilder isoOut = new StringBuilder();
        while (iso.find()) {
            String found = iso.group();
            String label = seedIso.contains(found) ? "<TS-SEED>" : inputIso.contains(found) ? "<TS-IN>" : "<TS>";
            iso.appendReplacement(isoOut, Matcher.quoteReplacement(label));
        }
        iso.appendTail(isoOut);
        Matcher epoch = EPOCH_VALUE.matcher(isoOut.toString());
        StringBuilder epochOut = new StringBuilder();
        while (epoch.find()) {
            long found = Long.parseLong(epoch.group(2));
            String label = seedEpoch.contains(found) ? "<EPOCH-SEED>" : inputEpoch.contains(found) ? "<EPOCH-IN>" : "<EPOCH>";
            epoch.appendReplacement(epochOut, Matcher.quoteReplacement(epoch.group(1) + label));
        }
        epoch.appendTail(epochOut);
        String masked = epochOut.toString()
                .replaceAll("(\"id\":\\s*\"story-)[^\"]*\"", "$1<TS>\"");
        Matcher narrative = NARRATIVE_LINE.matcher(masked);
        StringBuilder sb = new StringBuilder();
        while (narrative.find()) {
            String line = narrative.group().replaceAll("\\b\\d{2}:\\d{2}\\b", "<HH:MM>");
            narrative.appendReplacement(sb, Matcher.quoteReplacement(line));
        }
        narrative.appendTail(sb);
        return sb.toString();
    }

    /** An ISO-8601 instant "seconds" ago, remembered as a case input. */
    String isoAgo(long seconds) {
        String value = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(seconds).toString();
        inputIso.add(value);
        return value;
    }

    /** An epoch-seconds number "seconds" ago, remembered as a case input. */
    long epochAgo(long seconds) {
        long value = Instant.now().getEpochSecond() - seconds;
        inputEpoch.add(value);
        return value;
    }

    // ---------------------------------------------------------------- harness

    private static Path goldenDir() {
        Path dir = Path.of("src/test/resources/ops-golden");
        if (!Files.isDirectory(dir)) {
            dir = Path.of("watchtower-core").resolve(dir);
        }
        return dir;
    }

    String render(String template) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Matcher epoch = EPOCH_TOKEN.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (epoch.find()) {
            long value = now.getEpochSecond() - Long.parseLong(epoch.group(1));
            seedEpoch.add(value);
            epoch.appendReplacement(sb, Long.toString(value));
        }
        epoch.appendTail(sb);
        Matcher iso = ISO_TOKEN.matcher(sb.toString());
        StringBuilder out = new StringBuilder();
        while (iso.find()) {
            Instant value = now.minusSeconds(Long.parseLong(iso.group(1)));
            seedIso.add(value.toString());
            iso.appendReplacement(out, value.toString());
        }
        iso.appendTail(out);
        return out.toString();
    }

    /** Renders both seed templates into temp. @EPOCH-n@ = now minus n seconds; @ISO-n@ = the same instant as ISO-8601. */
    void seed() throws IOException {
        Path dir = goldenDir();
        String opsText = Files.readString(dir.resolve("_seed.ops.json.tmpl"), StandardCharsets.UTF_8);
        String stateText = Files.readString(dir.resolve("_seed.state.json.tmpl"), StandardCharsets.UTF_8);
        seedOps(render(opsText));
        seedState(render(stateText));
    }

    /**
     * The standard seed plus one KubeJS silent-fail entry, so a rules run raises an issue.script.* row. It is added here and
     * not in the seed template, which every seeded golden shares. R11 M5.
     */
    void seedWithKubejsSilentFail() throws IOException {
        Path dir = goldenDir();
        String opsText = Files.readString(dir.resolve("_seed.ops.json.tmpl"), StandardCharsets.UTF_8);
        String stateText = Files.readString(dir.resolve("_seed.state.json.tmpl"), StandardCharsets.UTF_8);
        JsonObject root = com.google.gson.JsonParser.parseString(render(opsText)).getAsJsonObject();
        JsonObject row = new JsonObject();
        row.addProperty("kind", "kubejs");
        row.addProperty("severity", "warning");
        row.addProperty("title", "KubeJS script error");
        row.addProperty("time", isoAgo(1800));
        row.addProperty("path", "kubejs/server_scripts/machines.js");
        row.addProperty("line", 42);
        row.addProperty("sample_line", "Error in 'ServerEvents.recipes': machines is not defined");
        row.addProperty("key", "kubejs|kubejs/server_scripts/machines.js:42");
        row.addProperty("first_seen", isoAgo(7200));
        row.addProperty("first_seen_epoch", epochAgo(7200));
        row.addProperty("last_seen", isoAgo(1800));
        row.addProperty("last_seen_epoch", epochAgo(1800));
        root.getAsJsonObject("silent_fails").getAsJsonArray("entries").add(row);
        seedOps(root.toString());
        seedState(render(stateText));
    }

    String actualText(Path file) throws IOException {
        return Files.isRegularFile(file) ? mask(Files.readString(file, StandardCharsets.UTF_8)) : ABSENT;
    }

    /**
     * Compares masked ops and state text with ops-golden/<caseName>.ops.json and .state.json.
     * A file that does not exist is compared as the literal text "<ABSENT>".
     * A missing golden file is written and the test fails with "recorded <name>; run again".
     */
    void check(String caseName) throws IOException {
        Path dir = goldenDir();
        List<String> recorded = new ArrayList<>();
        String[][] pairs = {
                {caseName + ".ops.json", actualOpsText()},
                {caseName + ".state.json", actualStateText()}
        };
        for (String[] pair : pairs) {
            Path golden = dir.resolve(pair[0]);
            if (!Files.isRegularFile(golden)) {
                Files.writeString(golden, pair[1], StandardCharsets.UTF_8);
                recorded.add(pair[0]);
            }
        }
        if (!recorded.isEmpty()) {
            fail("recorded " + String.join(", ", recorded) + "; run again");
        }
        for (String[] pair : pairs) {
            String expected = Files.readString(dir.resolve(pair[0]), StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertEquals(expected, pair[1], "golden mismatch: " + pair[0]);
        }
    }

    // ---------------------------------------------------------------- invented inputs

    private JsonArray twoMods() {
        JsonArray mods = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("id", "examplecore");
        a.addProperty("version", "1.4.2");
        a.addProperty("display_name", "Example Core");
        a.addProperty("jar_file", "examplecore-1.4.2.jar");
        JsonArray nested = new JsonArray();
        JsonObject n = new JsonObject();
        n.addProperty("id", "samplenested");
        n.addProperty("version", "?");
        n.addProperty("nested_path", "META-INF/jarjar/samplenested-2.0.0.jar");
        nested.add(n);
        a.add("jar_in_jar", nested);
        mods.add(a);
        JsonObject b = new JsonObject();
        b.addProperty("id", "samplelib");
        b.addProperty("version", "0.9.1");
        b.addProperty("display_name", "Sample Lib");
        b.addProperty("jar_file", "samplelib-0.9.1.jar");
        b.addProperty("nested", true);
        b.addProperty("parent_jar", "examplecore-1.4.2.jar");
        mods.add(b);
        return mods;
    }

    private JsonObject playerDirectory() {
        JsonObject o = new JsonObject();
        o.addProperty("scanned_at", isoAgo(301));
        o.addProperty("world_name", "world");
        JsonArray players = new JsonArray();
        JsonObject p = new JsonObject();
        p.addProperty("name", "sam_example");
        p.addProperty("online", true);
        players.add(p);
        o.add("players", players);
        o.addProperty("online_count", 1);
        o.addProperty("known_count", 1);
        return o;
    }

    private IssuesLiveRecord openRecord() {
        return IssuesLiveRecord.builder()
                .id("MOD_ERRORS")
                .key("MOD_ERRORS")
                .severity("warning")
                .status(IssuesLiveSchema.STATUS_OPEN)
                .firstSeen(isoAgo(311))
                .lastSeen(isoAgo(312))
                .lastEvidenceAt(isoAgo(313))
                .evidenceFingerprint("mod_errors:2")
                .source(IssuesLiveSchema.SOURCE_OPS)
                .message("Two mods logged errors.")
                .addEvidenceRef("ops:mod_issues")
                .addFixStep("Open the Mods tab and read the newest error.")
                .enrichedAt(isoAgo(314))
                .build();
    }

    private JsonObject modsInventoryBlock() {
        JsonObject changed = new JsonObject();
        changed.addProperty("jar", "samplelib-0.9.2.jar");
        changed.addProperty("mod_id", "samplelib");
        changed.addProperty("display_name", "Sample Lib");
        changed.addProperty("version", "0.9.2");
        changed.addProperty("mtime", 1_780_000_000L);
        changed.addProperty("size", 1024000L);
        changed.addProperty("change", "changed");
        changed.addProperty("prev_version", "0.9.1");
        JsonArray changedArr = new JsonArray();
        changedArr.add(changed);
        JsonObject diff = new JsonObject();
        diff.add("added", new JsonArray());
        diff.add("removed", new JsonArray());
        diff.add("changed", changedArr);
        diff.add("drift", new JsonArray());
        diff.addProperty("added_count", 0);
        diff.addProperty("removed_count", 0);
        diff.addProperty("changed_count", 1);
        diff.addProperty("drift_count", 0);
        diff.addProperty("has_changes", true);
        JsonObject block = new JsonObject();
        block.addProperty("scanned_at", isoAgo(321));
        block.add("diff", diff);
        block.addProperty("tldr", "1 updated since last report");
        block.addProperty("jar_count", 2);
        return block;
    }

    private JsonObject modsDeepBlock() {
        JsonObject classIndex = new JsonObject();
        classIndex.addProperty("status", "ready");
        classIndex.addProperty("jar_count", 3);
        classIndex.addProperty("entry_count", 8192);
        JsonObject block = new JsonObject();
        block.addProperty("updated_at", isoAgo(331));
        block.addProperty("trigger", "manual");
        block.add("class_index", classIndex);
        block.add("corrupt_jars", new JsonArray());
        block.addProperty("status", "ok");
        return block;
    }

    private JsonObject modsLightBlock() {
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "samplelib");
        mod.addProperty("version", "0.9.2");
        mod.addProperty("display_name", "Sample Lib");
        mod.addProperty("jar_file", "samplelib-0.9.2.jar");
        mod.addProperty("dependents_count", 2);
        JsonArray mods = new JsonArray();
        mods.add(mod);
        JsonObject block = new JsonObject();
        block.addProperty("updated_at", isoAgo(341));
        block.addProperty("trigger", "jar_change");
        block.add("mods", mods);
        return block;
    }

    private JsonObject modrinthSnapshot() {
        JsonObject update = new JsonObject();
        update.addProperty("mod_id", "samplelib");
        update.addProperty("current_version", "0.9.2");
        update.addProperty("latest_version", "1.0.0");
        JsonArray updates = new JsonArray();
        updates.add(update);
        JsonObject mod = new JsonObject();
        mod.addProperty("mod_id", "samplelib");
        mod.addProperty("matched", true);
        JsonArray mods = new JsonArray();
        mods.add(mod);
        JsonObject clientOnly = new JsonObject();
        clientOnly.addProperty("count", 1);
        JsonArray names = new JsonArray();
        names.add("examplemap");
        clientOnly.add("mods", names);
        JsonObject snapshot = new JsonObject();
        snapshot.add("modrinth_updates", updates);
        snapshot.add("mods", mods);
        snapshot.add("client_only_mods_summary", clientOnly);
        snapshot.addProperty("not_copied", "this member is not part of the block");
        return snapshot;
    }

    private JsonObject diskJumpBlock() {
        JsonObject b = new JsonObject();
        b.addProperty("active", true);
        b.addProperty("disk_use_pct", 88);
        b.addProperty("baseline_disk_use_pct", 70);
        b.addProperty("delta_pct", 18);
        b.addProperty("scanned_at", isoAgo(351));
        return b;
    }

    private JsonObject diskProjectionBlock() {
        JsonObject b = new JsonObject();
        b.addProperty("lookback_hours", 24);
        b.addProperty("disk_free_gb", 40.25);
        b.addProperty("disk_use_pct", 88);
        b.addProperty("sample_minutes", 1200);
        b.addProperty("verdict", "filling");
        b.addProperty("confidence", "high");
        b.addProperty("message", "At this rate the disk fills in about 6 days.");
        b.addProperty("scanned_at", isoAgo(361));
        return b;
    }

    private JsonObject classifier(String kind, String dimension, String label) {
        JsonObject c = new JsonObject();
        c.addProperty("kind", kind);
        c.addProperty("dimension", dimension);
        c.addProperty("severity", "warning");
        c.addProperty("label", label);
        return c;
    }

    /** One classifier that matches the seed (entity_cluster / overworld), one that does not, no streaks, one JSON null. */
    private JsonObject worldPressureBlock() {
        JsonObject dim = new JsonObject();
        dim.addProperty("id", "minecraft:overworld");
        dim.addProperty("entities", 420);
        dim.addProperty("loaded_chunks", 950);
        dim.addProperty("label", "Overworld");
        JsonArray dims = new JsonArray();
        dims.add(dim);
        JsonArray classifiers = new JsonArray();
        classifiers.add(classifier("entity_cluster", "minecraft:overworld", "Entities are clustered"));
        classifiers.add(classifier("chunk_growth", "minecraft:the_nether", "Chunk count is growing"));
        JsonObject meters = new JsonObject();
        meters.addProperty("write_await_ms", 1.5);
        meters.add("pregen_label", JsonNull.INSTANCE);
        JsonObject block = new JsonObject();
        block.addProperty("census_at", isoAgo(371));
        block.addProperty("learning", false);
        block.add("dimensions", dims);
        block.add("classifiers", classifiers);
        block.add("meters", meters);
        block.add("correlation_note", JsonNull.INSTANCE);
        return block;
    }

    private JsonObject softHangPeek() {
        JsonObject peek = new JsonObject();
        peek.addProperty(OpsCacheSchema.SOFT_HANG_ACTIVE, true);
        peek.addProperty(OpsCacheSchema.SOFT_HANG_PHASE, "ticking");
        peek.addProperty(OpsCacheSchema.SOFT_HANG_STALL_SECONDS, 75);
        peek.addProperty(OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE, "entity_tick");
        peek.addProperty(OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE_SUMMARY, "Looks stuck while ticking entities");
        peek.addProperty(OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE_CONFIDENCE, "medium");
        peek.addProperty(OpsCacheSchema.SOFT_HANG_SUSPECT_MOD, "examplecore");
        return peek;
    }

    private JsonObject digestEntry() {
        JsonObject crashes = new JsonObject();
        crashes.addProperty("count", 2);
        JsonObject entry = new JsonObject();
        entry.addProperty("id", "digest-new");
        entry.addProperty("generated_at", isoAgo(381));
        entry.addProperty("trigger", "manual");
        entry.addProperty("window_days", 7);
        entry.addProperty("grade", "degraded");
        entry.add("crashes", crashes);
        entry.addProperty("summary", "This week: grade Degraded, 2 crashes.");
        return entry;
    }

    private JsonObject lastBackupWithAgeDaysOnly() {
        JsonObject lb = new JsonObject();
        lb.addProperty("status", "ok");
        lb.addProperty("age_days", 0.5);
        lb.addProperty("path", "backups/world-c.zip");
        return lb;
    }

    private JsonArray inventoryOfTwo() {
        JsonObject a = new JsonObject();
        a.addProperty("path", "backups/world-a.zip");
        a.addProperty("size_gb", 1.25);
        a.addProperty("mtime", 1_780_000_000L);
        JsonObject b = new JsonObject();
        b.addProperty("path", "backups/world-b.zip");
        b.addProperty("size_gb", 2.5);
        b.addProperty("mtime", 1_780_003_600L);
        JsonArray inv = new JsonArray();
        inv.add(a);
        inv.add(b);
        return inv;
    }

    private JsonObject inventorySummaryObject() {
        JsonObject s = new JsonObject();
        s.addProperty("file_count", 2);
        s.addProperty("total_gb", 3.8);
        return s;
    }

    private JsonObject verifyObject() {
        JsonObject v = new JsonObject();
        v.addProperty("status", "ok");
        v.addProperty("checked_at", isoAgo(391));
        v.addProperty("entries", 240);
        return v;
    }

    private JsonObject backupExternalBlock() {
        JsonObject b = new JsonObject();
        b.addProperty("configured", true);
        b.addProperty("via", "file");
        b.addProperty("marker_path", "backup-heartbeat.json");
        b.addProperty("received_at", isoAgo(401));
        b.addProperty("status", "ok");
        b.addProperty("stale", false);
        return b;
    }

    // ---------------------------------------------------------------- invented inputs: scan, ledger, reconcile

    private Path missingRollupsPath() {
        return temp.resolve("no-rollups.json");
    }

    private JsonObject activityEvent(String time, String type, String detail) {
        JsonObject ev = new JsonObject();
        ev.addProperty("time", time);
        ev.addProperty("type", type);
        ev.addProperty("detail", detail);
        ev.addProperty("source", "scan");
        return ev;
    }

    private List<JsonObject> twoActivityEvents() {
        return List.of(
                activityEvent(isoAgo(411), "world_save", "World saved"),
                activityEvent(isoAgo(421), "player_join", "sam_example joined"));
    }

    /** crash-a.txt matches a seed row (blank label, weak "unknown" kind, most other keys blank); crash-c.txt is new. */
    private CrashMtimeScanner.ScanResult crashScan() {
        JsonArray hints = new JsonArray();
        hints.add("Update samplelib to the newest build.");
        // Blank for every carry-forward key except exception and confidence, where the incoming value wins.
        CrashMtimeScanner.CrashEntry matching = new CrashMtimeScanner.CrashEntry(
                "crash-a.txt", 1_780_002_000L, 5200L, "", true,
                "unknown", null, null, "java.lang.IllegalStateException: example failure",
                null, null, "low", null, null, null);
        CrashMtimeScanner.CrashEntry fresh = new CrashMtimeScanner.CrashEntry(
                "crash-c.txt", 1_780_003_000L, 6144L, "Example crash in samplelib", true,
                "mod_exception", "samplelib", null, "java.lang.NullPointerException: sample",
                "A mod hit an unexpected null value.", "samplelib", "medium", hints, Boolean.FALSE,
                "crash-c.txt|1780003000|6144");
        Map<String, Long> index = new LinkedHashMap<>();
        index.put("crash-a.txt", 1_780_002_000L);
        index.put("crash-c.txt", 1_780_003_000L);
        Map<String, String> fingerprints = new LinkedHashMap<>();
        fingerprints.put("crash-c.txt", "crash-c.txt|1780003000|6144");
        return new CrashMtimeScanner.ScanResult(
                Instant.now(), 2, 2, List.of(matching, fresh), index, fingerprints);
    }

    private JsonObject modErrorRow(String modId, String category, int total, String sample) {
        JsonObject row = new JsonObject();
        row.addProperty("mod_id", modId);
        row.addProperty("top_category", category);
        row.addProperty("total", total);
        JsonObject by = new JsonObject();
        by.addProperty(category, total);
        row.add("by_category", by);
        row.addProperty("sample_line", sample);
        return row;
    }

    /** examplecore|logger_error matches the seed; oldmod|logger_error matches a seed row that is past retention; newmod is new. */
    private JsonArray incomingModErrors() {
        JsonArray rows = new JsonArray();
        rows.add(modErrorRow("examplecore", "logger_error", 2,
                "[Server thread/ERROR] [examplecore/]: Failed to load recipe example:gadget"));
        rows.add(modErrorRow("newmod", "recipe_missing_item", 1,
                "[Server thread/ERROR] [newmod/]: Missing item example:sprocket in recipe"));
        rows.add(modErrorRow("oldmod", "logger_error", 1,
                "[Server thread/ERROR] [oldmod/]: Failed to read old data file again"));
        return rows;
    }

    private JsonObject silentFailRow(String path, int line, String time) {
        JsonObject row = new JsonObject();
        row.addProperty("kind", "script_error");
        row.addProperty("severity", "warning");
        row.addProperty("title", "Script failed quietly");
        row.addProperty("time", time);
        row.addProperty("path", path);
        row.addProperty("line", line);
        row.addProperty("sample_line", "Error in 'ServerEvents.recipes': " + path + " line " + line);
        return row;
    }

    /** example.js:12 matches the seed; old.js:3 matches a seed row that is past retention; new.js:7 is new. */
    private List<JsonObject> incomingSilentFails() {
        return List.of(
                silentFailRow("kubejs/server_scripts/example.js", 12, isoAgo(441)),
                silentFailRow("kubejs/server_scripts/old.js", 3, isoAgo(451)),
                silentFailRow("kubejs/server_scripts/new.js", 7, isoAgo(461)));
    }

    private JsonObject joinRejection(String kind, String player, String time, String reason, String... modIds) {
        JsonObject row = new JsonObject();
        row.addProperty("kind", kind);
        row.addProperty("platform", "java");
        row.addProperty("player", player);
        row.addProperty("time", time);
        row.addProperty("confidence", "high");
        row.addProperty("reason", reason);
        row.addProperty("sample_line", player + " lost connection: " + reason);
        JsonArray ids = new JsonArray();
        for (String id : modIds) {
            ids.add(id);
        }
        row.add("mod_ids", ids);
        return row;
    }

    /** First row has the key of the seed join_clinic entry; second is new. */
    private List<JsonObject> incomingJoinRejections() {
        return List.of(
                joinRejection("mod_mismatch", "alex_example", isoAgo(471),
                        "Client is missing mod examplecore", "examplecore"),
                joinRejection("missing_mod", "sam_example", isoAgo(481),
                        "Client is missing mods examplecore and unknownmod", "examplecore", "unknownmod"));
    }

    private OpsLogTailScanner.ScanResult logScanWithNewData() {
        JsonObject kube = new JsonObject();
        kube.addProperty("sample_line", "Error in 'ServerEvents.recipes': widget is not defined");
        JsonObject job = new JsonObject();
        job.addProperty("type", "backup_job");
        job.addProperty("detail", "Backup of world started");
        return new OpsLogTailScanner.ScanResult(
                Instant.now(), 1,
                List.of(activityEvent(isoAgo(431), "mod_jar_updated", "samplelib-0.9.2.jar")),
                incomingModErrors(), List.of(kube), incomingSilentFails(), incomingJoinRejections(),
                List.of(job), new JsonObject(), new JsonObject(), true);
    }

    private OpsLogTailScanner.ScanResult logScanQuiet() {
        return new OpsLogTailScanner.ScanResult(
                Instant.now(), 0, List.of(), new JsonArray(), List.of(), List.of(), List.of(),
                List.of(), new JsonObject(), new JsonObject(), false);
    }

    private JsonObject pregenHint() {
        JsonObject hint = new JsonObject();
        hint.addProperty("chunky_active", true);
        hint.addProperty("chunky_detail", "Chunky pregen at 40 percent");
        hint.addProperty("dh_active", false);
        return hint;
    }

    private JsonObject logStaleBlock() {
        JsonObject b = new JsonObject();
        b.addProperty("checked_at", isoAgo(491));
        b.addProperty("active", true);
        b.addProperty("gap_minutes", 7);
        b.addProperty("last_mtime", isoAgo(501));
        return b;
    }

    private JsonObject lagIssueEntry(String incidentId, boolean withSparkPath) {
        JsonObject e = new JsonObject();
        e.addProperty("id", "LAG-" + incidentId);
        e.addProperty("incident_id", incidentId);
        e.addProperty("severity", "warning");
        e.addProperty("time", isoAgo(511));
        e.addProperty("title", "Lag spike - MSPT 95ms - TPS 10.4");
        e.addProperty("narrative", "The server fell behind while players loaded new chunks.");
        JsonArray hints = new JsonArray();
        hints.add("Check chunk loading near spawn.");
        e.add("hints", hints);
        e.add("findings", new JsonArray());
        JsonObject metrics = new JsonObject();
        metrics.addProperty("tps", 10.4);
        metrics.addProperty("mspt", 95.0);
        metrics.addProperty("players_online", 3);
        e.add("metrics", metrics);
        e.add("players", new JsonArray());
        e.addProperty("resolved", false);
        if (withSparkPath) {
            e.addProperty("spark_profile_path", "spark/example-profile.sparkprofile");
        }
        return e;
    }

    private JsonObject lagIncidentEvent(String incidentId) {
        JsonObject ev = new JsonObject();
        ev.addProperty("time", isoAgo(521));
        ev.addProperty("type", "lag_incident");
        ev.addProperty("detail", "Lag spike captured");
        ev.addProperty("incident_id", incidentId);
        ev.addProperty("source", "scan");
        return ev;
    }

    private JsonObject incidentMarker(String incidentId) {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", incidentId);
        return incident;
    }

    private JsonObject episode(String endedAt, String narrative) {
        JsonObject ep = new JsonObject();
        ep.addProperty("ended_at", endedAt);
        if (narrative != null) {
            ep.addProperty("narrative", narrative);
        }
        return ep;
    }

    /** One episode ended 60 s ago, one 560 s ago with no narrative (both kept), one 640 s ago (past the 600 s window, skipped). */
    private JsonArray recentEpisodes() {
        JsonArray episodes = new JsonArray();
        episodes.add(episode(isoAgo(60), "Lag stayed after the last player left"));
        episodes.add(episode(isoAgo(560), null));
        episodes.add(episode(isoAgo(640), "Too old to record"));
        return episodes;
    }

    private JsonArray oldEpisodes() {
        JsonArray episodes = new JsonArray();
        episodes.add(episode(isoAgo(7300), "Lag two hours ago"));
        return episodes;
    }

    private JsonObject crashSummary(String file, String time, String label, String kind) {
        JsonObject s = new JsonObject();
        s.addProperty("file", file);
        s.addProperty("time", time);
        s.addProperty("summary", "Example summary for " + file);
        s.addProperty("display_label", label);
        s.addProperty("failure_kind", kind);
        return s;
    }

    private CrashMtimeScanner.ScanResult crashScanWithoutFingerprints(boolean useNull) {
        CrashMtimeScanner.ScanResult full = crashScan();
        if (useNull) {
            return new CrashMtimeScanner.ScanResult(
                    full.scannedAt(), full.newCount(), full.unreviewed(), full.entries(), full.updatedIndex(), null);
        }
        return new CrashMtimeScanner.ScanResult(
                full.scannedAt(), full.newCount(), full.unreviewed(), full.entries(), full.updatedIndex());
    }

    /** performance-rollups.json shape: four rows inside 24 h (two low-TPS), two older rows inside 7 d (one low-TPS). */
    private Path rollupsFile() throws IOException {
        long[] agos = {3700, 3800, 3900, 4100, 100_000, 150_000};
        double[] p95 = {38.0, 41.0, 52.5, 44.0, 99.0, 97.0};
        boolean[] low = {true, false, true, false, true, false};
        double[] jitter = {9.5, 14.25, 7.0, 3.0, 40.0, 5.0};
        JsonArray rows = new JsonArray();
        for (int i = 0; i < agos.length; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", isoAgo(agos[i]));
            row.addProperty("mspt_p95", p95[i]);
            row.addProperty("low_tps_flag", low[i]);
            row.addProperty("mspt_jitter_max", jitter[i]);
            rows.add(row);
        }
        JsonObject root = new JsonObject();
        root.addProperty("retention_days", 90);
        root.add("rows", rows);
        Path file = temp.resolve("performance-rollups.json");
        Files.writeString(file, root.toString(), StandardCharsets.UTF_8);
        return file;
    }

    /**
     * An ISO instant in a fixed +05:30 offset, deliberately not registered as an input: the writer re-formats
     * incident times in the system zone, so a Z-form input would be labelled differently on a UTC machine.
     */
    private static String offsetAgo(long seconds) {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(seconds)
                .atOffset(ZoneOffset.ofHoursMinutes(5, 30)).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private JsonObject incidentFile(String id, String pinnedAt) {
        JsonObject incident = new JsonObject();
        incident.addProperty("id", id);
        incident.addProperty("pinned_at", pinnedAt);
        incident.addProperty("severity", "warning");
        incident.addProperty("tps", 12.5);
        incident.addProperty("mspt", 80.0);
        incident.addProperty("players_online", 3);
        JsonArray players = new JsonArray();
        JsonObject p = new JsonObject();
        p.addProperty("name", "sam_example");
        players.add(p);
        incident.add("players", players);
        return incident;
    }

    /** inc-rec-new is inside the 72 h lookback, inc-seed-b is inside it and matches a seed entry, inc-rec-old is past it. */
    private void writeIncidents(Path serverDir) throws IOException {
        Path dir = WatchtowerFiles.incidentsDir(serverDir);
        IncidentWriter.write(dir, incidentFile("inc-rec-new", offsetAgo(551)), 50);
        IncidentWriter.write(dir, incidentFile("inc-seed-b", offsetAgo(561)), 50);
        IncidentWriter.write(dir, incidentFile("inc-rec-old", offsetAgo(290_000)), 50);
    }

    /** Only meta.server_dir and one crash summary: no events, no optional.mod_log_errors, no issues. */
    private JsonObject minimalReconcileFacts(Path serverDir) {
        JsonObject facts = new JsonObject();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", serverDir.toString());
        facts.add("meta", meta);
        JsonArray summaries = new JsonArray();
        summaries.add(crashSummary("crash-a.txt", "2026-09-01T10:00:00Z", "Example crash in examplecore", "mod_exception"));
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", summaries);
        facts.add("optional", optional);
        return facts;
    }

    /** The crash summary times are fixed literals on purpose: the writer turns them into the unmasked number mtime. */
    private JsonObject reconcileFacts(Path serverDir) {
        JsonObject facts = new JsonObject();
        if (serverDir != null) {
            JsonObject meta = new JsonObject();
            meta.addProperty("server_dir", serverDir.toString());
            facts.add("meta", meta);
        }

        JsonArray summaries = new JsonArray();
        JsonObject a = crashSummary("crash-reports/crash-a.txt", "2026-09-01T10:00:00Z",
                "Example crash in examplecore", "mod_exception");
        a.addProperty("exception", "java.lang.IllegalStateException: example failure");
        a.addProperty("primary_mod_id", "examplecore");
        a.addProperty("plain_english", "A mod stopped the server while loading.");
        a.addProperty("acknowledged", false);
        JsonObject pre = new JsonObject();
        pre.addProperty("tps", 19.5);
        pre.addProperty("players_online", 2);
        a.add("pre_crash", pre);
        summaries.add(a);
        JsonObject b = crashSummary("crash-b.txt", "2026-08-30T08:30:00Z",
                "Out of memory while loading", "out_of_memory");
        b.addProperty("historical", true);
        b.addProperty("mod_file", "examplecore-1.4.2.jar");
        b.addProperty("category", "memory");
        b.addProperty("suspect_mod_id", "samplelib");
        b.addProperty("stall_mod_id", "examplecore");
        summaries.add(b);

        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", summaries);
        JsonArray modErrors = new JsonArray();
        modErrors.add(modErrorRow("examplecore", "logger_error", 4,
                "[Server thread/ERROR] [examplecore/]: Failed to load recipe example:gizmo"));
        modErrors.add(modErrorRow("reportmod", "recipe_missing_item", 2,
                "[Server thread/ERROR] [reportmod/]: Missing item example:bolt in recipe"));
        optional.add("mod_log_errors", modErrors);
        facts.add("optional", optional);

        JsonArray events = new JsonArray();
        events.add(activityEvent(isoAgo(531), "server_start", "Server started"));
        events.add(activityEvent(isoAgo(541), "clean_stop", "Server stopped cleanly"));
        facts.add("events", events);

        JsonArray issues = new JsonArray();
        JsonObject matching = new JsonObject();
        matching.addProperty("id", "BACKUP_STALE");
        matching.addProperty("severity", "warning");
        matching.addProperty("message", "The last backup is more than a day old.");
        JsonArray matchingSteps = new JsonArray();
        matchingSteps.add("Check that the backup job is still running.");
        matchingSteps.add("Run a manual backup before the next restart.");
        matching.add("fix_steps", matchingSteps);
        issues.add(matching);
        JsonObject added = new JsonObject();
        added.addProperty("id", "MOD_ERRORS");
        added.addProperty("severity", "warning");
        added.addProperty("message", "Two mods logged errors.");
        JsonArray addedSteps = new JsonArray();
        addedSteps.add("Open the Mods tab and read the newest error.");
        added.add("fix_steps", addedSteps);
        issues.add(added);
        facts.add("issues", issues);
        return facts;
    }

    // ---------------------------------------------------------------- cases

    @Test void runningMods_fresh() throws Exception {
        OpsCacheWriter.applyRunningMods(store(state), twoMods());
        check("runningMods_fresh");
    }

    @Test void runningMods_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyRunningMods(store(state), twoMods());
        check("runningMods_seeded");
    }

    @Test void runningMods_noState_fresh() throws Exception {
        OpsCacheWriter.applyRunningMods(store(null), twoMods());
        check("runningMods_noState_fresh");
    }

    @Test void runningMods_noState_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyRunningMods(store(null), twoMods());
        check("runningMods_noState_seeded");
    }

    @Test void mutate_fresh() throws Exception {
        OpsCacheWriter.mutate(store(null), c -> c.add("player_directory", playerDirectory()));
        check("mutate_fresh");
    }

    @Test void mutate_seeded() throws Exception {
        seed();
        OpsCacheWriter.mutate(store(null), c -> c.add("player_directory", playerDirectory()));
        check("mutate_seeded");
    }

    @Test void issuesLive_fresh() throws Exception {
        OpsCacheWriter.applyIssuesLive(store(state), List.of(openRecord()));
        check("issuesLive_fresh");
    }

    @Test void issuesLive_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyIssuesLive(store(state), List.of(openRecord()));
        check("issuesLive_seeded");
    }

    @Test void refreshIssuesLive_fresh() throws Exception {
        OpsCacheWriter.refreshIssuesLive(store(state), true, 14.0, DetectorSettings.allOn(), 24.0,
                IssueSuppressionStore.load(state, "", ""));
        check("refreshIssuesLive_fresh");
    }

    @Test void refreshIssuesLive_seeded() throws Exception {
        seed();
        OpsCacheWriter.refreshIssuesLive(store(state), true, 14.0, DetectorSettings.allOn(), 24.0,
                IssueSuppressionStore.load(state, "", ""));
        check("refreshIssuesLive_seeded");
    }

    /** The same seed with the built-in rules on, so the rows the rules raise are pinned too. */
    @Test void refreshIssuesLive_seededRules() throws Exception {
        seedWithKubejsSilentFail();
        OpsCacheWriter.refreshIssuesLive(store(state), true, 14.0, DetectorSettings.allOn(), 24.0,
                IssueSuppressionStore.load(state, "", ""), dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin());
        check("refreshIssuesLive_seededRules");
    }

    @Test void modsInventory_fresh() throws Exception {
        OpsCacheWriter.applyModsInventory(store(state), modsInventoryBlock());
        check("modsInventory_fresh");
    }

    @Test void modsInventory_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyModsInventory(store(state), modsInventoryBlock());
        check("modsInventory_seeded");
    }

    @Test void modsDeep_fresh() throws Exception {
        OpsCacheWriter.applyModsDeep(store(null), modsDeepBlock());
        check("modsDeep_fresh");
    }

    @Test void modsDeep_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyModsDeep(store(null), modsDeepBlock());
        check("modsDeep_seeded");
    }

    @Test void modsLight_fresh() throws Exception {
        OpsCacheWriter.applyModsLight(store(null), modsLightBlock());
        check("modsLight_fresh");
    }

    @Test void modsLight_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyModsLight(store(null), modsLightBlock());
        check("modsLight_seeded");
    }

    @Test void modrinthScan_fresh() throws Exception {
        OpsCacheWriter.applyModrinthScan(store(null), modrinthSnapshot());
        check("modrinthScan_fresh");
    }

    @Test void modrinthScan_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyModrinthScan(store(null), modrinthSnapshot());
        check("modrinthScan_seeded");
    }

    @Test void supportComposeAt_fresh() throws Exception {
        OpsCacheWriter.applySupportComposeAt(store(null));
        check("supportComposeAt_fresh");
    }

    @Test void supportComposeAt_seeded() throws Exception {
        seed();
        OpsCacheWriter.applySupportComposeAt(store(null));
        check("supportComposeAt_seeded");
    }

    @Test void diskJump_fresh() throws Exception {
        OpsCacheWriter.applyDiskJump(store(state), diskJumpBlock());
        check("diskJump_fresh");
    }

    @Test void diskJump_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyDiskJump(store(state), diskJumpBlock());
        check("diskJump_seeded");
    }

    @Test void diskProjection_fresh() throws Exception {
        OpsCacheWriter.applyDiskProjection(store(state), diskProjectionBlock());
        check("diskProjection_fresh");
    }

    @Test void diskProjection_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyDiskProjection(store(state), diskProjectionBlock());
        check("diskProjection_seeded");
    }

    @Test void worldPressure_fresh() throws Exception {
        OpsCacheWriter.applyWorldPressure(store(state), worldPressureBlock());
        check("worldPressure_fresh");
    }

    @Test void worldPressure_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyWorldPressure(store(state), worldPressureBlock());
        check("worldPressure_seeded");
    }

    @Test void softHang_set_fresh() throws Exception {
        OpsCacheWriter.applySoftHang(store(state), softHangPeek());
        check("softHang_set_fresh");
    }

    @Test void softHang_set_seeded() throws Exception {
        seed();
        OpsCacheWriter.applySoftHang(store(state), softHangPeek());
        check("softHang_set_seeded");
    }

    @Test void softHang_clear_fresh() throws Exception {
        OpsCacheWriter.applySoftHang(store(state), null);
        check("softHang_clear_fresh");
    }

    @Test void softHang_clear_seeded() throws Exception {
        seed();
        OpsCacheWriter.applySoftHang(store(state), null);
        check("softHang_clear_seeded");
    }

    @Test void softHang_noState_fresh() throws Exception {
        OpsCacheWriter.applySoftHang(store(null), softHangPeek());
        check("softHang_noState_fresh");
    }

    @Test void softHang_noState_seeded() throws Exception {
        seed();
        OpsCacheWriter.applySoftHang(store(null), softHangPeek());
        check("softHang_noState_seeded");
    }

    @Test void weeklyDigest_fresh() throws Exception {
        OpsCacheWriter.applyWeeklyDigest(store(state), digestEntry(), 2);
        check("weeklyDigest_fresh");
    }

    @Test void weeklyDigest_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyWeeklyDigest(store(state), digestEntry(), 2);
        check("weeklyDigest_seeded");
    }

    @Test void backupsLive_inventory_fresh() throws Exception {
        OpsCacheWriter.applyBackupsLive(store(state), lastBackupWithAgeDaysOnly(), inventoryOfTwo());
        check("backupsLive_inventory_fresh");
    }

    @Test void backupsLive_inventory_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyBackupsLive(store(state), lastBackupWithAgeDaysOnly(), inventoryOfTwo());
        check("backupsLive_inventory_seeded");
    }

    /**
     * G3 close fix: the seed's world-b row is 1.5 GB at mtime 1780003600. The scan above reports 2.5 GB, a different
     * backup under the same name, so its old verify is dropped. Here the scan reports the same size and time, so the
     * verify block must stay.
     */
    @Test void backupsLive_inventory_seeded_sameBackup() throws Exception {
        seed();
        JsonArray inv = inventoryOfTwo();
        inv.get(1).getAsJsonObject().addProperty("size_gb", 1.5);
        OpsCacheWriter.applyBackupsLive(store(state), lastBackupWithAgeDaysOnly(), inv);
        check("backupsLive_inventory_seeded_sameBackup");
    }

    @Test void backupsLive_summary_fresh() throws Exception {
        OpsCacheWriter.applyBackupsLive(store(state), null, inventorySummaryObject());
        check("backupsLive_summary_fresh");
    }

    @Test void backupsLive_summary_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyBackupsLive(store(state), null, inventorySummaryObject());
        check("backupsLive_summary_seeded");
    }

    @Test void backupVerify_hit_fresh() throws Exception {
        OpsCacheWriter.applyBackupVerify(store(state), "backups\\world-a.zip", verifyObject());
        check("backupVerify_hit_fresh");
    }

    @Test void backupVerify_hit_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyBackupVerify(store(state), "backups\\world-a.zip", verifyObject());
        check("backupVerify_hit_seeded");
    }

    @Test void backupVerify_noSection_fresh() throws Exception {
        OpsCacheWriter.applyBackupVerify(store(state), "x", verifyObject());
        check("backupVerify_noSection_fresh");
    }

    @Test void backupExternal_fresh() throws Exception {
        OpsCacheWriter.applyBackupExternal(store(state), backupExternalBlock());
        check("backupExternal_fresh");
    }

    @Test void backupExternal_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyBackupExternal(store(state), backupExternalBlock());
        check("backupExternal_seeded");
    }

    @Test void backupExternal_null_fresh() throws Exception {
        OpsCacheWriter.applyBackupExternal(store(state), null);
        check("backupExternal_null_fresh");
    }

    @Test void backupExternal_null_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyBackupExternal(store(state), null);
        check("backupExternal_null_seeded");
    }

    @Test void incidentStories_fresh() throws Exception {
        OpsCacheWriter.applyIncidentStories(store(state), new IncidentStoryBuilder.Settings(true, 30, 72, 10), null);
        check("incidentStories_fresh");
    }

    @Test void incidentStories_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyIncidentStories(store(state), new IncidentStoryBuilder.Settings(true, 30, 72, 10), null);
        check("incidentStories_seeded");
    }

    // ---------------------------------------------------------------- cases: scan, ledger, reconcile

    @Test void scanResult_fresh() throws Exception {
        OpsCacheWriter.applyScanResult(store(state), state, missingRollupsPath(), crashScan(), OpsCacheSchema.SOURCE_SCAN);
        check("scanResult_fresh");
    }

    @Test void scanResult_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyScanResult(store(state), state, missingRollupsPath(), crashScan(), OpsCacheSchema.SOURCE_SCAN);
        check("scanResult_seeded");
    }

    @Test void activityBackfill_fresh() throws Exception {
        OpsCacheWriter.applyActivityBackfillChunk(store(state), twoActivityEvents(), 5);
        check("activityBackfill_fresh");
    }

    @Test void activityBackfill_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyActivityBackfillChunk(store(state), twoActivityEvents(), 5);
        check("activityBackfill_seeded");
    }

    @Test void activityBackfill_empty_fresh() throws Exception {
        OpsCacheWriter.applyActivityBackfillChunk(store(state), List.of(), 0);
        check("activityBackfill_empty_fresh");
    }

    @Test void activityBackfill_empty_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyActivityBackfillChunk(store(state), List.of(), 0);
        check("activityBackfill_empty_seeded");
    }

    @Test void activityBackfill_noState_fresh() throws Exception {
        OpsCacheWriter.applyActivityBackfillChunk(store(null), twoActivityEvents(), 2);
        check("activityBackfill_noState_fresh");
    }

    @Test void activityBackfill_noState_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyActivityBackfillChunk(store(null), twoActivityEvents(), 2);
        check("activityBackfill_noState_seeded");
    }

    @Test void opsLogScan_newData_fresh() throws Exception {
        OpsCacheWriter.applyOpsLogScanResult(store(state), missingRollupsPath(), logScanWithNewData(),
                pregenHint(), null, logStaleBlock(), limits());
        check("opsLogScan_newData_fresh");
    }

    @Test void opsLogScan_newData_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyOpsLogScanResult(store(state), missingRollupsPath(), logScanWithNewData(),
                pregenHint(), null, logStaleBlock(), limits());
        check("opsLogScan_newData_seeded");
    }

    /** No mod_log_errors yet, so a scan without new data still takes the bump branch. */
    @Test void opsLogScan_quiet_fresh() throws Exception {
        OpsCacheWriter.applyOpsLogScanResult(store(state), missingRollupsPath(), logScanQuiet(),
                pregenHint(), null, logStaleBlock(), limits());
        check("opsLogScan_quiet_fresh");
    }

    /** mod_log_errors exists, so a scan without new data takes the no-bump branch. */
    @Test void opsLogScan_quiet_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyOpsLogScanResult(store(state), missingRollupsPath(), logScanQuiet(),
                pregenHint(), null, logStaleBlock(), limits());
        check("opsLogScan_quiet_seeded");
    }

    /** No-bump branch with no hints at all: only activity.updated_at moves (the seed's old activity.scanned_at is dropped). */
    @Test void opsLogScan_quiet_noHints_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyOpsLogScanResult(store(state), missingRollupsPath(), logScanQuiet(), null, null, null, limits());
        check("opsLogScan_quiet_noHints_seeded");
    }

    @Test void lagIncident_new_fresh() throws Exception {
        OpsCacheWriter.applyLagIncident(store(state), incidentMarker("inc-new-1"),
                lagIssueEntry("inc-new-1", false), lagIncidentEvent("inc-new-1"));
        check("lagIncident_new_fresh");
    }

    @Test void lagIncident_new_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyLagIncident(store(state), incidentMarker("inc-new-1"),
                lagIssueEntry("inc-new-1", false), lagIncidentEvent("inc-new-1"));
        check("lagIncident_new_seeded");
    }

    /** inc-seed-b is resolved in the seed; the refreshed entry must keep resolved and resolved_at_epoch. */
    @Test void lagIncident_replace_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyLagIncident(store(state), incidentMarker("inc-seed-b"),
                lagIssueEntry("inc-seed-b", true), lagIncidentEvent("inc-seed-b"));
        check("lagIncident_replace_seeded");
    }

    @Test void performanceSpike_recent_fresh() throws Exception {
        OpsCacheWriter.applyPerformanceSpikeEvents(store(state), recentEpisodes());
        check("performanceSpike_recent_fresh");
    }

    @Test void performanceSpike_recent_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyPerformanceSpikeEvents(store(state), recentEpisodes());
        check("performanceSpike_recent_seeded");
    }

    /** The input is not empty but the episode is too old, so nothing is written. */
    @Test void performanceSpike_old_fresh() throws Exception {
        OpsCacheWriter.applyPerformanceSpikeEvents(store(state), oldEpisodes());
        check("performanceSpike_old_fresh");
    }

    @Test void performanceSpike_old_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyPerformanceSpikeEvents(store(state), oldEpisodes());
        check("performanceSpike_old_seeded");
    }

    /** Healthy numbers: inc-seed-a gets resolved_at_epoch, inc-seed-c (epoch 1700 s old) becomes resolved, resolved ones are skipped. */
    @Test void lagResolution_fresh() throws Exception {
        OpsCacheWriter.updateLagIssueResolution(store(null), 20.0, 12.0, 18.0, 50.0);
        check("lagResolution_fresh");
    }

    @Test void lagResolution_seeded() throws Exception {
        seed();
        OpsCacheWriter.updateLagIssueResolution(store(null), 20.0, 12.0, 18.0, 50.0);
        check("lagResolution_seeded");
    }

    @Test void crashAcks_fresh() throws Exception {
        OpsCacheWriter.applyCrashAcks(store(state), state);
        check("crashAcks_fresh");
    }

    /** The seed ops-cache says crash-b is not acknowledged, the seed state says it is. */
    @Test void crashAcks_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyCrashAcks(store(state), state);
        check("crashAcks_seeded");
    }

    @Test void issueReview_review_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyIssueReview(store(state), "DISK_HIGH", true);
        check("issueReview_review_seeded");
    }

    @Test void issueReview_reopen_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyIssueReview(store(state), "BACKUP_STALE", false);
        check("issueReview_reopen_seeded");
    }

    @Test void issueReview_prefixed_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyIssueReview(store(state), "issue:DISK_HIGH", true);
        check("issueReview_prefixed_seeded");
    }

    @Test void issueReview_unknown_fresh() throws Exception {
        OpsCacheWriter.applyIssueReview(store(state), "NOT_IN_LEDGER", false);
        check("issueReview_unknown_fresh");
    }

    @Test void issueReview_unknown_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyIssueReview(store(state), "NOT_IN_LEDGER", false);
        check("issueReview_unknown_seeded");
    }

    @Test void issueReview_blank_fresh() throws Exception {
        OpsCacheWriter.applyIssueReview(store(state), "   ", false);
        check("issueReview_blank_fresh");
    }

    @Test void issueReview_blank_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyIssueReview(store(state), "   ", false);
        check("issueReview_blank_seeded");
    }

    @Test void reconcile_fresh() throws Exception {
        Path serverDir = Files.createDirectories(temp.resolve("server"));
        writeIncidents(serverDir);
        OpsCacheWriter.reconcileFromFacts(store(state), state, missingRollupsPath(), reconcileFacts(serverDir), 72);
        check("reconcile_fresh");
    }

    @Test void reconcile_seeded() throws Exception {
        seed();
        Path serverDir = Files.createDirectories(temp.resolve("server"));
        writeIncidents(serverDir);
        OpsCacheWriter.reconcileFromFacts(store(state), state, missingRollupsPath(), reconcileFacts(serverDir), 72);
        check("reconcile_seeded");
    }

    @Test void reconcile_noServerDir_fresh() throws Exception {
        OpsCacheWriter.reconcileFromFacts(store(state), state, missingRollupsPath(), reconcileFacts(null), 72);
        check("reconcile_noServerDir_fresh");
    }

    @Test void reconcile_noServerDir_seeded() throws Exception {
        seed();
        OpsCacheWriter.reconcileFromFacts(store(state), state, missingRollupsPath(), reconcileFacts(null), 72);
        check("reconcile_noServerDir_seeded");
    }

    // ---------------------------------------------------------------- cases: fix round 1

    /** Empty fingerprint map (fresh) and null fingerprint map (seeded): crash_fp_index must not be written. */
    @Test void scanResult_noFingerprints_fresh() throws Exception {
        OpsCacheWriter.applyScanResult(store(state), state, missingRollupsPath(), crashScanWithoutFingerprints(false),
                OpsCacheSchema.SOURCE_SCAN);
        check("scanResult_noFingerprints_fresh");
    }

    @Test void scanResult_noFingerprints_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyScanResult(store(state), state, missingRollupsPath(), crashScanWithoutFingerprints(true),
                OpsCacheSchema.SOURCE_SCAN);
        check("scanResult_noFingerprints_seeded");
    }

    /** Scorecard read from a real rollups file. */
    @Test void scanResult_withRollups_fresh() throws Exception {
        OpsCacheWriter.applyScanResult(store(state), state, rollupsFile(), crashScan(), OpsCacheSchema.SOURCE_SCAN);
        check("scanResult_withRollups_fresh");
    }

    private ActivityLedgerScanner.ScanResult activityScan() {
        return new ActivityLedgerScanner.ScanResult(
                Instant.now(), 2, twoActivityEvents(), new JsonObject(), new JsonObject());
    }

    @Test void activityScanResult_fresh() throws Exception {
        OpsCacheWriter.applyActivityScanResult(store(state), missingRollupsPath(), activityScan(), limits());
        check("activityScanResult_fresh");
    }

    @Test void activityScanResult_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyActivityScanResult(store(state), missingRollupsPath(), activityScan(), limits());
        check("activityScanResult_seeded");
    }

    /** The real production path (Spark auto-capture): refresh an entry with no new activity event. */
    @Test void lagIncident_replace_noEvent_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyLagIncident(store(state), incidentMarker("inc-seed-c"),
                lagIssueEntry("inc-seed-c", true), null);
        check("lagIncident_replace_noEvent_seeded");
    }

    /** Every crash acknowledged: latest_unreviewed must be removed and unreviewed must be 0. */
    @Test void crashAcks_allReviewed_seeded() throws Exception {
        seed();
        // Not isoAgo: the state file re-formats the time in the system zone, so a registered input would be
        // labelled <TS-IN> on a UTC machine and <TS> elsewhere.
        StateManager.acknowledgeCrash(state, "crash-a.txt",
                Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(571));
        OpsCacheWriter.applyCrashAcks(store(state), state);
        check("crashAcks_allReviewed_seeded");
    }

    @Test void issueReview_reviewUnknown_fresh() throws Exception {
        OpsCacheWriter.applyIssueReview(store(state), "NOT_IN_LEDGER", true);
        check("issueReview_reviewUnknown_fresh");
    }

    @Test void issueReview_reviewUnknown_seeded() throws Exception {
        seed();
        OpsCacheWriter.applyIssueReview(store(state), "NOT_IN_LEDGER", true);
        check("issueReview_reviewUnknown_seeded");
    }

    @Test void reconcile_minimal_fresh() throws Exception {
        Path serverDir = Files.createDirectories(temp.resolve("server"));
        OpsCacheWriter.reconcileFromFacts(store(state), state, missingRollupsPath(), minimalReconcileFacts(serverDir), 72);
        check("reconcile_minimal_fresh");
    }

    @Test void reconcile_minimal_seeded() throws Exception {
        seed();
        Path serverDir = Files.createDirectories(temp.resolve("server"));
        OpsCacheWriter.reconcileFromFacts(store(state), state, missingRollupsPath(), minimalReconcileFacts(serverDir), 72);
        check("reconcile_minimal_seeded");
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
