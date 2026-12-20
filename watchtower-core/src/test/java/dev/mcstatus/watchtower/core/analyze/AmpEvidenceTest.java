package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportScanner;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Findings from the real AMP test server, 25 Nov 2026 (NeoForge 1.21.1, Create 6.0.10, Railways 0.3.0-beta.2,
 * Distant Horizons 3.3.3, Chunky 1.4.23). The crash files are trimmed copies of the real ones with the user
 * path redacted. Every test runs the whole path: scan the file, gather, build the facts.
 */
class AmpEvidenceTest {

    @TempDir
    Path tmp;

    private static String resource(String name) throws Exception {
        try (InputStream in = AmpEvidenceTest.class.getResourceAsStream("/amp-evidence/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static JsonObject mod(String id, String version) {
        JsonObject m = new JsonObject();
        m.addProperty("id", id);
        m.addProperty("name", id);
        m.addProperty("version", version);
        return m;
    }

    /** The mods the AMP server really had that matter here. */
    private static JsonArray ampMods() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.10"));
        mods.add(mod("railways", "0.3.0-beta.2+neoforge-mc1.21.1"));
        mods.add(mod("chunky", "1.4.23"));
        mods.add(mod("distanthorizons", "3.3.3"));
        return mods;
    }

    /** Scans the named crash fixtures in a fresh server dir and returns the facts' crash rows. */
    private JsonObject facts(JsonArray mods, String... files) throws Exception {
        Path server = tmp.resolve("server");
        JsonObject staging = FactsAssemblyCases.serverStaging(server, false);
        Path crashes = server.resolve("crash-reports");
        Files.delete(crashes.resolve("crash-2026-11-07_10.00.00-server.txt"));
        int n = 0;
        for (String f : files) {
            Path file = crashes.resolve("crash-2026-11-07_11.0" + n + ".00-server.txt");
            Files.writeString(file, resource(f), StandardCharsets.UTF_8);
            Files.setLastModifiedTime(file, FileTime.from(FactsAssemblyCases.NOW.minusSeconds(3600 - n)));
            n++;
        }
        double cutoff = FactsAssemblyCases.NOW.minusSeconds(24L * 3600).getEpochSecond();
        CrashReportScanner.scanCrashReports(server.toString(), staging, cutoff, ReportProgress.NOOP);
        staging.getAsJsonObject("optional").add("mods", mods);
        GatheredInputs in = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits(),
                dev.mcstatus.watchtower.core.rulebook.RulebookService.builtin());
        return FactsBuilder.build(in);
    }

    private JsonObject row(JsonArray mods, String file) throws Exception {
        return facts(mods, file).getAsJsonObject("optional").getAsJsonArray("crash_summaries")
                .get(0).getAsJsonObject();
    }

    // ---- Defect 1: a version-only Create/Railways clash must not set a crash's verdict ----

    @Test
    void defect1_chunkyCrashIsNotAnEcosystemMismatchJustBecauseRailwaysIsInstalled() throws Exception {
        JsonObject r = row(ampMods(), "chunky-crash.txt");
        assertNotEquals("mod_load_ecosystem", r.get("failure_kind").getAsString(), r.toString());
        assertFalse(r.get("plain_english").getAsString().contains("railways"), r.toString());
    }

    @Test
    void defect1_fmlCrashIsNotAnEcosystemMismatchJustBecauseRailwaysIsInstalled() throws Exception {
        JsonObject r = row(ampMods(), "fml-crash.txt");
        assertNotEquals("mod_load_ecosystem", r.get("failure_kind").getAsString(), r.toString());
    }

    @Test
    void defect1_realCreateCrashWithOldRailwaysStillGetsTheVerdict() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.4"));
        mods.add(mod("railways", "1.6.5"));
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.NoClassDefFoundError: com/simibubi/create/foundation/Foo");
        crash.addProperty("description", "java.lang.NoClassDefFoundError: com/simibubi/create/foundation/Foo\n"
                + "\tat com.railwayteam.railways.mixin.MixinSomething.redirect(MixinSomething.java:40)");
        CrashClassifier.Classification c = CrashClassifier.classify(crash,
                new CrashClassifier.ClassifyContext(mods, dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.fromMods(mods), true));
        assertEquals(CrashClassifier.FK_MOD_LOAD_ECOSYSTEM, c.failureKind());
        assertEquals("railways", c.suspectModId());
    }

    @Test
    void defect1_railways03IsTheCurrentLineForCreate6() {
        JsonArray mods = new JsonArray();
        mods.add(mod("create", "6.0.10"));
        mods.add(mod("railways", "0.3.0-beta.2"));
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.RuntimeException: boom");
        crash.addProperty("description", "at com.simibubi.create.content.Thing.tick(Thing.java:1)\n"
                + "at com.railwayteam.railways.Foo.bar(Foo.java:2)");
        CrashClassifier.Classification c = CrashClassifier.classify(crash,
                new CrashClassifier.ClassifyContext(mods, dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.fromMods(mods), true));
        assertNotEquals(CrashClassifier.FK_MOD_LOAD_ECOSYSTEM, c.failureKind(),
                "Railways 0.3.x is the 1.21.1 line for Create 6.0.x, not a mismatch");
    }

    // ---- Defect 8: a provider that is not ready blames the mod that called it ----

    @Test
    void defect8_chunkyNotLoadedBlamesTheModThatCalledIt() throws Exception {
        JsonObject r = row(ampMods(), "chunky-crash.txt");
        assertEquals("mod_runtime", r.get("failure_kind").getAsString(), r.toString());
        assertEquals("distanthorizons", r.get("suspect_mod_id").getAsString(), r.toString());
        String plain = r.get("plain_english").getAsString();
        assertTrue(plain.contains("distanthorizons called chunky before chunky was ready"), plain);
        // Primary follows the suspect: fix words, the digest and the Modrinth lookup read primary_mod_id.
        assertEquals("distanthorizons", r.get("primary_mod_id").getAsString(), r.toString());
    }

    @Test
    void defect8_theOpsCacheEntryNamesTheCallerAsSuspectAndPrimary() throws Exception {
        Path server = tmp.resolve("server-oc");
        Path crashDir = server.resolve("crash-reports");
        Files.createDirectories(crashDir);
        Files.writeString(crashDir.resolve("crash-2026-11-25_13.29.05-server.txt"), resource("chunky-crash.txt"),
                StandardCharsets.UTF_8);
        var scan = dev.mcstatus.watchtower.core.collect.CrashMtimeScanner.scan(server.toString(), tmp.resolve("oc-state.json"));
        var entry = scan.entries().get(0);
        assertEquals("distanthorizons", entry.suspectModId());
        assertEquals("distanthorizons", entry.primaryModId());
    }

    // ---- Defect 9: an FML crash with several loading failures lists every one ----

    @Test
    void defect9_fmlCrashListsEveryLoadingFailure() throws Exception {
        JsonObject r = row(ampMods(), "fml-crash.txt");
        String all = r.toString();
        assertFalse(all.contains("No mod information provided"), all);
        String plain = r.get("plain_english").getAsString();
        assertTrue(plain.contains("SmartBlockPlacement-2.0.jar"), plain);
        assertTrue(plain.contains("flerovium"), plain);
        assertTrue(plain.contains("sodium"), plain);
    }

    // ---- Defect 10: flerovium needs sodium, a client-only mod. On a server the fix is to remove flerovium ----

    @Test
    void defect10_missingClientOnlyDependencyMeansRemoveTheMod() throws Exception {
        JsonObject r = row(ampMods(), "fml-crash.txt");
        assertEquals("Client-only mod on the server (flerovium)", r.get("title").getAsString(), r.toString());
        assertEquals("Remove flerovium from the server's mods folder, then restart", r.get("fix_headline").getAsString(), r.toString());
        String steps = r.getAsJsonArray("fix_steps").toString();
        assertTrue(steps.contains("flerovium needs sodium, which is a client-only mod. Remove flerovium"), steps);
        assertFalse(steps.contains("Install"), steps);
    }

    @Test
    void defect8_aCrashThrownInTheModsOwnCodeStaysWithThatMod() {
        JsonArray mods = new JsonArray();
        mods.add(mod("alpha", "1.0"));
        mods.add(mod("beta", "1.0"));
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.NullPointerException: boom");
        crash.addProperty("description", "java.lang.NullPointerException: boom\n"
                + "\tat TRANSFORMER/alpha@1.0/com.alpha.Thing.tick(Thing.java:1)\n"
                + "\tat TRANSFORMER/beta@1.0/com.beta.Caller.run(Caller.java:2)");
        CrashClassifier.Classification c = CrashClassifier.classify(crash,
                new CrashClassifier.ClassifyContext(mods, dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.fromMods(mods), true));
        assertNotEquals("beta", c.suspectModId());
    }


    // ---- AMP audit 4, defect 5: the Fabric jar in the same crash gets its own advice ----

    @Test
    void defect5_fabricJarInTheSameCrashGetsFabricAdvice() throws Exception {
        JsonObject r = row(ampMods(), "fml-crash.txt");
        String steps = r.getAsJsonArray("fix_steps").toString();
        String hints = r.getAsJsonArray("fix_hints").toString();
        assertTrue(steps.contains("SmartBlockPlacement-2.0.jar"), steps + "\n" + r);
        assertTrue(steps.toLowerCase().contains("fabric"), steps);
        assertTrue(hints.contains("SmartBlockPlacement-2.0.jar"), hints);
        assertTrue(r.get("title").getAsString().contains("flerovium"), r.toString());
        assertTrue(r.get("display_label").getAsString().contains("flerovium"), r.toString());
    }
}
