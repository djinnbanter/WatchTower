package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.ModJarMetadataCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModNestingLiveEnrichTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void resetCache() {
        ModJarMetadataCache.get().publish("", List.of());
    }

    @Test
    void foldRunningModsEnrichesFromSessionMetadataCacheWithoutDiskUnzip() {
        ModJarMetadataReader.ModDependency dep = new ModJarMetadataReader.ModDependency(
                "architectury", "required", true, "BOTH", "[13.0,)");
        ModJarMetadataReader.JarInJarEntry nested = new ModJarMetadataReader.JarInJarEntry(
                "flywheel", "1.0.0", "Flywheel", "META-INF/jarjar/flywheel.jar");
        ModJarMetadataReader.ModEntry entry = new ModJarMetadataReader.ModEntry(
                "create",
                "6.0.0",
                "Create",
                "Aesthetic technology",
                "javafml",
                "MOD",
                List.of(dep),
                "create-6.0.0.jar",
                true,
                "forge_in_neoforge_jar",
                List.of("create.mixins.json"),
                List.of(nested));
        ModJarMetadataCache.get().publish("fp-1", List.of(entry));

        JsonArray running = new JsonArray();
        JsonObject create = new JsonObject();
        create.addProperty("id", "create");
        create.addProperty("version", "6.0.0");
        create.addProperty("display_name", "Create");
        running.add(create);

        JsonObject fly = new JsonObject();
        fly.addProperty("id", "flywheel");
        fly.addProperty("version", "1.0.0");
        fly.addProperty("nested", true);
        fly.addProperty("parent_jar", "create-6.0.0.jar");
        running.add(fly);

        // No mods/ directory created on disk; must enrich strictly from ModJarMetadataCache.
        ModNesting.foldRunningMods(running, tempDir);

        assertEquals(1, running.size());
        JsonObject enriched = running.get(0).getAsJsonObject();
        assertEquals("create-6.0.0.jar", enriched.get("jar_file").getAsString());
        assertFalse(enriched.get("disabled").getAsBoolean());
        assertEquals("MOD", enriched.get("mod_type").getAsString());
        assertEquals("Aesthetic technology", enriched.get("description").getAsString());
        assertTrue(enriched.get("is_mcreator").getAsBoolean());
        assertEquals("forge_in_neoforge_jar", enriched.get("loader_hint").getAsString());
        assertEquals(1, enriched.getAsJsonArray("dependencies").size());
        assertEquals("architectury",
                enriched.getAsJsonArray("dependencies").get(0).getAsJsonObject().get("modId").getAsString());
        assertEquals("create.mixins.json",
                enriched.getAsJsonArray("mixin_configs").get(0).getAsString());
        assertEquals("flywheel",
                enriched.getAsJsonArray("nested_mod_ids").get(0).getAsString());
        assertEquals(1, enriched.getAsJsonArray("jar_in_jar").size());
    }
}
