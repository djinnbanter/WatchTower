package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CrashFingerprintGrouperTest {

    @Test
    void groupsFixtureWithinCapAndCollapsesWatchdogs() throws Exception {
        JsonArray input = JsonParser.parseString(Files.readString(resolveFixture("grouped-input.json"), StandardCharsets.UTF_8))
                .getAsJsonArray();
        JsonObject expected = JsonParser.parseString(Files.readString(resolveFixture("grouped-expected.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();

        JsonObject result = CrashFingerprintGrouper.group(input, new JsonObject());
        JsonArray groups = result.getAsJsonArray("groups");

        assertTrue(groups.size() <= 12, "groups.size()=" + groups.size());
        assertEquals(input.size(), result.get("count").getAsInt());
        assertEquals(expected.get("unreviewed_groups").getAsInt(), result.get("unreviewed_groups").getAsInt());
        assertEquals(input.size(), result.get("unreviewed").getAsInt());

        Set<String> fingerprints = new HashSet<>();
        int watchdogCount = 0;
        boolean sawCreate = false;
        for (JsonElement el : groups) {
            JsonObject g = el.getAsJsonObject();
            String fp = g.get("fingerprint").getAsString();
            assertTrue(fp.contains("|"), "fingerprint must contain |: " + fp);
            assertEquals(4, fp.split("\\|", -1).length, "fingerprint parts: " + fp);
            fingerprints.add(fp);
            if (fp.startsWith("watchdog|")) {
                watchdogCount = g.get("count").getAsInt();
            }
            if (fp.contains("|create|")) {
                sawCreate = true;
                assertEquals("A mod crashed while the server was running", g.get("label").getAsString());
            }
        }

        assertTrue(watchdogCount >= 5, "identical watchdog rows should collapse");
        assertTrue(sawCreate, "create mod_runtime group should exist");
        assertTrue(fingerprints.contains("watchdog|-|java.lang.Error|-"));
        assertTrue(fingerprints.contains("watchdog_pregen|squaremap|squaremap|squaremap"));
        assertTrue(fingerprints.contains("mod_runtime|create|create|create,neoforge"));
        assertTrue(fingerprints.contains("world_nbt_corrupt|-|java.io.EOFException|-"));

        for (JsonElement el : expected.getAsJsonArray("groups")) {
            String fp = el.getAsJsonObject().get("fingerprint").getAsString();
            assertTrue(fingerprints.contains(fp), "missing expected fingerprint: " + fp);
        }
    }

    private static JsonObject rowWithFrames(String exception, String... mods) {
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", "mod_runtime");
        row.addProperty("exception", exception);
        JsonArray frames = new JsonArray();
        for (String mod : mods) {
            JsonObject f = new JsonObject();
            f.addProperty("mod_id", mod);
            frames.add(f);
        }
        row.add("stack_frames", frames);
        return row;
    }

    @Test
    void topThreeByRankNotAlphabet() {
        JsonObject row = rowWithFrames("java.lang.IllegalStateException: x", "zeta", "alpha", "mid", "beta");
        String fp = CrashFingerprintGrouper.fingerprintOf(row);
        assertEquals("mod_runtime|-|zeta|zeta,alpha,mid", fp);
    }

    @Test
    void byIsExceptionOnlyWithoutSuspect() {
        JsonObject row = rowWithFrames("java.lang.IllegalStateException: x");
        assertEquals("mod_runtime|-|java.lang.IllegalStateException|-", CrashFingerprintGrouper.fingerprintOf(row));
    }

    @Test
    void memberJsonKeepsPairedPrimaryFile() {
        JsonArray input = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-wd.txt");
        row.addProperty("time", "2026-06-03T15:01:00+01:00");
        row.addProperty("failure_kind", CrashClassifier.FK_WATCHDOG_FOLLOWUP);
        row.addProperty("exception", "java.lang.Error: ServerHangWatchdog");
        row.addProperty("incident_id", "inc-crash-create.txt");
        row.addProperty("paired_primary_file", "crash-create.txt");
        row.addProperty("plain_english", "The main server thread stopped responding.");
        input.add(row);

        JsonObject result = CrashFingerprintGrouper.group(input, new JsonObject());
        JsonArray groups = result.getAsJsonArray("groups");
        assertFalse(groups.isEmpty());
        JsonObject member = groups.get(0).getAsJsonObject()
                .getAsJsonArray("members").get(0).getAsJsonObject();
        assertEquals("crash-create.txt", member.get("paired_primary_file").getAsString());
        assertEquals("inc-crash-create.txt", member.get("incident_id").getAsString());
    }

    @Test
    void memberJsonKeepsRuleSource() {
        JsonArray input = new JsonArray();
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-a.txt");
        row.addProperty("time", "2026-06-03T15:01:00+01:00");
        row.addProperty("failure_kind", CrashClassifier.FK_MOD_RUNTIME);
        row.addProperty("exception", "java.lang.NullPointerException");
        row.addProperty("rule_id", "crash.example.demo");
        row.addProperty("rule_source", "local");
        input.add(row);

        JsonObject member = CrashFingerprintGrouper.group(input, new JsonObject())
                .getAsJsonArray("groups").get(0).getAsJsonObject()
                .getAsJsonArray("members").get(0).getAsJsonObject();
        assertEquals("crash.example.demo", member.get("rule_id").getAsString());
        assertEquals("local", member.get("rule_source").getAsString());
    }

    @Test
    void ackKeysReduceUnreviewed() throws Exception {
        JsonArray input = JsonParser.parseString(Files.readString(resolveFixture("grouped-input.json"), StandardCharsets.UTF_8))
                .getAsJsonArray();
        JsonObject acks = new JsonObject();
        acks.add("crash-2026-06-01_10.00.00-server.txt", new JsonObject());
        acks.add("crash-reports/crash-2026-06-01_11.00.00-server.txt", new JsonObject());

        JsonObject result = CrashFingerprintGrouper.group(input, acks);
        assertEquals(input.size() - 2, result.get("unreviewed").getAsInt());

        JsonObject watchdogGroup = null;
        for (JsonElement el : result.getAsJsonArray("groups")) {
            JsonObject g = el.getAsJsonObject();
            if ("watchdog|-|java.lang.Error|-".equals(g.get("fingerprint").getAsString())) {
                watchdogGroup = g;
                break;
            }
        }
        assertNotNull(watchdogGroup);
        assertEquals(3, watchdogGroup.get("unreviewed").getAsInt());
    }

    private static Path resolveFixture(String name) {
        Path cwd = Path.of("").toAbsolutePath();
        Path[] candidates = {
                cwd.resolve("samples/fixtures/crash-inbox").resolve(name),
                cwd.resolve("../samples/fixtures/crash-inbox").resolve(name),
                cwd.resolve("../../samples/fixtures/crash-inbox").resolve(name),
        };
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        Path walked = cwd;
        for (int i = 0; i < 6; i++) {
            if (Files.isDirectory(walked.resolve("samples/fixtures"))) {
                Path hit = walked.resolve("samples/fixtures/crash-inbox").resolve(name);
                if (Files.isRegularFile(hit)) {
                    return hit;
                }
            }
            walked = walked.getParent();
            if (walked == null) {
                break;
            }
        }
        throw new IllegalStateException("fixture not found: " + name + " (cwd=" + cwd + ")");
    }

    private static final java.util.Map<String, String> GROUP_WORDS = new java.util.LinkedHashMap<>();
    static {
        GROUP_WORDS.put("mod_runtime", "A mod crashed while the server was running");
        GROUP_WORDS.put("mod_load_dependency", "A mod is missing a dependency");
        GROUP_WORDS.put("mod_load_failed", "A mod failed to load");
        GROUP_WORDS.put("mod_load_script", "A mod script failed to load");
        GROUP_WORDS.put("mod_load_mixin", "A mod's mixin failed to apply");
        GROUP_WORDS.put("mod_load_mixin_conflict", "Two mods' mixins clash");
        GROUP_WORDS.put("mod_load_duplicate", "The same mod is installed twice");
        GROUP_WORDS.put("mod_load_config", "A mod's config failed to load");
        GROUP_WORDS.put("mod_load_asset", "A mod's data or assets failed to load");
        GROUP_WORDS.put("mod_load_worldgen", "A mod's world generation data failed to load");
        GROUP_WORDS.put("mod_load_compat", "A mod does not support this game or loader version");
        GROUP_WORDS.put("mod_load_ecosystem", "A mod library or loader add-on failed");
        GROUP_WORDS.put("platform_mismatch", "Wrong loader or Minecraft version");
        GROUP_WORDS.put("env_lock", "Another process holds the world or server files");
        GROUP_WORDS.put("world_nbt_corrupt", "Corrupt world data");
        GROUP_WORDS.put("watchdog", "The server stopped responding");
        GROUP_WORDS.put("watchdog_followup", "Crash right after a watchdog stop");
        GROUP_WORDS.put("watchdog_pregen", "The server stopped responding during pregeneration");
        GROUP_WORDS.put("host_resource", "The host ran out of memory or another resource");
        GROUP_WORDS.put("external_kill", "The server was stopped from outside");
        GROUP_WORDS.put("loader", "The loader failed during startup");
        GROUP_WORDS.put("unknown", "Crash with no known cause");
    }

    @Test
    void labelUsesTextKeyForEveryKind() throws Exception {
        int seen = 0;
        for (java.lang.reflect.Field f : CrashClassifier.class.getFields()) {
            if (!f.getName().startsWith("FK_")
                    || !java.lang.reflect.Modifier.isStatic(f.getModifiers())
                    || f.getType() != String.class) {
                continue;
            }
            String kind = (String) f.get(null);
            seen++;
            String label = CrashFingerprintGrouper.labelFor(kind, null, kind + "|x|-|-", null);
            assertFalse(label.contains("_"), kind + " label shows the raw kind: " + label);
            assertNotEquals(kind, label);
            assertNotEquals("text.crash.group." + kind, label);
            assertEquals(GROUP_WORDS.get(kind), label, "words for " + kind);
        }
        assertEquals(GROUP_WORDS.size(), seen, "every FK_ kind has agreed words");
    }

    @Test
    void watchdogLabelIsPlain() {
        assertEquals("The server stopped responding",
                CrashFingerprintGrouper.labelFor("watchdog", null, "watchdog|x|-|-", null));
    }

    @Test
    void ruleTitleStillWins() {
        JsonObject seed = new JsonObject();
        seed.addProperty("title", "Create contraption crash");
        assertEquals("Create contraption crash",
                CrashFingerprintGrouper.labelFor("mod_runtime", null, "mod_runtime|x|-|-", seed));
    }

    @Test
    void otherBucketsUseTextKeys() {
        assertEquals("Other crashes",
                CrashFingerprintGrouper.labelFor("other", null, "other|other|-|-", null));
        assertEquals("Other mod runtime crashes",
                CrashFingerprintGrouper.labelFor("mod_runtime", null, "mod_runtime|other|-|-", null));
    }

    @Test
    void unknownOrBlankKindOtherBucketIsPlainOtherCrashes() {
        assertEquals("Other crashes",
                CrashFingerprintGrouper.labelFor("unknown", null, "unknown|other|-|-", null));
        assertEquals("Other crashes",
                CrashFingerprintGrouper.labelFor("", null, "|other|-|-", null));
        assertEquals("Other crashes",
                CrashFingerprintGrouper.labelFor(null, null, "unknown|other|-|-", null));
    }

    @Test
    void missingTextKeyFallsBackToHumanize() {
        try {
            dev.mcstatus.watchtower.core.rulebook.RulebookText.install(new dev.mcstatus.watchtower.core.rulebook.Rulebook(
                    "old", "1", java.util.List.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Set.of()));
            assertEquals("Loader", CrashFingerprintGrouper.labelFor("loader", null, "loader|x|-|-", null));
            String cross = CrashFingerprintGrouper.labelFor("other", null, "other|other|-|-", null);
            assertEquals("Other", cross);
            assertFalse(cross.contains("text.crash"), cross);
            String perKind = CrashFingerprintGrouper.labelFor("mod_runtime", null, "mod_runtime|other|-|-", null);
            assertEquals("Mod runtime", perKind);
            assertFalse(perKind.contains("text.crash") || perKind.contains("_"), perKind);
        } finally {
            dev.mcstatus.watchtower.core.rulebook.RulebookText.install(
                    dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin().current());
        }
    }

    @Test
    void everyKindHasAGroupTextId() throws Exception {
        for (java.lang.reflect.Field f : CrashClassifier.class.getFields()) {
            if (!f.getName().startsWith("FK_") || f.getType() != String.class) {
                continue;
            }
            String kind = (String) f.get(null);
            assertEquals("text.crash.group." + kind, CrashFingerprintGrouper.GROUP_TEXT_IDS.get(kind), kind);
        }
    }
}
