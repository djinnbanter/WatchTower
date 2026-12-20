package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * LL2 #4: a client-only Minecraft class loaded on the server is its own crash kind, ahead of the dependency kind.
 * The cases live in samples/rulebook-conformance/crash-client-on-server.json; the DR viewer test reads the same file.
 */
class CrashClientOnServerTest {

    private static JsonObject shared() {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path f = p.resolve("samples").resolve("rulebook-conformance").resolve("crash-client-on-server.json");
            if (Files.isRegularFile(f)) {
                try {
                    return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            }
        }
        fail("samples/rulebook-conformance/crash-client-on-server.json was not found above " + Path.of("").toAbsolutePath());
        return null;
    }

    private static JsonObject caseOf(String group, String id) {
        for (JsonElement e : shared().getAsJsonArray(group)) {
            if (id.equals(e.getAsJsonObject().get("id").getAsString())) {
                return e.getAsJsonObject();
            }
        }
        throw new AssertionError("no case " + id + " in " + group);
    }

    private static CrashClassifier.ClassifyContext installed(JsonObject k) {
        if (!k.has("installed") || k.get("installed").isJsonNull()) {
            return null;
        }
        JsonArray mods = new JsonArray();
        for (JsonElement id : k.getAsJsonArray("installed")) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id.getAsString());
            mods.add(m);
        }
        return new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), false);
    }

    private static JsonObject crashOf(JsonObject k) {
        JsonObject c = new JsonObject();
        c.addProperty("failure_message", k.get("failure_message").getAsString());
        c.addProperty("log_excerpt", k.get("log_excerpt").getAsString());
        if (k.has("row_owner")) {
            c.addProperty("primary_mod_id", k.get("row_owner").getAsString());
        }
        return c;
    }

    private static CrashClassifier.Classification classify(String id) {
        JsonObject k = caseOf("classify_cases", id);
        return CrashClassifier.classifyClientOnServer(k.get("text").getAsString(), installed(k), null);
    }

    @Test
    void oldAndNewWordingBothGiveTheClientOnServerKind() {
        for (String id : new String[] {"oldWording", "newWording"}) {
            JsonObject k = caseOf("decide_cases", id);
            JsonObject expect = k.getAsJsonObject("expect");
            CrashClassifier.Classified c = CrashClassifier.classifyFull(crashOf(k), installed(k));
            assertEquals(expect.get("failure_kind").getAsString(), c.classification().failureKind(), id);
            assertEquals(expect.get("rule_id").getAsString(), c.ruleId());
            assertEquals(expect.get("primary_mod_id").getAsString(), c.classification().primaryModId());
            assertTrue(c.classification().fixHints().get(0).getAsString()
                    .contains(expect.getAsJsonArray("first_hint_contains").get(0).getAsString()));
        }
    }

    @Test
    void mixinErrorFirstStaysAMixinCrash() {
        JsonObject k = caseOf("decide_cases", "mixinErrorFirstStaysAMixinCrash");
        CrashClassifier.Classified c = CrashClassifier.classifyFull(crashOf(k), installed(k));
        assertEquals(k.getAsJsonObject("expect").get("failure_kind").getAsString(), c.classification().failureKind());
    }

    @Test
    void aFramePackageThatIsNotAnInstalledModGivesNoCandidate() {
        assertNull(classify("framePackageNotAnInstalledMod"));
        // A package word of a plain frame names none, installed or not (LL4 task 10 round 4).
        assertNull(classify("framePackageIsAnInstalledMod"));
    }

    @Test
    void aPlainFrameBelowFrameworkFramesNamesNone() {
        assertNull(classify("frameworkFramesSkippedBeforeModPicked"));
    }

    @Test
    void twoConfirmedClientOnlyModsAreListedForRemoval() {
        CrashClassifier.Classification c = classify("twoConfirmedClientOnlyModsListedForRemoval");
        assertEquals("[\"sodium\",\"iris\"]", c.details().get("client_only_mods").toString());
        assertEquals("Back up the server first.", c.fixHints().get(0).getAsString());
        assertTrue(c.fixHints().get(1).getAsString().contains("Remove them"), c.fixHints().toString());
    }

    @Test
    void oneConfirmedAndOneUnknownModOnlyConfirmedGoInTheRemoveList() {
        CrashClassifier.Classification c = classify("oneConfirmedAndOneUnknownOnlyConfirmedRemoved");
        assertTrue(c.details() == null || !c.details().has("client_only_mods"), String.valueOf(c.details()));
        String all = c.fixHints().toString();
        assertFalse(all.contains("Remove them"), all);
        assertTrue(all.contains("contentmod loads client code on the server. Check the mod's page: if it says client only, remove it from the server's mods folder. If it also works on servers, try a version made for your Minecraft version and loader, or ask its author."), all);
        assertTrue(all.contains("sodium is a client-only mod"), all);
    }

    @Test
    void twoConfirmedAndOneUnknownKeepTheUnknownOutOfTheRemoveList() {
        CrashClassifier.Classification c = classify("twoConfirmedAndOneUnknownKeepUnknownOutOfList");
        assertEquals("[\"sodium\",\"iris\"]", c.details().get("client_only_mods").toString());
        assertFalse(c.fixHints().get(1).getAsString().contains("contentmod"), c.fixHints().toString());
        assertTrue(c.fixHints().toString().contains("contentmod loads client code on the server. Check the mod's page"),
                c.fixHints().toString());
    }

    @Test
    void backupSentenceComesBeforeTheFixedVersionStep() {
        String fix = classify("backupSentenceBeforeFixedVersionStep").fixHints().toString();
        assertTrue(fix.contains("Back up the server first"), fix);
        assertTrue(fix.indexOf("Back up the server first") < fix.indexOf("Check the mod's page"), fix);
        for (String id : new String[] {"text.crash.client_on_server.headline_mod", "text.crash.client_on_server.headline"}) {
            String h = dev.mcstatus.watchtower.core.rulebook.RulebookText.say(id,
                    dev.mcstatus.watchtower.core.rulebook.RulebookText.values("mod", "contentmod"));
            assertTrue(h.startsWith("Back up the server first"), h);
        }
    }

    @Test
    void frameWithTwoInstalledMatchesNamesNone() {
        JsonArray mods = new JsonArray();
        for (String id : new String[] {"examplemod", "otherexample"}) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            mods.add(m);
        }
        CrashClassifier.ClassifyContext cx = new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), false);
        String text = "Attempted to load class net/minecraft/client/gui/screens/Screen for invalid dist DEDICATED_SERVER\n"
                + "\tat com.examplemod.block.otherexample.X.run(X.java:12)";
        assertNull(CrashClassifier.classifyClientOnServer(text, cx, null));
    }

    // LL3 task 4: no "from mod" line, so the headline names the mod the reader of the row decided.
    @Test
    void clientOnServerHeadlineNamesFrameMod() {
        JsonObject k = caseOf("decide_cases", "headlineNamesFrameMod");
        CrashClassifier.Classified c = CrashClassifier.classifyFull(crashOf(k), installed(k));
        assertEquals("mod_client_on_server", c.classification().failureKind());
        JsonObject row = new JsonObject();
        row.addProperty("failure_kind", c.classification().failureKind());
        row.addProperty("primary_mod_id", c.classification().primaryModId());
        row.add("fix_hints", c.classification().fixHints());
        String headline = CrashFixWords.fixHeadline(row);
        String mod = k.get("headline_mod").getAsString();
        assertEquals(dev.mcstatus.watchtower.core.rulebook.RulebookText.say("text.crash.client_on_server.headline_mod",
                dev.mcstatus.watchtower.core.rulebook.RulebookText.values("mod", mod)), headline);
    }
}
