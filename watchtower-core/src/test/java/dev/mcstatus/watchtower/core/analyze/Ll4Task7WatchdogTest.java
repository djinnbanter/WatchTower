package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.log.LogFatalCrash;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LL4 task 7, patch 13: a watchdog stall names a mod only when its frames are on the Server thread. */
class Ll4Task7WatchdogTest {

    private static String report(String serverFrame, String otherFrame) {
        return "---- Minecraft Crash Report ----\n\n"
                + "Time: 2026-04-21 21:36:03\n"
                + "Description: Watching Server\n\n"
                + "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds (should be max 0.05)\n"
                + "\tat net.minecraft.server.dedicated.ServerWatchdog.run(ServerWatchdog.java:80)\n\n"
                + "-- Thread Dump --\n"
                + "Details:\n"
                + "\tThreads: \"Server thread\" Id=30 RUNNABLE\n"
                + serverFrame
                + "\n\t\"Worker-1\" Id=60 WAITING\n"
                + otherFrame
                + "\n-- System Details --\n";
    }

    private static final String MC_FRAME =
            "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.server.MinecraftServer.tickServer(MinecraftServer.java:1)\n";

    private static String frame(String id) {
        return "\tat TRANSFORMER/" + id + "@1.0.0/com.example." + id + ".Worker.run(Worker.java:5)\n";
    }

    @Test
    void parserPrimaryIgnoresFramesOfOtherThreads() {
        assertNull(CrashReportParser.extractPrimaryModId(report(MC_FRAME, frame("c2me_base"))));
    }

    @Test
    void parserPrimaryKeepsAFrameOnTheServerThread() {
        // LL4 task 10 round 2 (the c2me_base row): a frame library proves nothing on its own. Was: c2me_base.
        assertNull(CrashReportParser.extractPrimaryModId(report(frame("c2me_base"), frame("othermod"))));
        assertEquals("examplemod", CrashReportParser.extractPrimaryModId(report(frame("examplemod"), frame("othermod"))));
    }

    private static JsonObject crashWithStack(String stack) {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        crash.addProperty("summary", "Watching Server");
        crash.addProperty("description", "Watching Server");
        crash.addProperty("light_stack", stack);
        return crash;
    }

    @Test
    void stallModOnAnotherThreadIsNotNamed() {
        String text = report(MC_FRAME, frame("squaremap"));
        CrashClassifier.Classification c = CrashClassifier.classify(crashWithStack(text));
        assertEquals(CrashClassifier.FK_WATCHDOG, c.failureKind());
        assertNull(c.stallModId());
    }

    @Test
    void stallModOnTheServerThreadIsStillNamed() {
        String text = report(frame("squaremap"), MC_FRAME);
        CrashClassifier.Classification c = CrashClassifier.classify(crashWithStack(text));
        assertEquals(CrashClassifier.FK_WATCHDOG_PREGEN, c.failureKind());
        assertEquals("squaremap", c.stallModId());
    }

    @Test
    void mentionInTheTextAloneNamesNoStallMod() {
        JsonObject crash = crashWithStack(report(MC_FRAME, MC_FRAME));
        crash.addProperty("failure_message", "the chunky task was running");
        assertNull(CrashClassifier.classify(crash).stallModId());
    }

    @Test
    void watchdogAfterAnotherCrashInTheSameFileLosesToThatCrash() {
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "Exception ticking world");
        crash.addProperty("summary", "Exception ticking world");
        crash.addProperty("exception", "java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds");
        crash.addProperty("root_exception", "java.lang.NullPointerException: example");
        CrashClassifier.Classification c = CrashClassifier.classify(crash);
        assertNotEquals(CrashClassifier.FK_WATCHDOG, c.failureKind());
        assertNotEquals(CrashClassifier.FK_WATCHDOG_PREGEN, c.failureKind());
    }

    private static final String BOOT_START =
            "[28Nov2026 10:00:00.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21";
    private static final String DONE =
            "[28Nov2026 10:00:20.000] [Server thread/INFO] [minecraft/DedicatedServer]: Done (12.3s)! For help, type \"help\"";

    @Test
    void postDoneAbbreviatedServerWatchdogHangWithoutStackEmitsFired() {
        List<String> lines = List.of(
                BOOT_START,
                DONE,
                "[28Nov2026 10:01:21.240] [Server Watchdog/ERROR] [minecraft/ServerWatchdog]: A single server tick took 61.24 seconds (should be max 0.05)"
        );
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(lines, true, false);
        assertTrue(rec.isPresent(), "post-Done stackless ServerWatchdog hang should emit a crash record");
        CrashClassifier.Classified out = CrashClassifier.classifyFull(rec.get(), CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.watchdog.fired", out.ruleId());
        assertEquals(CrashClassifier.FK_WATCHDOG, out.classification().failureKind());
        assertFalse(rec.get().has("shutdown_hang"));
    }

    @Test
    void postDoneAbbreviatedMinecraftServerStopWithErrorAnnouncementEmitsCrash() {
        List<String> errorAnnounceOnly = List.of(
                BOOT_START,
                DONE,
                "[28Nov2026 10:05:00.000] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception",
                "java.lang.NullPointerException: tick crash",
                "\tat TRANSFORMER/examplemod@1.0/com.ex.examplemod.A.run(A.java:1)",
                "[28Nov2026 10:05:00.100] [Server thread/ERROR] [n.n.n.c.NeoForgeMod/]: Preparing crash report with UUID 00000000-0000-0000-0000-000000000000",
                "[28Nov2026 10:05:00.200] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server"
        );
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(errorAnnounceOnly, true, false);
        assertTrue(rec.isPresent(), "ERROR] crash report announcement on abbreviated server logger should prove stopEntry");
        assertEquals("examplemod", rec.get().get("primary_mod_id").getAsString());

        List<String> withSaved = List.of(
                BOOT_START,
                DONE,
                "[28Nov2026 10:05:00.000] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception",
                "java.lang.NullPointerException: tick crash",
                "\tat TRANSFORMER/examplemod@1.0/com.ex.examplemod.A.run(A.java:1)",
                "[28Nov2026 10:05:00.200] [Server thread/ERROR] [minecraft/MinecraftServer]: This crash report has been saved to: crash-reports/crash.txt",
                "[28Nov2026 10:05:00.300] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server"
        );
        Optional<JsonObject> savedRec = LogFatalCrash.builtin().fromBootWindow(withSaved, true, false);
        assertTrue(savedRec.isPresent(), "ERROR] saved crash report line on server logger should prove stopEntry");
        assertEquals("examplemod", savedRec.get().get("primary_mod_id").getAsString());
    }

    @Test
    void stoppingServerPrecedingWatchdogHangIsTaggedShutdownHang() {
        List<String> lines = List.of(
                BOOT_START,
                DONE,
                "[28Nov2026 10:01:00.000] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server",
                "[28Nov2026 10:02:01.000] [Server Watchdog/ERROR] [minecraft/ServerWatchdog]: A single server tick took 61.24 seconds (should be max 0.05)"
        );
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(lines, true, false);
        assertTrue(rec.isPresent(), "shutdown watchdog hang should emit a crash record");
        assertTrue(rec.get().has("shutdown_hang") && rec.get().get("shutdown_hang").getAsBoolean(),
                "shutdown_hang should be set on crash record when Stopping server preceded hang");
        CrashClassifier.Classified out = CrashClassifier.classifyFull(rec.get(), CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.watchdog.fired", out.ruleId());
        assertTrue(out.classification().details().has("shutdown_hang")
                && out.classification().details().get("shutdown_hang").getAsBoolean(),
                "shutdown_hang should be propagated into classification details");
    }

    @Test
    void lineOneNoSuchMethodErrorFollowedByWatchdogStaysPrimary() {
        JsonObject crash = new JsonObject();
        crash.addProperty("source", "latest_log");
        crash.addProperty("exception", "java.lang.NoSuchMethodError: 'void bagu_chan.bagus_lib.entity.brain.behaviors.AttackWithAnimation.<init>(int, int, int, double)'");
        crash.addProperty("description", "java.lang.NoSuchMethodError: 'void bagu_chan.bagus_lib.entity.brain.behaviors.AttackWithAnimation.<init>(int, int, int, double)'");
        crash.addProperty("primary_mod_id", "bagusmob");
        crash.addProperty("log_excerpt",
                "java.lang.NoSuchMethodError: 'void bagu_chan.bagus_lib.entity.brain.behaviors.AttackWithAnimation.<init>(int, int, int, double)'\n"
                + "\tat TRANSFORMER/bagusmob@1.21.1-8.0.0/baguchan.bagusmob.entity.brain.RudeHogAi.initFightActivity(RudeHogAi.java:112)\n"
                + "[06Apr2026 03:08:34.602] [Server Watchdog/ERROR] [net.minecraft.server.dedicated.ServerWatchdog/FATAL]: A single server tick took 60.00 seconds (should be max 0.05)");
        assertFalse(CrashClassifier.isWatchdog(crash),
                "earlier non-watchdog exception must prevent log_excerpt watchdog scan from flipping isWatchdog");
        CrashClassifier.Classified out = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
        assertNotEquals("crash.watchdog.fired", out.ruleId());
        assertEquals(CrashClassifier.FK_MOD_RUNTIME, out.classification().failureKind());
        assertEquals("bagusmob", out.classification().primaryModId());

        JsonObject blankEx = new JsonObject();
        blankEx.addProperty("log_excerpt", "[Server Watchdog/ERROR] [minecraft/ServerWatchdog]: A single server tick took 61.24 seconds");
        assertTrue(CrashClassifier.isWatchdog(blankEx),
                "blank exception should allow log_excerpt watchdog scan");

        List<String> bootLines = List.of(
                "[06Apr2026 03:07:34.000] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception",
                "java.lang.NoSuchMethodError: 'void bagu_chan.bagus_lib.entity.brain.behaviors.AttackWithAnimation.<init>(int, int, int, double)'",
                "\tat TRANSFORMER/bagusmob@1.21.1-8.0.0/baguchan.bagusmob.entity.brain.RudeHogAi.initFightActivity(RudeHogAi.java:112)",
                "[06Apr2026 03:08:34.602] [Server Watchdog/ERROR] [net.minecraft.server.dedicated.ServerWatchdog/FATAL]: A single server tick took 60.00 seconds (should be max 0.05)",
                "[06Apr2026 03:08:35.094] [Server Watchdog/FATAL] [n.n.n.c.NeoForgeMod/]: Preparing crash report with UUID fdd6a56e-dbd2-4789-abee-1d330fe9895d"
        );
        Optional<JsonObject> rec = LogFatalCrash.builtin().fromBootWindow(bootLines, false, false);
        assertTrue(rec.isPresent());
        assertEquals("bagusmob", rec.get().get("primary_mod_id").getAsString());
        assertTrue(rec.get().get("exception").getAsString().contains("NoSuchMethodError"));
    }

    @Test
    void renderThreadFatalShutdownReportIsNotMatchedAsServerCrash() {
        List<String> clientBoot = List.of(
                BOOT_START,
                "[28Nov2026 10:00:02.000] [Render thread/FATAL] [minecraft/Minecraft]: Unreported exception thrown!",
                "java.lang.NullPointerException: client error",
                "\tat TRANSFORMER/minecraft@1.21.1/net.minecraft.client.Minecraft.tick(Minecraft.java:1)",
                "[28Nov2026 10:00:02.100] [Render thread/FATAL] [minecraft/Minecraft]: Preparing crash report with UUID 00000000-0000-0000-0000-000000000000",
                "[28Nov2026 10:00:02.200] [Render thread/ERROR] [minecraft/Minecraft]: This crash report has been saved to: crash-reports/crash.txt"
        );
        assertTrue(LogFatalCrash.builtin().fromBootWindow(clientBoot, false, false).isEmpty(),
                "[Render thread/FATAL] boot crash must not match as dedicated server crash");

        List<String> clientPostDone = List.of(
                BOOT_START,
                DONE,
                "[28Nov2026 10:01:00.000] [Render thread/FATAL] [minecraft/Minecraft]: Stopping!"
        );
        assertTrue(LogFatalCrash.builtin().fromBootWindow(clientPostDone, true, false).isEmpty(),
                "[Render thread/FATAL] post-Done shutdown must not match as dedicated server crash");

        List<String> renderAnnounceOnly = List.of(
                BOOT_START,
                DONE,
                "[28Nov2026 10:05:00.000] [Server thread/ERROR] [minecraft/MinecraftServer]: Encountered an unexpected exception",
                "java.lang.NullPointerException: x",
                "[28Nov2026 10:05:00.100] [Render thread/FATAL] [minecraft/Minecraft]: Preparing crash report with UUID 00000000-0000-0000-0000-000000000000"
        );
        assertTrue(LogFatalCrash.builtin().fromBootWindow(renderAnnounceOnly, true, false).isEmpty(),
                "Render thread announcement must not validate server stopEntry");
    }
}
