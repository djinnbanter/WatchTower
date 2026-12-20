package dev.mcstatus.watchtower.core.collect;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.collect.log.StartupProfileScanner;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BootModLoadTest {

    private static String status(List<String> lines) {
        JsonObject out = StartupProfileScanner.scan(lines);
        return out.get("status").getAsString();
    }

    @Test
    void modLoadingHasFailedMarksBoot() {
        assertTrue(CrashClassifier.hasModLoadPhrase("mod loading has failed"));
        assertEquals("failed", status(List.of(
                "zip END header not found in early discovery",
                "Mod loading has failed before log4j")));
    }

    @Test
    void modLoadingExceptionMarksBoot() {
        assertEquals("failed", status(List.of(
                "[main/ERROR] [net.neoforged.fml.ModLoadingException]: something broke during load")));
    }

    @Test
    void doneBootStaysOk() {
        String s = status(List.of(
                "[26Jul2026 16:40:36.537] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Starting minecraft server version 1.21.1",
                "[26Jul2026 16:41:06.849] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (30.183s)! For help, type \"help\""));
        assertEquals("ok", s);
    }

    @Test
    void watchdogBeforeDoneStaysFailed() {
        assertEquals("failed", status(List.of(
                "[main/INFO] starting up",
                "[Server Watchdog/FATAL] [ServerHangWatchdog]: A single server tick took 60 seconds")));
    }

    @Test
    void modLoadingIssueHeaderStillFails() {
        assertEquals("failed", status(List.of(
                "[main/INFO] starting up",
                "-- Mod loading issue for: examplemod --")));
    }

    /** RC A6 (maintainer, 12 Nov): the loader's own context class names are not a mod-load failure. */
    @Test
    void modLoadingContextClassAloneDoesNotFailTheBoot() {
        assertEquals("unknown", status(List.of(
                "[main/INFO] starting up",
                "[modloading-worker-0/INFO] [net.neoforged.fml.javafmlmod.FMLModLoadingContext/]: registered",
                "[modloading-worker-0/DEBUG] [net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext/]: bus")));
        // A real failure next to the class name still fails.
        assertEquals("failed", status(List.of(
                "[main/INFO] [net.neoforged.fml.javafmlmod.FMLModLoadingContext/]: registered",
                "Mod loading has failed")));
    }

    @Test
    void plainModLineDoesNotFail() {
        assertFalse(CrashClassifier.hasModLoadPhrase("loaded 120 mods in the mods folder"));
        assertEquals("unknown", status(List.of(
                "[main/INFO] Loading 120 mods from the mods folder",
                "[main/INFO] mod loading is going fine")));
    }
}
