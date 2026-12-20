package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.collect.mods.ModNesting;
import dev.mcstatus.watchtower.core.collect.snapshot.ExtrasCollector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModJarMetadataCacheTest {

    @AfterEach
    void reset() {
        ModJarMetadataCache.get().resetForTests();
    }

    @Test
    void fingerprint_stable_for_same_jars(@TempDir Path mods) throws Exception {
        Path jar = mods.resolve("a.jar");
        Files.write(jar, new byte[]{1, 2, 3});
        String a = ModJarMetadataCache.fingerprintModsDir(mods);
        String b = ModJarMetadataCache.fingerprintModsDir(mods);
        assertEquals(a, b);
        assertTrue(a.contains("a.jar"));
    }

    @Test
    void cold_snapshot_is_empty_not_null() {
        ModJarMetadataCache.get().resetForTests();
        var s = ModJarMetadataCache.get().snapshot();
        assertFalse(s.ready());
        assertTrue(s.entries().isEmpty());
        assertTrue(ModJarMetadataCache.get().nestedIdToParentJar().isEmpty());
    }

    @Test
    void publish_then_invalidate_keeps_last_good() {
        ModJarMetadataCache cache = ModJarMetadataCache.get();
        cache.resetForTests();
        var nested = List.of(new ModJarMetadataReader.JarInJarEntry(
                "child", "1", "Child", "META-INF/jars/c.jar"));
        var parent = new ModJarMetadataReader.ModEntry(
                "parent", "1", "Parent", null, "neoforge", null, List.of(),
                "parent.jar", false, null, List.of(), nested);
        cache.publish("fp1", List.of(parent));
        assertEquals("parent.jar", cache.nestedIdToParentJar().get("child"));
        cache.invalidate("mutate");
        assertTrue(cache.isDirty());
        assertEquals("parent.jar", cache.nestedIdToParentJar().get("child"));
    }

    @Test
    void nestedIdToParentJar_cold_returns_empty_without_throwing() {
        ModJarMetadataCache.get().resetForTests();
        assertTrue(ModJarMetadataReader.nestedIdToParentJar(
                Path.of("definitely-missing-" + System.nanoTime()).toString()).isEmpty());
    }

    @Test
    void publish_stores_the_top_level_jar_count_without_disabled_jars(@TempDir Path mods) throws Exception {
        ModJarMetadataCache cache = ModJarMetadataCache.get();
        cache.resetForTests();
        assertEquals(0, cache.topLevelJarCount(), "before the first publish the count is 0");
        assertFalse(cache.jarCountKnown(), "0 before the first publish means not counted yet, not an empty folder");

        Files.write(mods.resolve("a.jar"), new byte[]{1});
        Files.write(mods.resolve("B.JAR"), new byte[]{1, 2});
        Files.write(mods.resolve("c.jar.disabled"), new byte[]{1, 2, 3});
        Files.write(mods.resolve("notes.txt"), new byte[]{1});
        Files.createDirectory(mods.resolve("folder.jar"));

        cache.publish(ModJarMetadataCache.fingerprintModsDir(mods), List.of());
        assertEquals(2, cache.topLevelJarCount());
        assertTrue(cache.jarCountKnown());
    }

    @Test
    void jar_count_is_published_before_the_jars_are_read(@TempDir Path mods) throws Exception {
        ModJarMetadataCache cache = ModJarMetadataCache.get();
        cache.resetForTests();
        Files.write(mods.resolve("a.jar"), new byte[]{1});
        Files.write(mods.resolve("b.jar"), new byte[]{1, 2});
        Files.write(mods.resolve("c.jar.disabled"), new byte[]{1, 2, 3});

        cache.publishJarCount(ModJarMetadataCache.fingerprintModsDir(mods));

        assertTrue(cache.jarCountKnown());
        assertEquals(2, cache.topLevelJarCount());
        assertFalse(cache.snapshot().ready(), "the count does not wait for the jar metadata");
        assertEquals("", cache.snapshot().fingerprint(),
                "the count alone must not look like a finished rebuild to the fingerprint check");
    }

    @Test
    void a_pipe_in_a_jar_name_does_not_break_the_count() {
        // Windows cannot create this name, so the fingerprint is written by hand.
        assertEquals(2, ModJarMetadataCache.countEnabledJars(
                "a.jar|1|3\nc.jar.disabled|3|4\nodd|name.jar|2|5"));
    }

    @Test
    void an_empty_or_unreadable_mods_folder_is_a_known_zero() {
        ModJarMetadataCache cache = ModJarMetadataCache.get();
        cache.resetForTests();
        cache.publishJarCount(ModJarMetadataCache.fingerprintModsDir(
                Path.of("no-such-mods-" + System.nanoTime())));
        assertTrue(cache.jarCountKnown());
        assertEquals(0, cache.topLevelJarCount());
    }

    @Test
    void top_level_mods_file_is_decided_from_the_path_alone() {
        Path mods = Path.of("server", "mods");
        assertTrue(ModNesting.isTopLevelModsFile(mods, Path.of("server", "mods", "create.jar")));
        assertTrue(ModNesting.isTopLevelModsFile(mods, Path.of("server", "other", "..", "mods", "create.jar")));
        assertFalse(ModNesting.isTopLevelModsFile(mods, Path.of("server", "mods", "sub", "create.jar")));
        assertFalse(ModNesting.isTopLevelModsFile(mods, Path.of("build", "libs", "create.jar")));
        assertFalse(ModNesting.isTopLevelModsFile(mods, null));
        assertFalse(ModNesting.isTopLevelModsFile(null, Path.of("server", "mods", "create.jar")));
    }

    @Test
    void a_jar_the_cache_read_from_mods_counts_as_top_level_by_name() {
        ModJarMetadataCache cache = ModJarMetadataCache.get();
        cache.resetForTests();
        assertFalse(cache.hasTopLevelJar("parent.jar"));
        var parent = new ModJarMetadataReader.ModEntry(
                "parent", "1", "Parent", null, "neoforge", null, List.of(),
                "parent.jar", false, null, List.of(), List.of());
        cache.publish("fp", List.of(parent));
        assertTrue(cache.hasTopLevelJar("parent.jar"));
        assertFalse(cache.hasTopLevelJar("other.jar"));
        assertFalse(cache.hasTopLevelJar(null));
    }

    @Test
    void the_report_fallback_counts_jars_the_same_way_as_the_cache(@TempDir Path server) throws Exception {
        Path mods = Files.createDirectory(server.resolve("mods"));
        Files.write(mods.resolve("a.jar"), new byte[]{1});
        Files.write(mods.resolve("B.JAR"), new byte[]{1, 2});
        Files.write(mods.resolve("c.jar.disabled"), new byte[]{1, 2, 3});
        Files.createDirectory(mods.resolve("folder.jar"));
        assertEquals(2, ExtrasCollector.countMods(server.toString()));
        assertEquals(0, ExtrasCollector.countMods(server.resolve("missing").toString()));
    }

    @Test
    void fingerprint_missing_dir_is_empty() {
        assertEquals("", ModJarMetadataCache.fingerprintModsDir(
                Path.of("no-such-mods-" + System.nanoTime())));
    }
}
