package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** R13 T16 (Q6): the facts document the Desk reads carries the in-range verdict on each jar dependency. */
class FactsDependencyVerdictTest {

    @Test
    void factsCarryTheVerdictOnEveryDependencyWithARange() throws Exception {
        JsonObject staging = FactsAssemblyCases.serverStaging(
                Path.of("build/facts-dependency-verdict").toAbsolutePath().normalize(), false);
        JsonArray mods = staging.getAsJsonObject("optional").getAsJsonArray("mods");
        JsonObject create = mods.get(0).getAsJsonObject();
        create.addProperty("version", "1.2.0-beta.2");
        JsonObject addon = new JsonObject();
        addon.addProperty("id", "createaddition");
        addon.addProperty("version", "1.4.0");
        JsonArray deps = new JsonArray();
        deps.add(dep("create", "[1.2.0,)"));
        deps.add(dep("create", "[1.1.0,1.3.0)"));
        deps.add(dep("create", "garbage]["));
        addon.add("dependencies", deps);
        mods.add(addon);

        GatheredInputs inputs = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        JsonObject facts = FactsBuilder.build(inputs);

        JsonObject out = null;
        for (var el : facts.getAsJsonObject("optional").getAsJsonArray("mods")) {
            if ("createaddition".equals(el.getAsJsonObject().get("id").getAsString())) {
                out = el.getAsJsonObject();
            }
        }
        assertNotNull(out);
        JsonArray outDeps = out.getAsJsonArray("dependencies");
        assertEquals("no", outDeps.get(0).getAsJsonObject().get("in_range").getAsString(), "1.2.0-beta.2 is before 1.2.0");
        assertEquals("yes", outDeps.get(1).getAsJsonObject().get("in_range").getAsString());
        assertEquals("unknown", outDeps.get(2).getAsJsonObject().get("in_range").getAsString());
    }

    private static JsonObject dep(String id, String range) {
        JsonObject d = new JsonObject();
        d.addProperty("modId", id);
        d.addProperty("mandatory", true);
        d.addProperty("versionRange", range);
        return d;
    }
}
