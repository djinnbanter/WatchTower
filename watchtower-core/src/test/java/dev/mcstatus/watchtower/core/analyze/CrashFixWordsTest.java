package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CrashFixWordsTest {

    static Path wordsFile() {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path f = p.resolve("samples").resolve("rulebook-conformance").resolve("crash-words.json");
            if (Files.isRegularFile(f)) {
                return f;
            }
        }
        fail("samples/rulebook-conformance/crash-words.json was not found above " + Path.of("").toAbsolutePath());
        return null;
    }

    @Test
    void matchesDeskRecording() throws IOException {
        JsonObject doc = JsonParser.parseString(Files.readString(wordsFile(), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray rows = doc.getAsJsonArray("rows");
        assertTrue(rows.size() >= 83);
        for (JsonElement el : rows) {
            JsonObject row = el.getAsJsonObject();
            JsonObject exp = row.getAsJsonObject("expected");
            String id = row.get("id").getAsString();
            assertEquals(exp.get("title").getAsString(), CrashFixWords.title(row), id + " title");
            assertEquals(exp.get("fix_headline").getAsString(), CrashFixWords.fixHeadline(row), id + " headline");
            List<String> steps = new ArrayList<>();
            exp.getAsJsonArray("fix_steps").forEach(s -> steps.add(s.getAsString()));
            assertEquals(steps, CrashFixWords.fixSteps(row), id + " steps");
            JsonElement c = exp.get("confidence_label");
            String expConf = c == null || c.isJsonNull() ? null : c.getAsString();
            assertEquals(expConf, CrashFixWords.confidenceLabel(row.get("confidence")), id + " confidence");
        }
    }

    @Test
    void fillKeepsKind() throws IOException {
        JsonObject doc = JsonParser.parseString(Files.readString(wordsFile(), StandardCharsets.UTF_8)).getAsJsonObject();
        for (JsonElement el : doc.getAsJsonArray("rows")) {
            JsonObject row = el.getAsJsonObject().deepCopy();
            row.remove("expected");
            JsonObject before = row.deepCopy();
            CrashFixWords.fill(row);
            for (String key : before.keySet()) {
                assertEquals(before.get(key), row.get(key), before.get("id") + " kept " + key);
            }
            assertTrue(row.has("title") && row.has("fix_headline") && row.has("fix_steps")
                    && row.has("fix_headline_first"));
            assertFalse(row.has("confidence_label") && row.get("confidence_label").isJsonNull());
        }
    }

    @Test
    void confidenceLabelOmittedWhenNull() {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", "watchdog");
        row.addProperty("confidence", "maybe");
        CrashFixWords.fill(row);
        assertFalse(row.has("confidence_label"));
        row.addProperty("confidence", 0.9);
        CrashFixWords.fill(row);
        assertEquals("High", row.get("confidence_label").getAsString());
    }

    @Test
    void headlineFirstForWatchdog() {
        JsonObject watchdog = rowWithUpdateFix("watchdog");
        CrashFixWords.fill(watchdog);
        assertTrue(watchdog.get("fix_headline_first").getAsBoolean());

        JsonObject config = rowWithUpdateFix("mod_load_config");
        CrashFixWords.fill(config);
        assertFalse(config.get("fix_headline_first").getAsBoolean());
    }

    @Test
    void anUnclassifiedCrashIsTitledCrashNotUnknown() {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", "unknown");
        row.addProperty("plain_english", "x".repeat(150));
        CrashFixWords.fill(row);
        assertEquals("Crash", row.get("title").getAsString());
        assertEquals("Crash", row.get("fix_headline").getAsString());

        JsonObject upper = new JsonObject();
        upper.addProperty("category", "Unknown");
        assertEquals("Crash", CrashFixWords.title(upper));
    }

    @Test
    void longModIdHitsEllipsisCap() {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", "mod_runtime");
        row.addProperty("primary_mod_id", "m".repeat(140));
        String h = CrashFixWords.fixHeadline(row);
        assertEquals(158, h.length());
        assertTrue(h.endsWith("…"));
    }

    @Test
    void wordsFollowFinalPackHints() {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "1",
                List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "crash", "", CrashClassifier.FK_WATCHDOG_FOLLOWUP,
                        "Ignored.", List.of("Pack step one."))),
                List.of()));
        try {
            JsonObject row = new JsonObject();
            row.addProperty("failure_kind", CrashClassifier.FK_WATCHDOG_FOLLOWUP);
            row.addProperty("category", "watchdog");
            JsonArray hints = new JsonArray();
            hints.add("Narrator step.");
            row.add("fix_hints", hints);
            JsonArray summaries = new JsonArray();
            summaries.add(row);
            JsonObject optional = new JsonObject();
            optional.add("crash_summaries", summaries);

            FactsBuilder.applyPackCrashHints(row);
            FactsBuilder.factCrashWords(optional);

            JsonArray steps = row.getAsJsonArray("fix_steps");
            assertEquals("Pack step one", steps.get(0).getAsString());
            for (JsonElement s : steps) {
                assertFalse(s.getAsString().contains("Narrator"));
            }
            assertEquals("Server tick hang", row.get("title").getAsString());
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    @Test
    void headlineFirstTable() {
        // kind, plain_english, create_issue, primary, expected fix_headline_first
        Object[][] cases = {
                {"watchdog_pregen", null, null, null, true},
                {"watchdog_followup", null, null, null, true},
                {"mod_runtime", null, "contraption_collision", "create", true},
                {"mod_runtime", "A Create contraption got stuck. " + "x".repeat(140), null, "create", true},
                {"mod_runtime", "A Create contraption got stuck", null, "create", false},
                {"mod_runtime", null, null, "create", true},
                {"mod_runtime", null, null, "othermod", false},
                {"mod_load_dependency", null, null, "create", false},
                {"watchdog", "Short plain sentence.", null, null, false},
        };
        for (Object[] c : cases) {
            JsonObject row = new JsonObject();
            row.addProperty("failure_kind", (String) c[0]);
            if (c[1] != null) {
                row.addProperty("plain_english", (String) c[1]);
            }
            if (c[2] != null) {
                row.addProperty("create_issue", (String) c[2]);
            }
            if (c[3] != null) {
                row.addProperty("primary_mod_id", (String) c[3]);
            }
            CrashFixWords.fill(row);
            assertEquals(c[4], row.get("fix_headline_first").getAsBoolean(), String.join("|", c[0] + "", c[1] + "", c[2] + "", c[3] + ""));
        }
        JsonObject withStall = new JsonObject();
        withStall.addProperty("failure_kind", "watchdog");
        withStall.addProperty("stall_mod_id", "chunky");
        CrashFixWords.fill(withStall);
        assertTrue(withStall.get("fix_headline_first").getAsBoolean());
    }

    @Test
    void buildFactsGivesWordsFromFinalPackHints() {
        IntelligencePackCatalog.install(new IntelligencePackSchema.LoadResult(
                "published", "1",
                List.of(new IntelligencePackSchema.Rule(
                        "pack-rule", "crash", "", CrashClassifier.FK_WATCHDOG_FOLLOWUP,
                        "Ignored.", List.of("Pack step from build."))),
                List.of()));
        try {
            JsonObject facts = FactsBuilder.buildFacts(stagingWithPair(), limits());
            JsonObject follow = null;
            for (JsonElement el : facts.getAsJsonObject("optional").getAsJsonArray("crash_summaries")) {
                JsonObject row = el.getAsJsonObject();
                if (CrashClassifier.FK_WATCHDOG_FOLLOWUP.equals(row.get("failure_kind").getAsString())) {
                    follow = row;
                }
            }
            assertNotNull(follow, "pairing should produce a watchdog_followup row");
            assertEquals("Pack step from build.", follow.getAsJsonArray("fix_hints").get(0).getAsString());
            assertEquals("Pack step from build", follow.getAsJsonArray("fix_steps").get(0).getAsString());
            assertTrue(follow.get("fix_headline_first").getAsBoolean());
            assertTrue(follow.has("title") && follow.has("fix_headline"));
        } finally {
            IntelligencePackCatalog.clearActive();
        }
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(
                RulebookService.builtin().current());
    }

    private static JsonObject stagingWithPair() {
        JsonObject staging = new JsonObject();
        JsonObject flags = new JsonObject();
        flags.addProperty("java_running", true);
        staging.add("flags", flags);
        JsonObject mc = new JsonObject();
        mc.addProperty("server_started", "2026-06-03T10:00:00+01:00");
        JsonArray crashes = new JsonArray();
        JsonObject primary = new JsonObject();
        primary.addProperty("file", "crash-create.txt");
        primary.addProperty("time", "2026-06-03T15:00:00+01:00");
        primary.addProperty("exception", "java.lang.NullPointerException");
        primary.addProperty("primary_mod_id", "create");
        crashes.add(primary);
        JsonObject watchdog = new JsonObject();
        watchdog.addProperty("file", "crash-wd.txt");
        watchdog.addProperty("time", "2026-06-03T15:00:45+01:00");
        watchdog.addProperty("exception",
                "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        crashes.add(watchdog);
        mc.add("new_crash_reports", crashes);
        staging.add("minecraft", mc);
        return staging;
    }

    private static JsonObject rowWithUpdateFix(String kind) {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", kind);
        row.addProperty("primary_mod_id", "create");
        JsonObject fix = new JsonObject();
        fix.addProperty("action", "update");
        row.add("mod_fix", fix);
        return row;
    }
}
