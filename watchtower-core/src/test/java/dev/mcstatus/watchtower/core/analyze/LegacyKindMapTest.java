package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LegacyKindMapTest {

    @Test
    void oomMapsOnRead() {
        assertEquals("host_resource", LegacyKindMap.mapStoredKind("oom", false));
        assertEquals("host_resource", LegacyKindMap.mapStoredKind("oom", true));
    }

    @Test
    void modLoadMapsWhenBare() {
        assertEquals("mod_load_dependency", LegacyKindMap.mapStoredKind("mod_load", false));
    }

    @Test
    void modLoadUnknownWhenSpecific() {
        assertEquals("unknown", LegacyKindMap.mapStoredKind("mod_load", true));
    }

    @Test
    void currentKindsAndNullPassThrough() {
        assertEquals("watchdog", LegacyKindMap.mapStoredKind("watchdog", false));
        assertNull(LegacyKindMap.mapStoredKind(null, true));
    }

    @Test
    void doesNotWriteBack() {
        String stored = "{\"file\":\"a.txt\",\"failure_kind\":\"oom\"}";
        JsonObject row = JsonParser.parseString(stored).getAsJsonObject();
        JsonObject mapped = LegacyKindMap.mapRow(row);
        assertEquals("host_resource", mapped.get("failure_kind").getAsString());
        assertEquals("oom", row.get("failure_kind").getAsString(), "input row must not change");
        assertEquals(stored, row.toString());
    }

    @Test
    void mapRowUsesRuleIdAsMoreSpecific() {
        JsonObject bare = JsonParser.parseString("{\"failure_kind\":\"mod_load\"}").getAsJsonObject();
        JsonObject specific = JsonParser.parseString("{\"failure_kind\":\"mod_load\",\"rule_id\":\"crash.x\"}").getAsJsonObject();
        assertEquals("mod_load_dependency", LegacyKindMap.mapRow(bare).get("failure_kind").getAsString());
        assertEquals("unknown", LegacyKindMap.mapRow(specific).get("failure_kind").getAsString());
    }

    @Test
    void matchesSharedFixture() throws Exception {
        JsonArray rows = fixture().getAsJsonArray("rows");
        assertTrue(rows.size() > 20);
        for (JsonElement el : rows) {
            JsonObject r = el.getAsJsonObject();
            String kind = r.get("kind").isJsonNull() ? null : r.get("kind").getAsString();
            boolean specific = nonBlank(r, "rule_id") || nonBlank(r, "matched_rule_id");
            String expected = r.get("expected").isJsonNull() ? null : r.get("expected").getAsString();
            assertEquals(expected, LegacyKindMap.mapStoredKind(kind, specific), r.get("name").getAsString());
        }
    }

    /** mapRow on a full stored row, driven by the shared fixture, with the old key as rows saved before R10 hold it. */
    @Test
    void mapRowMatchesSharedFixture() throws Exception {
        for (JsonElement el : fixture().getAsJsonArray("rows")) {
            JsonObject r = el.getAsJsonObject();
            JsonObject row = new JsonObject();
            row.addProperty("file", "x.txt");
            if (!r.get("kind").isJsonNull()) {
                row.add("failure_kind", r.get("kind"));
            }
            for (String key : new String[] {"rule_id", "matched_rule_id"}) {
                if (r.has(key)) {
                    row.add(key, r.get(key));
                }
            }
            String expected = r.get("expected").isJsonNull() ? null : r.get("expected").getAsString();
            JsonObject mapped = LegacyKindMap.mapRow(row);
            String got = mapped.has("failure_kind") ? mapped.get("failure_kind").getAsString() : null;
            assertEquals(expected, got, "mapRow " + r.get("name").getAsString());
        }
    }

    /** HEAD's FactsBuilder wrote the rule under matched_rule_id, so a real old row looks like this. */
    @Test
    void oldRowWithMatchedRuleIdIsMoreSpecific() {
        JsonObject old = JsonParser.parseString(
                "{\"file\":\"a.txt\",\"failure_kind\":\"mod_load\",\"matched_rule_id\":\"mypack/x\"}").getAsJsonObject();
        assertEquals("unknown", LegacyKindMap.mappedKind(old));
        assertEquals("unknown", LegacyKindMap.mapRow(old).get("failure_kind").getAsString());
    }

    private static boolean nonBlank(JsonObject r, String key) {
        return r.has(key) && r.get(key).isJsonPrimitive() && !r.get(key).getAsString().isBlank();
    }

    @Test
    void fixtureCoversEveryFailureKindConstant() throws Exception {
        Set<String> covered = new HashSet<>();
        for (JsonElement el : fixture().getAsJsonArray("rows")) {
            JsonObject r = el.getAsJsonObject();
            if (!r.get("kind").isJsonNull()) {
                covered.add(r.get("kind").getAsString());
            }
        }
        int seen = 0;
        for (Field f : CrashClassifier.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getName().startsWith("FK_")) {
                seen++;
                String kind = (String) f.get(null);
                assertTrue(covered.contains(kind), "fixture has no row for " + f.getName());
                assertEquals(kind, LegacyKindMap.mapStoredKind(kind, false), f.getName() + " must pass through");
            }
        }
        assertEquals(22, seen); // LL4 task 11: mod_load_failed
    }

    @Test
    void grouperReadsOldKindsButStoredRowsStayOld() {
        JsonArray input = JsonParser.parseString(
                "[{\"file\":\"a.txt\",\"time\":\"2026-01-01T00:00:00Z\",\"failure_kind\":\"oom\",\"exception\":\"java.lang.OutOfMemoryError\"},"
                        + "{\"file\":\"b.txt\",\"time\":\"2026-01-01T00:00:00Z\",\"failure_kind\":\"mod_load\",\"primary_mod_id\":\"sable\"}]")
                .getAsJsonArray();
        String before = input.toString();
        JsonObject result = CrashFingerprintGrouper.group(input, new JsonObject());
        Set<String> kinds = new HashSet<>();
        for (JsonElement g : result.getAsJsonArray("groups")) {
            kinds.add(g.getAsJsonObject().get("failure_kind").getAsString());
        }
        assertEquals(Set.of("host_resource", "mod_load_dependency"), kinds);
        assertEquals(before, input.toString(), "stored rows must not be rewritten");
    }

    private static JsonObject fixture() throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++, dir = dir.getParent()) {
            Path p = dir.resolve("samples/rulebook-conformance/legacy-kind-map.json");
            if (Files.exists(p)) {
                return JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
            }
        }
        fail("legacy-kind-map.json not found");
        return null;
    }
}
