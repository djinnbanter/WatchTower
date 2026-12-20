package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.analyze.ModLogCause;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Beta.4 task 1.2: wording stored by an older jar or rulebook is made again on the next scan. The mod is
 * create_connected with 57 data files (the AMP case), not railways.
 */
class IssueTextRefreshTest {

    private static final LimitResolver LIMITS = LimitResolver.bookOnly(RulebookService.builtinBook());
    private static final String NOW = "2026-12-15T12:00:00Z";

    @TempDir
    Path dir;

    @BeforeEach
    void stamp() {
        RulebookText.setJarVersion("1.0.0-beta.4");
    }

    @AfterEach
    void unstamp() {
        RulebookText.setJarVersion(null);
    }

    private static IssuesLiveRecord.Builder row(String status, String stamp, String... steps) {
        IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                .id("MOD-create_connected").key("MOD-create_connected")
                .severity("warning").status(status)
                .firstSeen("2026-12-13T10:00:00Z").lastSeen("2026-12-13T10:00:00Z")
                .evidenceFingerprint("fp-1").message("create_connected: 57 data files")
                .textVersion(stamp);
        for (String s : steps) {
            b.addFixStep(s);
        }
        return b;
    }

    @Test
    void oldFixStepsAreReplacedWhenTextVersionChanges() {
        IssuesLiveRecord prev = row(IssuesLiveSchema.STATUS_REVIEWED, "", "old step").build();
        IssuesLiveRecord incoming = row(IssuesLiveSchema.STATUS_OPEN, RulebookText.versionStamp(), "new step").build();
        List<IssuesLiveRecord> out = IssuesLiveStore.upsert(List.of(prev), incoming, NOW);
        assertEquals(1, out.size());
        assertEquals(List.of("new step"), out.get(0).fixSteps());
        assertEquals(RulebookText.versionStamp(), out.get(0).textVersion());
        assertEquals(IssuesLiveSchema.STATUS_REVIEWED, out.get(0).status(), "wording redo must not reopen a reviewed row");
    }

    @Test
    void sameTextVersionKeepsReviewedSteps() {
        String stamp = RulebookText.versionStamp();
        IssuesLiveRecord prev = row(IssuesLiveSchema.STATUS_REVIEWED, stamp, "old step").build();
        IssuesLiveRecord incoming = row(IssuesLiveSchema.STATUS_OPEN, stamp, "new step").build();
        List<IssuesLiveRecord> out = IssuesLiveStore.upsert(List.of(prev), incoming, NOW);
        assertEquals(List.of("old step"), out.get(0).fixSteps());
    }

    @Test
    void textVersionSurvivesTheJsonRoundTrip() {
        IssuesLiveRecord r = row(IssuesLiveSchema.STATUS_OPEN, "1.0.0-beta.4|2026.12.16", "a").build();
        JsonObject json = r.toJson();
        assertEquals("1.0.0-beta.4|2026.12.16", json.get("text_version").getAsString());
        assertEquals("1.0.0-beta.4|2026.12.16", IssuesLiveRecord.fromJson(json).textVersion());
        assertFalse(row(IssuesLiveSchema.STATUS_OPEN, "", "a").build().toJson().has("text_version"));
    }

    @Test
    void modLogEntriesAreRestampedWithoutNewLogData() throws Exception {
        Path ops = dir.resolve("ops-cache.json");
        Path state = dir.resolve("state.json");
        JsonArray kept = new JsonArray();
        for (int i = 0; i < 40; i++) {
            JsonObject f = new JsonObject();
            f.addProperty("kind", "recipe");
            f.addProperty("file", "create_connected:recipes/r" + i + ".json");
            f.addProperty("missing", "create:thing_" + i);
            f.addProperty("missing_kind", "item");
            kept.add(f);
        }
        JsonObject entry = new JsonObject();
        entry.addProperty("mod_id", "create_connected");
        entry.addProperty("total", 57);
        entry.addProperty("top_category", "recipe_missing_item");
        entry.add("data_files", kept);
        entry.addProperty("data_files_over", true);
        entry.addProperty("data_files_over_count", 17);
        entry.addProperty("last_seen_epoch", System.currentTimeMillis() / 1000L);
        JsonObject counts = new JsonObject();
        counts.addProperty("leftover_files", 57);
        entry.add("reason_counts", counts);
        entry.addProperty("reason", "create_connected could not load more than 40 data files");
        JsonArray entries = new JsonArray();
        entries.add(entry);
        JsonObject modBlock = new JsonObject();
        modBlock.add(OpsCacheSchema.MOD_LOG_ENTRIES, entries);
        JsonObject oldIssue = new JsonObject();
        oldIssue.addProperty("mod_id", "create_connected");
        oldIssue.addProperty("summary", "The game could not load more than 40 data files.");
        JsonArray peek = new JsonArray();
        peek.add(oldIssue);
        JsonObject modIssues = new JsonObject();
        modIssues.add(OpsCacheSchema.MOD_ISSUES_ENTRIES, peek);
        JsonObject doc = new JsonObject();
        doc.add(OpsCacheSchema.MOD_LOG_ERRORS, modBlock);
        doc.add(OpsCacheSchema.MOD_ISSUES, modIssues);
        Files.writeString(ops, doc + "\n", StandardCharsets.UTF_8);
        Files.writeString(state, "{}\n", StandardCharsets.UTF_8);

        Path server = Files.createDirectories(dir.resolve("server"));
        OpsStore store = new JsonOpsStore(ops, state);
        OpsLogTailScanner.ScanResult scan = OpsLogTailScanner.scanIncremental(server.toString(), state, 100);
        assertFalse(scan.hadNewData(), "this test is about a pass with no new log data");
        OpsCacheWriter.applyOpsLogScanResult(store, dir.resolve("no-rollups.json"), scan, null, null, null, LIMITS);

        JsonObject after = JsonParser.parseString(Files.readString(ops, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject block = after.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS);
        assertEquals(RulebookText.versionStamp(), block.get("text_version").getAsString());
        JsonObject row = block.getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES).get(0).getAsJsonObject();
        assertTrue(row.get("reason").getAsString().contains("57"), row.get("reason").getAsString());
        assertFalse(row.get("reason").getAsString().contains("more than 40"));
        // The issue peek is rebuilt from the stored rows too.
        String why = after.getAsJsonObject(OpsCacheSchema.MOD_ISSUES).getAsJsonArray(OpsCacheSchema.MOD_ISSUES_ENTRIES)
                .get(0).getAsJsonObject().get("summary").getAsString();
        assertTrue(why.contains("57"), why);
        assertFalse(why.contains("more than 40"));
    }

    @Test
    void dataManyOverSaysTrueCount() {
        JsonArray kept = new JsonArray();
        for (int i = 0; i < 40; i++) {
            JsonObject f = new JsonObject();
            f.addProperty("kind", "recipe");
            f.addProperty("file", "create_connected:recipes/r" + i + ".json");
            f.addProperty("missing", "create:thing_" + i);
            f.addProperty("missing_kind", "item");
            kept.add(f);
        }
        JsonObject row = new JsonObject();
        row.add("data_files", kept);
        row.addProperty("data_files_over", true);
        row.addProperty("data_files_over_count", 17);
        String why = ModLogCause.issueWhy("create_connected", ModErrorCategory.RECIPE_MISSING_ITEM, row, false);
        assertTrue(why.contains("57"), why);
        assertFalse(why.contains("40"), why);
    }
}
