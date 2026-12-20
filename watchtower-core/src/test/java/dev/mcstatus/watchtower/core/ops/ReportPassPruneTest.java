package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R44 final fix round, I2: only the live pass trims closed rows, and only with the admin's keep setting. The
 * report pass (onboarding discovery, the DR command line, every report merge) never deletes a row, and a pass
 * that could not read the setting skips the age trim instead of falling back to the 30-day default.
 */
class ReportPassPruneTest {

    @TempDir
    Path tmp;

    private static String daysAgo(long days) {
        return Instant.now().minusSeconds(days * 86400).toString();
    }

    private static JsonObject cacheWithOldResolvedRow() {
        JsonArray live = new JsonArray();
        live.add(JsonParser.parseString("{\"id\":\"DISK_FILL_PROJECTED\",\"key\":\"DISK_FILL_PROJECTED\","
                + "\"status\":\"resolved\",\"window\":\"live\",\"severity\":\"warning\",\"resolved_at\":\""
                + daysAgo(60) + "\"}").getAsJsonObject());
        JsonObject cache = new JsonObject();
        cache.add("issues_live", live);
        return cache;
    }

    private static JsonObject factsWithIssue() {
        return JsonParser.parseString("{\"issues\":[{\"id\":\"LOG_STALE\",\"severity\":\"warning\"}]}").getAsJsonObject();
    }

    private static List<String> keys(JsonObject cache) {
        List<String> out = new ArrayList<>();
        for (JsonElement el : cache.getAsJsonArray("issues_live")) {
            out.add(el.getAsJsonObject().get("key").getAsString());
        }
        return out;
    }

    @Test
    void reportPassNeverPrunes() throws IOException {
        // The report reconcile (onboarding discovery, the DR command line) reads no conf and never prunes.
        // It does not add the report's rows either: issues_live is the live pass's alone.
        Path serverDir = Files.createDirectories(tmp.resolve("server"));
        InMemoryOpsStore store = new InMemoryOpsStore();
        store.save(save -> cacheWithOldResolvedRow().entrySet()
                .forEach(e -> save.document().add(e.getKey(), e.getValue())));
        JsonObject facts = factsWithIssue();
        JsonObject meta = new JsonObject();
        meta.addProperty("server_dir", serverDir.toString());
        facts.add("meta", meta);
        OpsCacheWriter.reconcileFromFacts(store, tmp.resolve("state.json"), tmp.resolve("no-rollups.json"), facts, 72);
        List<String> after = keys(store.readDocument());
        assertTrue(after.contains("DISK_FILL_PROJECTED"), "a reconcile with no conf deleted a closed row: " + after);
        assertFalse(after.contains("LOG_STALE"), "a report added its row to the live ledger: " + after);
    }

    @Test
    void unreadableSettingSkipsAgePrune() throws IOException {
        // No rulebook service: the live pass holds only the built-in book and cannot know the admin's choice.
        InMemoryOpsStore store = new InMemoryOpsStore();
        store.save(save -> cacheWithOldResolvedRow().entrySet()
                .forEach(e -> save.document().add(e.getKey(), e.getValue())));
        OpsCacheWriter.refreshIssuesLive(store, true, 14, DetectorSettings.allOn(), 48,
                IssueSuppressionStore.load(null, "", ""));
        assertTrue(keys(store.readDocument()).contains("DISK_FILL_PROJECTED"),
                "the age trim ran without the admin's setting: " + keys(store.readDocument()));

        // A rulebook service that has not been handed the conf yet (boot, before the conf link) cannot either.
        RulebookService service = RulebookService.builtin();
        OpsCacheWriter.refreshIssuesLive(store, true, 14, DetectorSettings.allOn(), 48,
                IssueSuppressionStore.load(null, "", ""), service);
        assertTrue(keys(store.readDocument()).contains("DISK_FILL_PROJECTED"),
                "the age trim ran before the service read the conf: " + keys(store.readDocument()));
        service.useConf(dev.mcstatus.watchtower.core.config.WatchtowerConf.empty());
        OpsCacheWriter.refreshIssuesLive(store, true, 14, DetectorSettings.allOn(), 48,
                IssueSuppressionStore.load(null, "", ""), service);
        assertTrue(!keys(store.readDocument()).contains("DISK_FILL_PROJECTED"),
                "once the conf is read (no keep line: 30 days), the 60-day row goes: " + keys(store.readDocument()));

        // The same pass with the setting read trims as before.
        JsonObject cache = cacheWithOldResolvedRow();
        List<IssuesLiveRecord> kept = new dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle(
                new LimitResolver(RulebookService.builtinBook(), Map.of()))
                .apply(IssuesLiveStore.readAll(cache), dev.mcstatus.watchtower.core.ops.issues.Pass.builder(
                        "live", "live", Instant.now().toString()).ops(cache).build());
        assertEquals(List.of(), kept.stream().map(IssuesLiveRecord::key).toList(),
                "a read setting (the 30-day default) still trims the 60-day row");

        // And bookOnly, the resolver that never read the conf, keeps it.
        List<IssuesLiveRecord> unread = new dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle(
                LimitResolver.bookOnly(RulebookService.builtinBook()))
                .apply(IssuesLiveStore.readAll(cache), dev.mcstatus.watchtower.core.ops.issues.Pass.builder(
                        "live", "live", Instant.now().toString()).ops(cache).build());
        assertEquals(List.of("DISK_FILL_PROJECTED"), unread.stream().map(IssuesLiveRecord::key).toList());
    }
}
