package dev.mcstatus.watchtower.core.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B4: the form model keeps each setting's comment, default, range and allowed values. */
class TomlFormCommentsTest {

    private static JsonObject find(JsonArray fields, String path) {
        for (JsonElement el : fields) {
            JsonObject o = el.getAsJsonObject();
            if (path.equals(o.get("path").getAsString())) {
                return o;
            }
            if (o.has("children")) {
                JsonObject hit = find(o.getAsJsonArray("children"), path);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static JsonObject leaf(String toml, String path) {
        var r = TomlFormModel.parse(toml);
        assertTrue(r.formOk(), r.warnings().toString());
        JsonObject o = find(r.fields(), path);
        assertNotNull(o, path);
        return o;
    }

    @Test
    void keepsPlainCommentAboveSetting() {
        JsonObject o = leaf("""
                [general]
                	#Whether the press works on whole stacks.
                	bulkPressing = false
                """, "general.bulkPressing");
        assertEquals("Whether the press works on whole stacks.", o.get("comment").getAsString());
        assertFalse(o.has("default"));
        assertFalse(o.has("range"));
        assertFalse(o.has("allowed"));
    }

    @Test
    void splitsDefaultAndRangeFromTheDescription() {
        JsonObject o = leaf("""
                [recipes]
                	#.
                	#The maximum amount of ingredients for a firework.
                	# Default: 9
                	# Range: 1 ~ 81
                	maxFirework = 9
                """, "recipes.maxFirework");
        assertEquals("The maximum amount of ingredients for a firework.", o.get("comment").getAsString());
        assertEquals("9", o.get("default").getAsString());
        JsonObject range = o.getAsJsonObject("range");
        assertEquals("1", range.get("min").getAsString());
        assertEquals("81", range.get("max").getAsString());
        assertEquals("1 ~ 81", range.get("text").getAsString());
        // the old joined hint stays for older readers
        assertTrue(o.get("hint").getAsString().contains("Default"));
    }

    @Test
    void openEndedRanges() {
        JsonObject gt = leaf("# Range: > 1\nmaxA = 9\n", "maxA").getAsJsonObject("range");
        assertEquals("1", gt.get("min").getAsString());
        assertTrue(gt.get("min_open").getAsBoolean());
        assertFalse(gt.has("max"));
        JsonObject lt = leaf("# Range: < 100\nmaxB = 9\n", "maxB").getAsJsonObject("range");
        assertEquals("100", lt.get("max").getAsString());
        assertTrue(lt.get("max_open").getAsBoolean());
        assertFalse(lt.has("min"));
        JsonObject ge = leaf("# Range: >= 0.5\nmaxC = 1.0\n", "maxC").getAsJsonObject("range");
        assertEquals("0.5", ge.get("min").getAsString());
        assertFalse(ge.has("min_open"));
    }

    @Test
    void floatRangeWithNegatives() {
        JsonObject r = leaf("# Range: -1.5 ~ 2.5\nx = 0.5\n", "x").getAsJsonObject("range");
        assertEquals("-1.5", r.get("min").getAsString());
        assertEquals("2.5", r.get("max").getAsString());
    }

    @Test
    void allowedValuesBecomeAList() {
        JsonObject o = leaf("""
                #Which mode to use.
                #Allowed Values: PEACEFUL, NORMAL, HARD
                mode = "NORMAL"
                """, "mode");
        assertEquals("Which mode to use.", o.get("comment").getAsString());
        JsonArray allowed = o.getAsJsonArray("allowed");
        assertEquals(3, allowed.size());
        assertEquals("PEACEFUL", allowed.get(0).getAsString());
        assertEquals("HARD", allowed.get(2).getAsString());
    }

    @Test
    void multiLineCommentKeepsLineBreaks() {
        JsonObject o = leaf("""
                #First line of the description.
                #Second line with more detail.
                # Default: 20
                tick = 20
                """, "tick");
        assertEquals("First line of the description.\nSecond line with more detail.",
                o.get("comment").getAsString());
        assertEquals("20", o.get("default").getAsString());
    }

    @Test
    void commentBelongsOnlyToTheNextKey() {
        var r = TomlFormModel.parse("""
                #About a.
                a = 1
                b = 2
                """);
        assertEquals("About a.", find(r.fields(), "a").get("comment").getAsString());
        assertFalse(find(r.fields(), "b").has("comment"));
    }

    @Test
    void blankLineDropsAStrayComment() {
        var r = TomlFormModel.parse("""
                #Stray note about the whole file.

                a = 1
                """);
        assertFalse(find(r.fields(), "a").has("comment"));
    }

    @Test
    void sectionCommentSitsAboveTheTableHeader() {
        var r = TomlFormModel.parse("""
                #.
                #Packmakers' control panel for internal recipe compat
                [recipes]
                	#Allow bulk work.
                	bulk = true
                """);
        JsonObject table = find(r.fields(), "recipes");
        assertEquals("Packmakers' control panel for internal recipe compat", table.get("comment").getAsString());
        assertEquals("Allow bulk work.", find(r.fields(), "recipes.bulk").get("comment").getAsString());
    }

    @Test
    void sectionWithoutCommentHasNone() {
        var r = TomlFormModel.parse("[a]\nx = 1\n");
        assertFalse(find(r.fields(), "a").has("comment"));
    }

    @Test
    void arraysAndQuotedStringsKeepTheirComments() {
        var r = TomlFormModel.parse("""
                #Blocks that never break.
                #Default: ["minecraft:bedrock", "minecraft:barrier"]
                unbreakable = ["minecraft:bedrock"]
                #Greeting shown on join.
                #Default: "Hello there"
                greeting = "Hello # there"
                """);
        JsonObject arr = find(r.fields(), "unbreakable");
        assertEquals("Blocks that never break.", arr.get("comment").getAsString());
        assertEquals("[\"minecraft:bedrock\", \"minecraft:barrier\"]", arr.get("default").getAsString());
        JsonObject str = find(r.fields(), "greeting");
        assertEquals("\"Hello there\"", str.get("default").getAsString());
        assertEquals("Hello # there", str.get("value").getAsString());
    }

    @Test
    void decorativeDotLinesAreIgnored() {
        JsonObject o = leaf("#.\n#.\nx = 1\n", "x");
        assertFalse(o.has("comment"));
    }

    @Test
    void commentsDoNotChangeTheSavedFile() {
        String original = """
                #.
                #Section about stuff
                [s]
                	#Describe a.
                	# Default: 1
                	# Range: 0 ~ 5
                	a = 1 # inline
                """;
        var r = TomlFormModel.parse(original);
        find(r.fields(), "s.a").addProperty("value", 4);
        String out = TomlFormModel.applyValues(original, r.fields());
        assertEquals(original.replace("a = 1 # inline", "a = 4 # inline"), out);
    }

    // Gate-fix, review M6: a header with a trailing comment, and array lines that start with a bracket.
    @Test
    void aSectionHeaderWithATrailingCommentKeepsItsName() {
        JsonObject o = leaf("""
                [general] # tweaks
                	#Whether the press works on whole stacks.
                	bulkPressing = false
                """, "general.bulkPressing");
        assertEquals("Whether the press works on whole stacks.", o.get("comment").getAsString());
    }

    @Test
    void aMultiLineArrayWhoseLinesStartWithABracketIsNotASection() {
        // The comment reader is tested on its own: the form may not show an array at all.
        TomlFormModel.Meta meta = TomlFormModel.extractMeta("""
                [general]
                	#Pairs of values.
                	pairs = [
                	[1, 2],
                	[3, 4]
                	]
                	#Whether the press works on whole stacks.
                	bulkPressing = false
                """);
        assertEquals(java.util.List.of("Whether the press works on whole stacks."),
                meta.leaves.get("general.bulkPressing").comment);
        assertFalse(meta.leaves.containsKey("1, 2],"), meta.leaves.keySet().toString());
    }
}
