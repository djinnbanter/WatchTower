package dev.mcstatus.watchtower.neoforge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A tick crash skips NeoForge's ServerStoppingEvent and posts only ServerStoppedEvent. WatchTower must stop on
 * that path too, or the dashboard's non-daemon HTTP dispatcher keeps the JVM alive until the server watchdog
 * writes a second crash report 60 s later.
 */
class WatchtowerBootstrapCrashStopTest {

    @Test
    void stopRunsOncePerStartWhicheverEventComesFirst() {
        WatchtowerBootstrap.StopOnce once = new WatchtowerBootstrap.StopOnce();
        assertFalse(once.claim(), "no stop before a start");
        once.arm();
        assertTrue(once.claim(), "the first stop event after a start runs the stop");
        assertFalse(once.claim(), "the stopped event after an orderly stop does nothing");
        once.arm();
        assertTrue(once.claim(), "the next start gets its own stop");
    }

    @Test
    void bothStopEventsRunTheStopAndOnlyTheOrderlyOneMarksACleanStop() throws Exception {
        String text = Files.readString(Path.of(
                "src/main/java/dev/mcstatus/watchtower/neoforge/WatchtowerBootstrap.java"), StandardCharsets.UTF_8);
        String stopping = between(text, "public static void onServerStopping(ServerStoppingEvent event)", "}");
        assertTrue(stopping.contains("stopEverything(true)"), "orderly stop runs the stop");

        int stopped = text.indexOf("public static void onServerStopped(ServerStoppedEvent event)");
        assertTrue(stopped >= 0, "a ServerStoppedEvent handler exists for the crash path");
        assertTrue(text.lastIndexOf("@SubscribeEvent", stopped) > text.indexOf("stopEverything(true)"),
                "the crash-path handler is subscribed");
        assertTrue(between(text.substring(stopped), "{", "}").contains("stopEverything(false)"),
                "crash path runs the stop");

        String body = between(text, "private static void stopEverything(boolean orderly)", "static final class JobsLifecycle");
        assertTrue(body.indexOf("STOP_ONCE.claim()") >= 0
                        && body.indexOf("STOP_ONCE.claim()") < body.indexOf("JobsLifecycle.stop("),
                "the once-guard comes before any stop work");
        assertTrue(body.contains("HTTP.stop()"), "the dashboard server stops on both paths");
        assertTrue(body.contains("if (ctx != null && orderly)"),
                "a crash must not stamp the clean-stop marker");

        String start = between(text, "public static void onServerStarted", "MinecraftServer server = event.getServer()");
        assertTrue(start.contains("STOP_ONCE.arm()"), "the start arms the stop before anything can throw");
    }

    private static String between(String text, String from, String to) {
        int a = text.indexOf(from);
        assertTrue(a >= 0, from);
        int b = text.indexOf(to, a + from.length());
        assertTrue(b > a, to);
        return text.substring(a, b);
    }
}
