package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LL4 task 10. Each part has its own section. Names are made up (examplemod and friends). The DR twin is
 * web/dr-viewer/analyze/ll4Task10.test.mjs.
 */
class Ll4Task10Test {

    private static final String HEAD = "---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\n";

    private static JsonObject parsed(String text, List<String> known) {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-sample.txt");
        CrashReportParser.parse(text, known).applyTo(row);
        return row;
    }

    private static CrashClassifier.ClassifyContext boot() {
        return new CrashClassifier.ClassifyContext(null, MixinConfigIndex.empty(), true);
    }

    private static String primary(JsonObject row) {
        return row.has("primary_mod_id") && !row.get("primary_mod_id").isJsonNull()
                ? row.get("primary_mod_id").getAsString() : null;
    }

    // Part 1, #20: a masked version in the frame

    private static String tickingReport(String version) {
        return HEAD + "Description: Ticking entity\n\n"
                + "java.lang.NullPointerException: Cannot invoke \"Object.hashCode()\" because \"x\" is null\n"
                + "\tat TRANSFORMER/examplemod@" + version + "/com.example.mod.Widget.tick(Widget.java:10)\n"
                + "\tat net.minecraft.world.entity.Entity.baseTick(Entity.java:1)\n\n"
                + "-- Entity being ticked --\nDetails:\n"
                + "\tEntity Type: examplemod:widget (com.example.mod.Widget)\n"
                + "\tEntity ID: 12\n\tEntity's Exact location: 10.20, 64.00, -3.70\n";
    }

    @Test
    void aMaskedVersionStillNamesTheMod() {
        JsonObject masked = parsed(tickingReport("**.**.**.**"), List.of());
        assertEquals("examplemod", primary(masked));
        JsonObject plain = parsed(tickingReport("1.2.3"), List.of());
        assertEquals("examplemod", primary(plain));
    }

    @Test
    void aMaskedVersionKeepsTheFrameForTheClassifier() {
        JsonObject masked = parsed(tickingReport("**.**.**.**"), List.of());
        assertTrue(masked.getAsJsonArray("stack_frames").toString().contains("com.example.mod.Widget"),
                masked.get("stack_frames").toString());
    }

    @Test
    void theClassifierSeesTheModFrameWithAMaskedVersion() {
        CrashClassifier.Classification masked = CrashClassifier.classify(
                parsed(tickingReport("**.**.**.**"), List.of()), boot());
        CrashClassifier.Classification plain = CrashClassifier.classify(
                parsed(tickingReport("1.2.3"), List.of()), boot());
        assertEquals(plain.failureKind(), masked.failureKind());
        assertEquals(plain.suspectModId(), masked.suspectModId());
        assertEquals("examplemod", masked.suspectModId(), masked.toString());
        assertFalse("unknown".equals(masked.failureKind()), masked.toString());
    }

    @Test
    void aSlashInsideTheVersionPartDoesNotRunOn() {
        // Near miss: the version part ends at the first slash, so a frame cannot swallow the class path.
        JsonObject row = parsed(HEAD + "Description: x\n\njava.lang.Exception: x\n"
                + "\tat TRANSFORMER/examplemod@1.0/com.example.mod.A.run(A.java:1)\n", List.of());
        assertEquals("examplemod", primary(row));
    }

    @Test
    void aFrameWithNoVersionIsNotAModFrame() {
        JsonObject row = parsed(HEAD + "Description: x\n\njava.lang.Exception: x\n"
                + "\tat TRANSFORMER/examplemod/com.example.mod.A.run(A.java:1)\n", List.of());
        assertNull(primary(row));
    }

    @Test
    void vanillaIdsWithAMaskedVersionStayUnnamed() {
        JsonObject row = parsed(HEAD + "Description: x\n\njava.lang.Exception: x\n"
                + "\tat TRANSFORMER/minecraft@**.**.**/net.minecraft.A.run(A.java:1)\n", List.of());
        assertNull(primary(row));
        assertFalse(row.toString().contains("\"primary_mod_id\":\"minecraft\""));
    }

    // Part 1, #20: a throw inside a library module with no caller in the frames

    private static final String INSIDE_FRAME =
            "\tat TRANSFORMER/fabric_screen_api_v1@2.0.25+4228281319/net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.remove(ScreenEvents.java:111)\n";

    private static CrashNarrator.Narrative narrate(JsonObject row) {
        return CrashNarrator.narrate(row, new JsonArray(), boot(), null);
    }

    @Test
    void aThrowInsideALibraryModuleSaysCallerNotKnown() {
        JsonObject row = parsed(HEAD + "Description: Unexpected error\n\n"
                + "java.lang.NullPointerException: Screen cannot be null\n" + INSIDE_FRAME
                + "\tat net.minecraft.client.Minecraft.setScreen(Minecraft.java:1)\n", List.of());
        assertNull(primary(row));
        String plain = narrate(row).plainEnglish();
        assertTrue(plain.contains("inside fabric_screen_api_v1, caller not known"), plain);
        assertNull(CrashClassifier.classify(row, boot()).suspectModId());
    }

    @Test
    void aCallerInTheFramesIsNamedNotTheLibrary() {
        JsonObject row = parsed(HEAD + "Description: Unexpected error\n\n"
                + "java.lang.NullPointerException: Screen cannot be null\n" + INSIDE_FRAME
                + "\tat TRANSFORMER/examplemod@1.0/com.example.mod.Gui.close(Gui.java:5)\n", List.of());
        assertEquals("examplemod", primary(row));
        assertFalse(narrate(row).plainEnglish().contains("caller not known"));
    }

    @Test
    void aVanillaFrameIsNotALibraryModule() {
        JsonObject row = parsed(HEAD + "Description: Unexpected error\n\n"
                + "java.lang.NullPointerException: x\n"
                + "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.client.Minecraft.setScreen(Minecraft.java:1)\n", List.of());
        assertFalse(narrate(row).plainEnglish().contains("caller not known"));
    }

    // Part 1, #20: Kotlin for Forge could not find its Kotlin library

    private static JsonObject rawCrash(String text) {
        JsonObject c = new JsonObject();
        c.addProperty("failure_message", text);
        c.addProperty("log_excerpt", text);
        return c;
    }

    private static CrashClassifier.ClassifyContext installed(String... ids) {
        JsonArray mods = new JsonArray();
        for (String id : ids) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            mods.add(m);
        }
        return new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), false);
    }

    private static final String KOTLIN = "java.lang.NoClassDefFoundError: kotlin/jvm/internal/Intrinsics\n"
            + "\tat thedarkcolour.kotlinforforge.neoforge.KotlinLanguageLoader.loadMod(KotlinLanguageLoader.java:20)";

    @Test
    void kotlinForForgeOwnsTheRowAndSaysReinstall() {
        CrashClassifier.Classified c = CrashClassifier.classifyFull(rawCrash(KOTLIN), installed("othermod"));
        assertEquals("crash.mod.kotlin-missing-library", c.ruleId());
        JsonObject row = new JsonObject();
        row.addProperty("rule_id", c.ruleId());
        row.addProperty("failure_kind", c.classification().failureKind());
        row.addProperty("category", c.classification().category());
        assertEquals("Kotlin for Forge could not find its Kotlin library", CrashFixWords.title(row));
        assertTrue(CrashFixWords.fixHeadline(row).contains("reinstall the full Kotlin for Forge jar"),
                CrashFixWords.fixHeadline(row));
    }

    @Test
    void aMissingKotlinClassWithoutTheKotlinLoaderIsNotKotlinForForge() {
        CrashClassifier.Classified c = CrashClassifier.classifyFull(rawCrash(
                "java.lang.NoClassDefFoundError: kotlin/jvm/internal/Intrinsics\n"
                        + "\tat com.example.othermod.Thing.run(Thing.java:12)"), installed("othermod"));
        assertFalse("crash.mod.kotlin-missing-library".equals(c.ruleId()), c.ruleId());
    }

    @Test
    void theKotlinLoaderWithoutAMissingClassIsNotKotlinForForge() {
        CrashClassifier.Classified c = CrashClassifier.classifyFull(rawCrash(
                "java.lang.IllegalStateException: bad config\n"
                        + "\tat thedarkcolour.kotlinforforge.neoforge.KotlinLanguageLoader.loadMod(KotlinLanguageLoader.java:20)"),
                installed("othermod"));
        assertFalse("crash.mod.kotlin-missing-library".equals(c.ruleId()), c.ruleId());
    }

    // Part 3, #4: a mixin could not attach to the code it expects

    private static String injectionReport(String frameMod, String cause) {
        return HEAD + "Description: Initializing game\n\n"
                + "java.lang.RuntimeException: Mixin transformation of net.minecraft.world.level.Level failed\n"
                + "Caused by: org.spongepowered.asm.mixin.injection.throwables.InjectionError: " + cause + "\n"
                + frameMod;
    }

    private static final String FROM_MOD = "Critical injection failure: @Inject annotation on onTick could not find any targets "
            + "in examplemod.mixins.json:LevelMixin from mod examplemod";

    private static CrashClassifier.Classified full(String text, String... installedIds) {
        return CrashClassifier.classifyFull(parsed(text, List.of(installedIds)), installed(installedIds));
    }

    @Test
    void anInjectionFailureNamesTheModFromTheMixinText() {
        CrashClassifier.Classified c = full(injectionReport("", FROM_MOD), "examplemod", "othermod");
        assertEquals("crash.mod.mixin-injection-failed", c.ruleId());
        assertEquals("examplemod", c.classification().suspectModId());
        JsonObject row = parsed(injectionReport("", FROM_MOD), List.of("examplemod", "othermod"));
        String plain = CrashNarrator.narrate(row, new JsonArray(), installed("examplemod", "othermod"), null).plainEnglish();
        assertEquals("Mixin from mod examplemod could not attach to the code it expects. This examplemod may be made for another version of Minecraft or of the mod it changes.", plain);
        assertTrue(c.classification().fixHints().get(0).getAsString().equals("Back up the server first."));
    }

    @Test
    void theBracketIdNamesTheModForApplicationFailures() {
        CrashClassifier.Classified c = full(injectionReport("",
                "Mixin application of examplemod.mixins.json:LevelMixin from Example Mod (examplemod) has failed"),
                "examplemod");
        assertEquals("crash.mod.mixin-injection-failed", c.ruleId());
        assertEquals("examplemod", c.classification().suspectModId());
    }

    @Test
    void aFailedInjectionCheckWithOnlyAConfigNameUsesTheConfigPrefixWhenInstalled() {
        String cause = "@Inject(...) in examplemod.mixins.json:LevelMixin failed injection check, (0/1) succeeded";
        assertEquals("examplemod", full(injectionReport("", cause), "examplemod").classification().suspectModId());
        // Near miss: the prefix is not an installed mod, so no name.
        assertNull(full(injectionReport("", cause), "othermod").classification().suspectModId());
    }

    @Test
    void twoDifferentOwnersNameNone() {
        // Round 2, B5: an owner counts only after a config.json:Class. Was: a config name on its own.
        String cause = "Critical injection failure in a.mixins.json:A from mod examplemod and b.mixins.json:B from mod othermod";
        CrashClassifier.Classified c = full(injectionReport("", cause), "examplemod", "othermod");
        assertEquals("crash.mod.mixin-injection-failed", c.ruleId());
        assertNull(c.classification().suspectModId());
    }

    @Test
    void whenMixinThrewTheRowAndTheSentenceNameTheModOfTheText() {
        // Round 4, R3-m3: was primary othermod with a sentence about examplemod, so one row named two mods.
        String frame = "\tat TRANSFORMER/othermod@1.0/com.example.other.Thing.run(Thing.java:3)\n";
        CrashClassifier.Classified c = full(injectionReport(frame, FROM_MOD), "examplemod", "othermod");
        assertEquals("examplemod", c.classification().primaryModId());
        assertEquals("examplemod", c.classification().suspectModId());
    }

    @Test
    void aSoftMixinTextIsNotAnInjectionFailure() {
        CrashClassifier.Classified c = full(injectionReport("", "An injection check passed for examplemod, application queued"),
                "examplemod");
        assertFalse("crash.mod.mixin-injection-failed".equals(c.ruleId()), c.ruleId());
    }

    @Test
    void theClearerMixinRulesStillWin() {
        CrashClassifier.Classified init = full(injectionReport("",
                "MixinInitialisationError: Error initialising mixin config examplemod.mixins.json; " + FROM_MOD), "examplemod");
        assertEquals("crash.mod.load-mixin", init.ruleId());
    }

    // Part 4, #5: blame order. A wrapper is never the cause; a handler name fills only when no mod is named.

    private static String blameReport(String... frames) {
        return HEAD + "Description: Ticking entity\n\njava.lang.NullPointerException: x\n" + String.join("", frames);
    }

    private static String xf(String id, String cls) {
        return "\tat TRANSFORMER/" + id + "@1.0/" + cls + ".run(A.java:1)\n";
    }

    private static final String HANDLER = "\tat net.minecraft.client.gui.Font.localvar$ckn000$examplemod$exampleFont(Font.java:10)\n";

    @Test
    void aWrapperFrameIsNeverBlamedWhileAnotherModIsInTheFrames() {
        for (String wrapper : new String[] {"architectury", "connector", "neruina"}) {
            assertEquals("examplemod", primary(parsed(blameReport(xf(wrapper, "com.example.wrap.Hook"),
                    xf("examplemod", "com.example.mod.A")), List.of())), wrapper);
        }
    }

    @Test
    void aWrapperAloneInTheFramesNamesNone() {
        assertNull(primary(parsed(blameReport(xf("architectury", "com.example.wrap.Hook")), List.of())));
        assertNull(primary(parsed(blameReport(xf("neruina", "com.example.wrap.Hook")), List.of("neruina"))));
    }

    @Test
    void aHandlerNameFillsWhenNoModFrameNamesOne() {
        assertEquals("examplemod", primary(parsed(blameReport(HANDLER), List.of())));
        assertEquals("examplemod", primary(parsed(blameReport(HANDLER), List.of("examplemod", "othermod"))));
        // Near miss: the handler id is not installed, so no name.
        assertNull(primary(parsed(blameReport(HANDLER), List.of("othermod"))));
    }

    @Test
    void theHandlerOnTopIsNamedBeforeTheModFrameUnderIt() {
        // LL4 final review B2: the handler on top is the code that threw. Was: othermod, the mod of the frame under it.
        assertEquals("examplemod", primary(parsed(blameReport(HANDLER, xf("othermod", "com.example.other.A")), List.of("examplemod", "othermod"))));
        // A wrapper does not count as the named mod: the handler fills.
        assertEquals("examplemod", primary(parsed(blameReport(HANDLER, xf("architectury", "com.example.wrap.Hook")), List.of())));
    }

    @Test
    void theHandlerThatThrewIsNamedOverOneBelowIt() {
        String other = "\tat net.minecraft.client.gui.Font.redirect$zjb000$othermod$thing(Font.java:11)\n";
        // Round 2, B6: only the top handler threw. Was: null, because any second handler in the stack hid the first.
        assertEquals("examplemod", primary(parsed(blameReport(HANDLER, other), List.of())));
        assertEquals("othermod", primary(parsed(blameReport(other, HANDLER), List.of())));
        // The game and loaders never own a handler.
        assertNull(primary(parsed(blameReport("\tat net.minecraft.A.handler$zzc000$minecraft$x(A.java:1)\n"), List.of())));
    }

    @Test
    void aPlainDollarInAFrameIsNotAHandlerName() {
        assertNull(primary(parsed(blameReport("\tat net.minecraft.A.lambda$run$0(A.java:1)\n"), List.of())));
    }

    // Part 5, G3: a missing method, field or implementation between two mods

    // Round 2, B7: the owner of the called class is proven by a frame of libmod in the same package, and the two mods do
    // not share their first two package words. Was: com.example.mod against com.example.libmod, owned by a package word.
    private static final String CALLER_FRAME = "\tat TRANSFORMER/examplemod@1.0/org.caller.mod.Widget.tick(Widget.java:10)\n"
            + "\tat TRANSFORMER/libmod@1.0/com.example.libmod.api.Other.run(Other.java:3)\n"
            + "\tat net.minecraft.world.entity.Entity.baseTick(Entity.java:1)\n";

    private static String apiReport(String error, String frames) {
        return HEAD + "Description: Ticking entity\n\n" + error + "\n" + frames;
    }

    private static CrashClassifier.Classification apiClassify(String error, String frames, String... ids) {
        JsonObject row = parsed(apiReport(error, frames), List.of(ids));
        return CrashClassifier.classify(row, installed(ids));
    }

    private static String apiPlain(String error, String frames, String... ids) {
        JsonObject row = parsed(apiReport(error, frames), List.of(ids));
        return CrashNarrator.narrate(row, new JsonArray(), installed(ids), null).plainEnglish();
    }

    private static boolean hasApi(CrashClassifier.Classification c) {
        return c.details() != null && c.details().has("api_called");
    }

    @Test
    void aMissingMethodOfAnotherModNamesTheCallerAndTheCalled() {
        String err = "java.lang.NoSuchMethodError: 'void com.example.libmod.api.Thing.run(int)'";
        CrashClassifier.Classification c = apiClassify(err, CALLER_FRAME, "examplemod", "libmod");
        assertEquals("examplemod", c.primaryModId(), c.toString());
        assertEquals("libmod", c.details().get("api_called").getAsString());
        String plain = apiPlain(err, CALLER_FRAME, "examplemod", "libmod");
        assertTrue(plain.contains("examplemod calls code that the installed libmod does not have"), plain);
        assertTrue(c.fixHints().toString().contains("Back up the server first."), c.fixHints().toString());
    }

    @Test
    void anOlderMethodFormAlsoNamesTheCalled() {
        String err = "java.lang.NoSuchMethodError: com.example.libmod.api.Thing.run(I)V";
        assertEquals("libmod", apiClassify(err, CALLER_FRAME, "examplemod", "libmod").details().get("api_called").getAsString());
    }

    @Test
    void anAbstractMethodErrorNamesTheModWhoseClassLacksTheMethod() {
        // Round 2, B7: was api_called libmod with the frame owner as the caller, whatever mod the receiver class is in.
        String err = "java.lang.AbstractMethodError: Receiver class org.caller.mod.Impl does not define or inherit an implementation"
                + " of the resolved method 'abstract void run()' of interface com.example.libmod.api.Thing.";
        CrashClassifier.Classification c = apiClassify(err, CALLER_FRAME, "examplemod", "libmod");
        assertEquals("examplemod", c.details().get("api_lacks").getAsString(), c.toString());
        assertEquals("libmod", c.details().get("api_expects").getAsString(), c.toString());
        assertEquals("examplemod", c.primaryModId());
    }

    @Test
    void aMissingFieldNamesNoOwnerSoNoClaim() {
        // The JVM message holds only the field name, so the owner is not known.
        String err = "java.lang.NoSuchFieldError: counter";
        assertFalse(hasApi(apiClassify(err, CALLER_FRAME, "examplemod", "libmod")));
        assertFalse(apiPlain(err, CALLER_FRAME, "examplemod", "libmod").contains("does not have"));
    }

    @Test
    void aMinecraftOrLoaderClassIsNotAModToModMismatch() {
        String mc = "java.lang.NoSuchMethodError: 'void net.minecraft.world.level.Level.thing(int)'";
        assertFalse(hasApi(apiClassify(mc, CALLER_FRAME, "examplemod", "libmod")));
        String loader = "java.lang.NoSuchMethodError: 'void net.neoforged.neoforge.common.Thing.run()'";
        assertFalse(hasApi(apiClassify(loader, CALLER_FRAME, "examplemod", "libmod")));
        // Still the mod in the frame, as before.
        assertEquals("examplemod", apiClassify(mc, CALLER_FRAME, "examplemod", "libmod").primaryModId());
        assertFalse(apiPlain(mc, CALLER_FRAME, "examplemod", "libmod").contains("does not have"));
    }

    @Test
    void aMissingMethodInTheCallersOwnClassIsAPlainBug() {
        String err = "java.lang.NoSuchMethodError: 'void org.caller.mod.Helper.run(int)'";
        assertFalse(hasApi(apiClassify(err, CALLER_FRAME, "examplemod", "libmod")));
    }

    @Test
    void aLibraryClassIsNotAMod() {
        String err = "java.lang.NoSuchMethodError: 'void com.google.common.collect.Thing.run(int)'";
        assertFalse(hasApi(apiClassify(err, CALLER_FRAME, "examplemod", "libmod")));
    }

    @Test
    void aCalledModThatIsNotInstalledMakesNoClaim() {
        String err = "java.lang.NoSuchMethodError: 'void com.example.libmod.api.Thing.run(int)'";
        // Round 2, B7: without its own frame, so nothing proves libmod is loaded. Was: CALLER_FRAME, which had no libmod frame.
        String frames = CALLER_FRAME.lines().filter(x -> !x.contains("libmod")).collect(java.util.stream.Collectors.joining("\n")) + "\n";
        assertFalse(hasApi(apiClassify(err, frames, "examplemod")));
        assertFalse(hasApi(apiClassify(err, frames)));
    }

    @Test
    void noModFrameMeansNoCaller() {
        String err = "java.lang.NoSuchMethodError: 'void com.example.libmod.api.Thing.run(int)'";
        assertFalse(hasApi(apiClassify(err, "\tat net.minecraft.world.entity.Entity.baseTick(Entity.java:1)\n", "examplemod", "libmod")));
    }

    @Test
    void anotherErrorTypeMentioningTheClassIsNotAnApiMismatch() {
        String err = "java.lang.IllegalStateException: Cannot use com.example.libmod.api.Thing.run(int) here";
        assertFalse(hasApi(apiClassify(err, CALLER_FRAME, "examplemod", "libmod")));
    }

    // Part 7, G7: a watchdog stall is not pinned on a mod from a vanilla stack

    private static String watchdogReport(String serverFrames, String dumpFrames) {
        return HEAD + "Description: Watching Server\n\njava.lang.Error: Server Watchdog detected that a single server tick took 60.00 seconds (should be max 0.05)\n"
                + "\tat net.minecraft.server.dedicated.ServerWatchdog.run(ServerWatchdog.java:52)\n"
                + "\n-- Thread Dump --\nDetails:\n\tThreads: \"Server thread\" prio=8 Id=1 RUNNABLE\n" + serverFrames
                + "\t\"Worker-1\" daemon prio=5 Id=40 WAITING\n" + dumpFrames;
    }

    @Test
    void aWatchdogOnAVanillaStackIsNotPinnedOnAHandlerName() {
        assertNull(primary(parsed(watchdogReport(HANDLER, ""), List.of("examplemod"))));
        // Near miss: the same handler on a crash that is not a watchdog still fills.
        assertEquals("examplemod", primary(parsed(blameReport(HANDLER), List.of("examplemod"))));
    }

    @Test
    void aWatchdogWithAModFrameOnTheServerThreadStillNamesIt() {
        assertEquals("examplemod", primary(parsed(watchdogReport(xf("examplemod", "com.example.mod.A"), ""), List.of("examplemod"))));
    }

    @Test
    void aModSeenOnlyOnAnotherThreadIsNotNamedAndNotInTheFrames() {
        JsonObject row = parsed(watchdogReport("\tat net.minecraft.server.MinecraftServer.tickServer(MinecraftServer.java:1)\n",
                xf("examplemod", "com.example.mod.A")), List.of("examplemod"));
        assertNull(primary(row));
        assertFalse(row.toString().contains("\"mod_id\":\"examplemod\""));
    }
}
