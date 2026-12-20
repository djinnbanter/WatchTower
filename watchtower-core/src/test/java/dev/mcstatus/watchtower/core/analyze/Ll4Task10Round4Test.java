package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashMtimeScanner;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.CrashReportScanner;
import dev.mcstatus.watchtower.core.collect.CrashStack;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import dev.mcstatus.watchtower.core.collect.mods.InstalledModIds;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.collect.mods.ModJarMetadataReader;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStoreTestAdapters;
import dev.mcstatus.watchtower.core.ops.write.CacheBlocks;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.util.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * LL4 task 10 round 4. Each input is one in which a mod that is not the cause could be named, read by the live scan, by the
 * report and, for a log, by the log reader. Names are made up. The DR twin is web/dr-viewer/analyze/ll4Task10Round4.test.mjs.
 */
class Ll4Task10Round4Test {

    private static final String FATAL = "[30Nov2026 10:00:02.000] [main/ERROR] [net.neoforged.fml.loading.ModLoader/]: Mod loading has failed";
    private static final String STOP = "[30Nov2026 10:00:30.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server";
    private static final String HEADER = "---- Minecraft Crash Report ----\n\nTime: 2026-11-30 10:00:00\nDescription: ";
    private static final String HEAD = HEADER + "Exception in server tick loop\n\n";
    private static final String SECTION = "\n\nA detailed walkthrough of the error, its code path and all known details is as follows:\n"
            + "-----\n\n-- Head --\nThread: Server thread\n";
    private static final String DETAILS = "\n-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n";
    private static final String TAIL = SECTION + DETAILS;
    private static final String NPE = "java.lang.NullPointerException: x";
    private static final String SOE = "java.lang.StackOverflowError: null";
    private static final String OUTER = "java.lang.RuntimeException: o";
    private static final String INJECT = "org.spongepowered.asm.mixin.injection.throwables.InjectionError: Critical injection failure: ";
    private static final String BETA_MIXIN = INJECT + "x in betamod.mixins.json:M from mod betamod";
    private static final String FILE = "crash-2026-11-30_10.00.00-server.txt";
    private static final List<String> IDS = List.of("alphamod", "betamod", "gammamod", "squaremap", "chunky");

    @TempDir
    Path tmp;
    private int dirs;

    @BeforeEach
    void clean() {
        InstalledModIds.clearForTests();
    }

    @AfterEach
    void closeStores() throws Exception {
        OpsStoreTestAdapters.cleanUp();
    }

    private static String l(String... lines) {
        return String.join("\n", lines) + "\n";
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

    private static final String ALPHA = xf("alphamod", "com.ex.alphamod.A");
    private static final String BETA = xf("betamod", "com.ex.betamod.B");
    private static final String GAMMA = xf("gammamod", "com.ex.gammamod.C");
    private static final String WRAP = mc("Level", "wrapOperation$zza000$alphamod$wrapSet");

    private static String repeat(int n, String... lines) {
        return String.join("\n", Collections.nCopies(n, String.join("\n", lines)));
    }

    private static String game(int n) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(mc("G" + i));
        }
        return String.join("\n", out);
    }

    private static String str(JsonObject row, String key) {
        return Json.str(row, key, null);
    }

    // ------------------------------------------------------------------ the readers

    private Path server(String report) throws Exception {
        Path server = tmp.resolve("s" + dirs++);
        Files.createDirectories(server.resolve("crash-reports"));
        Files.createDirectories(server.resolve("mods"));
        Files.writeString(server.resolve("crash-reports").resolve(FILE), report, StandardCharsets.UTF_8);
        for (String id : IDS) {
            try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(server.resolve("mods").resolve(id + "-1.0.jar")))) {
                z.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
                z.write(("[[mods]]\nmodId=\"" + id + "\"\nversion=\"1.0\"\n").getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
        return server;
    }

    private static CrashMtimeScanner.ScanResult scan(Path server) throws Exception {
        return CrashMtimeScanner.scan(server.toString(), server.resolve("state.json"), true, true);
    }

    private static JsonObject live(Path server) throws Exception {
        return CacheBlocks.buildCrashesBlock(scan(server), "scan", null).getAsJsonArray("entries").get(0).getAsJsonObject();
    }

    private static JsonArray mods() {
        JsonArray out = new JsonArray();
        for (String id : IDS) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            m.addProperty("jar_file", id + ".jar");
            out.add(m);
        }
        return out;
    }

    private static CrashClassifier.ClassifyContext context(JarClassIndex index) {
        return index == null ? new CrashClassifier.ClassifyContext(mods(), MixinConfigIndex.empty(), false)
                : new CrashClassifier.ClassifyContext(mods(), MixinConfigIndex.empty(), false, index);
    }

    private static JsonObject deep(Path server) {
        JsonObject staging = new JsonObject();
        staging.add("meta", new JsonObject());
        staging.add("minecraft", new JsonObject());
        staging.add("events", new JsonArray());
        JsonObject optional = new JsonObject();
        optional.add("mods", ModJarMetadataReader.listModsFromDir(server.toString()));
        staging.add("optional", optional);
        CrashReportScanner.scanCrashReports(server.toString(), staging, 0, ReportProgress.NOOP);
        GatheredInputs in = FactsGather.gather(staging, FactsAssemblyCases.NOW, FactsAssemblyCases.limits(),
                new RulebookService(RulebookService.builtinBook()));
        return FactsBuilder.build(in).getAsJsonObject("optional").getAsJsonArray("crash_summaries").get(0).getAsJsonObject();
    }

    private static String said(JsonObject row) {
        return str(row, "plain_english") + " " + row.get("fix_hints") + " " + str(row, "display_title");
    }

    /** The report row and the live row name the mod, and no other. Null: none. */
    private JsonObject names(String report, String id, String... others) throws Exception {
        Path server = server(report);
        JsonObject row = deep(server);
        for (JsonObject r : List.of(row, live(server))) {
            assertEquals(id, str(r, "primary_mod_id"), r.toString());
            assertTrue(str(r, "suspect_mod_id") == null || str(r, "suspect_mod_id").equals(id), r.toString());
            for (String o : others) {
                assertFalse(said(r).contains(o), o + " in " + said(r));
            }
        }
        return row;
    }

    private JsonObject report(String body, String id, String... others) throws Exception {
        return names(HEAD + body + TAIL, id, others);
    }

    private static JsonObject logRow(String... lines) {
        return LogFatalCrash.active().fromBootWindow(List.of(String.join("\n", lines).split("\n")), false, false, Set.copyOf(IDS)).orElseThrow();
    }

    private static void log(String id, String... lines) {
        JsonObject row = logRow(lines);
        CrashClassifier.Classification c = CrashClassifier.classify(row, context(null));
        assertEquals(id, c.primaryModId(), row.toString());
        assertTrue(c.suspectModId() == null || c.suspectModId().equals(id), c.toString());
    }

    // ------------------------------------------------------------------ R3-1

    @Test
    void aHandlerThatWrapsACallIsNoPartOfTheLoop() throws Exception {
        report(l(SOE, repeat(60, WRAP, mc("Level", "setBlock"), mc("Block", "neighborChanged"))), null, "alphamod");
        for (String kind : List.of("wrapMethod", "redirect", "wrapWithCondition")) {
            report(l(SOE, repeat(60, mc("Level", kind + "$zza000$alphamod$x"), mc("Level", "setBlock"))), null, "alphamod");
        }
        // The code the handler ran, up to the call it wraps.
        report(l(SOE, repeat(60, mc("Level", "setBlock"), "\tat com.llamalad7.mixinextras.injector.wrapoperation.A.call(A.java:1)",
                xf("alphamod", "com.ex.alphamod.Hooks"), WRAP)), null, "alphamod");
        log(null, FATAL, SOE, repeat(60, WRAP, mc("Level", "setBlock")), STOP);
        // Near miss: a mod that calls itself, and an inject handler that makes a call.
        report(l(SOE, repeat(60, ALPHA, mc("Level", "setBlock"))), "alphamod");
        report(l(SOE, repeat(60, mc("Level", "handler$zza000$alphamod$onSet"), mc("Level", "setBlock"))), "alphamod");
    }

    @Test
    void aPlaceMustRepeatAboutAsOftenAsTheLoop() throws Exception {
        String cfg = xf("alphamod", "com.ex.alphamod.Cfg");
        report(l(SOE, cfg, cfg, repeat(150, mc("A"), mc("B"))), null, "alphamod");
        report(l(SOE, cfg, cfg, repeat(150, BETA, mc("B"))), "betamod", "alphamod");
        report(l(SOE, repeat(60, ALPHA, ALPHA, ALPHA, BETA)), null, "alphamod", "betamod");
        report(l(SOE, repeat(60, ALPHA, mc("Level", "redirect$zza000$betamod$x"))), null, "alphamod", "betamod");
    }

    // ------------------------------------------------------------------ R3-2

    @Test
    void aWordOfAPackageNamesNoMod() throws Exception {
        for (String p : List.of("knot//", "")) {
            for (String w : List.of("plugin", "addon", "support", "mixin", "shadow", "hooks", "module")) {
                report(l(NPE, "\tat " + p + "org.other." + w + ".betamod.H.run(A.java:1)"), null, "betamod");
            }
            report(l(NPE, "\tat " + p + "dev.vendor.mods.alphamod.addition.Plugin.run(A.java:1)"), null, "alphamod");
            report(l(NPE, "\tat " + p + "me.stranger.lib.Core.run(A.java:1)", "\tat " + p + "com.ex.alphamod.A.run(A.java:1)"), null, "alphamod");
            report(l(OUTER, "\tat " + p + "com.ex.alphamod.A.run(A.java:1)", "Caused by: " + NPE,
                    "\tat " + p + "me.stranger.lib.Core.run(A.java:1)"), null, "alphamod");
            log(null, FATAL, NPE, "\tat " + p + "com.ex.alphamod.A.run(A.java:1)", STOP);
        }
        JsonObject client = report(l("java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/Gui for invalid dist DEDICATED_SERVER",
                "\tat org.other.plugin.betamod.H.run(A.java:1)"), null, "betamod");
        assertEquals("mod_client_on_server", str(client, "failure_kind"));
    }

    private JarClassIndex index(Map<String, List<String>> jars) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("idx" + dirs++));
        Path modDir = Files.createDirectories(dir.resolve("mods"));
        for (Map.Entry<String, List<String>> jar : jars.entrySet()) {
            try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(modDir.resolve(jar.getKey() + ".jar")))) {
                for (String cls : jar.getValue()) {
                    z.putNextEntry(new ZipEntry(cls.replace('.', '/') + ".class"));
                    z.write(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
                    z.closeEntry();
                }
            }
        }
        Files.createDirectories(dir.resolve("watchtower"));
        return JarClassIndex.build(modDir, mods(), dir.resolve("watchtower").resolve("forensics-cache.json"));
    }

    private static void indexed(JarClassIndex index, String id, String body) {
        CrashReportParser.ReportOwner owner = CrashReportParser.parse(HEAD + body + TAIL, IDS).owner();
        assertNull(owner.id(), body);
        JsonObject row = new JsonObject();
        row.addProperty("file", FILE);
        row.addProperty("exception", body.split("\n")[0]);
        if (owner.firstClass() != null) {
            row.addProperty("first_class", owner.firstClass());
        }
        assertEquals(id, CrashClassifier.classify(row, context(index)).primaryModId(), body);
        assertNull(CrashClassifier.classify(row, context(null)).primaryModId(), body);
    }

    @Test
    void theJarIndexMustHoldTheClassItselfInOneModOnly() throws Exception {
        JarClassIndex one = index(Map.of("alphamod", List.of("com.ex.alphamod.A"), "betamod", List.of("org.other.Core", "com.ex.alphamod.sub.D")));
        for (String p : List.of("knot//", "")) {
            String a = "\tat " + p + "com.ex.alphamod.A.run(A.java:1)";
            indexed(one, "alphamod", l(NPE, mc("X"), a));
            // Another class of the same name, the same package, a package above and a package below.
            for (String cls : List.of("net.zzz.A", "com.ex.alphamod.Other", "com.ex.Thing", "com.ex.alphamod.sub.A", "me.stranger.Core")) {
                indexed(one, null, l(NPE, "\tat " + p + cls + ".run(A.java:1)"));
            }
            // A stranger on top, and a cause that holds only a stranger, end the search.
            indexed(one, null, l(NPE, "\tat " + p + "me.stranger.lib.Core.run(A.java:1)", a));
            indexed(one, null, l(OUTER, a, "Caused by: " + NPE, "\tat " + p + "me.stranger.lib.Core.run(A.java:1)"));
        }
        JarClassIndex two = index(Map.of("alphamod", List.of("com.ex.alphamod.A"), "betamod", List.of("com.ex.alphamod.A")));
        indexed(two, null, l(NPE, "\tat knot//com.ex.alphamod.A.run(A.java:1)"));
    }

    @Test
    void theJarIndexIsAskedForALogRowToo() throws Exception {
        JarClassIndex one = index(Map.of("alphamod", List.of("com.ex.alphamod.A")));
        String a = "\tat com.ex.alphamod.A.run(A.java:1)";
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put(a, "alphamod");
        cases.put("\tat me.stranger.Core.run(A.java:1)\n" + a, null);
        cases.put(a + "\n" + GAMMA + "\n" + BETA, null);
        for (Map.Entry<String, String> c : cases.entrySet()) {
            JsonObject row = logRow(FATAL, NPE, c.getKey(), STOP);
            assertEquals(c.getValue(), CrashClassifier.classify(row, context(one)).primaryModId(), row.toString());
        }
        // Two fatal entries of two classes.
        JsonObject row = logRow(FATAL, NPE, a, FATAL, NPE, "\tat me.stranger.Core.run(A.java:1)", STOP);
        assertNull(CrashClassifier.classify(row, context(one)).primaryModId(), row.toString());
    }

    // ------------------------------------------------------------------ the other places that can name a mod

    @Test
    void aFrameOfALaterSectionIsNotAskedWhenAStrangerThrew() throws Exception {
        names(HEAD + l(NPE, "\tat me.stranger.lib.Core.run(A.java:1)") + SECTION + "Stacktrace:\n" + ALPHA + "\n" + DETAILS, null, "alphamod");
        names(HEAD + l(NPE, mc("A")) + SECTION + "Stacktrace:\n" + ALPHA + "\n" + DETAILS, "alphamod");
    }

    @Test
    void aSuppressedStackIsNotTheFailure() throws Exception {
        String closed = l(NPE, mc("A"), "\tSuppressed: java.lang.IllegalStateException: close", "\t" + ALPHA);
        report(closed, null, "alphamod");
        log(null, FATAL, closed.strip(), STOP);
        names(HEAD + l(NPE, mc("A")) + SECTION + "Stacktrace:\n\tSuppressed: java.lang.IllegalStateException: close\n" + ALPHA + "\n" + DETAILS,
                null, "alphamod");
        // The loader's own way: the failures of its workers hang on one exception.
        String hung = "java.util.concurrent.CompletionException: x\n" + mc("A") + "\n\tSuppressed: " + NPE + "\n\t" + ALPHA
                + "\n\tSuppressed: " + NPE + "\n\t";
        report(hung + ALPHA + "\n", "alphamod");
        report(hung + BETA + "\n", null, "alphamod", "betamod");
        String queue = "\tat MC-BOOTSTRAP/fml_loader@4.0.1/net.neoforged.fml.DeferredWorkQueue.runTasks(A.java:1)\n\tSuppressed: " + NPE + "\n\t";
        log("alphamod", FATAL, OUTER, queue + ALPHA, STOP);
    }

    private static String flat(String... lines) {
        return (HEAD + String.join("\n", lines)).replaceAll("\\s*\\n\\s*", " ");
    }

    @Test
    void aReportThatLostItsLineEndsNamesAModOnlyWhenItIsTheOnlyOne() throws Exception {
        names(flat(NPE, ALPHA, mc("A")), "alphamod");
        // An unknown crash quotes the text, so only the named mods are asked.
        names(flat(OUTER, ALPHA, "Caused by: " + NPE, BETA), null);
        names(flat(SOE, ALPHA, mc("A"), mc("A")), null);
        names(flat(NPE, mc("A"), "Suppressed: " + NPE, ALPHA), null);
    }

    @Test
    void aMixinThatAFrameListsIsNoCause() {
        String listed = mc("A") + " ~[server.jar%1!/:?] {re:mixin,re:classloading,pl:mixin:APP:alphamod.mixins.json:M,pl:mixin:A}";
        log(null, FATAL, NPE, listed, STOP);
        log("gammamod", FATAL, NPE, listed, GAMMA, STOP);
    }

    @Test
    void aLaterLineOfTheLogIsNotTheMixinThatFailed() {
        String warn = "[30Nov2026 10:00:05.000] [main/WARN] [mixin/]: Critical injection failure: x in betamod.mixins.json:M from mod betamod";
        log("gammamod", FATAL, NPE, GAMMA, warn, STOP);
        log(null, FATAL, NPE, mc("A"), warn, "x in betamod.mixins.json:M from mod betamod", STOP);
        // An error line of another mod after the failure of the first.
        log("gammamod", FATAL, NPE, GAMMA, warn.replace("WARN", "ERROR"), STOP);
        // Near miss: Mixin threw.
        log("betamod", FATAL, OUTER, ALPHA, "Caused by: " + BETA_MIXIN, STOP);
    }

    @Test
    void aModIsNotBlamedForACallerThatIsAboveItInTheText() throws Exception {
        report(l(OUTER, xf("alphamod", "com.ex.alphamod.ThingProvider"), BETA,
                "Caused by: java.lang.IllegalStateException: Config is not ready", GAMMA), "gammamod", "alphamod", "betamod");
    }

    @Test
    void theNameOfAThingIsNoMod() throws Exception {
        names(HEADER + "Ticking alphamod:thing\n\n" + l(NPE, mc("A")) + TAIL, null);
        names(HEADER + "Ticking alphamod:thing\n\n" + l(NPE, GAMMA) + TAIL, "gammamod");
    }

    @Test
    void aMissingMethodIsNotPinnedOnAModThatSharesAParentPackage() throws Exception {
        report(l("java.lang.AbstractMethodError: Receiver class com.ex.sub.Impl does not define or inherit an implementation of the resolved method"
                + " 'void run()' of interface net.api.Api.", mc("A"), xf("alphamod", "com.ex.Core")), null, "alphamod");
    }

    @Test
    void aClassBuiltForANewerJavaIsNotPinnedOnAClassOfTheSameName() throws Exception {
        JarClassIndex one = index(Map.of("alphamod", List.of("com.ex.alphamod.A")));
        String text = "java.lang.UnsupportedClassVersionError: %s has been compiled by a more recent version of the Java Runtime (class file version 69.0), this version of the Java Runtime only recognizes class file versions up to 65.0";
        for (String cls : List.of("net/zzz/A", "com/ex/alphamod/Other")) {
            JsonObject row = new JsonObject();
            row.addProperty("file", FILE);
            row.addProperty("exception", text.formatted(cls));
            CrashClassifier.Classification c = CrashClassifier.classify(row, context(one));
            assertNull(c.primaryModId(), cls);
            assertNull(c.suspectModId(), cls);
        }
        JsonObject row = new JsonObject();
        row.addProperty("file", FILE);
        row.addProperty("exception", text.formatted("com/ex/alphamod/A"));
        assertEquals("alphamod", CrashClassifier.classify(row, context(one)).primaryModId());
    }

    @Test
    void aWordInsideANameIsNotAStalledMapMod() throws Exception {
        String hang = HEADER + "Watching Server\n\njava.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds (should be max 0.05)\n" + mc("A") + "\n";
        assertNull(str(deep(server(hang + "\tat com.ex.chunkyborder.B.run(A.java:1)\n" + TAIL)), "stall_mod_id"));
        assertEquals("chunky", str(deep(server(hang + xf("chunky", "org.popcraft.chunky.T") + "\n" + TAIL)), "stall_mod_id"));
    }

    // ------------------------------------------------------------------ R3-3

    private static JsonObject oldCrashes() {
        JsonObject row = new JsonObject();
        row.addProperty("file", FILE);
        row.addProperty("source", OpsCacheSchema.SOURCE_SCAN);
        row.addProperty("primary_mod_id", "gammamod");
        row.addProperty("suspect_mod_id", "gammamod");
        row.addProperty("failure_kind", "mod_runtime");
        row.addProperty("rule_id", "crash.mod.runtime");
        row.addProperty("rule_summary", "An old sentence about gammamod.");
        row.addProperty("category", "mod");
        row.addProperty("summary", "Old gammamod summary");
        JsonArray entries = new JsonArray();
        entries.add(row);
        JsonObject crashes = new JsonObject();
        crashes.add("entries", entries);
        return crashes;
    }

    @Test
    void theOldKindAndWordsGoWithTheOldModOnEveryEngine() throws Exception {
        Set<String> engines = new TreeSet<>();
        for (String body : List.of(l(NPE, "\tat knot//com.ex.Thing.run(A.java:1)"), l(SOE, repeat(20, ALPHA, BETA)))) {
            Path server = server(HEAD + body + TAIL);
            JsonObject report = deep(server);
            for (OpsStoreTestAdapters.Named engine : OpsStoreTestAdapters.all()) {
                engines.add(engine.name());
                engine.store().save(save -> save.document().add(OpsCacheSchema.CRASHES, oldCrashes()));
                assertTrue(engine.store().readDocument().toString().contains("gammamod"), engine.name());
                OpsCacheWriter.applyScanResult(engine.store(), server.resolve("state-" + engine.name().replaceAll("\\W", "") + ".json"),
                        server.resolve("no-rollups.json"), scan(server), OpsCacheSchema.SOURCE_SCAN);
                JsonObject row = engine.store().readDocument().getAsJsonObject(OpsCacheSchema.CRASHES)
                        .getAsJsonArray("entries").get(0).getAsJsonObject();
                for (String key : List.of("primary_mod_id", "suspect_mod_id", "failure_kind", "rule_id")) {
                    assertEquals(str(report, key), str(row, key), engine.name() + " " + key + row);
                }
                assertFalse("mod".equals(str(row, "category")), engine.name() + row);
                assertFalse(row.toString().contains("gammamod"), engine.name() + row);
            }
        }
        assertTrue(engines.toString().toLowerCase().contains("json") && engines.toString().toLowerCase().contains("sqlite"), engines.toString());
    }

    // ------------------------------------------------------------------ R3-4

    @Test
    void whatIsPastedBelowAReportIsNotRead() throws Exception {
        String own = HEAD + l(NPE, GAMMA) + TAIL + "\n";
        JsonObject row = names(own + "[10:00:01] [main/ERROR]: x\n\tMod File: /srv/mods/alphamod-1.0.jar\n", "gammamod", "alphamod");
        assertNull(str(row, "mod_file"));
        names(own + "[10:00:01] [main/ERROR]: " + BETA_MIXIN + "\nCaused by: " + BETA_MIXIN + "\n", "gammamod", "betamod");
        names(HEAD + l(NPE, mc("A")) + TAIL + "\n" + HEAD + l(NPE, ALPHA)
                + "\tMod File: /srv/mods/alphamod-1.0.jar\n\tFailure message: A (alphamod) has failed to load correctly\n", null, "alphamod");
        // A decided owner stays the suspect, whatever a Mod File line says.
        names(HEAD + l(NPE, GAMMA) + SECTION + "\tMod File: /srv/mods/alphamod-1.0.jar\n" + DETAILS, "gammamod");
        // An owner that nothing proves is not replaced by a Mod File line.
        names(HEAD + l(SOE, repeat(20, ALPHA, BETA)) + SECTION + "\tMod File: /srv/mods/alphamod-1.0.jar\n" + DETAILS, null);
    }

    // ------------------------------------------------------------------ R3-5

    private static String loadReport(Map<String, String> details) {
        StringBuilder s = new StringBuilder(HEADER + "Mod loading failures have occurred; consult the issue messages for more details\n\n"
                + "net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed\n\n\n"
                + "A detailed walkthrough of the error, its code path and all known details is as follows:\n-----\n\n-- Head --\nThread: main\n\n");
        details.forEach((id, why) -> s.append("-- Mod loading issue for: ").append(id).append(" --\nDetails:\n\tMod file: /srv/mods/")
                .append(id).append("-1.0.jar\n\tFailure message: The Mod (").append(id).append(") has failed to load correctly\n\t\t")
                .append(why).append("\n\tException message: ").append(why).append("\n\n"));
        return s + DETAILS;
    }

    @Test
    void withTwoFailedModsEveryModIsInTheSentence() throws Exception {
        for (String why : List.of(INJECT + "x in alphamod.mixins.json:M from mod alphamod",
                "MixinInitialisationError: Error initialising mixin config alphamod.mixins.json",
                "net.minecraft.ResourceLocationException: Non [a-z0-9/._-] character in path of location: alphamod:Bad")) {
            Map<String, String> two = new LinkedHashMap<>();
            two.put("alphamod", why);
            two.put("betamod", NPE);
            JsonObject row = names(loadReport(two), null);
            String plain = str(row, "plain_english");
            assertTrue(plain.contains("alphamod") && plain.contains("betamod"), row.toString());
            assertTrue(row.get("fix_hints").toString().contains("one at a time"), row.toString());
            assertFalse(String.valueOf(str(row, "display_title")).contains("alphamod"), row.toString());
        }
    }

    // ------------------------------------------------------------------ R3-m1 to m4

    @Test
    void aPartThatWasNotReadLeavesTheOwnerOpen() throws Exception {
        report(l(OUTER, ALPHA, game(CrashStack.MAX_LINES + 10), "Caused by: " + NPE, BETA), null, "alphamod", "betamod");
        Path server = server(HEAD + l(OUTER, ALPHA, "Caused by: " + BETA_MIXIN, game(700), "Caused by: " + NPE, GAMMA) + TAIL);
        assertNull(str(live(server), "primary_mod_id"));
        JsonObject row = deep(server);
        assertEquals("gammamod", str(row, "primary_mod_id"));
        assertFalse(said(row).contains("betamod"), said(row));
    }

    // ------------------------------------------------------------------ round 5, R4-1

    private static final String APPLY = "org.spongepowered.asm.mixin.throwables.MixinApplyError: Mixin [betamod.mixins.json:M from mod betamod] from phase [DEFAULT] in config [betamod.mixins.json] FAILED during APPLY";
    private static final String INJECTION = INJECT + "Callback method onTick in betamod.mixins.json:M from mod betamod failed injection check";
    private static final String BULLET = "net.neoforged.fml.ModLoadingException: Loading errors encountered:\n\t- Alpha (alphamod) has failed to load correctly";
    private static final String TRANSFORM = "java.lang.RuntimeException: Mixin transformation of net.minecraft.A failed";
    private static final String LOADER = "\tat MC-BOOTSTRAP/fml_loader@4.0.1/net.neoforged.fml.ModLoader.waitForTask(A.java:1)";
    private static final String HUNG = "\tSuppressed: " + TRANSFORM + "\n\t" + ALPHA + "\n\tCaused by: " + APPLY + "\n\tCaused by: " + INJECTION;

    private static void logSays(String id, String kind, String other, String... lines) {
        JsonObject row = logRow(lines);
        CrashClassifier.Classification c = CrashClassifier.classify(row, context(null));
        assertEquals(id, c.primaryModId(), row.toString());
        assertEquals(kind, c.failureKind(), row.toString());
        JsonArray mods = mods();
        CrashNarrator.Narrative n = CrashNarrator.narrate(row, mods, context(null), c);
        String said = n.plainEnglish() + " " + n.fixHints();
        assertTrue(n.plainEnglish().contains(id), said);
        assertTrue(n.fixHints().toString().contains(id), said);
        assertFalse(said.contains(other), said);
    }

    @Test
    void aDroppedMixinAnswerDoesNotWinTheKind() throws Exception {
        // Was mod_load_dependency. LL4 G5: no line of these logs states a dependency.
        String kind = "mod_load_failed";
        logSays("alphamod", kind, "betamod", FATAL, BULLET, "\t§7" + TRANSFORM, LOADER, HUNG, STOP);
        logSays("alphamod", kind, "betamod", FATAL, BULLET, LOADER, HUNG, STOP);
        logSays("alphamod", kind, "betamod", FATAL, BULLET, LOADER, "Caused by: " + TRANSFORM, ALPHA, "Caused by: " + APPLY,
                "Caused by: " + INJECTION, LOADER, STOP);
        logSays("alphamod", kind, "betamod", FATAL, BULLET, LOADER, "[30Nov2026 10:00:05.000] [main/ERROR] [mixin/]: " + INJECTION, STOP);
        logSays("alphamod", kind, "betamod", FATAL, BULLET, "\t§7" + INJECT
                + "x in betamod.mixins.json:M from mod betamod and gammamod.mixins.json:N from mod gammamod", LOADER, STOP);
        for (String mixin : List.of(INJECTION, "org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config alphamod.mixins.json")) {
            JsonObject row = report(l(OUTER, mc("A"), "Caused by: " + mixin, mc("B"), "Caused by: " + NPE, GAMMA), "gammamod", "alphamod", "betamod");
            assertEquals("mod_runtime", str(row, "failure_kind"));
            assertTrue(row.get("fix_hints").toString().contains("gammamod"), row.toString());
        }
    }

    @Test
    void theExceptionTheLoaderReportsForTheBulletNamesTheModOfTheMixin() throws Exception {
        logSays("betamod", "mod_load_mixin", "gammamod", FATAL, BULLET, "\t§7" + INJECTION, LOADER, STOP);
        logSays("betamod", "mod_load_mixin", "gammamod", FATAL, BULLET + ": " + INJECTION, LOADER, STOP);
        logSays("alphamod", "mod_load_mixin", "betamod", FATAL, BULLET, "\t§7" + INJECT + "x in alphamod.mixins.json:M from mod alphamod", LOADER, STOP);
        JsonObject row = names(loadReport(Map.of("alphamod", INJECTION)), "betamod");
        assertEquals("mod_load_mixin", str(row, "failure_kind"));
        assertTrue(str(row, "plain_english").contains("betamod") && row.get("fix_hints").toString().contains("betamod"), row.toString());
    }

    @Test
    void theMixinErrorOfADeeperCauseIsRead() throws Exception {
        JsonObject row = report(l("java.lang.RuntimeException: Mixin transformation failed", ALPHA,
                "Caused by: org.spongepowered.asm.mixin.transformer.throwables.MixinTransformerError: An unexpected critical error was encountered",
                "Caused by: org.spongepowered.asm.mixin.throwables.MixinApplyError: Mixin [betamod.mixins.json:M from mod betamod] from phase [DEFAULT] in config [betamod.mixins.json] FAILED during APPLY",
                "Caused by: " + INJECT + "Callback method onTick in betamod.mixins.json:M from mod betamod failed injection check"),
                "betamod", "alphamod");
        assertEquals("mod_load_mixin", str(row, "failure_kind"));
    }

    @Test
    void aMixinConfigIsNotSaidToBeOfTheModOfAFrame() throws Exception {
        String start = "Caused by: org.spongepowered.asm.mixin.throwables.MixinInitialisationError: Error initialising mixin config ";
        JsonObject row = deep(server(HEAD + l(OUTER, mc("A"), start + "alphamod.mixins.json", GAMMA) + TAIL));
        assertEquals("mod_load_mixin", str(row, "failure_kind"));
        assertEquals("alphamod", str(row, "suspect_mod_id"));
        assertTrue(str(row, "plain_english").contains("alphamod") && !said(row).contains("gammamod"), said(row));
        JsonObject other = deep(server(HEAD + l(OUTER, mc("A"), start + "other.mixins.json", GAMMA) + TAIL));
        assertFalse(str(other, "plain_english").contains("gammamod"), said(other));
    }
}
