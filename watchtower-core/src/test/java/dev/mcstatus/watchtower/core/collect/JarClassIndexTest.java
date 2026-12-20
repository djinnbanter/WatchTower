package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class JarClassIndexTest {

    @TempDir
    Path tmp;

    @Test
    void findsClassByFqnAndSimpleName() throws Exception {
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);
        Path jar = mods.resolve("create-6.0.4.jar");
        writeJarWithClass(jar, "com/simibubi/create/content/kinetics/ContraptionHandler.class");

        JsonArray modsJson = new JsonArray();
        JsonObject create = new JsonObject();
        create.addProperty("id", "create");
        create.addProperty("jar_file", "create-6.0.4.jar");
        modsJson.add(create);

        Path cache = tmp.resolve("watchtower").resolve("forensics-cache.json");
        JarClassIndex index = JarClassIndex.build(mods, modsJson, cache);
        assertFalse(index.stats().fromCache());
        assertEquals(1, index.stats().jarCount());
        assertTrue(index.stats().entryCount() >= 1);

        List<JarClassIndex.Match> byFqn = index.findClass(
                "com.simibubi.create.content.kinetics.ContraptionHandler", true);
        assertEquals(1, byFqn.size());
        assertEquals("create", byFqn.get(0).modId());
        assertEquals("create-6.0.4.jar", byFqn.get(0).jar());

        List<JarClassIndex.Match> bySimple = index.findClass("ContraptionHandler", true);
        assertFalse(bySimple.isEmpty());
        assertEquals("create", bySimple.get(0).modId());

        // cache hit
        JarClassIndex cached = JarClassIndex.build(mods, modsJson, cache);
        assertTrue(cached.stats().fromCache());
        assertEquals(1, cached.findClass("com/simibubi/create/content/kinetics/ContraptionHandler", true).size());
        assertEquals(1, JarClassIndex.loadCached(mods, cache).stats().jarCount());
        assertNotNull(JarClassIndex.peekCacheStats(cache));
    }

    @Test
    void findsNestedJarClassOneLevel() throws Exception {
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);
        Path jar = mods.resolve("wrapper-1.0.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar))) {
            jos.putNextEntry(new ZipEntry("META-INF/jarjar/inner.jar"));
            byte[] nested = nestedJarBytes("com/example/InnerClass.class");
            jos.write(nested);
            jos.closeEntry();
        }
        JsonArray modsJson = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "wrapper");
        mod.addProperty("jar_file", "wrapper-1.0.jar");
        modsJson.add(mod);

        JarClassIndex index = JarClassIndex.build(mods, modsJson, null);
        List<JarClassIndex.Match> matches = index.findClass("com.example.InnerClass", true);
        assertFalse(matches.isEmpty());
        assertTrue(matches.get(0).innerPath().contains("!/"));
        assertTrue(matches.get(0).innerPath().contains("inner.jar"));

        assertTrue(index.findClass("com.example.InnerClass", false).isEmpty(),
                "include_nested=false must hide nested matches");
    }

    @Test
    void packagePrefixLookup() throws Exception {
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);
        writeJarWithClass(mods.resolve("example-1.jar"), "com/example/mod/Foo.class");
        JsonArray modsJson = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("id", "example");
        mod.addProperty("jar_file", "example-1.jar");
        modsJson.add(mod);
        JarClassIndex index = JarClassIndex.build(mods, modsJson, null);
        JarClassIndex.Match expected = new JarClassIndex.Match("example", "example-1.jar", "com/example/mod",
                "jar_entry_scan");
        assertEquals(java.util.List.of(expected), index.findPackage("com.example", "prefix"));
        assertEquals(java.util.List.of(expected), index.findPackage("com/example/mod", "exact_package"));
    }

    @Test
    void incrementalRebuildOnlyTouchesChangedJar() throws Exception {
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);
        writeJarWithClass(mods.resolve("alpha-1.jar"), "com/alpha/A.class");
        writeJarWithClass(mods.resolve("beta-1.jar"), "com/beta/B.class");

        JsonArray modsJson = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("id", "alpha");
        a.addProperty("jar_file", "alpha-1.jar");
        modsJson.add(a);
        JsonObject b = new JsonObject();
        b.addProperty("id", "beta");
        b.addProperty("jar_file", "beta-1.jar");
        modsJson.add(b);

        Path cache = tmp.resolve("watchtower").resolve("forensics-cache.json");
        JarClassIndex first = JarClassIndex.build(mods, modsJson, cache);
        assertEquals(2, first.stats().jarCount());
        assertEquals(2, first.stats().jarsRebuilt());
        assertEquals(0, first.stats().jarsReused());

        // Touch only beta (new content → new size/mtime)
        Thread.sleep(5);
        writeJarWithClass(mods.resolve("beta-1.jar"), "com/beta/B2.class");

        JarClassIndex second = JarClassIndex.build(mods, modsJson, cache);
        assertFalse(second.stats().fromCache());
        assertEquals(1, second.stats().jarsRebuilt());
        assertEquals(1, second.stats().jarsReused());
        assertFalse(second.findClass("com.alpha.A", true).isEmpty());
        assertFalse(second.findClass("com.beta.B2", true).isEmpty());
        assertTrue(second.findClass("com.beta.B", true).isEmpty());
    }

    /**
     * R53 T4e: reading the cache header or the class list never builds a tree of one JSON object per class. With
     * 2,000 classes, peeking at the header allocates less than the file is long.
     */
    @Test
    void jarIndexNoTreePerClass() throws Exception {
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);
        Path jar = mods.resolve("big-1.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar))) {
            for (int i = 0; i < 2000; i++) {
                jos.putNextEntry(new ZipEntry("com/example/big/pkg" + (i % 20) + "/Class" + i + ".class"));
                jos.write(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
                jos.closeEntry();
            }
        }
        JsonArray modsJson = new JsonArray();
        JsonObject big = new JsonObject();
        big.addProperty("id", "big");
        big.addProperty("jar_file", "big-1.jar");
        modsJson.add(big);
        Path cache = tmp.resolve("watchtower").resolve("forensics-cache.json");
        JarClassIndex built = JarClassIndex.build(mods, modsJson, cache);
        assertEquals(2000, built.stats().entryCount());
        long fileBytes = Files.size(cache);

        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory
                .getThreadMXBean();
        long id = Thread.currentThread().getId();
        JarClassIndex.peekCacheStats(cache);
        long before = mx.getThreadAllocatedBytes(id);
        JarClassIndex.BuildStats stats = JarClassIndex.peekCacheStats(cache);
        long peekAllocated = mx.getThreadAllocatedBytes(id) - before;
        assertEquals(2000, stats.entryCount());
        assertTrue(peekAllocated < fileBytes, "peek allocated " + peekAllocated + " for a " + fileBytes + " byte file");

        JarClassIndex reloaded = JarClassIndex.loadCached(mods, cache);
        assertNotNull(reloaded);
        assertEquals(2000, reloaded.stats().entryCount());
        assertEquals(1, reloaded.findClass("com.example.big.pkg3.Class1503", true).size());
    }

    @Test
    void brokenCacheIsRebuiltNotThrown() throws Exception {
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);
        writeJarWithClass(mods.resolve("a-1.jar"), "com/a/A.class");
        JsonArray modsJson = new JsonArray();
        JsonObject a = new JsonObject();
        a.addProperty("id", "a");
        a.addProperty("jar_file", "a-1.jar");
        modsJson.add(a);
        Path cache = tmp.resolve("watchtower").resolve("forensics-cache.json");
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, "{\"fingerprints\": {\"a-1.jar\": {\"size\":", java.nio.charset.StandardCharsets.UTF_8);
        assertNull(JarClassIndex.loadCached(mods, cache));
        assertNull(JarClassIndex.peekCacheStats(cache));
        JarClassIndex index = JarClassIndex.build(mods, modsJson, cache);
        assertFalse(index.findClass("com.a.A", true).isEmpty());
    }

    private static void writeJarWithClass(Path jar, String classEntry) throws Exception {
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar))) {
            jos.putNextEntry(new ZipEntry(classEntry));
            jos.write(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
            jos.closeEntry();
        }
    }

    private static byte[] nestedJarBytes(String classEntry) throws Exception {
        Path nested = Files.createTempFile("nested", ".jar");
        try {
            writeJarWithClass(nested, classEntry);
            return Files.readAllBytes(nested);
        } finally {
            Files.deleteIfExists(nested);
        }
    }

    @Test
    void modsOwningPackageUsesLongestPrefix() throws Exception {
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);
        writeJarWithClass(mods.resolve("moda-1.jar"), "com/examplevendor/a/X.class");
        writeJarWithClass(mods.resolve("modb-1.jar"), "com/examplevendor/Y.class");
        JsonArray modsJson = new JsonArray();
        for (String[] m : new String[][] {{"moda", "moda-1.jar"}, {"modb", "modb-1.jar"}}) {
            JsonObject o = new JsonObject();
            o.addProperty("id", m[0]);
            o.addProperty("jar_file", m[1]);
            modsJson.add(o);
        }
        JarClassIndex index = JarClassIndex.build(mods, modsJson, tmp.resolve("c.json"));
        assertEquals(java.util.Set.of("moda"), index.modsOwningPackage("com/examplevendor/a/x"));
        assertEquals(java.util.Set.of("modb"), index.modsOwningPackage("com.examplevendor"));
        // com/examplevendor is only 2 segments, so it is never answered for a deeper unindexed package.
        assertEquals(java.util.Set.of(), index.modsOwningPackage("com.examplevendor.other"));
        assertEquals(java.util.Set.of(), index.modsOwningPackage("org/unrelated"));
        assertEquals(java.util.Set.of(), index.modsOwningPackage(""));
    }

    private JarClassIndex indexOfPackages(String[][] mods) throws Exception {
        Path dir = tmp.resolve("mods");
        Files.createDirectories(dir);
        JsonArray arr = new JsonArray();
        for (String[] m : mods) {
            writeJarWithClass(dir.resolve(m[0] + "-1.jar"), m[1]);
            JsonObject o = new JsonObject();
            o.addProperty("id", m[0]);
            o.addProperty("jar_file", m[0] + "-1.jar");
            arr.add(o);
        }
        return JarClassIndex.build(dir, arr, tmp.resolve("c2.json"));
    }

    @Test
    void modsOwningPackageNeverAnswersAtAShallowParent() throws Exception {
        JarClassIndex one = indexOfPackages(new String[][] {{"moda", "com/vendor/X.class"}});
        assertEquals(java.util.Set.of("moda"), one.modsOwningPackage("com/vendor"));
        assertEquals(java.util.Set.of(), one.modsOwningPackage("com/vendor/unindexed/deep"));
        JarClassIndex alpha = indexOfPackages(new String[][] {{"moda", "com/alpha/core/X.class"}});
        assertEquals(java.util.Set.of(), alpha.modsOwningPackage("com/beta/x"));
    }

    @Test
    void modsOwningPackageStillWalksUpFromAnUnindexedSubpackage() throws Exception {
        JarClassIndex alpha = indexOfPackages(new String[][] {{"moda", "com/alpha/core/X.class"}});
        assertEquals(java.util.Set.of("moda"), alpha.modsOwningPackage("com.alpha.core.sub"));
    }
}
