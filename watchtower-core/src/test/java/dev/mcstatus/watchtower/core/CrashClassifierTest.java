package dev.mcstatus.watchtower.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CrashClassifierTest {

    @Test
    void classifiesModLoadingCrash() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "net.neoforged.neoforge.logging.CrashReportExtender");
        crash.addProperty("mod_file", "create-6.0.8.jar");
        crash.addProperty("summary", "Mod loading error has occurred");

        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals("mod", c.category());
        assertEquals("create", c.suspectModId());
        assertEquals(CrashClassifier.FK_MOD_LOAD_FAILED, c.failureKind());
        assertFalse(c.fixHints().isEmpty());
    }

    @Test
    void scriptWordInsideAnotherWordIsNotAScriptError() {
        JsonObject near = new JsonObject();
        near.addProperty("exception", "net.neoforged.neoforge.logging.CrashReportExtender");
        near.addProperty("summary", "Mod loading error has occurred");
        near.addProperty("description", "subscriptionmod failed to load: invalid description");
        assertEquals(CrashClassifier.FK_MOD_LOAD_FAILED, CrashClassifier.classify(near).failureKind());

        JsonObject real = new JsonObject();
        real.addProperty("exception", "net.neoforged.neoforge.logging.CrashReportExtender");
        real.addProperty("summary", "Mod loading error has occurred");
        real.addProperty("description", "server_scripts:main.js#5: error");
        assertEquals(CrashClassifier.FK_MOD_LOAD_SCRIPT, CrashClassifier.classify(real).failureKind());
    }

    @Test
    void classifiesWatchdogAsHostResource() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        crash.addProperty("summary", "Watching Server");

        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals("host_resource", c.category());
        assertEquals(CrashClassifier.FK_WATCHDOG, c.failureKind());
        assertNull(c.suspectModId());
        assertTrue(c.fixHints().get(0).getAsString().toLowerCase().contains("hang")
                || c.fixHints().get(0).getAsString().toLowerCase().contains("thread"));
        assertTrue(c.fixHints().toString().toLowerCase().contains("dump")
                || c.fixHints().toString().toLowerCase().contains("thread"));
    }

    @Test
    void classifiesOomAsHostResource() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.OutOfMemoryError: Java heap space");

        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals("host_resource", c.category());
        assertEquals(CrashClassifier.FK_HOST_RESOURCE, c.failureKind());
    }

    @Test
    void classifiesCreateNpeViaPrimaryModId() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.NullPointerException: mf.axis is null");
        crash.addProperty("description", "Exception ticking world");
        crash.addProperty("primary_mod_id", "create");
        crash.addProperty("summary", "Exception ticking world");

        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals("mod", c.category());
        assertEquals(CrashClassifier.FK_MOD_RUNTIME, c.failureKind());
        assertEquals("create", c.primaryModId());
        assertEquals("create", c.suspectModId());
        assertEquals(CrashClassifier.CREATE_ISSUE_CONTRAPTION, c.details().get("create_issue").getAsString());
        assertTrue(c.details().has("exception_class"));
        String hints = c.fixHints().toString();
        // LL4 task 7: the null-axis message has its own text, so the old assembly steps no longer lead. This crash has no
        // mod list, so the Create version is unknown and the text that makes no claim about 6.0.10 is used (fix round 1).
        assertTrue(hints.contains("moving structure hit a block at its own centre"), "null-axis text should lead");
        assertFalse(hints.contains("There is no fixed Create for this yet"), "no version, so no claim about 6.0.10");
        assertFalse(hints.toLowerCase().contains("flywheel"),
                "contraption collision must not lead with Flywheel");
    }

    @Test
    void createRuntimeWithoutContraptionEvidenceStaysGeneric() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.NullPointerException: Cannot invoke \"com.simibubi.create.content.kinetics.belt.BeltBlockEntity.getSpeed()\"");
        crash.addProperty("description", "Exception ticking world");
        crash.addProperty("primary_mod_id", "create");
        crash.addProperty("summary", "Exception ticking world");
        crash.addProperty("stack",
                "at TRANSFORMER/create@6.0.10/com.simibubi.create.content.kinetics.belt.BeltBlockEntity.tick(BeltBlockEntity.java:10)");

        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals(CrashClassifier.FK_MOD_RUNTIME, c.failureKind());
        assertEquals("create", c.primaryModId());
        assertFalse(c.details().has("create_issue"), "must not invent contraption_collision from mod id alone");
        String hints = c.fixHints().toString().toLowerCase();
        assertFalse(hints.contains("contraption"));
        assertFalse(hints.contains("flywheel"), "generic Create runtime must not invent Flywheel advice");
        assertTrue(hints.contains("create") || hints.contains("addon") || hints.contains("inspect"));
    }

    @Test
    void createNpeFixtureSetsContraptionIssue() throws Exception {
        Path fixture = Path.of("samples/fixtures/crash-intelligence/create-npe.txt");
        if (!Files.isRegularFile(fixture)) {
            fixture = Path.of("../samples/fixtures/crash-intelligence/create-npe.txt");
        }
        String text = Files.readString(fixture);
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.NullPointerException: Cannot invoke \"com.simibubi.create.content.contraptions.ContraptionCollision.mf()\" because \"mf.axis\" is null");
        crash.addProperty("description", text);
        crash.addProperty("primary_mod_id", "create");
        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals(CrashClassifier.CREATE_ISSUE_CONTRAPTION, c.details().get("create_issue").getAsString());
        assertTrue(c.details().has("hot_frame"), "TRANSFORMER create frame should populate hot_frame");
        assertTrue(c.details().get("hot_frame").getAsString().contains("ContraptionCollision"));
    }

    @Test
    void classifiesNbtCorrupt() {
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "Loading NBT data");
        crash.addProperty("exception", "java.io.EOFException: Unexpected end of ZLIB input stream");
        crash.addProperty("summary", "Loading NBT data");

        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals(CrashClassifier.FK_WORLD_NBT_CORRUPT, c.failureKind());
        assertEquals("host_resource", c.category());
    }

    @Test
    void classifiesWatchdogPregenStallMod() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        crash.addProperty("summary", "Watching Server");
        crash.addProperty("primary_mod_id", "squaremap");

        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals(CrashClassifier.FK_WATCHDOG_PREGEN, c.failureKind());
        assertEquals("squaremap", c.stallModId());
    }

    @Test
    void envLockLeadsWithStopProcessesNotReboot() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.nio.file.FileSystemException: world/session.lock: The process cannot access the file because it is being used by another process");
        crash.addProperty("description", "Exception in server tick loop");
        crash.addProperty("summary", "Exception in server tick loop");

        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals(CrashClassifier.FK_ENV_LOCK, c.failureKind());
        String hints = c.fixHints().toString().toLowerCase();
        assertTrue(hints.contains("stop") || hints.contains("close") || hints.contains("holding"));
        assertTrue(hints.contains("session.lock"));
        assertTrue(c.fixHints().toString().contains("Back up the world first. Do not delete session.lock unless you are sure nothing else is running."));
        assertFalse(c.fixHints().get(0).getAsString().toLowerCase().contains("restart the machine"));
    }

    @Test
    void rejectsPlaceholderModFile() {
        assertNull(CrashClassifier.sanitizeModId("<No mod information provided>"));
        assertNull(CrashClassifier.sanitizeModId("java.lang.Error"));
    }

    @Test
    void sanitizeStripsJarVersionsAndLoaderTags() {
        assertEquals("supplementaries", CrashClassifier.sanitizeModId("supplementaries-1.21-3.2.0-neoforge.jar"));
        assertEquals("alloyed", CrashClassifier.sanitizeModId("alloyed-3.0.9+1.21.1-neoforge"));
        assertEquals("create-cardboarded-conveynience",
                CrashClassifier.sanitizeModId("create-cardboarded-conveynience-1.21.1-neoforge-1.0.0.jar"));
        assertEquals("create", CrashClassifier.sanitizeModId("create-6.0.0.jar"));
        assertEquals("ae2", CrashClassifier.sanitizeModId("ae2"));
    }

    @Test
    void missingDependencySaysInstallNotRemove() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.RuntimeException: Mod loading has failed");
        crash.addProperty("mod_file", "supplementaries-1.21-3.2.0-neoforge.jar");
        crash.addProperty("failure_message",
                "Mod supplementaries requires amendments 1.3 or above. Currently, amendments is not installed");
        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals(CrashClassifier.FK_MOD_LOAD_DEPENDENCY, c.failureKind());
        assertEquals("supplementaries", c.suspectModId());
        assertEquals("amendments", c.details().get("missing_mod_id").getAsString());
        assertEquals("Back up the server first.", c.fixHints().get(0).getAsString());
        assertEquals("Install amendments 1.3 or newer in mods/, then restart.", c.fixHints().get(1).getAsString());
        var n = dev.mcstatus.watchtower.core.analyze.CrashNarrator.narrate(crash, new JsonArray());
        assertEquals("supplementaries needs amendments 1.3 or newer, and amendments is not installed.", n.plainEnglish());
    }

    @Test
    void dependencyTooOldSaysUpdate() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.RuntimeException: Mod loading has failed");
        crash.addProperty("mod_file", "create-6.0.0.jar");
        crash.addProperty("failure_message", "Mod create requires flywheel 1.0.0 or above. Currently, flywheel is 0.11.3");
        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals("Back up the server first.", c.fixHints().get(0).getAsString());
        assertEquals("Update flywheel to 1.0.0 or newer (the server has 0.11.3), then restart.",
                c.fixHints().get(1).getAsString());
        var n = dev.mcstatus.watchtower.core.analyze.CrashNarrator.narrate(crash, new JsonArray());
        assertEquals("create needs flywheel 1.0.0 or newer, but the server has flywheel 0.11.3.", n.plainEnglish());
    }

    @Test
    void classifiesMixinInitToCreate() throws Exception {
        Path fixture = resolveCaParity("mixin-config-init-server.txt");
        Path modsPath = resolveCaParity("mixin-config-init-mods.json");
        String text = Files.readString(fixture);
        JsonArray mods = JsonParser.parseString(Files.readString(modsPath)).getAsJsonObject()
                .getAsJsonArray("mods");
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config create.mixins.json");
        crash.addProperty("description", text);
        crash.addProperty("summary", "Mod loading has failed");
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                mods, MixinConfigIndex.fromMods(mods), true);
        CrashClassifier.Classification c = CrashClassifier.classify(crash, ctx);
        assertEquals(CrashClassifier.FK_MOD_LOAD_MIXIN, c.failureKind());
        assertEquals("create", c.primaryModId());
        assertEquals("create", c.suspectModId());
        assertEquals("create.mixins.json", c.details().get("mixin_config").getAsString());
        assertEquals("java_asm_level", c.details().get("exception_detail").getAsString());
    }

    @Test
    void mixinMultiConfigLineDoesNotInventPrimary() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "mixin failed");
        crash.addProperty("description",
                "Caused by: org.spongepowered.asm.mixin.Mixin apply a.mixins.json and b.mixins.json");
        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertNotEquals(CrashClassifier.FK_MOD_LOAD_MIXIN, c.failureKind());
    }

    @Test
    void mixinUnknownConfigStillSetsKind() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config mystery.mixins.json");
        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertEquals(CrashClassifier.FK_MOD_LOAD_MIXIN, c.failureKind());
        assertNull(c.primaryModId());
        assertEquals("mystery.mixins.json", c.details().get("mixin_config").getAsString());
    }

    @Test
    void classifyLightWatchdogPregenFromHead() throws Exception {
        Path fixture = resolveCrashIntel("watchdog-squaremap-head.txt");
        String head = Files.readString(fixture);
        CrashClassifier.Classification c = CrashClassifier.classifyLight(head);
        assertEquals(CrashClassifier.FK_WATCHDOG_PREGEN, c.failureKind());
        assertEquals("squaremap", c.stallModId());
    }

    @Test
    void classifyLightFmlAlloyedModLoad() throws Exception {
        Path fixture = resolveCrashIntel("fml-alloyed-load.txt");
        String head = Files.readString(fixture);
        CrashClassifier.Classification c = CrashClassifier.classifyLight(head);
        assertEquals("mod", c.category());
        assertEquals(CrashClassifier.FK_MOD_LOAD_FAILED, c.failureKind());
        assertEquals("alloyed", c.primaryModId());
        assertEquals("alloyed", CrashClassifier.modLoadingIssueFor(head));
    }

    @Test
    void classifyLightWatchingServerDescription() {
        String head = """
                ---- Minecraft Crash Report ----
                Description: Watching Server
                java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds
                """;
        CrashClassifier.Classification c = CrashClassifier.classifyLight(head);
        assertEquals(CrashClassifier.FK_WATCHDOG, c.failureKind());
    }

    /** LL5 Patch 6: the loader cannot read a Java 22 class (2485367501). The server's Java is too new; no mod is blamed. */
    @Test
    void asmMajorVersion66IsJavaTooNewWithNoModBlamed() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.IllegalArgumentException: Unsupported class file major version 66");
        crash.addProperty("primary_mod_id", "examplemod");
        CrashClassifier.Classified c = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals(CrashClassifier.FK_PLATFORM_MISMATCH, c.classification().failureKind());
        assertEquals("crash.platform.mismatch", c.ruleId());
        assertNull(c.classification().primaryModId());
        JsonObject d = c.classification().details();
        assertTrue(d.get("java_too_new").getAsBoolean());
        assertEquals(22, d.get("compiled_java").getAsInt());
        var n = dev.mcstatus.watchtower.core.analyze.CrashNarrator.narrate(crash, null);
        assertTrue(n.plainEnglish().contains("Java 22"), n.plainEnglish());
        String hints = c.classification().fixHints().toString();
        assertTrue(hints.contains("Java 21"), hints);
        assertFalse(hints.contains("Java 22 or newer"), hints);
    }

    @Test
    void asmMajorVersion70IsJava26TooNew() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception",
                "java.lang.IllegalArgumentException: Unsupported class file major version 70");
        CrashClassifier.Classification c = CrashClassifier.classify(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals(CrashClassifier.FK_PLATFORM_MISMATCH, c.failureKind());
        assertEquals(26, c.details().get("compiled_java").getAsInt());
        String hints = c.fixHints().toString();
        assertTrue(hints.contains("Java 21") && hints.contains("before 26.1"), hints);
    }

    @Test
    void loaderRequiresNewerJavaIsPlatformMismatch() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.RuntimeException: Current Java is 17 but we require at least 21");
        CrashClassifier.Classified c = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.platform.mismatch", c.ruleId());
        JsonObject d = c.classification().details();
        assertEquals(21, d.get("required_java").getAsInt());
        assertEquals(17, d.get("host_java").getAsInt());
        assertNull(c.classification().primaryModId());
        var n = dev.mcstatus.watchtower.core.analyze.CrashNarrator.narrate(crash, null);
        assertTrue(n.plainEnglish().contains("Java 21") && n.plainEnglish().contains("Java 17"), n.plainEnglish());
    }

    /** A mod built for Java 22 on a Java 21 server: update the mod, do not move the server to Java 22. */
    @Test
    void modBuiltForJava22OnJava21SaysUpdateTheMod() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.UnsupportedClassVersionError: com/example/examplemod/ExampleMod has"
                + " been compiled by a more recent version of the Java Runtime (class file version 66.0), this version"
                + " of the Java Runtime only recognizes class file versions up to 65.0");
        CrashClassifier.Classification c = CrashClassifier.classify(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals(CrashClassifier.FK_PLATFORM_MISMATCH, c.failureKind());
        assertTrue(c.details().get("java_too_new").getAsBoolean());
        String hints = c.fixHints().toString();
        assertFalse(hints.contains("Java 22 or newer"), hints);
    }

    private static Path resolveCrashIntel(String name) {
        Path p = Path.of("..", "samples", "fixtures", "crash-intelligence", name);
        if (!Files.isRegularFile(p)) {
            p = Path.of("samples", "fixtures", "crash-intelligence", name);
        }
        return p;
    }

    private static Path resolveCaParity(String name) {
        Path p = Path.of("..", "samples", "fixtures", "ca-parity", name);
        if (!Files.isRegularFile(p)) {
            p = Path.of("samples", "fixtures", "ca-parity", name);
        }
        return p;
    }
}
