package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.ModDependencyRange;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** R13 T16 (Q6): the server says whether a dependency's installed version is inside its declared range. */
class ModDependencyRangeTest {

    @Test
    void verdictYesNoUnknown() {
        assertEquals("yes", ModDependencyRange.verdict("[6.0.0,6.1.0)", "6.0.2"));
        assertEquals("no", ModDependencyRange.verdict("[6.0.0,6.1.0)", "6.1.0"));
        assertEquals("no", ModDependencyRange.verdict("[6.0.0,)", "5.1.0"));
        assertEquals("unknown", ModDependencyRange.verdict("not a range at all ][", "6.0.0"));
        assertEquals("unknown", ModDependencyRange.verdict("[6.0.0,)", null));
        assertEquals("unknown", ModDependencyRange.verdict("[6.0.0,)", "?"));
        assertEquals("unknown", ModDependencyRange.verdict(null, "6.0.0"));
        assertEquals("unknown", ModDependencyRange.verdict("  ", "6.0.0"));
        assertEquals("yes", ModDependencyRange.verdict("*", "1.21.1-3.8.2"));
        assertEquals("no", ModDependencyRange.verdict("[1.21.1-3.9.0,)", "1.21.1-3.8.2"));
        assertEquals("yes", ModDependencyRange.verdict("[1.21.1-3.9.0,)", "1.21.1-3.9.0"));
        assertEquals("yes", ModDependencyRange.verdict("[1.2.3]", "1.2.3"));
        assertEquals("no", ModDependencyRange.verdict("[1.2.3]", "1.2.4"));
    }

    @Test
    void betaReadsBeforeTheRelease() {
        assertEquals("no", ModDependencyRange.verdict("[1.2.0,)", "1.2.0-beta.2"));
        assertEquals("yes", ModDependencyRange.verdict("[1.2.0-beta.1,)", "1.2.0-beta.2"));
        assertEquals("yes", ModDependencyRange.verdict("[1.2.0,)", "1.2.0"));
    }

    @Test
    void annotateWritesInRangeOnEveryDependencyWithARange() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.0"));
        mods.add(mod("flywheel", "1.0.2"));
        JsonObject addon = mod("createaddition", "1.4.0",
                dep("create", "[6.0.0,6.1.0)"),
                dep("flywheel", "[1.2.0,)"),
                dep("ponder", "[1.0.0,)"),
                dep("minecraft", null),
                dep("create", "[[[bad"));
        mods.add(addon);

        ModDependencyRange.annotate(mods);

        JsonArray deps = addon.getAsJsonArray("dependencies");
        assertEquals("yes", deps.get(0).getAsJsonObject().get("in_range").getAsString());
        assertEquals("no", deps.get(1).getAsJsonObject().get("in_range").getAsString());
        assertEquals("unknown", deps.get(2).getAsJsonObject().get("in_range").getAsString(), "partner not installed");
        assertFalse(deps.get(3).getAsJsonObject().has("in_range"), "no declared range, nothing to say");
        assertEquals("unknown", deps.get(4).getAsJsonObject().get("in_range").getAsString());
    }

    @Test
    void annotateToleratesOddRows() {
        JsonArray mods = new JsonArray();
        mods.add(new JsonObject());
        JsonObject noDeps = mod("a", "1.0");
        mods.add(noDeps);
        JsonObject oddDeps = mod("b", "1.0");
        oddDeps.addProperty("dependencies", "nope");
        mods.add(oddDeps);
        ModDependencyRange.annotate(mods);
        ModDependencyRange.annotate(null);
        assertFalse(noDeps.has("dependencies"));
    }

    private static JsonObject mod(String id, String version, JsonObject... deps) {
        JsonObject m = new JsonObject();
        m.addProperty("id", id);
        m.addProperty("version", version);
        if (deps.length > 0) {
            JsonArray arr = new JsonArray();
            for (JsonObject d : deps) {
                arr.add(d);
            }
            m.add("dependencies", arr);
        }
        return m;
    }

    private static JsonObject dep(String modId, String range) {
        JsonObject d = new JsonObject();
        d.addProperty("modId", modId);
        d.addProperty("mandatory", true);
        if (range != null) {
            d.addProperty("versionRange", range);
        }
        return d;
    }
}
