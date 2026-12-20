package dev.mcstatus.watchtower.core.collect.mods;

import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModResolverTest {

    private final ModResolver r = ModResolver.of(List.of("examplevendor examplemod otherexample"), Set.of("examplelib"));

    @Test
    void segmentEqualsInstalledIdNamesIt() {
        assertEquals("examplemod", r.resolveFrame("com.examplemod.block.Tile", Set.of("examplemod")));
    }

    @Test
    void ioGithubAuthorModAtSegmentThree() {
        assertEquals("examplemod", r.resolveFrame("io.github.someauthor.examplemod.X", Set.of("examplemod")));
    }

    @Test
    void namespaceHintMapsToTheOneInstalledTarget() {
        assertEquals("examplemod", r.resolveFrame("dev.examplevendor.core.X", Set.of("examplemod")));
    }

    @Test
    void namespaceHintWithTwoInstalledTargetsNamesNone() {
        assertNull(r.resolveFrame("dev.examplevendor.core.X", Set.of("examplemod", "otherexample")));
    }

    @Test
    void hintTargetNotInstalledIsDropped() {
        assertNull(r.resolveFrame("dev.examplevendor.core.X", Set.of("unrelated")));
    }

    @Test
    void twoInstalledIdsInOnePackageNamesNone() {
        assertNull(r.resolveFrame("com.examplemod.compat.otherexample.X", Set.of("examplemod", "otherexample")));
    }

    @Test
    void libraryOnlyMatchNamesNone() {
        assertNull(r.resolveFrame("com.examplelib.X", Set.of("examplelib")));
    }

    @Test
    void emptyInstalledSetNamesNone() {
        assertNull(r.resolveFrame("com.examplemod.X", Set.of()));
    }

    @Test
    void directSegmentBeatsHintTargets() {
        assertEquals("examplemod",
                r.resolveFrame("net.examplevendor.mods.examplemod.X", Set.of("examplemod", "otherexample")));
    }

    @Test
    void installedIdsMatchCaseInsensitively() {
        assertEquals("examplemod", r.resolveFrame("com.examplemod.X", Set.of("ExampleMod")));
        assertEquals("examplemod", r.resolveWord("examplemod", Set.of("ExampleMod")));
    }

    @Test
    void classNameNeverACandidateWithoutParens() {
        assertNull(r.resolveFrame("com.other.examplemod", Set.of("examplemod")));
        assertEquals("examplemod", r.resolveFrame("com.examplemod.Thing", Set.of("examplemod")));
    }

    @Test
    void atPrefixIsStripped() {
        assertEquals("examplemod",
                r.resolveFrame("	at com.examplemod.Tick.run(Tick.java:5)", Set.of("examplemod")));
        // With the prefix kept, "at" would be segment 0 and "com" segment 1; an id named like the first word must not match.
        assertNull(r.resolveFrame("	at examplemod.core.X.run(X.java:5)", Set.of("examplemod")));
    }

    @Test
    void libraryDirectMatchBlocksHints() {
        ModResolver lib = ModResolver.of(List.of("examplevendor examplemod"), Set.of("examplelib"));
        assertNull(
                lib.resolveFrame("dev.examplevendor.examplelib.X", Set.of("examplelib", "examplemod")));
    }

    private final ModResolver stopped = ModResolver.of(List.of(), List.of("compat"), Set.of());

    @Test
    void segmentAfterCompatIsNeverACandidate() {
        assertNull(stopped.resolveFrame("com.othermod.compat.examplemod.X", Set.of("examplemod")));
    }

    @Test
    void segmentBeforeCompatStillCounts() {
        assertEquals("examplemod",
                stopped.resolveFrame("com.examplemod.compat.othermod.X", Set.of("examplemod", "othermod")));
    }

    @Test
    void detailSaysAmbiguousForTwoDirectMatches() {
        ModResolver.Resolution d = r.resolveFrameDetail("com.examplemod.compat.otherexample.X",
                Set.of("examplemod", "otherexample"));
        assertNull(d.id());
        assertTrue(d.ambiguous());
    }

    @Test
    void detailSaysNotAmbiguousForNoMatch() {
        ModResolver.Resolution d = r.resolveFrameDetail("com.nothing.here.X", Set.of("examplemod"));
        assertNull(d.id());
        assertTrue(!d.ambiguous());
    }

    @Test
    void segmentZeroIsNeverACandidate() {
        assertNull(r.resolveFrame("examplemod.core.X", Set.of("examplemod")));
    }

    @Test
    void methodPartAndInnerClassAreDropped() {
        assertEquals("examplemod",
                r.resolveFrame("com.examplemod.block.Tile$Inner.tick(Tile.java:12)", Set.of("examplemod")));
    }

    @Test
    void resolveWordInstalledIdReturnsItself() {
        assertEquals("examplemod", r.resolveWord("examplemod", Set.of("examplemod")));
    }

    @Test
    void resolveWordNamespaceReturnsMapping() {
        assertEquals("examplemod", r.resolveWord("examplevendor", Set.of("examplemod")));
    }

    @Test
    void resolveWordUnknownIsNull() {
        assertNull(r.resolveWord("github", Set.of("examplemod")));
    }

    @Test
    void builtinListLoadsWithNoProblems() {
        List<String> items = RulebookService.builtinBook().lists().get(ModResolver.NAMESPACE_LIST);
        assertTrue(items != null && !items.isEmpty());
        assertEquals(List.of(), ModResolver.problems(items));
        assertEquals("sodium",
                ModResolver.builtin().resolveFrame("net.caffeinemc.mods.sodium.client.X", Set.of("sodium")));
    }

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path tmp;

    private JarClassIndex indexOf(String[][] jars, String... idAndJar) throws Exception {
        java.nio.file.Path mods = tmp.resolve("mods");
        for (String[] j : jars) {
            jar(mods, j[0], java.util.Arrays.copyOfRange(j, 1, j.length));
        }
        return JarClassIndex.build(mods, modsJson(idAndJar), tmp.resolve("cache.json"));
    }

    @Test
    void indexOwnerWinsOverHints() throws Exception {
        JarClassIndex idx = indexOf(new String[][] {{"examplemod-1.jar", "com/othervendor/thing/Y.class"}},
                "examplemod", "examplemod-1.jar");
        assertNull(r.resolveFrame("com.othervendor.thing.X", Set.of("examplemod")));
        assertEquals("examplemod", r.resolveFrame("com.othervendor.thing.X", Set.of("examplemod"), idx));
    }

    @Test
    void indexWithTwoOwnersFallsBackAndNamesNone() throws Exception {
        JarClassIndex idx = indexOf(new String[][] {
                {"a-1.jar", "com/othervendor/thing/Y.class", "com/third/thing/Y.class"},
                {"b-1.jar", "com/othervendor/thing/Z.class", "com/third/thing/Z.class"}},
                "examplemod", "a-1.jar", "otherexample", "b-1.jar");
        assertNull(r.resolveFrame("com.othervendor.thing.X", Set.of("examplemod", "otherexample"), idx));
        // Two owners: the index names none, so the two-argument rules run and the package word names the third mod.
        assertEquals("third",
                r.resolveFrame("com.third.thing.X", Set.of("examplemod", "otherexample", "third"), idx));
    }

    @Test
    void indexOwnerNotInstalledOrLibraryIsIgnored() throws Exception {
        JarClassIndex idx = indexOf(new String[][] {{"lib-1.jar", "com/othervendor/thing/Y.class"}},
                "examplelib", "lib-1.jar");
        assertNull(r.resolveFrame("com.othervendor.thing.X", Set.of("examplelib", "examplemod"), idx));
        assertNull(r.resolveFrame("com.othervendor.thing.X", Set.of("examplemod"), idx));
    }

    @Test
    void nullIndexEqualsTwoArgumentForm() {
        assertEquals("examplemod", r.resolveFrame("com.examplemod.X", Set.of("examplemod"), null));
        assertEquals(r.resolveFrameDetail("com.nothing.here.X", Set.of("examplemod")),
                r.resolveFrameDetail("com.nothing.here.X", Set.of("examplemod"), null));
    }

    private static void jar(java.nio.file.Path dir, String file, String... classEntries) throws Exception {
        java.nio.file.Files.createDirectories(dir);
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(
                java.nio.file.Files.newOutputStream(dir.resolve(file)))) {
            for (String c : classEntries) {
                z.putNextEntry(new java.util.zip.ZipEntry(c));
                z.write(new byte[] {1});
                z.closeEntry();
            }
        }
    }

    private static com.google.gson.JsonArray modsJson(String... idAndJar) {
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        for (int i = 0; i < idAndJar.length; i += 2) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("id", idAndJar[i]);
            o.addProperty("jar_file", idAndJar[i + 1]);
            a.add(o);
        }
        return a;
    }

    @Test
    void indexOwnerBeatsADirectSegmentMatch() throws Exception {
        JarClassIndex idx = indexOf(new String[][] {{"modb-1.jar", "com/examplemod/compat/Y.class"}},
                "modb", "modb-1.jar");
        assertEquals("examplemod", r.resolveFrame("com.examplemod.compat.Y", Set.of("examplemod", "modb")));
        assertEquals("modb", r.resolveFrame("com.examplemod.compat.Y", Set.of("examplemod", "modb"), idx));
    }

    // Final fix I1: a logger word that is an installed library names that library; frames still do not.
    @Test
    void resolveWordInstalledLibraryNamesIt() {
        assertEquals("examplelib", r.resolveWord("examplelib", Set.of("examplelib", "examplemod")));
        assertNull(r.resolveFrame("com.examplelib.X", Set.of("examplelib")));
    }

    // Final fix I2: spaces and hyphens fold to _, then a separator-free match against one installed id.
    @Test
    void resolveWordFoldsSpacesAndHyphens() {
        assertEquals("example_mod", r.resolveWord("Example Mod", Set.of("example_mod")));
        assertEquals("example_mod", r.resolveWord("example-mod", Set.of("example_mod")));
        assertEquals("example_mod", r.resolveWord("examplemod", Set.of("example_mod")));
        assertEquals("examplemod", r.resolveWord("example_mod", Set.of("examplemod")));
    }

    @Test
    void resolveWordTwoIdsThatFoldTheSameNameNone() {
        assertNull(r.resolveWord("Example Mod", Set.of("example_mod", "examplemod")));
        assertEquals("examplemod", r.resolveWord("examplemod", Set.of("example_mod", "examplemod")));
    }

    // Final fix M2: a dotted logger may name its mod by segment 0, only when nothing else fits.
    @Test
    void loggerSegmentZeroNamesAnInstalledMod() {
        assertEquals("examplemod", r.resolveLoggerFrame("examplemod.core.Thing", Set.of("examplemod")));
        assertNull(r.resolveLoggerFrame("examplelib.core.Thing", Set.of("examplelib")));
        assertEquals("examplemod", r.resolveLoggerFrame("com.examplemod.Thing", Set.of("examplemod")));
        assertEquals("otherexample", r.resolveLoggerFrame("examplemod.compat.otherexample.Thing", Set.of("examplemod", "otherexample")));
    }

    @Test
    void patchouliIsStillALibraryForBlame() {
        assertTrue(ModResolver.builtin().isLibrary("patchouli"));
        assertTrue(ModResolver.builtin().isLibrary("moonlight"));
        assertTrue(ModResolver.builtin().isLibrary("xaerolib"));
        assertNull(ModResolver.builtin().resolveFrame("vazkii.patchouli.api.X", Set.of("patchouli")));
    }
}
