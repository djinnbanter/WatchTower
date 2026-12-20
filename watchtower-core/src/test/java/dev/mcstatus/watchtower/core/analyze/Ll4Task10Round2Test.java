package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * LL4 task 10 round 2: the inputs of the review, read on the final row of the report. Names are made up. The DR twin is
 * web/dr-viewer/analyze/ll4Task10Round2.test.mjs, with the same inputs.
 */
class Ll4Task10Round2Test {

    private static final String FATAL = "[30Nov2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModLoader/]: Mod loading has failed";
    private static final String STOP = "[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server";
    private static final String HEAD = "---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\nDescription: Exception in server tick loop\n\n";
    private static final String NPE = "java.lang.NullPointerException: x";

    /** The final row: what the report builder writes for one crash. */
    private record Row(JsonObject json) {

        String str(String key) {
            return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsString() : null;
        }

        String primary() {
            return str("primary_mod_id");
        }

        String suspect() {
            return str("suspect_mod_id");
        }

        String plain() {
            return str("plain_english");
        }

        String rule() {
            return str("rule_id");
        }

        List<String> hints() {
            List<String> out = new ArrayList<>();
            json.getAsJsonArray("fix_hints").forEach(h -> out.add(h.getAsString()));
            return out;
        }

        boolean says(String id) {
            return java.util.regex.Pattern.compile("\\b" + id + "\\b").matcher(plain() + " " + String.join(" ", hints())).find();
        }

        boolean hasApi() {
            return json.has("api_called") || json.has("api_lacks");
        }

        void unnamed() {
            assertNull(primary(), json.toString());
            assertNull(suspect(), json.toString());
        }
    }

    private static Row finalRow(JsonObject crash, List<String> ids) {
        JsonObject staging = new JsonObject();
        staging.add("meta", new JsonObject());
        JsonArray crashes = new JsonArray();
        crashes.add(crash);
        JsonObject mc = new JsonObject();
        mc.add("new_crash_reports", crashes);
        staging.add("minecraft", mc);
        JsonArray mods = new JsonArray();
        for (String id : ids) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            mods.add(m);
        }
        JsonObject optional = new JsonObject();
        optional.add("mods", mods);
        staging.add("optional", optional);
        GatheredInputs in = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits(),
                new RulebookService(RulebookService.builtinBook()));
        JsonArray rows = FactsBuilder.build(in).getAsJsonObject("optional").getAsJsonArray("crash_summaries");
        assertEquals(1, rows.size());
        return new Row(rows.get(0).getAsJsonObject());
    }

    private static JsonObject parsed(String text, List<String> ids) {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-x.txt");
        row.addProperty("time", "2026-11-30T10:00:00Z");
        CrashReportParser.parse(text, ids).applyTo(row);
        return row;
    }

    private static Row report(String body, String... ids) {
        return finalRow(parsed(HEAD + body, List.of(ids)), List.of(ids));
    }

    private static Row list(List<String> ids, String... lines) {
        JsonObject rec = LogFatalCrash.active().fromBootWindow(List.of(lines), false, false, Set.copyOf(ids)).orElseThrow();
        return finalRow(rec, ids);
    }

    private static Row log(String... lines) {
        return list(List.of(), lines);
    }

    private static String l(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private static String bullet(String name, String id) {
        return "\t- " + name + " (" + id + ") has failed to load correctly";
    }

    private static String xf(String id, String cls) {
        return "\tat TRANSFORMER/" + id + "@1.0/" + cls + ".run(A.java:1)";
    }

    private static String mc(String cls, String method) {
        return "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft." + cls + "." + method + "(A.java:1)";
    }

    private static String mc(String cls) {
        return mc(cls, "tick");
    }

    // B1: the final row keeps the decision of the log reader

    @Test
    void b1TwoFailedModsNameNoneAndBothAreListed() {
        Row row = log(FATAL, bullet("A", "alphamod"), xf("alphamod", "com.ex.alphamod.A"), bullet("B", "betamod"),
                xf("betamod", "com.ex.betamod.B"), STOP);
        row.unnamed();
        assertEquals("2 mods failed to load: alphamod, betamod.", row.plain());
        assertTrue(row.hints().get(0).startsWith("Back up the server first."), row.hints().toString());
    }

    @Test
    void b1ALibraryFrameAloneNamesNone() {
        Row row = log(FATAL, NPE, xf("sodium", "net.caffeinemc.A"), STOP);
        row.unnamed();
        assertFalse(row.says("sodium"), row.plain());
    }

    @Test
    void b1OneFailedModIsNamed() {
        assertEquals("alphamod", log(FATAL, bullet("A", "alphamod"), STOP).primary());
        assertEquals("alphamod", log(FATAL, NPE, xf("alphamod", "com.ex.alphamod.A"), STOP).primary());
    }

    // B2: only the fatal entries are read

    @Test
    void b2TheNextLogEntryNeverNamesAMod() {
        Row row = log(FATAL, "[30Nov2026 10:00:03.000] [Server thread/WARN] [betamod/]: Could not read skin cache",
                "java.io.IOException: x", xf("betamod", "com.ex.betamod.Skin"), STOP);
        row.unnamed();
        assertFalse(row.says("betamod"), row.plain());
    }

    @Test
    void b2ABulletInAnInfoOrWarnEntryIsNotRead() {
        for (String level : List.of("INFO", "WARN")) {
            log(FATAL, "[30Nov2026 10:00:03.000] [main/" + level + "] [x/]: note",
                    "[30Nov2026 10:00:04.000] [main/WARN] [x/]: - B (betamod) has failed to load correctly", STOP).unnamed();
        }
    }

    @Test
    void b2ALaterFatalEntryAndAPrintedReportStillNameTheMod() {
        assertEquals("alphamod", log(FATAL, "[30Nov2026 10:00:03.000] [main/FATAL] [x/]: Failed to start", NPE,
                xf("alphamod", "com.ex.alphamod.A"), STOP).primary());
        assertEquals("alphamod", log(FATAL, "[30Nov2026 10:00:03.000] [main/INFO] [STDOUT/]: ---- Minecraft Crash Report ----",
                "Description: Mod loading failures have occurred", NPE, xf("alphamod", "com.ex.alphamod.A"), STOP).primary());
    }

    private static String[] hung(String... ids) {
        List<String> out = new ArrayList<>(List.of(FATAL, "java.util.concurrent.CompletionException: x",
                "\tat java.base/java.util.concurrent.A.run(A.java:1)"));
        for (String id : ids) {
            out.add("\tSuppressed: " + NPE);
            out.add("\t\tat TRANSFORMER/" + id + "@1.0/com.ex." + id + ".A.run(A.java:1)");
        }
        out.add(STOP);
        return out.toArray(String[]::new);
    }

    @Test
    void b2SuppressedStacksNameAModOnlyWhenItIsTheOnlyOne() {
        assertEquals("alphamod", log(hung("alphamod", "alphamod")).primary());
        log(hung("alphamod", "betamod")).unnamed();
    }

    // B3: a thread dump in the log

    private static Row dump(String server, String other) {
        return log("[30Nov2026 10:00:02.000] [Server Watchdog/FATAL] [x/]: A single server tick took 60.00 seconds (should be max 0.05)",
                "[30Nov2026 10:00:02.100] [Server Watchdog/FATAL] [x/]: Considering it to be crashed, server will forcibly shutdown.",
                "\"Server thread\" prio=8 Id=1 RUNNABLE", server, "\"Worker-1\" daemon prio=5 Id=40 WAITING", other, STOP);
    }

    @Test
    void b3AModSeenOnlyOnAnotherThreadIsNotNamed() {
        Row row = dump(mc("world.level.Level"), xf("betamod", "com.ex.betamod.Worker"));
        row.unnamed();
        assertFalse(row.says("betamod"), row.plain());
    }

    @Test
    void b3AHandlerNameOnAnotherThreadOrOnTheWatchdogStackIsNotAName() {
        String handler = mc("world.level.Level", "handler$abc000$betamod$x");
        dump(mc("world.level.Level"), handler).unnamed();
        dump(handler, mc("A")).unnamed();
    }

    @Test
    void b3AModFrameOnTheServerThreadIsNamed() {
        assertEquals("alphamod", dump(xf("alphamod", "com.ex.alphamod.Tick"), xf("betamod", "com.ex.betamod.Worker")).primary());
    }

    // B4 and B5: who a mixin text names

    private static final String INJECT = "org.spongepowered.asm.mixin.injection.throwables.InjectionError: Critical injection failure: ";

    private static String ownerOf(String text, String... ids) {
        CrashClassifier.Classification c = CrashClassifier.classifyMixinInjection(text,
                new CrashClassifier.ClassifyContext(new JsonArray(), MixinConfigIndex.empty(), false), Set.of(ids), null);
        return c.details() != null && c.details().has("mixin_owner") ? c.details().get("mixin_owner").getAsString() : null;
    }

    @Test
    void b4TheSentenceNamesTheOwnerTheTextGives() {
        Row r = report(l("java.lang.RuntimeException: wrap", xf("alphamod", "com.ex.alphamod.Init"),
                "Caused by: " + INJECT + "Callback method onTick in betamod.mixins.json:LevelMixin from mod betamod failed injection check",
                "\tat org.spongepowered.asm.mixin.injection.struct.InjectionInfo.postInject(A.java:1)"), "alphamod", "betamod");
        assertEquals("crash.mod.mixin-injection-failed", r.rule());
        assertEquals("betamod", r.suspect());
        assertEquals("betamod", r.primary());
        assertTrue(r.plain().startsWith("Mixin from mod betamod could not attach"), r.plain());
        assertFalse(r.says("alphamod"), r.plain() + r.hints());
        assertTrue(r.hints().get(0).startsWith("Back up the server first."), r.hints().toString());
    }

    @Test
    void b4WithNoOwnerInTheTextTheWordsAreGeneric() {
        Row r = report(l("java.lang.RuntimeException: wrap", xf("alphamod", "com.ex.alphamod.Init"),
                "Caused by: " + INJECT + "something"), "alphamod", "betamod");
        assertTrue(r.plain().startsWith("A mixin could not attach"), r.plain());
        assertFalse(r.says("alphamod"), r.plain() + r.hints());
    }

    @Test
    void b5TheSpongeArrowAndAFullStopAreNotPartOfTheId() {
        for (String[] ids : new String[][] {{}, {"betamod", "alphamod"}}) {
            assertEquals("betamod", ownerOf("Critical injection failure in betamod.mixins.json:LevelMixin from mod betamod->@Inject::onTick(V) bad", ids));
            assertEquals("betamod", ownerOf("Critical injection failure in betamod.mixins.json:LevelMixin from mod betamod.", ids));
        }
        for (String[] ids : new String[][] {{}, {"beta-mod"}}) {
            assertEquals("beta-mod", ownerOf("Critical injection failure in beta-mod.mixins.json:LevelMixin from mod beta-mod failed", ids));
        }
    }

    @Test
    void b5AWordAfterFromModWithNoConfigBeforeItIsNotAnId() {
        for (String[] ids : new String[][] {{}, {"the", "alphamod"}}) {
            assertNull(ownerOf("Critical injection failure while loading a class from mod the server has", ids));
        }
    }

    @Test
    void b5AWrapperOrTheLoaderIsNeverTheOwner() {
        for (String id : List.of("connector", "architectury", "neoforge", "mixinextras")) {
            for (String[] ids : new String[][] {{}, {id}}) {
                assertNull(ownerOf("Critical injection failure in " + id + ".mixins.json:LevelMixin from mod " + id + " failed", ids), id);
            }
            assertNull(ownerOf("Mixin application of x.mixins.json:M from Some Name (" + id + ") has failed", id), id);
        }
    }

    @Test
    void b5AConfigThatIsOnlyMentionedNamesNone() {
        assertNull(ownerOf("Critical injection failure: com.x.LevelMixin. Loaded configs alphamod.mixins.json", "alphamod"));
        assertNull(ownerOf("Critical injection failure in lib.alphamod.mixins.json:LevelMixin", "alphamod"));
        assertEquals("alphamod", ownerOf("Critical injection failure in alphamod.mixins.json:LevelMixin", "alphamod"));
    }

    @Test
    void b5TheMixinListOfAFrameNamesNone() {
        assertNull(ownerOf("Critical injection failure\n\tat net.minecraft.A.b(A.java:1) {re:mixin,pl:mixin:APP:alphamod.mixins.json:LevelMixin from mod alphamod,pl:mixin:A}", "alphamod"));
    }

    @Test
    void b5HalfAnIdOfACutLineIsNotTaken() {
        assertNull(ownerOf("Critical injection failure in betamod.mixins.json:LevelMixin from mod beta"));
        assertEquals("alphamod", ownerOf("Critical injection failure in alphamod-common.mixins.json:LevelMixin from mod alphamod "));
    }

    private static Row applyFailed(String text) {
        return log("[30Nov2026 10:00:02.000] [main/ERROR] [mixin/]: Mixin apply failed " + text, STOP);
    }

    @Test
    void b5AFatalLogLineKeepsTheIdAndDropsTheArrow() {
        assertEquals("betamod", applyFailed("betamod.mixins.json:LevelMixin from mod betamod->@Inject::x").primary());
        assertNull(applyFailed("while reading a class from mod the server has").primary());
        assertNull(applyFailed("connector.mixins.json:LevelMixin from mod connector -> x").primary());
    }

    // B6: which handler name proves a mod

    private static String h(String injector, String id) {
        return mc("world.level.Level", injector + "$abc000$" + id + "$a");
    }

    @Test
    void b6ARedirectOrAWrapBelowTheTopNamesNone() {
        String[][] cases = {{"redirect", "lithium"}, {"wrapOperation", "modernfix"}, {"redirect", "alphamod"},
                {"wrapOperation", "alphamod"}, {"wrapMethod", "alphamod"}, {"wrapWithCondition", "alphamod"}};
        for (String[] c : cases) {
            Row r = report(l(NPE, mc("A"), mc("B"), h(c[0], c[1])), c[1]);
            assertNull(r.primary(), c[0] + c[1]);
            assertFalse(r.says(c[1]), r.plain());
        }
    }

    @Test
    void b6LoaderPartsOptimisersLibrariesAndWrappersAreNeverNamedByAHandler() {
        for (String id : List.of("fabric", "fabric_events_interaction_v0", "mixinextras", "lithium", "modernfix", "c2me_base",
                "architectury", "minecraft", "balm")) {
            assertNull(report(l(NPE, h("handler", id))).primary(), id);
            assertNull(report(l(NPE, h("handler", id)), id).primary(), id);
        }
    }

    @Test
    void b6ADiskNetworkOrMemoryErrorIsNotPinnedOnAHandler() {
        for (String head : List.of("java.io.IOException: disk full",
                "java.nio.file.FileSystemException: x: No space left on device", "java.net.BindException: in use",
                "java.lang.OutOfMemoryError: Java heap space")) {
            assertNull(report(l(head, h("handler", "alphamod")), "alphamod").primary(), head);
            assertNull(report(l(NPE, mc("A"), "Caused by: " + head, h("handler", "alphamod")), "alphamod").primary(), head);
        }
    }

    @Test
    void b6OnlyTheInnermostExceptionIsReadNotALaterSection() {
        assertNull(report(l(NPE, mc("A"), "",
                "A detailed walkthrough of the error, its code path and all known details is as follows:", "", "-- Head --",
                "Stacktrace:", h("handler", "alphamod")), "alphamod").primary());
        assertNull(report(l("java.lang.RuntimeException: wrap", h("handler", "alphamod"), "Caused by: " + NPE, mc("A")), "alphamod").primary());
    }

    @Test
    void b6OtherCodeAboveTheHandlerNamesNone() {
        assertNull(report(l(NPE, "\tat com.other.lib.Thing.run(A.java:1)", h("handler", "alphamod")), "alphamod").primary());
        assertNull(report(l(NPE, mc("A"), mc("B"), mc("C"), mc("D"), mc("E"), h("handler", "alphamod")), "alphamod").primary());
        assertNull(report(l(NPE, mc("A", "othermod$merged"), h("handler", "alphamod")), "alphamod").primary());
    }

    @Test
    void b6TheHandlerThatThrewIsNamed() {
        assertEquals("alphamod", report(l(NPE, h("handler", "alphamod")), "alphamod").primary());
        assertEquals("alphamod", report(l(NPE, h("handler", "alphamod"))).primary());
        assertEquals("alphamod", report(l(NPE, "\tat java.base/java.util.Objects.requireNonNull(A.java:1)", mc("A"),
                mc("B", "lambda$x$0"), h("handler", "alphamod")), "alphamod").primary());
        assertEquals("alphamod", report(l(NPE, h("wrapMethod", "alphamod")), "alphamod").primary());
        assertEquals("alphamod", report(l(NPE, h("redirect", "alphamod")), "alphamod").primary());
    }

    @Test
    void i4AHandlerIdThatIsNotInstalledIsNotNamed() {
        report(l(NPE, h("handler", "notmod")), "alphamod").unnamed();
        assertEquals("notmod", report(l(NPE, h("handler", "notmod")), "notmod").primary());
    }

    // B7: who calls what

    private static final String NSME = "java.lang.NoSuchMethodError: 'void com.ex.libmod.api.Thing.run(int)'";
    private static final String LIB = xf("libmod", "com.ex.libmod.api.Other");
    private static final String ALPHA = xf("alphamod", "org.alpha.mod.Widget");

    @Test
    void b7TheFrameThatMadeTheCallIsTheCaller() {
        Row r = report(l(NSME, ALPHA, LIB), "alphamod", "libmod");
        assertEquals("alphamod", r.primary());
        assertEquals("alphamod", r.suspect());
        assertEquals("alphamod", r.str("api_caller"));
        assertEquals("libmod", r.str("api_called"));
        assertTrue(r.plain().contains("alphamod calls code that the installed libmod does not have"), r.plain());
        assertTrue(r.hints().get(0).startsWith("Back up the server first."), r.hints().toString());
    }

    @Test
    void b7AHandlerAtTheTopMadeTheCall() {
        Row r = report(l(NSME, mc("Level", "handler$abc000$hookmod$onTick"), ALPHA, LIB), "alphamod", "libmod", "hookmod");
        assertEquals("hookmod", r.primary());
        assertEquals("hookmod", r.str("api_caller"));
        assertEquals("libmod", r.str("api_called"));
        assertFalse(r.says("alphamod"), r.plain() + r.hints());
    }

    @Test
    void b7AWrapperOrTheGameAtTheTopLeavesTheCallerUnknown() {
        for (String top : List.of(xf("architectury", "dev.arch.Hook"), mc("Level"), mc("Level", "handler$abc000$notmod$x"))) {
            Row r = report(l(NSME, top, ALPHA, LIB), "alphamod", "libmod");
            assertFalse(r.hasApi(), top);
            assertNull(r.primary(), top);
            assertFalse(r.says("alphamod"), r.plain() + r.hints());
        }
    }

    @Test
    void b7TheInnermostExceptionDecidesTheCaller() {
        Row r = report(l("java.lang.RuntimeException: wrap", ALPHA, "Caused by: " + NSME, xf("gammamod", "net.gamma.Caller"), LIB),
                "alphamod", "gammamod", "libmod");
        assertEquals("gammamod", r.primary());
        assertEquals("gammamod", r.str("api_caller"));
        assertEquals("libmod", r.str("api_called"));
        assertFalse(r.says("alphamod"), r.plain() + r.hints());
    }

    private static final String AME = "java.lang.AbstractMethodError: Receiver class com.im.implmod.Impl does not define or inherit an"
            + " implementation of the resolved method 'abstract void run()' of interface com.ex.libmod.api.Thing.";

    @Test
    void b7AnAbstractMethodErrorBlamesTheClassThatLacksTheMethod() {
        Row r = report(l(AME, ALPHA, xf("implmod", "com.im.implmod.Start"), LIB), "alphamod", "implmod", "libmod");
        assertEquals("implmod", r.primary());
        assertEquals("implmod", r.suspect());
        assertEquals("implmod", r.str("api_lacks"));
        assertEquals("libmod", r.str("api_expects"));
        assertTrue(r.plain().startsWith("implmod does not have a method that the installed libmod asks it for."), r.plain());
        assertFalse(r.says("alphamod"), r.plain() + r.hints());
    }

    @Test
    void b7AnUnprovenReceiverNamesNoMod() {
        Row r = report(l(AME, ALPHA, LIB), "alphamod", "implmod", "libmod");
        assertNull(r.primary());
        assertFalse(r.hasApi());
        assertFalse(r.says("alphamod") || r.says("implmod") || r.says("libmod"), r.plain() + r.hints());
    }

    @Test
    void b7AWordOfAPackageIsNotAnOwner() {
        String[][] cases = {{"net.somevendor.unlisted.create.Bridge", "create"}, {"com.vendor.mymod.api.Thing", "api"},
                {"org.alpha.curios.Helper", "curios"}};
        for (String[] c : cases) {
            Row r = report(l("java.lang.NoSuchMethodError: 'void " + c[0] + ".run(int)'", ALPHA), "alphamod", c[1]);
            assertFalse(r.hasApi(), c[0]);
            assertEquals("alphamod", r.primary(), c[0]);
        }
    }

    @Test
    void b7TheCallersOwnFirstTwoPackageWordsMakeNoClaim() {
        assertFalse(report(l("java.lang.NoSuchMethodError: 'void org.alpha.addon.Helper.run(int)'", ALPHA,
                xf("addonmod", "org.alpha.addon.Start")), "alphamod", "addonmod").hasApi());
    }

    @Test
    void b7WithAModFileLineTheSuspectIsTheCallerTheTextNames() {
        Row r = report(l(NSME, ALPHA, LIB, "", "-- Mod --", "Mod File: betamod.jar"), "alphamod", "betamod", "libmod");
        assertEquals("alphamod", r.primary());
        assertEquals("alphamod", r.suspect());
    }

    /** The jar index stands in for a frame of the called mod, when one installed mod holds the package. The DR viewer has no index. */
    @Test
    void b7TheJarIndexProvesTheOwnerWhenOneInstalledModHoldsThePackage(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) throws Exception {
        java.nio.file.Path mods = java.nio.file.Files.createDirectories(tmp.resolve("mods"));
        JsonArray list = new JsonArray();
        for (String id : List.of("alphamod", "libmod")) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            m.addProperty("jar_file", id + ".jar");
            list.add(m);
        }
        for (String[] jar : new String[][] {{"libmod.jar", "com/ex/libmod/api/Thing.class"}, {"alphamod.jar", "org/alpha/mod/Widget.class"}}) {
            try (java.util.jar.JarOutputStream out = new java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(mods.resolve(jar[0])))) {
                out.putNextEntry(new java.util.zip.ZipEntry(jar[1]));
                out.write(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
                out.closeEntry();
            }
        }
        java.nio.file.Files.createDirectories(tmp.resolve("watchtower"));
        var index = dev.mcstatus.watchtower.core.collect.mods.JarClassIndex.build(mods, list, tmp.resolve("watchtower").resolve("forensics-cache.json"));
        JsonObject crash = parsed(HEAD + l(NSME, ALPHA), List.of("alphamod", "libmod"));
        var with = CrashClassifier.classify(crash, new CrashClassifier.ClassifyContext(list, MixinConfigIndex.empty(), false, index));
        assertEquals("libmod", with.details().get("api_called").getAsString());
        assertEquals("alphamod", with.primaryModId());
        var without = CrashClassifier.classify(crash, new CrashClassifier.ClassifyContext(list, MixinConfigIndex.empty(), false));
        assertFalse(without.details() != null && without.details().has("api_called"));
    }

    private static long parseMs(String text) {
        long t = System.nanoTime();
        parsed(text, List.of());
        return (System.nanoTime() - t) / 1_000_000;
    }

    @Test
    void b7AnEndlessClassNameIsReadInTime() {
        parseMs(HEAD + l(NPE, ALPHA));
        for (String head : List.of("java.lang.NoSuchMethodError: " + "a.".repeat(50000),
                "java.lang.AbstractMethodError: Receiver class " + "a.".repeat(50000) + " of interface " + "b.".repeat(50000))) {
            long ms = parseMs(HEAD + l(head, ALPHA));
            assertTrue(ms < 200, head.substring(0, 40) + " " + ms);
        }
    }

    // I1: thrown inside a library

    private static final String FABRIC = "\tat TRANSFORMER/fabric_events_interaction_v0@1.0/net.fabricmc.fabric.api.event.A.run(A.java:1)";

    @Test
    void i1OnlyTheFirstFrameSaysTheErrorWasThrownInsideALibrary() {
        for (String body : List.of(l(NPE, mc("A"), mc("B"), mc("C"), FABRIC),
                l(NPE, "\tat com.vendorx.somemod.Widget.tick(A.java:1)", FABRIC),
                l(NPE, mc("A"), "", "-- Entity being ticked --", "Stacktrace:", FABRIC))) {
            assertFalse(report(body).plain().contains("thrown inside"), report(body).plain());
        }
        String plain = report(l(NPE, FABRIC, mc("A"))).plain();
        assertTrue(plain.contains("thrown inside fabric_events_interaction_v0, caller not known"), plain);
    }

    // I2: library frames and cause blocks in a log

    @Test
    void i2AWellKnownLibraryAboveTheModIsNotNamed() {
        for (String id : List.of("geckolib", "mixinextras", "forgeconfigapiport", "kotlinforforge", "balm", "cloth_config")) {
            assertEquals("alphamod", log(FATAL, NPE, xf(id, "com.lib.Core"), xf("alphamod", "com.ex.alphamod.A"), STOP).primary(), id);
            assertNull(log(FATAL, NPE, xf(id, "com.lib.Core"), STOP).primary(), id);
        }
    }

    @Test
    void i2TwoModsInTheSameBlockNameNone() {
        assertEquals("alphamod", log(FATAL, NPE, xf("alphamod", "com.ex.alphamod.A"), xf("betamod", "com.ex.betamod.B"), STOP).primary());
    }

    @Test
    void i2TheLastCauseBlockComesFirst() {
        assertEquals("betamod", log(FATAL, "java.lang.RuntimeException: wrap", xf("alphamod", "com.ex.alphamod.A"),
                "Caused by: " + NPE, xf("betamod", "com.ex.betamod.B"), STOP).primary());
        assertEquals("alphamod", log(FATAL, "java.lang.RuntimeException: wrap", xf("alphamod", "com.ex.alphamod.A"),
                "Caused by: " + NPE, mc("A"), STOP).primary());
    }

    // I3: the Kotlin rule says one thing

    private static final String KLL = "\tat thedarkcolour.kotlinforforge.neoforge.KotlinLanguageLoader.loadMod(A.java:20)";

    @Test
    void i3AMissingBaseKotlinClassTellsOneStory() {
        Row row = report(l("java.lang.NoClassDefFoundError: kotlin/jvm/internal/Intrinsics", KLL));
        assertEquals("crash.mod.kotlin-missing-library", row.rule());
        assertEquals("kotlinforforge", row.primary());
        assertEquals("Kotlin for Forge started but could not find its own Kotlin library.", row.plain());
        assertEquals(List.of("Back up the server first.", "Reinstall the full Kotlin for Forge jar in `mods/`."), row.hints());
    }

    @Test
    void i3AClassOfANewerKotlinIsTheFaultOfTheModThatWantsIt() {
        Row r = report(l("java.lang.NoClassDefFoundError: kotlin/uuid/Uuid", xf("alphamod", "com.ex.alphamod.A"), KLL), "alphamod", "kotlinforforge");
        assertNotEquals("crash.mod.kotlin-missing-library", r.rule());
        assertEquals("alphamod", r.primary());
        assertEquals("crash.mod.kotlin-missing-library", report(l("java.lang.NoClassDefFoundError: kotlin/Unit", KLL), "kotlinforforge").rule());
    }

    // I5: time

    @Test
    void i5AFrameLineOfAHundredThousandLettersIsReadInTime() {
        parseMs(HEAD + l(NPE, ALPHA));
        ownerOf("Critical injection failure in alphamod.mixins.json:LevelMixin", "alphamod");
        for (String line : List.of("\tat " + "a".repeat(100000) + "(A.java:1)",
                "\tat net.minecraft.A." + "a$abc000$".repeat(11000) + "(A.java:1)", "\tat " + "a.".repeat(50000) + "b(A.java:1)",
                "x.".repeat(50000), "Critical injection failure " + " from mod ".repeat(10000),
                "Critical injection failure " + "a.json:".repeat(14000), "Mixin application of " + "x".repeat(100000))) {
            long ms = parseMs(HEAD + l(NPE, line));
            assertTrue(ms < 200, line.substring(0, 30) + " parser " + ms);
            long t = System.nanoTime();
            ownerOf("Critical injection failure " + line, "alphamod");
            ms = (System.nanoTime() - t) / 1_000_000;
            assertTrue(ms < 200, line.substring(0, 30) + " mixin " + ms);
        }
    }

    // I6: a bullet id must be a mod of this server

    @Test
    void i6ABulletIdThatIsNotInstalledIsNotTaken() {
        String the = "\t- Something in (the) has failed to load correctly";
        assertNull(list(List.of("alphamod"), FATAL, the, STOP).primary());
        assertEquals("alphamod", list(List.of("alphamod"), FATAL, the, bullet("A", "alphamod"), STOP).primary());
        assertEquals("betamod", list(List.of("alphamod"), FATAL, bullet("B", "betamod"), xf("betamod", "com.ex.betamod.B"), STOP).primary());
    }

    // The nine rows

    @Test
    void aDispatchBulletNamesTheFailingModInALogAndInAReport() {
        String b = "\t- Alpha Mod (alphamod) encountered an error while dispatching the net.neoforged.neoforge.registries.RegisterEvent event";
        assertEquals("alphamod", log(FATAL, b, xf("callermod", "com.ex.caller.A"), STOP).primary());
        String head = "net.neoforged.fml.ModLoadingException: Loading errors encountered:";
        assertEquals("alphamod", report(l(head, b, xf("callermod", "com.ex.caller.A")), "alphamod", "callermod").primary());
        Row two = report(l(head, b, b.replace("Alpha Mod (alphamod)", "Beta Mod (betamod)"), xf("callermod", "com.ex.caller.A")),
                "alphamod", "betamod", "callermod");
        assertNull(two.primary());
        assertEquals("2 mods failed to load: alphamod, betamod.", two.plain());
    }

    @Test
    void aReportNamesTheFirstModOfTheDeepestCauseBlock() {
        assertEquals("alphamod", report(l("java.lang.ExceptionInInitializerError: null", xf("callermod", "com.ex.caller.A"),
                "Caused by: java.lang.RuntimeException: Attempted to load class x", mc("A"), xf("alphamod", "com.ex.alphamod.A")),
                "alphamod", "callermod").primary());
    }

    private static String soe(String... frames) {
        return report("java.lang.StackOverflowError: Exception in server tick loop\n" + l(frames), "alphamod", "betamod", "lithium").primary();
    }

    @Test
    void aStackOverflowNamesAModOnlyWhenItOwnsTheRepeatingPart() {
        String a = xf("alphamod", "com.ex.alphamod.A");
        String b = xf("betamod", "com.ex.betamod.B");
        String wrap = mc("Level", "wrapOperation$abc000$betamod$x");
        assertEquals("alphamod", soe(a, mc("A"), a, mc("A"), b));
        assertNull(soe(a, b, a, b, a, b));
        assertNull(soe(a, mc("A"), b));
        // Nothing repeats, so nothing proves who called itself (LL4 task 10 round 3).
        assertNull(soe(mc("A"), a));
        assertNull(soe(a, wrap, a, wrap));
    }

    @Test
    void aClassCastWithTwoModsBelowTheGameNamesNone() {
        String cast = "java.lang.ClassCastException: class a.B cannot be cast to class c.D";
        String a = xf("alphamod", "com.ex.alphamod.A");
        String b = xf("betamod", "com.ex.betamod.B");
        Row none = report(l(cast, mc("A"), a, b), "alphamod", "betamod");
        assertNull(none.primary());
        assertFalse(none.says("alphamod") || none.says("betamod"), none.plain() + none.hints());
        assertEquals("alphamod", report(l(cast, a, b), "alphamod", "betamod").primary());
        assertEquals("alphamod", report(l(cast, mc("A"), a), "alphamod").primary());
    }

    @Test
    void aFrameLibraryAloneIsCantTellOnTheReportPath() {
        assertNull(report(l(NPE, xf("c2me_base", "com.ishland.c2me.base.A"))).primary());
        assertEquals("creativecore", report(l(NPE, xf("creativecore", "team.creative.A"))).primary());
    }

    private static Row pregen(String frame) {
        String dh = xf("distanthorizons", "com.seibel.A");
        String text = "[30Nov2026 10:00:00.000] [DH/WARN] [x/]: note\njava.lang.IllegalStateException: y\n" + dh + "\n"
                + HEAD.replace("Exception in server tick loop", "Watching Server")
                + l("java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds (should be max 0.05)",
                frame, "", "-- System Details --", "Details:", dh);
        return finalRow(parsed(text, List.of()), List.of());
    }

    @Test
    void aPregenModNeedsAFrameOnTheStalledStack() {
        Row off = pregen(xf("alphamod", "com.ex.alphamod.A"));
        assertEquals("crash.watchdog.fired", off.rule());
        assertEquals("alphamod", off.primary());
        assertEquals("alphamod", off.suspect());
        assertEquals("crash.watchdog.pregen", pregen(xf("distanthorizons", "com.seibel.A")).rule());
    }

    // Minors

    @Test
    void m4AVersionRangeIsNotAMinimumVersion() {
        for (String v : List.of("[2.0,3.0)", "(,3.0)")) {
            assertNull(CrashClassifier.classifyMissingDependency("Mod alphamod requires libshared " + v + " or above", null), v);
        }
        assertEquals("2.0", CrashClassifier.classifyMissingDependency("Mod alphamod requires libshared 2.0 or above", null)
                .details().get("min_version").getAsString());
    }

    @Test
    void theLoadMixinSentencesHoldNoDash() {
        RulebookService.builtinBook().text().forEach((id, text) -> {
            if (id.startsWith("text.crash.narrator.mixin_load")) {
                assertFalse(String.valueOf(text).contains("—"), id);
            }
        });
    }
}
