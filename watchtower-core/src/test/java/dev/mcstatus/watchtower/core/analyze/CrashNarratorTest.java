package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CrashNarratorTest {

    @Test
    void narratesWatchdogWithHighConfidence() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60000.00 seconds");
        crash.addProperty("summary", "Watching Server");
        crash.addProperty("watchdog_tick_ms", 60000);

        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertEquals("high", n.confidence());
        assertFalse(n.manualReview());
        assertTrue(n.plainEnglish().contains("tick watchdog"));
        assertEquals("Server hung", n.likelyCause());
        String hints = n.fixHints().toString().toLowerCase();
        assertTrue(hints.contains("thread dump") || hints.contains("dump"),
                "watchdog advice should lead with thread dump");
    }

    @Test
    void narratesModLoadFailure() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "Mod loading has failed");
        crash.addProperty("mod_file", "sable-neoforge-1.21.1");
        crash.addProperty("failure_message", "Mod sable has failed to load");

        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertFalse(n.manualReview());
        // LL4 task 9 round 3. Old: contains "loading" (from "failed while loading"). New: "failed to load", because
        // the guessed-cause sentence is gone and the named mod gets "<mod> failed to load."
        assertTrue(n.plainEnglish().contains("failed to load"), n.plainEnglish());
        assertEquals("Mod failed to load", n.likelyCause());
    }

    @Test
    void narratesLanguageProviderDependency() throws Exception {
        java.nio.file.Path p = java.nio.file.Path.of("samples", "fixtures", "ca-parity",
                "language-provider-mismatch.log");
        if (!java.nio.file.Files.isRegularFile(p)) {
            p = java.nio.file.Path.of("..", "samples", "fixtures", "ca-parity",
                    "language-provider-mismatch.log");
        }
        String text = java.nio.file.Files.readString(p);
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "ModLoadingException");
        crash.addProperty("description", text);
        crash.addProperty("summary", text.length() > 80 ? text.substring(0, 80) : text);
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                new JsonArray(), null, true);
        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray(), ctx);
        assertFalse(n.manualReview());
        assertEquals("Mod failed to load", n.likelyCause());
        assertTrue(n.plainEnglish().toLowerCase().contains("language provider")
                || n.plainEnglish().toLowerCase().contains("dependency")
                || n.plainEnglish().contains("failed to load"), n.plainEnglish());
    }

    @Test
    void unknownCrashSetsManualReview() {
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-2026-06-16_test.txt");
        crash.addProperty("time", "2026-06-16T12:00:00+01:00");
        crash.addProperty("summary", "Something odd happened");

        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertTrue(n.manualReview());
        assertEquals("low", n.confidence());
        assertFalse(n.fixHints().isEmpty());
    }

    @Test
    void createContraptionEvidenceGetsCollisionNarrative() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.NullPointerException: Cannot invoke \"com.simibubi.create.content.contraptions.ContraptionCollision.mf()\" because \"mf.pos\" is null");
        crash.addProperty("description", "Exception ticking world");
        crash.addProperty("primary_mod_id", "create");
        crash.addProperty("stack",
                "at TRANSFORMER/create@6.0.10/com.simibubi.create.content.contraptions.ContraptionCollision.tick(ContraptionCollision.java:42)");

        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertTrue(n.plainEnglish().toLowerCase().contains("contraption"));
        assertTrue(n.plainEnglish().toLowerCase().contains("assembly")
                || n.plainEnglish().toLowerCase().contains("stop"));
        assertFalse(n.plainEnglish().toLowerCase().contains("flywheel"));
        String hints = n.fixHints().toString().toLowerCase();
        assertTrue(hints.contains("contraption") || hints.contains("bearing") || hints.contains("assembly"));
        assertFalse(hints.contains("flywheel"));
    }

    @Test
    void createWithoutContraptionEvidenceDoesNotClaimCollision() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.NullPointerException: Cannot invoke \"com.simibubi.create.content.kinetics.belt.BeltBlockEntity.getSpeed()\"");
        crash.addProperty("description", "Exception ticking world");
        crash.addProperty("primary_mod_id", "create");
        crash.addProperty("stack",
                "at TRANSFORMER/create@6.0.10/com.simibubi.create.content.kinetics.belt.BeltBlockEntity.tick(BeltBlockEntity.java:10)");

        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertFalse(n.plainEnglish().toLowerCase().contains("contraption"));
        assertTrue(n.plainEnglish().toLowerCase().contains("create crashed during play"));
        assertFalse(n.plainEnglish().toLowerCase().contains("flywheel"));
        assertFalse(n.fixHints().toString().toLowerCase().contains("contraption"));
        assertFalse(n.fixHints().toString().toLowerCase().contains("flywheel"));
    }

    @Test
    void nonBlankFailureAloneDoesNotForceModLoadNarrative() {
        JsonObject crash = new JsonObject();
        crash.addProperty("file", "crash-odd.txt");
        crash.addProperty("time", "2026-08-06T12:00:00+01:00");
        crash.addProperty("summary", "Something odd happened");
        crash.addProperty("failure_message", "See stack below");
        crash.addProperty("exception", "java.lang.IllegalStateException: odd");

        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertNotEquals("Mod failed to load", n.likelyCause(),
                "any non-blank failure_message must not force mod-load narration");
        assertFalse(n.plainEnglish().toLowerCase().contains("failed while loading"),
                "must not use mod-load plain English solely because failure_message is set");
    }

    @Test
    void realModLoadingExceptionStillNarratesModLoad() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.fml.ModLoadingException: Mod foo failed");
        crash.addProperty("failure_message", "Mod foo failed to load");
        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertEquals("Mod failed to load", n.likelyCause());
    }

    @Test
    void watchdogFollowupDoesNotUsePregenTemplateEvenWithStallMod() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        crash.addProperty("failure_kind", CrashClassifier.FK_WATCHDOG_FOLLOWUP);
        crash.addProperty("stall_mod_id", "chunky");
        crash.addProperty("watchdog_tick_ms", 60000);
        crash.addProperty("paired_primary_file", "crash-create.txt");

        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertEquals("Server hung", n.likelyCause());
        assertFalse(n.plainEnglish().toLowerCase().contains("chunky pregen"),
                "follow-up must not claim Chunky pregen contention");
        assertTrue(n.plainEnglish().toLowerCase().contains("thread dump")
                        || n.plainEnglish().toLowerCase().contains("tick watchdog"),
                "follow-up should use generic watchdog narration");
    }

    @Test
    void watchdogPregenKindStillUsesPregenTemplate() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        crash.addProperty("failure_kind", CrashClassifier.FK_WATCHDOG_PREGEN);
        crash.addProperty("stall_mod_id", "chunky");
        crash.addProperty("watchdog_tick_ms", 60000);

        CrashNarrator.Narrative n = CrashNarrator.narrate(crash, new JsonArray());
        assertEquals("Tick hang / pregen contention", n.likelyCause());
        assertTrue(n.plainEnglish().toLowerCase().contains("pregen"));
    }

    // ---- R8 task 4 pins: every moved sentence, byte for byte ----


    private static java.nio.file.Path caFixture(String name) {
        java.nio.file.Path p = java.nio.file.Path.of("..", "samples", "fixtures", "ca-parity", name);
        return java.nio.file.Files.isRegularFile(p) ? p
                : java.nio.file.Path.of("samples", "fixtures", "ca-parity", name);
    }

    private static JsonObject caCrash(String file, String exception) throws Exception {
        String text = java.nio.file.Files.readString(caFixture(file));
        JsonObject c = new JsonObject();
        c.addProperty("exception", exception);
        c.addProperty("description", text);
        c.addProperty("summary", text.length() > 80 ? text.substring(0, 80) : text);
        return c;
    }

    private static JsonArray caMods(String file) throws Exception {
        return com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(caFixture(file)))
                .getAsJsonObject().getAsJsonArray("mods");
    }

    private static JsonArray oneMod(String id, String version) {
        JsonArray a = new JsonArray();
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("version", version);
        a.add(o);
        return a;
    }

    private static CrashNarrator.Narrative narrateWith(JsonObject crash, JsonArray mods, boolean bootFailed) {
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                mods, dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.fromMods(mods), bootFailed);
        return CrashNarrator.narrate(crash, mods, ctx);
    }

    private static void pin(CrashNarrator.Narrative n, String plain, String cause, String confidence) {
        assertEquals(plain, n.plainEnglish());
        assertEquals(cause, n.likelyCause());
        assertEquals(confidence, n.confidence());
    }

    @Test
    void pinMixinLoadWithModAndConfig() throws Exception {
        JsonObject crash = caCrash("mixin-config-init-server.txt",
                "org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config create.mixins.json");
        pin(narrateWith(crash, caMods("mixin-config-init-mods.json"), true),
                "Mixin config create.mixins.json failed while loading mod create. Update or remove that mod.",
                "Mixin load failure", "high");
    }

    @Test
    void pinMixinLoadConfigOnly() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config mystery.mixins.json");
        pin(narrateWith(crash, new JsonArray(), false),
                "Mixin config mystery.mixins.json failed to load. Identify the owning mod and update or remove it.",
                "Mixin load failure", "medium");
    }

    @Test
    void pinMixinLoadGenericWithoutConfigToken() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "org.spongepowered.asm.mixin.throwables.MixinInitialisationError");
        pin(narrateWith(crash, new JsonArray(), false),
                "A mixin config failed to initialise during mod loading.",
                "Mixin load failure", "medium");
    }

    @Test
    void pinMixinConflictPairAndGeneric() throws Exception {
        pin(narrateWith(caCrash("mixin-conflict-server.txt", "MixinTransformerError"),
                        caMods("mixin-conflict-mods.json"), true),
                "Mixin conflict between examplemod and othermod. Update both mods.",
                "Mixin conflict", "high");
        JsonArray mods = new JsonArray();
        JsonObject only = new JsonObject();
        only.addProperty("id", "examplemod");
        JsonArray configs = new JsonArray();
        configs.add("mixins.examplemod.json");
        only.add("mixin_configs", configs);
        mods.add(only);
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "MixinTransformerError");
        crash.addProperty("description",
                "mixins.examplemod.json conflict. Skipping mixins.unknownmod.json @ com.example.Foo");
        pin(narrateWith(crash, mods, true),
                "Two mods' mixins conflict during apply. Update or remove one of them.",
                "Mixin conflict", "high");
    }

    @Test
    void pinConfigAssetDuplicateWorldgenCompatScript() throws Exception {
        pin(narrateWith(caCrash("server-config-corrupt-server.txt", "ConfigLoadingException"), new JsonArray(), false),
                "A mod SERVER config (.toml) failed to parse. Back up the server, then correct the file.",
                "Corrupt server config", "high");
        pin(narrateWith(caCrash("invalid-resource-location.txt", "ResourceLocationException"), new JsonArray(), false),
                "Invalid resource location coolmod:Bad. Fix the illegal characters in the datapack or mod that owns it.",
                "Invalid asset path", "high");
        pin(narrateWith(caCrash("duplicate-mods-boot.log", "EarlyLoadingException: Duplicate mods found"),
                        new JsonArray(), true),
                "Duplicate mod jars blocked boot. Remove the duplicate from mods/.",
                "Duplicate mods", "high");
        pin(narrateWith(caCrash("feature-order-cycle.txt", "IllegalStateException: Feature order cycle found"),
                        new JsonArray(), false),
                "World generation data failed to load. Remove or update the biome/terrain mod or datapack the error names.",
                "Worldgen feature cycle", "high");
        pin(narrateWith(caCrash("ferrite-neighbor-table.txt", "UnsupportedOperationException"), new JsonArray(), false),
                "A mod read a block table that FerriteCore removes to save memory. Back up config/ferritecore-mixin.toml, set populateNeighborTable = true, and restart. This uses a little more memory. Report the crash to FerriteCore as its message asks.",
                "FerriteCore compat", "high");
        pin(narrateWith(caCrash("kubejs-datapack.txt", "IllegalStateException"), oneMod("kubejs", "2101.7"), false),
                "KubeJS datapack failed to parse. Fix or remove the broken script under kubejs/data.",
                "KubeJS script error", "high");
    }

    @Test
    void pinEcosystemMismatch() throws Exception {
        pin(narrateWith(caCrash("create6-missing-class.txt", "NoClassDefFoundError"), oneMod("create", "6.0.4"), false),
                "Ecosystem mismatch for create. Align Create/Railways/addon versions or update the gated mod.",
                "Mod ecosystem mismatch", "high");
        pin(narrateWith(caCrash("create6-railways-cnfe-server.txt", "NoClassDefFoundError"),
                        caMods("create6-railways-mods.json"), true),
                "Ecosystem mismatch for railways. Align Create/Railways/addon versions or update the gated mod.",
                "Mod ecosystem mismatch", "high");
    }

    @Test
    void pinMissingDependencyBranches() {
        JsonObject missing = new JsonObject();
        missing.addProperty("exception", "java.lang.RuntimeException: Mod loading has failed");
        missing.addProperty("mod_file", "supplementaries-1.21-3.2.0-neoforge.jar");
        missing.addProperty("failure_message",
                "Mod supplementaries requires amendments 1.3 or above. Currently, amendments is not installed");
        pin(narrateWith(missing, new JsonArray(), false),
                "supplementaries needs amendments 1.3 or newer, and amendments is not installed.",
                "Required mod missing", "high");

        JsonObject old = new JsonObject();
        old.addProperty("exception", "java.lang.RuntimeException: Mod loading has failed");
        old.addProperty("mod_file", "create-6.0.0.jar");
        old.addProperty("failure_message", "Mod create requires flywheel 1.0.0 or above. Currently, flywheel is 0.11.3");
        pin(narrateWith(old, new JsonArray(), false),
                "create needs flywheel 1.0.0 or newer, but the server has flywheel 0.11.3.",
                "Required mod too old", "high");

        JsonObject unknown = new JsonObject();
        unknown.addProperty("exception", "java.lang.RuntimeException: Mod loading has failed");
        unknown.addProperty("mod_file", "create-6.0.0.jar");
        unknown.addProperty("failure_message", "Mod create requires flywheel 1.0.0 or above");
        pin(narrateWith(unknown, new JsonArray(), false),
                "create needs flywheel 1.0.0 or newer.",
                // LL4 task 11 round 1. Old: "Required mod missing or too old". A range can also refuse a mod that is too new.
                "Required mod missing or the wrong version", "high");
    }

    @Test
    void pinModLoadGenericNarrative() throws Exception {
        JsonObject withFile = new JsonObject();
        withFile.addProperty("exception", "Mod loading has failed");
        withFile.addProperty("mod_file", "sable-neoforge-1.21.1");
        withFile.addProperty("failure_message", "Mod sable has failed to load");
        pin(narrateWith(withFile, new JsonArray(), false),
                // LL4 task 9 round 4. Old: "sable failed to load. The log line does not say why." (round 3), and before
                // that a guessed cause. New: the owner is named and the parsed failure message is quoted.
                "sable failed to load. The log says: \"Mod sable has failed to load\"",
                "Mod failed to load", "high");

        JsonObject noFile = new JsonObject();
        noFile.addProperty("exception", "net.neoforged.fml.ModLoadingException: Mod foo failed");
        pin(narrateWith(noFile, new JsonArray(), false),
                // LL4 task 9 round 3. Old: "NeoForge failed while loading a mod - often a version mismatch ...".
                // New: no parsed owner, so one neutral sentence with no guessed cause.
                "A mod failed to load. WatchTower cannot tell which one, or why, from this log.",
                "Mod failed to load", "medium");
    }

    @Test
    void pinPlatformEnvLockNbt() throws Exception {
        pin(narrateWith(caCrash("unsupported-class-version.txt", "UnsupportedClassVersionError"),
                        new JsonArray(), false),
                "A jar needs a newer Java than the server runs: it needs Java 21, and the server runs Java 17.",
                "Java version mismatch", "high");
        pin(narrateWith(caCrash("env-lock-windows.txt", "FileSystemException"), new JsonArray(), false),
                "A file or the world folder is locked by another process. Close other Minecraft/Java instances and retry.",
                "File in use", "high");
        JsonObject nbt = new JsonObject();
        nbt.addProperty("description", "Loading NBT data");
        nbt.addProperty("exception", "java.io.EOFException: Unexpected end of ZLIB input stream");
        nbt.addProperty("summary", "Loading NBT data");
        pin(narrateWith(nbt, new JsonArray(), false),
                "World or chunk NBT data looks corrupt (ZLIB/EOF while loading). Restore the affected region from a backup.",
                "Corrupt world data", "high");
    }

    @Test
    void pinWatchdogSentences() {
        JsonObject hung = new JsonObject();
        hung.addProperty("exception", "java.lang.Error: ServerHangWatchdog detected");
        pin(narrateWith(hung, new JsonArray(), false),
                "The main server thread stopped responding for ~60s (tick watchdog). Read the thread dump first. "
                        + "The cause can be lag, pregen or a heavy assembly, not always a broken mod.",
                "Server hung", "high");

        JsonObject pregen = new JsonObject();
        pregen.addProperty("exception", "java.lang.Error: ServerHangWatchdog detected");
        pregen.addProperty("failure_kind", CrashClassifier.FK_WATCHDOG_PREGEN);
        pregen.addProperty("stall_mod_id", "chunky");
        pregen.addProperty("watchdog_tick_ms", 125999);
        pin(narrateWith(pregen, new JsonArray(), false),
                "Server tick hang: chunky blocked while Chunky pregen was active (~125s). "
                        + "Pause pregen or defer map render.",
                "Tick hang / pregen contention", "high");
    }

    @Test
    void pinOutOfMemorySentences() throws Exception {
        pin(narrateWith(caCrash("oom-heap.txt", "OutOfMemoryError"), new JsonArray(), false),
                "Java ran out of heap memory during play.", "Out of memory", "high");
        pin(narrateWith(caCrash("oom-native.txt", "OutOfMemoryError"), new JsonArray(), false),
                "The JVM ran out of native or direct memory.", "Out of native memory", "high");
    }

    @Test
    void metaspaceNarration() {
        JsonObject c = new JsonObject();
        c.addProperty("exception", "java.lang.OutOfMemoryError: Metaspace");
        c.addProperty("description", "java.lang.OutOfMemoryError: Metaspace");
        c.addProperty("summary", "java.lang.OutOfMemoryError: Metaspace");
        CrashNarrator.Narrative n = narrateWith(c, new JsonArray(), false);
        assertTrue(n.plainEnglish().contains("Metaspace"), n.plainEnglish());
        assertTrue(n.plainEnglish().contains("-Xmx will not fix it"), n.plainEnglish());
        assertFalse(n.plainEnglish().contains("heap memory"), n.plainEnglish());
        assertEquals("Out of Metaspace", n.likelyCause());
    }

    @Test
    void pinModCrashSentences() {
        JsonObject generic = new JsonObject();
        generic.addProperty("exception", "java.lang.NullPointerException: boom");
        generic.addProperty("description", "Exception ticking world");
        generic.addProperty("primary_mod_id", "somemod");
        generic.addProperty("stack", "at TRANSFORMER/somemod@1.0/com.example.somemod.Foo.tick(Foo.java:42)");
        pin(narrateWith(generic, new JsonArray(), false),
                "The crash points to mod somemod.",
                "Mod crash", "medium");

        JsonObject contraption = new JsonObject();
        contraption.addProperty("exception",
                "java.lang.NullPointerException: Cannot invoke \"com.simibubi.create.content.contraptions.ContraptionCollision.mf()\" because \"mf.axis\" is null");
        contraption.addProperty("description", "Exception ticking world");
        contraption.addProperty("primary_mod_id", "create");
        contraption.addProperty("stack",
                "at TRANSFORMER/create@6.0.10/com.simibubi.create.content.contraptions.ContraptionCollision.tick(ContraptionCollision.java:42)");
        pin(narrateWith(contraption, new JsonArray(), false),
                "Create crashed because a moving structure hit a block at its own centre (create).",
                "Mod crash", "medium");

        JsonObject plain = new JsonObject();
        plain.addProperty("exception",
                "java.lang.NullPointerException: Cannot invoke \"com.simibubi.create.content.kinetics.belt.BeltBlockEntity.getSpeed()\"");
        plain.addProperty("description", "Exception ticking world");
        plain.addProperty("primary_mod_id", "create");
        plain.addProperty("stack",
                "at TRANSFORMER/create@6.0.10/com.simibubi.create.content.kinetics.belt.BeltBlockEntity.tick(BeltBlockEntity.java:10)");
        pin(narrateWith(plain, new JsonArray(), false),
                "Create crashed during play (create)."
                        + " Inspect the stack and update Create or matching addons if versions look wrong.",
                "Mod crash", "medium");
    }

    @Test
    void pinLoaderBootstrapSentence() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: modlauncher failed");
        pin(narrateWith(crash, new JsonArray(), false),
                "The mod loader failed, and WatchTower cannot tell the cause from this log.",
                "Loader bootstrap failure", "medium");
    }

    @Test
    void pinUnknownCrashSentences() {
        JsonObject all = new JsonObject();
        all.addProperty("file", "crash-1.txt");
        all.addProperty("time", "2026-06-16T12:00:00+01:00");
        all.addProperty("summary", "Something odd happened");
        CrashNarrator.Narrative n = narrateWith(all, new JsonArray(), false);
        pin(n, "We could not determine a specific cause for crash report crash-1.txt (2026-06-16T12:00:00+01:00). "
                + "The report mentions: Something odd happened.", "Unknown", "low");
        assertTrue(n.manualReview());
        assertEquals("[\"Open the full crash report under crash-reports/ and read the root exception\","
                        + "\"Search the mod id or exception online or in your pack issue tracker\","
                        + "\"Mark reviewed after you confirm the crash is resolved or historical\"]",
                n.fixHints().toString());

        pin(narrateWith(new JsonObject(), new JsonArray(), false),
                "We could not determine a specific cause.", "Unknown", "low");

        JsonObject longText = new JsonObject();
        longText.addProperty("file", "crash-3.txt");
        longText.addProperty("description", "x".repeat(200));
        pin(narrateWith(longText, new JsonArray(), false),
                "We could not determine a specific cause for crash report crash-3.txt. The report mentions: "
                        + "x".repeat(160) + "….", "Unknown", "low");

        JsonObject timeOnly = new JsonObject();
        timeOnly.addProperty("time", "T");
        timeOnly.addProperty("exception", "java.lang.IllegalStateException: odd");
        pin(narrateWith(timeOnly, new JsonArray(), false),
                "We could not determine a specific cause (T). The report mentions: java.lang.IllegalStateException: odd.",
                "Unknown", "low");
    }

    @Test
    void noDeadHintReaders() {
        for (java.lang.reflect.Method m : CrashNarrator.class.getDeclaredMethods()) {
            assertFalse(m.getName().equals("hintsWatchdog") || m.getName().equals("hintsOom"), m.getName());
        }
    }
}
