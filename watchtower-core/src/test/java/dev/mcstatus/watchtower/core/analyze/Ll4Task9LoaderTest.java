package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * LL4 task 9, patch 11: the loader rule fires only when the fatal line is a loader or launcher line and no mod
 * frame sits in the stack. A log-only crash with a mod frame, or a plain network line, is not a loader failure.
 */
class Ll4Task9LoaderTest {

    private static final String LOADER_FRAMES =
            "\tat cpw.mods.modlauncher.Launcher.run(Launcher.java:108)\n"
                    + "\tat cpw.mods.bootstraplauncher.BootstrapLauncher.main(BootstrapLauncher.java:141)\n";

    private static String ruleId(String exception, String excerpt) {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", exception);
        crash.addProperty("summary", exception);
        crash.addProperty("log_excerpt", excerpt);
        return CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty()).ruleId();
    }

    @Test
    void realLoaderFailureWithNoModsStillFires() {
        assertEquals("crash.loader.failed", ruleId(
                "Exception in thread \"main\" cpw.mods.bootstraplauncher.BootstrapLauncher: the boot classpath is empty",
                LOADER_FRAMES));
    }

    @Test
    void launcherExceptionClassOnTheFatalLineFires() {
        assertEquals("crash.loader.failed", ruleId(
                "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: Error loading transformer",
                LOADER_FRAMES));
    }

    @Test
    void modFrameUnderLoaderFramesIsNotALoaderFailure() {
        // Old answer: loader (the text names cpw.mods). The frame under the launcher is a mod's.
        assertNotEquals("crash.loader.failed", ruleId(
                "java.lang.NullPointerException: Cannot invoke \"Object.toString()\" because \"x\" is null",
                "\tat com.examplevendor.examplemod.Widget.tick(Widget.java:41)\n" + LOADER_FRAMES));
    }

    @Test
    void loaderFatalLineWithAModFrameIsNotALoaderFailure() {
        assertNotEquals("crash.loader.failed", ruleId(
                "cpw.mods.modlauncher.api.IncompatibleEnvironmentException: Error loading transformer",
                "\tat com.examplevendor.examplemod.Widget.tick(Widget.java:41)\n" + LOADER_FRAMES));
    }

    @Test
    void ordinaryExceptionWithOnlyLauncherFramesIsNotCalledALoaderFailure() {
        assertNotEquals("crash.loader.failed", ruleId(
                "java.lang.IllegalStateException: something odd", LOADER_FRAMES));
    }

    @Test
    void connectionResetNeverCounts() {
        assertNotEquals("crash.loader.failed", ruleId(
                "java.io.IOException: Connection reset by peer",
                "\tat net.neoforged.neoforge.network.registration.NetworkRegistry.x(NetworkRegistry.java:5)\n"
                        + LOADER_FRAMES));
        assertNotEquals("crash.loader.failed", ruleId(
                "cpw.mods.modlauncher.Launcher: Connection reset", LOADER_FRAMES));
    }

    @Test
    void transformerFrameStillNamesTheMod() {
        JsonObject crash = new JsonObject();
        crash.addProperty("exception", "java.lang.NullPointerException: x");
        crash.addProperty("log_excerpt",
                "\tat TRANSFORMER/examplemod@1.0.0/com.examplevendor.examplemod.Widget.tick(Widget.java:41)\n"
                        + LOADER_FRAMES);
        // The reader of the row names the owner (LL4 task 10 round 4).
        crash.addProperty("primary_mod_id", "examplemod");
        CrashClassifier.Classified c = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
        assertEquals("crash.mod.runtime", c.ruleId());
    }
}
