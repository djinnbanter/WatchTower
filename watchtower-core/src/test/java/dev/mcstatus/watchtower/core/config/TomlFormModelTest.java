package dev.mcstatus.watchtower.core.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TomlFormModelTest {

    private static Path fixture(String name) {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path p : new Path[]{
                cwd.resolve("samples/fixtures/mod-config-form").resolve(name),
                cwd.resolve("../samples/fixtures/mod-config-form").resolve(name),
                cwd.resolve("../../samples/fixtures/mod-config-form").resolve(name)
        }) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("fixture missing: " + name);
    }

    private static JsonObject findByPath(JsonArray fields, String path) {
        for (JsonElement el : fields) {
            JsonObject o = el.getAsJsonObject();
            if (path.equals(o.get("path").getAsString())) {
                return o;
            }
            if (o.has("children") && o.get("children").isJsonArray()) {
                JsonObject nested = findByPath(o.getAsJsonArray("children"), path);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static Map<String, String> leafValues(JsonArray fields) {
        Map<String, String> out = new HashMap<>();
        collectLeaves(fields, out);
        return out;
    }

    private static void collectLeaves(JsonArray fields, Map<String, String> out) {
        for (JsonElement el : fields) {
            JsonObject o = el.getAsJsonObject();
            String kind = o.get("kind").getAsString();
            if ("table".equals(kind)) {
                collectLeaves(o.getAsJsonArray("children"), out);
            } else {
                out.put(o.get("path").getAsString(), o.get("value").toString());
            }
        }
    }

    @Test
    void parseSimpleOffersForm() throws Exception {
        String toml = Files.readString(fixture("simple.toml"));
        var r = TomlFormModel.parse(toml);
        assertTrue(r.formOk());
        assertFalse(r.fields().isEmpty());
        assertEquals("true", leafValues(r.fields()).get("enabled"));
    }

    @Test
    void badTomlFallsBack() throws Exception {
        String toml = Files.readString(fixture("bad.toml"));
        var r = TomlFormModel.parse(toml);
        assertFalse(r.formOk());
        assertFalse(r.warnings().isEmpty());
    }

    @Test
    void roundTripNestedValues() {
        String toml = """
                [recipes]
                bulkPressing = false
                maxFireworkIngredientsInCrafter = 9
                """;
        var r = TomlFormModel.parse(toml);
        assertTrue(r.formOk());
        String out = TomlFormModel.serialize(r.fields());
        var again = TomlFormModel.parse(out);
        assertTrue(again.formOk());
        assertEquals(leafValues(r.fields()), leafValues(again.fields()));
    }

    @Test
    void hintsFromDefaultComment() {
        String toml = """
                # Default: 20
                # Range: > 5
                tickrateSyncTimer = 20
                """;
        var r = TomlFormModel.parse(toml);
        assertTrue(r.formOk());
        JsonObject leaf = findByPath(r.fields(), "tickrateSyncTimer");
        assertTrue(leaf != null);
        assertTrue(leaf.get("hint").getAsString().contains("Default"));
    }

    @Test
    void nestedCommentsFixtureParses() throws Exception {
        String toml = Files.readString(fixture("nested-comments.toml"));
        var r = TomlFormModel.parse(toml);
        assertTrue(r.formOk());
        JsonObject leaf = findByPath(r.fields(), "recipes.maxFireworkIngredientsInCrafter");
        assertTrue(leaf != null);
        assertEquals(9, leaf.get("value").getAsInt());
        assertTrue(leaf.has("hint") && leaf.get("hint").getAsString().contains("Default"));
    }

    @Test
    void applyValuesPreservesLayoutAndComments() {
        String original = """
                #.
                # NightConfig style header
                #.

                [general]
                # Default: true
                enabled = true # keep me
                name = "alpha"

                [general.limits]
                  max = 10
                """;
        var r = TomlFormModel.parse(original);
        assertTrue(r.formOk());
        JsonObject enabled = findByPath(r.fields(), "general.enabled");
        assertTrue(enabled != null);
        enabled.addProperty("value", false);

        String out = TomlFormModel.applyValues(original, r.fields());
        assertTrue(out.startsWith("#."));
        assertTrue(out.contains("# NightConfig style header"));
        assertTrue(out.contains("enabled = false # keep me"));
        assertTrue(out.contains("name = \"alpha\""));
        assertTrue(out.contains("  max = 10"));
        assertFalse(out.contains("WatchTower form rewrite"));

        String[] a = original.split("\\R", -1);
        String[] b = out.split("\\R", -1);
        assertEquals(a.length, b.length);
        int diffs = 0;
        for (int i = 0; i < a.length; i++) {
            if (!a[i].equals(b[i])) {
                diffs++;
                assertTrue(b[i].contains("enabled = false"));
            }
        }
        assertEquals(1, diffs);
    }

    @Test
    void applyValuesNoOpKeepsBytes() {
        String original = "[x]\ny = 1\n";
        var r = TomlFormModel.parse(original);
        assertTrue(r.formOk());
        assertEquals(original, TomlFormModel.applyValues(original, r.fields()));
    }

    private static void assertRefused(String toml, String reason) {
        var r = TomlFormModel.parse(toml);
        assertFalse(r.formOk(), toml);
        assertTrue(r.fields().isEmpty());
        assertTrue(r.warnings().contains("unsupported_structure: " + reason), r.warnings().toString());
    }

    @Test
    void refusesArrayOfTables() {
        assertRefused("[[items]]\nname = \"a\"\n", "array_of_tables");
    }

    @Test
    void refusesMultilineStrings() {
        assertRefused("s = \"\"\"\nline\n\"\"\"\n", "multiline_string");
        assertRefused("s = '''\nline\n'''\n", "multiline_string");
    }

    @Test
    void refusesInlineTables() {
        assertRefused("t = { a = 1 }\n", "inline_table");
        assertRefused("l = [1, { a = 2 }]\n", "inline_table");
    }

    @Test
    void refusesBigIntegers() {
        assertRefused("n = 9007199254740993\n", "big_integer");
        assertRefused("n = -9007199254740993\n", "big_integer");
    }

    @Test
    void refusesDuplicateKeys() {
        assertRefused("a = 1\na = 2\n", "duplicate_key");
        assertRefused("[x]\na = 1\n[x]\nb = 2\n", "duplicate_key");
    }

    @Test
    void refusesHeadersAndKeysTheModelDoesNotCover() {
        assertRefused("[\"a.b\"]\nc = 1\n", "dotted_header");
        assertRefused("[a.\"b c\"]\nc = 1\n", "dotted_header");
        assertRefused("[a..b]\nc = 1\n", "dotted_header");
        assertRefused("a.b = 1\n", "dotted_header");
    }

    @Test
    void refusesMultilineArrays() {
        assertRefused("l = [\n  1,\n  2,\n]\n", "multiline_array");
    }

    @Test
    void doesNotRefuseLookalikes() {
        assertTrue(TomlFormModel.parse("l = [[1, 2], [3]]\n").formOk());
        assertTrue(TomlFormModel.parse("s = \"see [[docs]]\"\n").formOk());
        assertTrue(TomlFormModel.parse("# [[not a table]]\na = 1\n").formOk());
        assertTrue(TomlFormModel.parse("s = \"a {b}\"\n").formOk());
        assertTrue(TomlFormModel.parse("n = 9007199254740991\n").formOk());
        assertTrue(TomlFormModel.parse("[a.b]\nc = 1\n").formOk());
    }

    @Test
    void applyValuesRefusesAFileTheFormCannotRoundTrip() {
        String original = "l = [\n 1,\n]\nx = 1\n";
        var fields = new JsonArray();
        var leaf = new JsonObject();
        leaf.addProperty("kind", "integer");
        leaf.addProperty("key", "x");
        leaf.addProperty("path", "x");
        leaf.addProperty("section", "");
        leaf.addProperty("value", 2);
        fields.add(leaf);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> TomlFormModel.applyValues(original, fields));
    }

    @Test
    void applyValuesKeepsMixedLineEndingsAndTypedNumber() {
        String original = "# c\r\na = 1.0\r\nb = 2\nc = 3 # note\r\n";
        var r = TomlFormModel.parse(original);
        assertTrue(r.formOk());
        assertEquals(original, TomlFormModel.applyValues(original, r.fields()));
        findByPath(r.fields(), "b").addProperty("value", 9);
        assertEquals("# c\r\na = 1.0\r\nb = 9\nc = 3 # note\r\n", TomlFormModel.applyValues(original, r.fields()));
        JsonObject a = findByPath(r.fields(), "a");
        a.addProperty("value", 2.5);
        a.addProperty("raw", "2.50");
        assertEquals("# c\r\na = 2.50\r\nb = 9\nc = 3 # note\r\n", TomlFormModel.applyValues(original, r.fields()));
    }

    @Test
    void applyValuesEscapesEditedStringsAndKeepsCommentSpacing() {
        String original = "s = \"a\"\t#x\np = \"q\\\\\" # c\n";
        var r = TomlFormModel.parse(original);
        assertTrue(r.formOk());
        findByPath(r.fields(), "s").addProperty("value", "x\ny\t\"z\"\\");
        findByPath(r.fields(), "p").addProperty("value", "r");
        assertEquals("s = \"x\\ny\\t\\\"z\\\"\\\\\"\t#x\np = \"r\" # c\n", TomlFormModel.applyValues(original, r.fields()));
    }

    private static JsonObject parityTable() throws Exception {
        return com.google.gson.JsonParser.parseString(Files.readString(fixture("form-parity.json"))).getAsJsonObject();
    }

    @Test
    void parityTableFilesAgreeWithTheDesk() throws Exception {
        for (JsonElement el : parityTable().getAsJsonArray("files")) {
            JsonObject row = el.getAsJsonObject();
            String toml = row.get("toml").getAsString();
            var r = TomlFormModel.parse(toml);
            assertEquals(row.get("ok").getAsBoolean(), r.formOk(), toml + " -> " + r.warnings());
            if (row.has("reason")) {
                assertTrue(r.warnings().contains("unsupported_structure: " + row.get("reason").getAsString()), toml);
            }
            if (r.formOk()) {
                assertEquals(toml, TomlFormModel.applyValues(toml, r.fields()), "untouched bytes: " + toml);
            }
        }
    }

    @Test
    void parityTableNumbersAgreeWithTheDesk() throws Exception {
        for (JsonElement el : parityTable().getAsJsonArray("numbers")) {
            JsonObject row = el.getAsJsonObject();
            String kind = row.get("kind").getAsString();
            String text = row.get("text").getAsString();
            boolean ok = row.get("ok").getAsBoolean();
            String original = "integer".equals(kind) ? "a = 1\n" : "a = 1.5\n";
            var r = TomlFormModel.parse(original);
            JsonObject a = findByPath(r.fields(), "a");
            a.addProperty("value", 42);
            a.addProperty("raw", text);
            String label = kind + " " + text;
            if (!ok) {
                org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                        () -> TomlFormModel.applyValues(original, r.fields()), label);
            } else {
                boolean wholeFloat = "number".equals(kind) && text.trim().matches("[+-]?(?:0|[1-9](?:_?\\d)*)");
                assertEquals("a = " + text.trim() + (wholeFloat ? ".0" : "") + "\n",
                        TomlFormModel.applyValues(original, r.fields()), label);
            }
        }
    }

    @Test
    void integerFieldRefusesAFractionalApiValue() {
        String original = "a = 1\n";
        var r = TomlFormModel.parse(original);
        findByPath(r.fields(), "a").addProperty("value", 2.5);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> TomlFormModel.applyValues(original, r.fields()));
    }

}
