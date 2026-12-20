package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CrashReportParserTest {

    private static final Path FIXTURES = Path.of("..", "samples", "fixtures", "crash-intelligence");

    @Test
    void extractsWatchdogMilliseconds() {
        Integer ms = CrashReportParser.extractWatchdogMs(
                "ServerHangWatchdog detected that a single server tick took 45000 milliseconds");
        assertEquals(45000, ms);
    }

    @Test
    void extractsWatchdogSeconds() {
        Integer ms = CrashReportParser.extractWatchdogMs(
                "ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        assertEquals(60000, ms);
    }

    @Test
    void clampsCorruptWatchdogSecondsCounter() {
        Integer ms = CrashReportParser.extractWatchdogMs(
                "ServerHangWatchdog detected that a single server tick took 60000004.00 seconds");
        assertEquals(60000, ms);
    }

    @Test
    void extractsPrimaryModIdFromTransformerStack() throws Exception {
        String text = readFixture("create-npe.txt");
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("create"));
        assertEquals("create", parsed.primaryModId());
        assertTrue(parsed.modFile() == null || parsed.modFile().isBlank());
    }

    @Test
    void parsesWatchdogSecondsFixture() throws Exception {
        String text = readFixture("watchdog-seconds.txt");
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        assertEquals(60000, parsed.watchdogTickMs());
    }

    @Test
    void parsesWatchdogPregenFixture() throws Exception {
        String text = readFixture("watchdog-pregen.txt");
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("squaremap"));
        assertEquals("squaremap", parsed.primaryModId());
        assertEquals(60000, parsed.watchdogTickMs());
        JsonObject report = new JsonObject();
        parsed.applyTo(report);
        assertEquals("squaremap", report.get("primary_mod_id").getAsString());
        assertEquals(60000, report.get("watchdog_tick_ms").getAsInt());
    }

    private static final String CRASH_HEAD =
            "---- Minecraft Crash Report ----\nDescription: Ticking\n\njava.lang.NullPointerException: x\n";

    @Test
    void tabLedFrameIsRead() {
        String text = CRASH_HEAD + "\tat com.simibubi.create.Foo.tick(Foo.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("create"));
        assertEquals(1, parsed.stackFrames().size());
        assertEquals("com.simibubi.create.Foo.tick",
                parsed.stackFrames().get(0).getAsJsonObject().get("method").getAsString());
    }

    @Test
    void nettyFrameIsNotPrimaryMod() {
        String text = CRASH_HEAD
                + "\tat io.netty.channel.X.run(X.java:1)\n"
                + "\tat com.simibubi.create.Foo.tick(Foo.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("create"));
        // A plain frame names no mod by its package words. Its class is kept for the jar class index (LL4 task 10 round 4).
        assertNull(parsed.primaryModId());
        assertEquals("com.simibubi.create.Foo", parsed.owner().firstClass());
        assertEquals(1, parsed.stackFrames().size());
    }

    @Test
    void transformerFrameUsesClassPart() {
        String text = CRASH_HEAD + "\tat TRANSFORMER/netty@4.1/io.netty.X.run(X.java:1)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        assertEquals(0, parsed.stackFrames().size());
        assertNull(parsed.primaryModId());
    }

    @Test
    void bootstrapLibraryFramesAreSkipped() {
        String text = CRASH_HEAD
                + "\tat MC-BOOTSTRAP/io.netty.common@4.1.97.Final/io.netty.util.concurrent.X.run(X.java:1)\n"
                + "\tat MC-BOOTSTRAP/it.unimi.dsi.fastutil@8.5.12/it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap.forEach(R.java:9)\n"
                + "\tat java.base@21.0.11/java.lang.Thread.run(Thread.java:1583)\n"
                + "\tat TRANSFORMER/create@6.0.8/com.simibubi.create.Foo.tick(Foo.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        assertEquals(1, parsed.stackFrames().size());
        assertEquals("create", parsed.stackFrames().get(0).getAsJsonObject().get("mod_id").getAsString());
        assertEquals("create", parsed.primaryModId());
    }

    @Test
    void layerPluginLibraryFrameIsSkipped() {
        String text = CRASH_HEAD
                + "\tat LAYER PLUGIN/netty@4.1/io.netty.channel.X.run(X.java:544)\n"
                + "\tat platform/java.net.http@21.0.11/jdk.internal.net.http.HttpClientImpl.run(H.java:1)\n"
                + "\tat com.simibubi.create.Foo.tick(Foo.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("create"));
        String all = parsed.stackFrames().toString();
        assertFalse(all.contains("jdk.internal"), all);
        assertFalse(all.contains("io.netty"), all);
        assertEquals(1, parsed.stackFrames().size(), all);
    }

    @Test
    void layerPluginModFrameIsRead() {
        String text = CRASH_HEAD
                + "\tat LAYER PLUGIN/bluenbt@3.3.0/de.bluecolored.bluenbt.BlueNBT.read(BlueNBT.java:408)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        assertEquals(1, parsed.stackFrames().size());
    }

    @Test
    void modIdNotTakenFromVendorOrCompatSegment() {
        // LL2 #6: no blame from a vendor or author segment unless it is an installed mod id.
        String text = CRASH_HEAD + "\tat com.x.compat.jei.Foo.tick(Foo.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("jei"));
        assertEquals(1, parsed.stackFrames().size());
        assertFalse(parsed.stackFrames().get(0).getAsJsonObject().has("mod_id"));
    }

    @Test
    void authorPackageMapsToInstalledMod() {
        String text = CRASH_HEAD
                + "\tat net.mehvahdjukaar.supplementaries.common.X.tick(X.java:1)\n"
                + "\tat net.mehvahdjukaar.moonlight.api.Y.run(Y.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("supplementaries", "moonlight"));
        assertEquals("supplementaries", parsed.stackFrames().get(0).getAsJsonObject().get("mod_id").getAsString());
        assertFalse(parsed.stackFrames().get(1).getAsJsonObject().has("mod_id"));
    }

    @Test
    void libraryLosesToTransformerNamedMod() {
        String text = CRASH_HEAD
                + "\tat net.mehvahdjukaar.moonlight.api.Y.run(Y.java:2)\n"
                + "\tat TRANSFORMER/supplementaries@1.0/net.mehvahdjukaar.supplementaries.common.X.tick(X.java:1)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("supplementaries", "moonlight"));
        String all = parsed.stackFrames().toString();
        assertFalse(parsed.stackFrames().get(0).getAsJsonObject().has("mod_id"), all);
        assertEquals("supplementaries", parsed.stackFrames().get(1).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void patchouliPackageGuessStillLosesToAnotherMod() {
        String text = CRASH_HEAD
                + "\tat vazkii.patchouli.api.Y.run(Y.java:2)\n"
                + "\tat TRANSFORMER/othermod@1.0/net.example.othermod.common.X.tick(X.java:1)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("othermod", "patchouli"));
        String all = parsed.stackFrames().toString();
        assertFalse(parsed.stackFrames().get(0).getAsJsonObject().has("mod_id"), all);
        assertEquals("othermod", parsed.stackFrames().get(1).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void libraryOnlyCandidateStillNamed() {
        String text = CRASH_HEAD + "\tat net.mehvahdjukaar.moonlight.api.Y.run(Y.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("moonlight"));
        assertEquals("moonlight", parsed.stackFrames().get(0).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void libraryOnlyGuessNeverReadsClassName() {
        // "moonlight" is the class name here, so it is not a package candidate.
        assertNull(CrashReportParser.guessModId("com.other.moonlight.run", java.util.Set.of("moonlight")));
    }

    @Test
    void libraryOnlyGuessStopsAtCompat() {
        java.util.Set<String> have = java.util.Set.of("moonlight", "jei");
        assertEquals("moonlight", CrashReportParser.guessModId("net.moonlight.compat.jei.X.run", have));
        assertNull(CrashReportParser.guessModId("com.other.compat.moonlight.X.run", have));
    }

    @Test
    void ioGithubFrameNamesInstalledMod() {
        String text = CRASH_HEAD + "\tat io.github.someauthor.examplemod.Tick.run(Tick.java:5)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("examplemod"));
        assertEquals("examplemod", parsed.stackFrames().get(0).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void twoMatchesInFrameNameNone() {
        String text = CRASH_HEAD + "\tat com.examplemod.block.otherexample.X.run(X.java:5)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("examplemod", "otherexample"));
        for (var f : parsed.stackFrames()) {
            assertFalse(f.getAsJsonObject().has("mod_id"), f.toString());
        }
    }

    @Test
    void unknownPackageBlamesNobody() {
        String text = CRASH_HEAD + "\tat io.github.someone.lib.Z.go(Z.java:1)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("create"));
        for (var f : parsed.stackFrames()) {
            assertFalse(f.getAsJsonObject().has("mod_id"), f.toString());
        }
    }

    @Test
    void loaderNamesNeverBlamed() {
        String text = CRASH_HEAD
                + "\tat net.fabricmc.loader.A.b(A.java:1)\n"
                + "\tat org.lwjgl.glfw.B.c(B.java:1)\n"
                + "\tat com.github.someone.C.d(C.java:1)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        for (var f : parsed.stackFrames()) {
            assertFalse(f.getAsJsonObject().has("mod_id"), f.toString());
        }
    }

    @Test
    void vendorNameSegmentStillFindsInstalledMod() {
        String text = CRASH_HEAD + "\tat com.simibubi.create.Foo.tick(Foo.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("create"));
        assertEquals("create", parsed.stackFrames().get(0).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void transformerIdAlwaysWins() {
        String text = CRASH_HEAD + "\tat TRANSFORMER/mymod@1.0/com.x.compat.jei.Foo.tick(Foo.java:2)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("jei"));
        assertEquals("mymod", parsed.stackFrames().get(0).getAsJsonObject().get("mod_id").getAsString());
    }

    @Test
    void hiddenClassFramesUseTheClassNotTheAddress() {
        String text = CRASH_HEAD
                + "\tat MC-BOOTSTRAP/datafixerupper@8.0.16/com.mojang.serialization.MapDecoder$$Lambda/0x000071e75f9e0450.apply(Unknown Source)\n"
                + "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.level.ServerLevel$$Lambda/0x000071e75f9e0450.accept(Unknown Source)\n"
                + "\tat me.lucko.luckperms.FileWatcher$$Lambda/0x00007f590f0ec498.run(Unknown Source)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        String all = parsed.stackFrames().toString();
        assertEquals(1, parsed.stackFrames().size(), all);
        // LL2 #6: no blame from a vendor or author segment unless it is an installed mod id.
        assertFalse(parsed.stackFrames().get(0).getAsJsonObject().has("mod_id"));
    }

    @Test
    void hiddenClassFrameNamesInstalledMod() {
        // LL2 #6: no blame from a vendor or author segment unless it is an installed mod id.
        String text = CRASH_HEAD
                + "\tat me.lucko.luckperms.FileWatcher$$Lambda/0x00007f590f0ec498.run(Unknown Source)\n";
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of("luckperms"));
        assertEquals(1, parsed.stackFrames().size());
        assertEquals("luckperms", parsed.stackFrames().get(0).getAsJsonObject().get("mod_id").getAsString());
    }

    private static String readFixture(String name) throws Exception {
        Path p = FIXTURES.resolve(name);
        if (!Files.isRegularFile(p)) {
            p = Path.of("samples", "fixtures", "crash-intelligence", name);
        }
        assertTrue(Files.isRegularFile(p), "missing fixture: " + name);
        return Files.readString(p);
    }

    // LL5 Task 8 (Patch 12, 3786101895): a crash report printed through Bootstrap:realStdoutPrintln parses like a file.
    private static final String STDOUT_BODY = "// Why did you do that?\n"
            + "Time: 2026-01-06 19:18:17\n"
            + "Description: Exception generating new chunk\n\n"
            + "java.lang.IllegalStateException: Feature order cycle found\n"
            + "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.biome.FeatureSorter.buildFeaturesPerStep(FeatureSorter.java:99)\n"
            + "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.world.level.chunk.ChunkGenerator.lambda$new$2(ChunkGenerator.java:96)\n\n"
            + "-- System Details --\nDetails:\n\tMinecraft Version: 1.21.1\n\tType: Dedicated Server (map_server.txt)\n";

    @Test
    void bracketedRealStdoutPrintlnHeaderParsesAsServerCrash() {
        String text = "[19:18:17] [Worker-Main-2/INFO] [STDOUT/]: [net.minecraft.server.Bootstrap:realStdoutPrintln:135]: "
                + "---- Minecraft Crash Report ----\n" + STDOUT_BODY;
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        assertEquals("Exception generating new chunk", parsed.description());
        assertTrue(parsed.exception().startsWith("java.lang.IllegalStateException: Feature order cycle found"), parsed.exception());
        assertFalse(CrashReportParser.clientReport(text));
    }

    @Test
    void bareRealStdoutPrintlnHeaderParsesAsServerCrash() {
        String text = "[19:18:17] [Server thread/ERROR] [STDOUT/]: Bootstrap:realStdoutPrintln ---- Minecraft Crash Report ----\n"
                + STDOUT_BODY;
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text, List.of());
        assertEquals("Exception generating new chunk", parsed.description());
        assertTrue(parsed.exception().startsWith("java.lang.IllegalStateException: Feature order cycle found"), parsed.exception());
        assertFalse(CrashReportParser.clientReport(text));
    }

    // LL5 Task 8 (Patch 12): a report pasted as a Discord/GitHub "> " quote parses once the quote is taken off.
    @Test
    void markdownQuotedReportParsesAsServerCrash() {
        StringBuilder text = new StringBuilder("> ---- Minecraft Crash Report ----\n");
        for (String line : STDOUT_BODY.split("\n", -1)) {
            text.append("> ").append(line).append('\n');
        }
        CrashReportParser.ParsedCrash parsed = CrashReportParser.parse(text.toString(), List.of());
        assertEquals("Exception generating new chunk", parsed.description());
        assertTrue(parsed.exception().startsWith("java.lang.IllegalStateException: Feature order cycle found"), parsed.exception());
        assertFalse(CrashReportParser.clientReport(text.toString()));
    }
}
