package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * LL2 lab check: the real error often sits on the lines under "Failure message:" and in "Exception message:", not on the
 * first line. These tests run synthetic report text through the real parser, so a rule that needs that text is tested
 * the way a crash report reaches it.
 */
class CrashReportBodyTest {

    private static final String HEAD = "---- Minecraft Crash Report ----\n"
            + "// Example\n\n"
            + "Time: 2025-01-01 10:00:00\n"
            + "Description: Mod loading failures have occurred; consult the issue messages for more details\n\n"
            + "net.neoforged.neoforge.logging.CrashReportExtender$ModLoadingCrashException: Mod loading has failed\n\n\n"
            + "A detailed walkthrough of the error, its code path and all known details is as follows:\n"
            + "---------------------------------------------------------------------------------------\n\n"
            + "-- Head --\nThread: main\nStacktrace:\n"
            + "\tat MC-BOOTSTRAP/fml_loader@4.0.24/net.neoforged.fml.common.asm.RuntimeDistCleaner.processClassWithFlags(RuntimeDistCleaner.java:60) ~[loader.jar:4.0] {}\n";

    private static CrashClassifier.Classified classify(String report) {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-sample.txt");
        CrashReportParser.parse(report, List.of()).applyTo(row);
        return CrashClassifier.classifyFull(row, null);
    }

    @Test
    void errorUnderTheFailureMessageLineReachesTheRules() {
        String report = HEAD
                + "-- Mod loading issue --\nDetails:\n\tMod file: <No mod information provided>\n"
                + "\tFailure message: An uncaught parallel processing error has occurred.\n"
                + "\t\tjava.lang.NullPointerException: Trying to access unbound value: ResourceKey[minecraft:block / integrateddynamics:example_block]\n"
                + "\tMod version: <No mod information provided>\n"
                + "\tException message: java.lang.NullPointerException: Trying to access unbound value: ResourceKey[minecraft:block / integrateddynamics:example_block]\n"
                + "Stacktrace:\n\tat java.base/java.util.ArrayList.forEach(Unknown Source) ~[?:?] {}\n";
        CrashClassifier.Classified c = classify(report);
        assertEquals("crash.mod.intdyn-unbound", c.ruleId());
    }

    @Test
    void clientClassUnderTheFailureMessageLineGivesTheClientOnServerKind() {
        String report = HEAD
                + "-- Mod loading issue for: examplemod --\nDetails:\n"
                + "\tMod file: /mods/examplemod-1.0.jar\n"
                + "\tFailure message: Example Mod (examplemod) has failed to load correctly\n"
                + "\t\tjava.lang.BootstrapMethodError: java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER\n"
                + "\tMod version: 1.0\n"
                + "\tException message: java.lang.RuntimeException: Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER\n"
                + "Stacktrace:\n\tat java.base/java.util.ArrayList.forEach(Unknown Source) ~[?:?] {}\n";
        CrashClassifier.Classified c = classify(report);
        assertEquals("crash.mod.client-on-server", c.ruleId());
        assertEquals("mod_client_on_server", c.classification().failureKind());
    }

    @Test
    void indentedCauseLinesAreKeptButTheNextFieldIsNot() {
        String report = HEAD
                + "-- Mod loading issue --\nDetails:\n"
                + "\tFailure message: First line\n\t\tdetail one\n\t\tdetail two\n"
                + "\tMod version: nope-not-detail\n";
        JsonObject row = new JsonObject();
        CrashReportParser.parse(report, List.of()).applyTo(row);
        String detail = row.get("failure_detail").getAsString();
        assertTrue(detail.contains("detail one") && detail.contains("detail two"));
        assertFalse(detail.contains("nope-not-detail"));
        assertEquals("First line", row.get("failure_message").getAsString());
    }

    @Test
    void severalUnconfirmedClientClassFailuresNameEveryModButStayHedged() {
        String report = HEAD
                + "-- Mod loading issue --\nDetails:\n"
                + "\tFailure message: Example One (modone) has failed to load correctly\n"
                + "\t\tjava.lang.BootstrapMethodError: Attempted to load class net/minecraft/client/Minecraft for invalid dist DEDICATED_SERVER\n"
                + "\tMod version: 1.0\n"
                + "-- Mod loading issue --\nDetails:\n"
                + "\tFailure message: Example Two (modtwo) has failed to load correctly\n"
                + "\t\tjava.lang.BootstrapMethodError: Attempted to load class net/minecraft/client/gui/Gui for invalid dist DEDICATED_SERVER\n"
                + "\tMod version: 2.0\n";
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-sample.txt");
        CrashReportParser.parse(report, List.of()).applyTo(row);
        CrashClassifier.Classified c = CrashClassifier.classifyFull(row, null);
        assertEquals("crash.mod.client-on-server", c.ruleId());
        assertEquals("mod_client_on_server", c.classification().failureKind());
        // Neither mod is confirmed client-only, so no flat remove list. Each gets the hedged sentence.
        assertTrue(c.classification().details() == null || !c.classification().details().has("client_only_mods"));
        String hints = c.classification().fixHints().toString();
        assertTrue(hints.contains("modone loads client code on the server. Check the mod's page: if it says client only, remove it from the server's mods folder. If it also works on servers, try a version made for your Minecraft version and loader, or ask its author.")
                && hints.contains("modtwo loads client code on the server. Check the mod's page: if it says client only, remove it from the server's mods folder. If it also works on servers, try a version made for your Minecraft version and loader, or ask its author."), hints);
        assertFalse(hints.contains("Remove them"), hints);
    }

    @Test
    void aMixinConfigFileTypeIsNeverTakenAsAModId() {
        JsonObject row = new JsonObject();
        row.addProperty("file", "crash-sample.txt");
        row.addProperty("exception", "org.spongepowered.asm.mixin.transformer.throwables.MixinTransformerError");
        row.addProperty("failure_message", "Mixin apply failed examplemod.mixins.json:SomeMixin from mod examplemod");
        CrashClassifier.Classified c = CrashClassifier.classifyFull(row, null);
        String blame = String.valueOf(c.classification().suspectModId()) + c.classification().primaryModId();
        assertFalse(blame.contains("json"), blame);
    }
}
