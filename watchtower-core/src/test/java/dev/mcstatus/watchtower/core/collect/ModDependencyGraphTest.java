package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.ModDependencyGraph;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ModDependencyGraphTest {

    @Test
    void toTreeNestsDependentsAndDependencies() {
        JsonArray mods = new JsonArray();
        mods.add(modWithDeps("create", "somecorelib"));
        mods.add(mod("somecorelib"));
        mods.add(modWithDeps("railways", "create"));

        ModDependencyGraph graph = ModDependencyGraph.fromMods(mods);
        assertEquals(1, graph.dependentsCount("create"));
        assertEquals(List.of("railways"), graph.dependentsOf("create"));

        JsonObject dependents = graph.toTree("create", ModDependencyGraph.Direction.DEPENDENTS, 6);
        assertEquals("create", dependents.get("mod_id").getAsString());
        assertEquals(1, dependents.getAsJsonArray("children").size());
        assertEquals("railways", dependents.getAsJsonArray("children").get(0).getAsJsonObject()
                .get("mod_id").getAsString());

        JsonObject dependencies = graph.toTree("create", ModDependencyGraph.Direction.DEPENDENCIES, 6);
        assertEquals(1, dependencies.getAsJsonArray("children").size());
        assertEquals("somecorelib", dependencies.getAsJsonArray("children").get(0).getAsJsonObject()
                .get("mod_id").getAsString());
    }

    @Test
    void toTreeGuardsCyclesAndDepth() {
        JsonArray mods = new JsonArray();
        mods.add(modWithDeps("a", "b"));
        mods.add(modWithDeps("b", "a"));
        ModDependencyGraph graph = ModDependencyGraph.fromMods(mods);

        JsonObject tree = graph.toTree("a", ModDependencyGraph.Direction.DEPENDENCIES, 6);
        JsonObject child = tree.getAsJsonArray("children").get(0).getAsJsonObject();
        assertEquals("b", child.get("mod_id").getAsString());
        // Cycle A→B→A must not recurse forever; visited set prevents re-adding a under b.
        assertEquals(0, child.getAsJsonArray("children").size());

        JsonObject shallow = graph.toTree("a", ModDependencyGraph.Direction.DEPENDENCIES, 0);
        assertEquals(0, shallow.getAsJsonArray("children").size());
    }

    @Test
    void incompatibleAndDiscouragedAreNeverMandatoryAndPreserveType() {
        JsonArray mods = new JsonArray();
        JsonObject create = mod("create");
        JsonArray deps = new JsonArray();
        JsonObject palladium = new JsonObject();
        palladium.addProperty("modId", "palladium");
        palladium.addProperty("type", "incompatible");
        palladium.addProperty("mandatory", true);
        deps.add(palladium);
        JsonObject radium = new JsonObject();
        radium.addProperty("modId", "radium");
        radium.addProperty("type", "discouraged");
        deps.add(radium);
        JsonObject flywheel = new JsonObject();
        flywheel.addProperty("modId", "flywheel");
        flywheel.addProperty("type", "required");
        deps.add(flywheel);
        create.add("dependencies", deps);
        mods.add(create);
        mods.add(mod("palladium"));
        mods.add(mod("radium"));
        mods.add(mod("flywheel"));

        ModDependencyGraph graph = ModDependencyGraph.fromMods(mods);
        assertEquals(List.of(), graph.dependentsOf("palladium"));
        assertEquals(List.of(), graph.dependentsOf("radium"));
        assertEquals(List.of("create"), graph.dependentsOf("flywheel"));
        assertFalse(graph.expandProtected(Set.of("create"), 4).contains("palladium"));
        assertFalse(graph.expandProtected(Set.of("create"), 4).contains("radium"));

        JsonObject tree = graph.toTree("create", ModDependencyGraph.Direction.DEPENDENCIES, 2);
        var children = tree.getAsJsonArray("children");
        assertEquals(3, children.size());
        for (var el : children) {
            JsonObject c = el.getAsJsonObject();
            if ("palladium".equals(c.get("mod_id").getAsString())) {
                assertFalse(c.get("mandatory").getAsBoolean());
                assertEquals("incompatible", c.get("type").getAsString());
            } else if ("radium".equals(c.get("mod_id").getAsString())) {
                assertFalse(c.get("mandatory").getAsBoolean());
                assertEquals("discouraged", c.get("type").getAsString());
            }
        }
    }

    private static JsonObject mod(String id) {
        JsonObject m = new JsonObject();
        m.addProperty("id", id);
        m.addProperty("version", "1.0");
        return m;
    }

    private static JsonObject modWithDeps(String id, String... deps) {
        JsonObject m = mod(id);
        JsonArray arr = new JsonArray();
        for (String depId : deps) {
            JsonObject d = new JsonObject();
            d.addProperty("modId", depId);
            d.addProperty("mandatory", true);
            arr.add(d);
        }
        m.add("dependencies", arr);
        return m;
    }
}
