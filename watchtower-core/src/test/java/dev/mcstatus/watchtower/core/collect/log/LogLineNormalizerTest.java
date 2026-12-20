package dev.mcstatus.watchtower.core.collect.log;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogLineNormalizerTest {

    @Test
    void stripsQuotedPasteWhenHeaderAndStackExceedThreshold() {
        List<String> lines = List.of(
                "> ---- Minecraft Crash Report ----",
                "> java.lang.module.ResolutionException: Module foo and bar export pkg",
                "> \tat cpw.mods.bootstraplauncher/Main.main(Main.java:10)",
                "> \tat java.base/java.lang.Class.forName(Class.java:400)");
        List<String> out = LogLineNormalizer.unwrapWrapperPrefixes(lines);
        assertEquals("---- Minecraft Crash Report ----", out.get(0));
        assertEquals("java.lang.module.ResolutionException: Module foo and bar export pkg", out.get(1));
        assertTrue(out.get(2).startsWith("\tat "));
        assertTrue(out.get(3).startsWith("\tat "));
    }

    @Test
    void stripsSingleQuotesAtTwentyFivePercentThresholdAndProtectsDoubleQuotes() {
        List<String> lines = List.of(
                "> ---- Minecraft Crash Report ----",
                ">> nested quote stays untouched",
                "java.lang.IllegalStateException: Crash",
                "\tat net.minecraft.server.Main.main(Main.java:100)");
        List<String> out = LogLineNormalizer.unwrapWrapperPrefixes(lines);
        assertEquals("---- Minecraft Crash Report ----", out.get(0));
        assertEquals(">> nested quote stays untouched", out.get(1));
    }

    @Test
    void preservesRegistryDataLoaderTreeIndentation() {
        List<String> lines = List.of(
                "[12:00:00] [main/INFO] [minecraft/DedicatedServer]: Starting minecraft server",
                "[12:00:00] [main/ERROR] [minecraft/RegistryDataLoader]: Failed to load registries",
                "> Errors in registry minecraft:worldgen/biome:",
                ">> Errors in element mypack:bad_biome:",
                "java.lang.IllegalStateException: Failed to parse element");
        List<String> out = LogLineNormalizer.unwrapWrapperPrefixes(lines);
        assertEquals("> Errors in registry minecraft:worldgen/biome:", out.get(2));
        assertEquals(">> Errors in element mypack:bad_biome:", out.get(3));
    }

    @Test
    void handlesNullAndEmptyInUnwrapWrapperPrefixes() {
        assertEquals(List.of(), LogLineNormalizer.unwrapWrapperPrefixes(null));
        assertEquals(List.of(), LogLineNormalizer.unwrapWrapperPrefixes(List.of()));

        List<String> withNull = Arrays.asList("> line one", null, "> line three", "line four");
        List<String> out = LogLineNormalizer.unwrapWrapperPrefixes(withNull);
        assertEquals(List.of("line one", "", "line three", "line four"), out);
    }

    @Test
    void stripsStdoutWrapperAcrossLevelsAndFormats() {
        String plainStdout = "[12:00:00] [main/INFO] [cp.mo.mo.Launcher/MODLAUNCHER]: Bootstrap:realStdoutPrintln ---- Minecraft Crash Report ----";
        assertEquals("---- Minecraft Crash Report ----", LogLineNormalizer.normalizeLogLine(plainStdout, false));

        String bracketedStdout = "[12:00:00] [main/INFO] [cp.mo.mo.Launcher/MODLAUNCHER]: [Bootstrap:realStdoutPrintln:135]: ---- Minecraft Crash Report ----";
        assertEquals("---- Minecraft Crash Report ----", LogLineNormalizer.normalizeLogLine(bracketedStdout, false));

        String errorStdout = "[12:00:00] [Server thread/ERROR] [cp.mo.mo.Launcher/MODLAUNCHER]: [cpw.mods.modlauncher.Bootstrap:realStdoutPrintln:135]: java.lang.RuntimeException: boom";
        assertEquals("java.lang.RuntimeException: boom", LogLineNormalizer.normalizeLogLine(errorStdout, false));

        assertEquals("[12:00:00 ERROR]: Fatal crash", LogLineNormalizer.normalizeLogLine("[12:00:00 ERROR]: Fatal crash", true));
    }

    @Test
    void normalizesPanelLevelsOnlyWhenAllowed() {
        String panelError = "[Error] Server failed to boot";
        String panelFatal = "[Fatal] Out of memory";

        assertEquals("[00:00:00] [Server thread/ERROR] [panel/Panel]: Server failed to boot",
                LogLineNormalizer.normalizeLogLine(panelError, true));
        assertEquals("[00:00:00] [Server thread/FATAL] [panel/Panel]: Out of memory",
                LogLineNormalizer.normalizeLogLine(panelFatal, true));

        assertEquals(panelError, LogLineNormalizer.normalizeLogLine(panelError, false));
        assertEquals(panelFatal, LogLineNormalizer.normalizeLogLine(panelFatal, false));
        assertEquals("[Error]no-space", LogLineNormalizer.normalizeLogLine("[Error]no-space", true));
        // LL5 Task 8: some host panels put a bare HH:mm:ss time before the tag.
        assertEquals("[00:00:00] [Server thread/ERROR] [panel/Panel]: [x.ModContainer/LOADING]: boom",
                LogLineNormalizer.normalizeLogLine("13:15:19  [Error] [x.ModContainer/LOADING]: boom", true));
        assertEquals("12:00 [Error] x", LogLineNormalizer.normalizeLogLine("12:00 [Error] x", true));
    }

    @Test
    void handlesNullAndEmptyInNormalizeLogLine() {
        assertEquals("", LogLineNormalizer.normalizeLogLine(null, true));
        assertEquals("", LogLineNormalizer.normalizeLogLine(null, false));
        assertEquals("", LogLineNormalizer.normalizeLogLine("", true));
    }

    @Test
    void checksServerVsClientFatalThread() {
        assertTrue(LogLineNormalizer.isServerFatalThread(
                "[12:00:00] [Server Watchdog/ERROR] [minecraft/ServerWatchdog]: A single server tick took 62.10 seconds"));
        assertTrue(LogLineNormalizer.isServerFatalThread(
                "[12:00:00] [Worker-Main-4/ERROR] [minecraft/Util]: Exception in worker"));
        assertTrue(LogLineNormalizer.isServerFatalThread(
                "[12:00:00] [Server thread/FATAL] [minecraft/MinecraftServer]: Stopping"));
        assertTrue(LogLineNormalizer.isServerFatalThread(
                "[12:00:00] [main/ERROR] [minecraft/Main]: Failed"));
        assertTrue(LogLineNormalizer.isServerFatalThread("[12:00:00 ERROR]: Fatal crash"));
        assertTrue(LogLineNormalizer.isServerFatalThread("[12:00:00 FATAL]: Fatal crash"));

        assertFalse(LogLineNormalizer.isServerFatalThread(
                "[12:00:00] [Render thread/FATAL] [minecraft/Minecraft]: Stopping!"));
        assertFalse(LogLineNormalizer.isServerFatalThread(
                "[12:00:00] [Client thread/ERROR] [minecraft/Minecraft]: Failed to render"));
        assertFalse(LogLineNormalizer.isServerFatalThread(null));
        assertFalse(LogLineNormalizer.isServerFatalThread(""));
        assertFalse(LogLineNormalizer.isServerFatalThread("plain text line"));
    }
}
