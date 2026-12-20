package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModVersionRequirementsCacheTest {

    @Test
    void recordAndLoadRoundTripPersistsRangesAndDependencies(@TempDir Path dir) throws Exception {
        Path wt = dir.resolve("watchtower");
        ModJarMetadataReader.ModEntry parsed = new ModJarMetadataReader.ModEntry(
                "create",
                "6.0.6",
                "Create",
                null,
                "javafml",
                null,
                List.of(
                        new ModJarMetadataReader.ModDependency("minecraft", "required", true, "BOTH", "[1.21.1]"),
                        new ModJarMetadataReader.ModDependency("neoforge", "required", true, "BOTH", "[21.1.0,)"),
                        new ModJarMetadataReader.ModDependency("flywheel", "required", true, "BOTH", "[1.0.2,)"),
                        new ModJarMetadataReader.ModDependency("jei", "optional", false, "CLIENT", "[19.0,)")),
                "create-6.0.6.jar",
                false,
                null);

        ModVersionRequirementsCache.record(wt, "ver_create_606", parsed);

        Path cacheFile = wt.resolve(ModVersionRequirementsCache.FILENAME);
        assertTrue(Files.isRegularFile(cacheFile));

        JsonObject json = JsonParser.parseString(Files.readString(cacheFile, StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject rawEntry = json.getAsJsonObject("entries").getAsJsonObject("ver_create_606");
        assertNotNull(rawEntry.get("checked_at").getAsString());
        assertEquals("create", rawEntry.get("mod_id").getAsString());
        assertEquals("6.0.6", rawEntry.get("version").getAsString());
        assertEquals("[1.21.1]", rawEntry.get("minecraft_range").getAsString());
        assertEquals("[21.1.0,)", rawEntry.get("neoforge_range").getAsString());
        JsonArray rawDeps = rawEntry.getAsJsonArray("dependencies");
        assertEquals(4, rawDeps.size());
        assertEquals("flywheel", rawDeps.get(2).getAsJsonObject().get("mod_id").getAsString());
        assertEquals("[1.0.2,)", rawDeps.get(2).getAsJsonObject().get("version_range").getAsString());

        Map<String, ModVersionRequirementsCache.Entry> loaded = ModVersionRequirementsCache.load(wt);
        assertEquals(1, loaded.size());
        ModVersionRequirementsCache.Entry entry = loaded.get("ver_create_606");
        assertNotNull(entry);
        assertEquals("create", entry.modId());
        assertEquals("6.0.6", entry.version());
        assertEquals("[1.21.1]", entry.minecraftRange());
        assertEquals("[21.1.0,)", entry.neoforgeRange());
        assertEquals(4, entry.dependencies().size());
        assertEquals("[1.0.2,)", entry.dependencies().get(2).versionRange());
        assertFalseOrOptional(entry.dependencies().get(3));
    }

    private static void assertFalseOrOptional(ModJarMetadataReader.ModDependency dep) {
        assertEquals("optional", dep.type());
        assertEquals("CLIENT", dep.side());
        assertEquals(false, dep.mandatory());
    }

    @Test
    void saveAndLoadPreservesMultipleEntriesAndHandlesCorruptFile(@TempDir Path dir) throws Exception {
        Path wt = dir.resolve("watchtower");
        Map<String, ModVersionRequirementsCache.Entry> map = new LinkedHashMap<>();
        map.put("v1", new ModVersionRequirementsCache.Entry(
                "2026-12-17T00:00:00Z", "modA", "1.0", "[1.21.1]", "[21.1,)", List.of()));
        map.put("v2", new ModVersionRequirementsCache.Entry(
                "2026-12-17T00:01:00Z", "modB", "2.0", "[1.21.1]", "[21.1,)",
                List.of(new ModJarMetadataReader.ModDependency("lib", "required", true, "BOTH", "[2.0,)"))));
        ModVersionRequirementsCache.save(wt, map);

        Map<String, ModVersionRequirementsCache.Entry> loaded = ModVersionRequirementsCache.load(wt);
        assertEquals(2, loaded.size());
        assertEquals("modB", loaded.get("v2").modId());
        assertEquals("[2.0,)", loaded.get("v2").dependencies().get(0).versionRange());

        Files.writeString(wt.resolve(ModVersionRequirementsCache.FILENAME), "{not-valid-json", StandardCharsets.UTF_8);
        assertTrue(ModVersionRequirementsCache.load(wt).isEmpty());
        assertTrue(ModVersionRequirementsCache.load(dir.resolve("missing")).isEmpty());
    }
}
