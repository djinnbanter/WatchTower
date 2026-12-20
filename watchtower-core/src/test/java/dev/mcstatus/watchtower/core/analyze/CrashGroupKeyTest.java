package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** R10 Task 4: the group key follows the rule id, the label follows the title, and rows carry {@code rule_id} only. */
class CrashGroupKeyTest {

    private static final String NPE = "java.lang.NullPointerException: boom";

    private static JsonObject row(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static JsonArray rows(String... json) {
        JsonArray a = new JsonArray();
        for (String j : json) {
            a.add(row(j));
        }
        return a;
    }

    @Test
    void sameKindDifferentRuleDoesNotGroup() {
        JsonObject out = CrashFingerprintGrouper.group(rows(
                "{\"file\":\"a.txt\",\"failure_kind\":\"mod_runtime\",\"rule_id\":\"crash.example.a\","
                        + "\"primary_mod_id\":\"create\",\"exception\":\"" + NPE + "\"}",
                "{\"file\":\"b.txt\",\"failure_kind\":\"mod_runtime\",\"rule_id\":\"crash.example.b\","
                        + "\"primary_mod_id\":\"create\",\"exception\":\"" + NPE + "\"}"), new JsonObject());
        assertEquals(2, out.getAsJsonArray("groups").size());
    }

    @Test
    void sameRuleSameModGroupsTogether() {
        JsonObject out = CrashFingerprintGrouper.group(rows(
                "{\"file\":\"a.txt\",\"failure_kind\":\"mod_runtime\",\"rule_id\":\"crash.example.a\","
                        + "\"primary_mod_id\":\"create\",\"exception\":\"" + NPE + "\"}",
                "{\"file\":\"b.txt\",\"failure_kind\":\"mod_runtime\",\"rule_id\":\"crash.example.a\","
                        + "\"primary_mod_id\":\"create\",\"exception\":\"" + NPE + "\"}"), new JsonObject());
        assertEquals(1, out.getAsJsonArray("groups").size());
    }

    @Test
    void keyStartsWithRuleIdWhenPresent() {
        JsonObject r = row("{\"failure_kind\":\"mod_runtime\",\"rule_id\":\"crash.example.a\","
                + "\"primary_mod_id\":\"create\",\"exception\":\"" + NPE + "\"}");
        assertEquals("crash.example.a|create|java.lang.NullPointerException|-",
                CrashFingerprintGrouper.fingerprintOf(r));
    }

    @Test
    void missingRuleIdKeepsOldKey() {
        // Recorded from the code before this task: kind first, no rule id.
        JsonObject r = row("{\"failure_kind\":\"mod_runtime\",\"primary_mod_id\":\"create\","
                + "\"exception\":\"" + NPE + "\"}");
        assertEquals("mod_runtime|create|java.lang.NullPointerException|-", CrashFingerprintGrouper.fingerprintOf(r));
        JsonObject blank = row("{\"failure_kind\":\"mod_runtime\",\"rule_id\":\"  \",\"primary_mod_id\":\"create\","
                + "\"exception\":\"" + NPE + "\"}");
        assertEquals("mod_runtime|create|java.lang.NullPointerException|-",
                CrashFingerprintGrouper.fingerprintOf(blank));
    }

    @Test
    void rowStoredBeforeR10WithOnlyMatchedRuleIdIsStillRead() {
        JsonObject old = row("{\"file\":\"a.txt\",\"failure_kind\":\"mod_runtime\","
                + "\"matched_rule_id\":\"crash.create.contraption-null-axis\",\"matched_pack_id\":\"builtin\","
                + "\"primary_mod_id\":\"create\",\"exception\":\"" + NPE + "\"}");
        String before = old.toString();
        assertEquals("crash.create.contraption-null-axis|create|java.lang.NullPointerException|-",
                CrashFingerprintGrouper.fingerprintOf(old));
        JsonArray in = new JsonArray();
        in.add(old);
        JsonObject out = CrashFingerprintGrouper.group(in, new JsonObject());
        JsonObject member = out.getAsJsonArray("groups").get(0).getAsJsonObject()
                .getAsJsonArray("members").get(0).getAsJsonObject();
        assertEquals("crash.create.contraption-null-axis", member.get("rule_id").getAsString());
        assertFalse(member.has("matched_rule_id"), "the old key is read, never written");
        assertEquals(before, old.toString(), "the stored row is not changed");
    }

    @Test
    void ruleIdBeatsOldKeyWhenBothPresent() {
        JsonObject r = row("{\"failure_kind\":\"mod_runtime\",\"rule_id\":\"crash.new\","
                + "\"matched_rule_id\":\"crash.old\",\"primary_mod_id\":\"create\"}");
        assertTrue(CrashFingerprintGrouper.fingerprintOf(r).startsWith("crash.new|"));
    }

    @Test
    void labelUsesTitle() {
        JsonObject out = CrashFingerprintGrouper.group(rows(
                "{\"file\":\"a.txt\",\"failure_kind\":\"watchdog_pregen\",\"title\":\"Map pregen stalled the tick\"}",
                "{\"file\":\"b.txt\",\"failure_kind\":\"watchdog\"}"), new JsonObject());
        JsonArray groups = out.getAsJsonArray("groups");
        boolean sawTitle = false;
        boolean sawKind = false;
        for (JsonElement el : groups) {
            String label = el.getAsJsonObject().get("label").getAsString();
            sawTitle |= "Map pregen stalled the tick".equals(label);
            sawKind |= "The server stopped responding".equals(label);
        }
        assertTrue(sawTitle, groups.toString());
        assertTrue(sawKind, groups.toString());
    }

    @Test
    void labelForHasNoOldPhrases() throws Exception {
        Path p = Path.of("src/main/java/dev/mcstatus/watchtower/core/analyze/CrashFingerprintGrouper.java");
        if (!Files.isRegularFile(p)) {
            p = Path.of("watchtower-core").resolve(p);
        }
        String src = Files.readString(p);
        assertFalse(src.contains("Generic tick stall"));
        assertFalse(src.contains("Pregen / map stall"));
        assertFalse(src.contains("Mod crash"));
    }
}
