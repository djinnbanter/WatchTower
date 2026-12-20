package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FactsAssemblyTest {

    static final Path SERVER_ROOT = Path.of("build/facts-assembly").toAbsolutePath().normalize();
    static final Path TODAY = Path.of("src/test/resources/facts-assembly/today-digests.tsv").toAbsolutePath();

    /**
     * Records what the code at the start of R43 produced, case by case. Run once on the old tree with
     * FACTS_ASSEMBLY_WRITE=true. The test below compares the new path against that file.
     *
     * <p>Run it ONLY on the tree before R43 Task 5. On any later tree {@code ReportPipeline.buildFacts} is the new
     * path, so recording would copy the code under test into its own oracle. It stays skipped by default. The
     * file holds the recorded answer from that tree. After R43 the approved way to re-record is a throwaway
     * test that runs FactsGather plus FactsAssembly and writes the file, with the reason recorded in the sprint
     * ledger (R12 T12 did this for the after-GC sentence). Never remove this guard to do it, and delete the
     * throwaway test afterwards.
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "FACTS_ASSEMBLY_WRITE", matches = "true")
    void recordToday() throws Exception {
        if (FactsGather.class != null) {
            throw new IllegalStateException("recordToday only records on the tree before R43 Task 5; this tree has FactsGather");
        }
        StringBuilder out = new StringBuilder();
        for (FactsAssemblyCases.Case c : FactsAssemblyCases.all(SERVER_ROOT)) {
            JsonObject facts = ReportPipeline.buildFacts(c.staging(), FactsAssemblyCases.NOW,
                    FactsAssemblyCases.limits());
            out.append(c.id()).append('\t').append(FactsAssemblyCases.digest(facts, SERVER_ROOT)).append('\t')
                    .append(FactsAssemblyCases.sortedDigest(facts, SERVER_ROOT)).append('\n');
        }
        Files.createDirectories(TODAY.getParent());
        Files.writeString(TODAY, out.toString(), StandardCharsets.UTF_8);
    }

    private static Map<String, String[]> today() throws Exception {
        Map<String, String[]> rows = new LinkedHashMap<>();
        for (String line : Files.readAllLines(TODAY, StandardCharsets.UTF_8)) {
            String[] cols = line.split("\t");
            rows.put(cols[0], new String[] {cols[1], cols[2]});
        }
        return rows;
    }

    private static FactsDocument assembleNew(JsonObject staging) {
        GatheredInputs inputs = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        return new FactsAssembly(List.of(FactsStatusStep.standalone(FactsAssemblyCases.limits(), FactsAssemblyCases.NOW)))
                .assemble(inputs);
    }

    // ------------------------------------------------------------------ same answer as before

    @Test
    void sameDocumentAsToday() throws Exception {
        Map<String, String[]> expected = today();
        List<FactsAssemblyCases.Case> cases = FactsAssemblyCases.all(SERVER_ROOT);
        assertEquals(expected.keySet(), cases.stream().map(FactsAssemblyCases.Case::id)
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new)),
                "the recorded cases and the cases in the test must be the same list");
        for (FactsAssemblyCases.Case c : cases) {
            JsonObject facts = assembleNew(c.staging()).json();
            String[] want = expected.get(c.id());
            assertEquals(want[1], FactsAssemblyCases.sortedDigest(facts, SERVER_ROOT),
                    c.id() + ": facts differ from the document the old path produced (keys sorted)");
            assertEquals(want[0], FactsAssemblyCases.digest(facts, SERVER_ROOT),
                    c.id() + ": facts differ from the document the old path produced (document order)");
        }
    }

    @Test
    void buildReadsNoFileAfterGather() throws Exception {
        Path dir = SERVER_ROOT.resolve("no-file-access");
        JsonObject staging = FactsAssemblyCases.serverStaging(dir, true);
        GatheredInputs inputs = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        String before = FactsAssemblyCases.digest(FactsBuilder.build(inputs), SERVER_ROOT);

        FactsAssemblyCases.deleteTree(dir);
        assertFalse(Files.exists(dir), "the server folder must be gone for this test to mean anything");

        String after = FactsAssemblyCases.digest(FactsBuilder.build(inputs), SERVER_ROOT);
        assertEquals(before, after, "building facts must not depend on the server folder once the inputs are gathered");
    }

    @Test
    void buildDoesNotChangeTheGatheredStaging() throws Exception {
        JsonObject staging = FactsAssemblyCases.serverStaging(SERVER_ROOT.resolve("staging-untouched"), true);
        GatheredInputs inputs = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        String stagingBefore = inputs.staging().toString();
        FactsBuilder.build(inputs);
        assertEquals(stagingBefore, inputs.staging().toString());
    }

    @Test
    void gatherSamplesTheJvmOnlyWhenStagingCarriesNone() throws Exception {
        JsonObject withSample = FactsAssemblyCases.serverStaging(SERVER_ROOT.resolve("jvm-with"), false);
        assertNull(FactsGather.gather(withSample, FactsAssemblyCases.NOW, FactsAssemblyCases.limits()).jvmSample());

        JsonObject without = FactsAssemblyCases.serverStaging(SERVER_ROOT.resolve("jvm-without"), false);
        without.getAsJsonObject("optional").remove("jvm_health_sample");
        assertNotNull(FactsGather.gather(without, FactsAssemblyCases.NOW, FactsAssemblyCases.limits()).jvmSample());
    }

    @Test
    void crashSuspectPastTheJarCapKeepsItsModrinthInfo() throws Exception {
        Path dir = SERVER_ROOT.resolve("big-pack");
        JsonObject staging = FactsAssemblyCases.serverStaging(dir, true);
        int cap = dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService.maxJarsPerReport();
        int suspectIndex = cap + 38;
        JsonArray mods = new JsonArray();
        for (int i = 0; i < cap + 88; i++) {
            Path jar = dir.resolve("mods/pack" + i + ".jar");
            Files.write(jar, ("jar number " + i).getBytes(StandardCharsets.UTF_8));
            JsonObject mod = new JsonObject();
            mod.addProperty("id", "pack" + i);
            mod.addProperty("name", "Pack " + i);
            mod.addProperty("version", "1.0");
            mod.addProperty("jar_file", "pack" + i + ".jar");
            mods.add(mod);
        }
        staging.getAsJsonObject("optional").add("mods", mods);
        staging.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports").get(0).getAsJsonObject()
                .addProperty("primary_mod_id", "pack" + suspectIndex);
        String hash = dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService
                .sha512Hex(dir.resolve("mods/pack" + suspectIndex + ".jar"));
        dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService.persistCache(
                dev.mcstatus.watchtower.core.WatchtowerFiles.modrinthCache(dir),
                Map.of(hash, new dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService.SideInfo(
                        "proj", "pack-slug", "required", "required", "Pack", false,
                        "v1", "1.0", true, "v2", "2.0", "https://modrinth.com/mod/pack-slug/version/2.0",
                        null, null, null, null, null, null, List.of(), List.of(), null, java.time.Instant.now())));
        dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService.resetForTests();

        GatheredInputs inputs = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        assertTrue(inputs.modrinthInfo().containsKey("pack" + suspectIndex),
                "the crash suspect must be looked up first, ahead of the jar cap");
        assertTrue(FactsBuilder.build(inputs).toString().contains("pack" + suspectIndex));
    }

    @Test
    void builderPathsMatchBuiltFacts() throws Exception {
        Set<String> stepPaths = FactsStatusStep.standalone(FactsAssemblyCases.limits(), FactsAssemblyCases.NOW)
                .ownedPaths();
        assertFalse(stepPaths.contains("meta.collection_warnings"), "the builder owns the warnings array");
        assertTrue(FactsAssembly.BUILDER_PATHS.contains("meta.collection_warnings"));
        assertTrue(FactsAssembly.BUILDER_PATHS.contains("optional.config_health"));
        for (FactsAssemblyCases.Case c : FactsAssemblyCases.all(SERVER_ROOT)) {
            JsonObject staging = c.staging();
            JsonObject built = FactsBuilder.build(FactsGather.gather(staging, FactsAssemblyCases.NOW,
                    FactsAssemblyCases.limits()));
            // The step owns the status words and the card, so the build must not write them.
            assertFalse(has(built, "optional.safe_restart") && !has(staging, "optional.safe_restart"),
                    c.id() + ": the build still writes the safe-restart card");
            assertFalse(has(built, "health.status"), c.id() + ": the build still writes health.status");
            assertFalse(has(built, "health.status_note"), c.id() + ": the build still writes health.status_note");
            // Every key the build adds on its own is listed, so no contributor can claim it by mistake.
            for (String key : built.keySet()) {
                if (key.equals("meta") || key.equals("optional")) {
                    continue;
                }
                assertTrue(covered(key, stepPaths), c.id() + ": the build adds " + key + " but BUILDER_PATHS does not list it");
            }
            for (String parent : List.of("meta", "optional")) {
                JsonObject out = built.has(parent) && built.get(parent).isJsonObject() ? built.getAsJsonObject(parent) : new JsonObject();
                JsonObject in = staging.has(parent) && staging.get(parent).isJsonObject() ? staging.getAsJsonObject(parent) : new JsonObject();
                for (String key : out.keySet()) {
                    if (in.has(key)) {
                        continue;
                    }
                    assertTrue(covered(parent + "." + key, stepPaths),
                            c.id() + ": the build adds " + parent + "." + key + " but BUILDER_PATHS does not list it");
                }
            }
        }
    }

    private static boolean covered(String path, Set<String> stepPaths) {
        for (String owned : stepPaths) {
            if (path.equals(owned) || path.startsWith(owned + ".")) {
                return true;
            }
        }
        for (String owned : FactsAssembly.BUILDER_PATHS) {
            if (path.equals(owned) || path.startsWith(owned + ".")) {
                return true;
            }
        }
        return false;
    }

    private static boolean has(JsonObject doc, String dotted) {
        JsonObject at = doc;
        String[] parts = dotted.split("\\.");
        for (int i = 0; i < parts.length; i++) {
            if (at == null || !at.has(parts[i])) {
                return false;
            }
            if (i < parts.length - 1) {
                at = at.get(parts[i]).isJsonObject() ? at.getAsJsonObject(parts[i]) : null;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ contributors

    private record Contributor(String name, Set<String> paths, java.util.function.Consumer<FactsDocument.Writer> body)
            implements FactsContributor {
        @Override
        public Set<String> ownedPaths() {
            return paths;
        }

        @Override
        public void contribute(FactsDocument.Writer out) {
            body.accept(out);
        }
    }

    private static Contributor owns(String name, String... paths) {
        return new Contributor(name, Set.of(paths), w -> { });
    }

    @Test
    void twoContributorsOneKeyFailsAtStartup() {
        IllegalStateException same = assertThrows(IllegalStateException.class, () ->
                new FactsAssembly(List.of(owns("first", "optional.lag_incidents"), owns("second", "optional.lag_incidents"))));
        assertTrue(same.getMessage().contains("optional.lag_incidents"), same.getMessage());
        assertTrue(same.getMessage().contains("first") && same.getMessage().contains("second"), same.getMessage());
    }

    @Test
    void aContributorOwningAParentOverlapsItsChild() {
        assertThrows(IllegalStateException.class, () ->
                new FactsAssembly(List.of(owns("whole", "optional"), owns("part", "optional.lag_incidents"))));
    }

    @Test
    void aContributorCannotClaimAKeyTheBuilderWrites() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () ->
                new FactsAssembly(List.of(owns("greedy", "optional.crash_summaries"))));
        assertTrue(e.getMessage().contains("greedy") && e.getMessage().contains("optional.crash_summaries"), e.getMessage());
        assertThrows(IllegalStateException.class, () -> new FactsAssembly(List.of(owns("whole", "optional"))));
        assertThrows(IllegalStateException.class, () -> new FactsAssembly(List.of(owns("sys", "system.host"))));
    }

    @Test
    void siblingKeysAreNotAConflict() {
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> new FactsAssembly(List.of(owns("a", "optional.lag"), owns("b", "optional.lag_incidents"))));
    }

    @Test
    void contributorWritesLandInTheDocument() throws Exception {
        Contributor writer = new Contributor("incidents", Set.of("optional.lag_incidents", "meta.engine"), w -> {
            w.set("optional.lag_incidents", new JsonPrimitive("two"));
            w.set("meta.engine", new JsonPrimitive("watchtower"));
        });
        JsonObject staging = FactsAssemblyCases.all(SERVER_ROOT).get(0).staging();
        GatheredInputs inputs = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        JsonObject facts = new FactsAssembly(List.of(writer)).assemble(inputs).json();
        assertEquals("two", facts.getAsJsonObject("optional").get("lag_incidents").getAsString());
        assertEquals("watchtower", facts.getAsJsonObject("meta").get("engine").getAsString());
    }

    @Test
    void contributorCannotWriteOutsideItsPaths() throws Exception {
        Contributor stray = new Contributor("stray", Set.of("optional.lag_incidents"),
                w -> w.set("optional.something_else", new JsonPrimitive(1)));
        GatheredInputs inputs = FactsGather.gather(FactsAssemblyCases.all(SERVER_ROOT).get(0).staging(),
                FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new FactsAssembly(List.of(stray)).assemble(inputs));
        assertTrue(e.getMessage().contains("stray") && e.getMessage().contains("optional.something_else"), e.getMessage());
    }

    @Test
    void writeAfterFreezeThrows() throws Exception {
        List<FactsDocument.Writer> kept = new ArrayList<>();
        Contributor keeper = new Contributor("keeper", Set.of("optional.kept"), kept::add);
        GatheredInputs inputs = FactsGather.gather(FactsAssemblyCases.all(SERVER_ROOT).get(0).staging(),
                FactsAssemblyCases.NOW, FactsAssemblyCases.limits());
        FactsDocument doc = new FactsAssembly(List.of(keeper)).assemble(inputs);
        assertTrue(doc.isFrozen());
        assertThrows(IllegalStateException.class, () -> kept.get(0).set("optional.kept", new JsonPrimitive(1)));
    }

    @Test
    void theJsonYouGetIsACopy() throws Exception {
        FactsDocument doc = assembleNew(FactsAssemblyCases.all(SERVER_ROOT).get(0).staging());
        String before = doc.json().toString();
        doc.json().add("scribble", new JsonPrimitive("x"));
        doc.json().getAsJsonObject("meta").addProperty("scribble", "x");
        assertEquals(before, doc.json().toString());
    }

    @Test
    void aWriterStoresACopyOfTheValueItWasGiven() {
        FactsDocument doc = new FactsDocument(new JsonObject());
        FactsDocument.Writer w = doc.writerFor("test", Set.of("optional.thing"));
        JsonObject value = new JsonObject();
        value.addProperty("a", 1);
        w.set("optional.thing", value);
        doc.freeze();

        value.addProperty("a", 2);

        assertEquals(1, doc.json().getAsJsonObject("optional").getAsJsonObject("thing").get("a").getAsInt());
    }
}
