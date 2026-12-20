package dev.mcstatus.watchtower.core.ops;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.storage.StorageNotices;
import org.junit.jupiter.api.Test;

import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.rulebook.IssueIdMigration;
import dev.mcstatus.watchtower.core.rulebook.IssueKeyMigration;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Sprint R44 rule 1: a present condition raises the same row on the same pass as before the lifecycle.
 * One live pass runs over every sample ops cache, from an empty ledger and from the sample's own ledger.
 * The rows that pass detected (last seen now and not closed) must match the rows the pre-R44 code detected,
 * recorded at HEAD 31fceb2 in {@code issues-lifecycle/head-detected-rows.json}. The lifecycle's own fields
 * (window and the hold-down counters) are left out, because they did not exist before.
 */
class IssuesLivePresentConditionTest {

    private static final String NOW = "2026-11-08T12:00:00Z";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final List<String> LIFECYCLE_FIELDS = List.of(
            IssuesLiveSchema.WINDOW, IssuesLiveSchema.CLEAR_PASSES, IssuesLiveSchema.CLEAR_SINCE,
            IssuesLiveSchema.RESOLVED_REASON, IssuesLiveSchema.SUPERSEDED_BY, IssuesLiveSchema.SUPPRESSED_BY);

    /** Paths from the repository root. */
    private static final List<String> SAMPLES = List.of(
            "samples/fixtures/issues-live/client-on-server-band.json",
            "samples/fixtures/issues-live/join-sync-positive.json",
            "samples/fixtures/issues-live/missed-pass-open.json",
            "samples/fixtures/issues-live/mod-jar-drift.json",
            "samples/fixtures/issues-live/open-log-stale.json",
            "samples/fixtures/issues-live/overlap-ack.json",
            "samples/fixtures/issues-live/reviewed-tick-lag.json",
            "samples/fixtures/issues-live/silent-fail.json",
            // activity-ledger-basic.json is an old-format file on purpose (activity.scanned_at): old ops-cache.json files still load.
            "samples/fixtures/ops-cache/activity-ledger-basic.json",
            "samples/fixtures/ops-cache/crash-scan-basic.json",
            "samples/fixtures/ops-cache/incident-story-negative.json",
            "samples/fixtures/ops-cache/incident-story-positive.json",
            "samples/fixtures/ops-cache/mod-jar-drift-positive.json",
            "samples/fixtures/ops-cache/weekly-digest-positive.json",
            "samples/fixtures/ops-cache/weekly-digest-sparse.json",
            "samples/fixtures/soft-hang/active.json",
            "samples/fixtures/soft-hang/recovered.json",
            "watchtower-core/src/test/resources/rulebook-findings/ops-cache.json",
            "samples/fixtures/ops-cache/desk-preview-frozen.json");

    @Test
    void presentConditionsRaiseTheSameRowsAsBefore() throws IOException {
        Path root = repoRoot();
        Path baseline = root.resolve("watchtower-core/src/test/resources/issues-lifecycle/head-detected-rows.json");
        JsonObject actual = new JsonObject();
        for (String sample : SAMPLES) {
            JsonObject cache = JsonParser.parseString(
                    Files.readString(root.resolve(sample), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject one = new JsonObject();
            one.add("fresh", detected(cache, List.of()));
            one.add("loaded", detected(cache, migrated(cache)));
            actual.add(sample, one);
        }
        if (!Files.isRegularFile(baseline)) {
            Files.createDirectories(baseline.getParent());
            Files.writeString(baseline, GSON.toJson(actual) + "\n", StandardCharsets.UTF_8);
            fail("recorded " + baseline + "; run again");
        }
        JsonObject head = JsonParser.parseString(
                Files.readString(baseline, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(head.keySet(), actual.keySet());
        int rows = 0;
        for (String sample : SAMPLES) {
            for (String mode : List.of("fresh", "loaded")) {
                JsonArray want = head.getAsJsonObject(sample).getAsJsonArray(mode);
                JsonArray got = actual.getAsJsonObject(sample).getAsJsonArray(mode);
                assertEquals(GSON.toJson(want), GSON.toJson(got), sample + " " + mode);
                rows += want.size();
            }
        }
        assertTrue(rows > 20, "the samples should raise rows, found " + rows);
    }

    /**
     * The sample's own rows as a store carries them after the boot migrations: old keys, then old ids. Only rows
     * whose new id the current build emits are carried; a row whose Java raiser still emits the old key stays put,
     * so the set grows by itself as the later tasks move raisers into rules.
     */
    @Test
    void liveLogStaleNeedsPlayersOrUnknown() {
        String cache0 = "{\"log_stale\":{\"active\":true,\"gap_minutes\":20.0,\"message\":\"Server log looks stale\"%s}}";
        assertEquals(0, LiveRuleSupport.raise(
                JsonParser.parseString(String.format(cache0, ",\"players_online\":0")).getAsJsonObject(),
                List.of(), NOW).size(), "nobody online");
        assertEquals(1, LiveRuleSupport.raise(
                JsonParser.parseString(String.format(cache0, ",\"players_online\":2")).getAsJsonObject(),
                List.of(), NOW).size(), "two online");
        assertEquals(1, LiveRuleSupport.raise(
                JsonParser.parseString(String.format(cache0, "")).getAsJsonObject(),
                List.of(), NOW).size(), "count unknown");
    }

    private static List<IssuesLiveRecord> migrated(JsonObject cache) throws IOException {
        java.util.Set<String> emitted = new java.util.HashSet<>();
        RulebookService.builtin().current().rules().forEach(r -> emitted.add(r.id()));
        InMemoryOpsStore ops = new InMemoryOpsStore();
        JsonArray carried = new JsonArray();
        JsonArray kept = new JsonArray();
        if (cache.has("issues_live") && cache.get("issues_live").isJsonArray()) {
            for (JsonElement el : cache.getAsJsonArray("issues_live")) {
                String key = el.isJsonObject() && el.getAsJsonObject().has("key")
                        ? el.getAsJsonObject().get("key").getAsString() : "";
                boolean moves = dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves.legacyTarget(IssuesLiveStore.canonicalIssueKey(key))
                        .map(k -> IssueIdMoves.live(k).map(m -> emitted.contains(m.ruleId())).orElse(false)).orElse(false)
                        || IssueIdMoves.live(key).map(m -> emitted.contains(m.ruleId())).orElse(false);
                (moves ? carried : kept).add(el.deepCopy());
            }
        }
        ops.save(save -> {
            cache.deepCopy().entrySet().forEach(e -> save.document().add(e.getKey(), e.getValue()));
            save.document().add("issues_live", carried);
        });
        InMemoryStateStore state = new InMemoryStateStore();
        IssueKeyMigration.apply(state, ops);
        IssueIdMigration.apply(state, ops);
        JsonObject doc = ops.readDocument();
        JsonArray all = doc.has("issues_live") ? doc.getAsJsonArray("issues_live") : new JsonArray();
        kept.forEach(all::add);
        doc.add("issues_live", all);
        return IssuesLiveStore.readAll(doc);
    }

    private static JsonArray detected(JsonObject cache, List<IssuesLiveRecord> existing) {
        StorageNotices.clear();
        LimitResolver limits = LimitResolver.bookOnly(RulebookService.builtin().current());
        List<IssuesLiveRecord> out = IssuesLiveEvaluators.evaluateAndMerge(
                cache.deepCopy(), existing, true, NOW, limits);
        // The log, disk and backup checks are rules now, so their rows come from the rule pass.
        out = new ArrayList<>(out);
        out.addAll(LiveRuleSupport.raise(cache.deepCopy(), existing, NOW));
        List<JsonObject> rows = new ArrayList<>();
        for (IssuesLiveRecord r : out) {
            if (!NOW.equals(r.lastSeen()) || IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(r.status())) {
                continue;
            }
            JsonObject j = r.toJson();
            LIFECYCLE_FIELDS.forEach(j::remove);
            rows.add(sorted(j));
        }
        rows.sort(Comparator.comparing(j -> j.get("key").getAsString()));
        JsonArray arr = new JsonArray();
        rows.forEach(arr::add);
        return arr;
    }

    private static JsonObject sorted(JsonObject o) {
        Map<String, JsonElement> m = new TreeMap<>();
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            m.put(e.getKey(), e.getValue());
        }
        JsonObject out = new JsonObject();
        m.forEach(out::add);
        return out;
    }

    private static Path repoRoot() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        for (int i = 0; i < 6 && cur != null; i++) {
            if (Files.isRegularFile(cur.resolve("samples/fixtures/rulebook-golden/manifest.json"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        throw new IllegalStateException("repository root not found from " + Path.of("").toAbsolutePath());
    }
}
