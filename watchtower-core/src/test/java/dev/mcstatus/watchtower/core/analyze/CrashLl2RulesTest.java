package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import org.junit.jupiter.api.Test;

/** LL2 #13-#20: each new crash rule owns the row for its sample text, and its near-miss gives another owner. */
class CrashLl2RulesTest {

    private static JsonObject crash(String description, String text) {
        JsonObject c = new JsonObject();
        if (description != null) {
            c.addProperty("description", description);
        }
        c.addProperty("failure_message", text);
        c.addProperty("log_excerpt", text);
        return c;
    }

    private static CrashClassifier.ClassifyContext installed(String... ids) {
        JsonArray mods = new JsonArray();
        for (String id : ids) {
            JsonObject m = new JsonObject();
            m.addProperty("id", id);
            mods.add(m);
        }
        return new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), false);
    }

    private static CrashClassifier.Classified run(String description, String text) {
        return CrashClassifier.classifyFull(crash(description, text), installed("othermod"));
    }

    private static void owns(String ruleId, String kind, String description, String text, String nearMiss) {
        CrashClassifier.Classified c = run(description, text);
        assertEquals(ruleId, c.ruleId());
        assertEquals(kind, c.classification().failureKind());
        assertNotEquals(ruleId, run(null, nearMiss).ruleId());
    }

    @Test
    void mekanismCapCache() {
        owns("crash.mod.mekanism-cap-cache", "mod_runtime", null,
                "java.lang.IllegalStateException: Do not call getCapability on an invalid cache!\n\tat mekanism.common.lib.transmitter.TransmitterExample.tick(ExampleTransmitter.java:40)",
                "java.lang.IllegalStateException: Do not call getCapability on an invalid cache!\n\tat com.example.othermod.CacheUser.tick(CacheUser.java:12)");
    }

    @Test
    void carryOnPotion() {
        owns("crash.mod.carryon-potion", "mod_runtime", null,
                "java.lang.NullPointerException: item data is null\n\tat tschipp.carryon.common.carry.CarryOnCommon.potionLevel(CarryOnCommon.java:30)",
                "java.lang.NullPointerException: value missing\n\tat tschipp.carryon.common.carry.CarryOnExample.pickup(CarryOnExample.java:70)");
    }

    @Test
    void integratedDynamicsUnbound() {
        owns("crash.mod.intdyn-unbound", "mod_runtime", null,
                "java.lang.IllegalStateException: Trying to access unbound value: ResourceKey[minecraft:block / integrateddynamics:example_block]",
                "java.lang.IllegalStateException: Trying to access unbound value: ResourceKey[minecraft:item]");
    }

    @Test
    void quarkDoubleNamespace() {
        owns("crash.mod.quark-double-namespace", "mod_load_config", null,
                "Caused by: ResourceLocationException - Non [a-z0-9/._-] character in path of location: quark:quark:example_option",
                "Invalid namespace in location: Example Namespace:example_path");
    }

    @Test
    void nbtTooBig() {
        owns("crash.world.nbt-too-big", "host_resource", null,
                "io.netty.handler.codec.EncoderException: net.minecraft.nbt.NbtAccounterException: Tried to read NBT tag that was too big; tried to allocate: 2100000 bytes",
                "java.lang.RuntimeException: example failure with no size problem");
    }

    @Test
    void manualDebug() {
        owns("crash.client.manual-debug", "unknown", "Manually triggered debug crash",
                "java.lang.Throwable: Manually triggered debug crash\n\tat com.example.client.ExampleKeyHandler.handle(ExampleKeyHandler.java:20)",
                "java.lang.RuntimeException: example failure with no debug key");
    }

    @Test
    void sableNativeLibrary() {
        owns("crash.host.native-library-sable", "host_resource", null,
                "java.lang.UnsatisfiedLinkError: Failed to load native library sable_rapier for this platform",
                "java.lang.UnsatisfiedLinkError: no examplelib in java.library.path");
    }

    /** The row the live scan would build for this crash, with its rule id, ready for the words. */
    private static JsonObject rowFor(String description, String text, String... mods) {
        CrashClassifier.Classified c = CrashClassifier.classifyFull(crash(description, text), installed(mods));
        JsonObject row = new JsonObject();
        row.addProperty("rule_id", c.ruleId());
        row.addProperty("category", c.classification().category());
        row.addProperty("failure_kind", c.classification().failureKind());
        if (c.classification().primaryModId() != null) {
            row.addProperty("primary_mod_id", c.classification().primaryModId());
        }
        row.add("fix_hints", c.classification().fixHints());
        return row;
    }

    private static final String NBT = "io.netty.handler.codec.EncoderException: net.minecraft.nbt.NbtAccounterException: Tried to read NBT tag that was too big; tried to allocate: 2100000 bytes";
    private static final String SABLE = "java.lang.UnsatisfiedLinkError: Failed to load native library sable_rapier for this platform";
    private static final String QUARK = "Caused by: ResourceLocationException - Non [a-z0-9/._-] character in path of location: quark:quark:example_option";
    private static final String MEK = "java.lang.IllegalStateException: Do not call getCapability on an invalid cache!\n\tat mekanism.common.lib.transmitter.TransmitterExample.tick(ExampleTransmitter.java:40)";
    private static final String INTDYN = "java.lang.IllegalStateException: Trying to access unbound value: ResourceKey[minecraft:block / integrateddynamics:example_block]\n\tat org.cyclops.integrateddynamics.Example.tick(Example.java:10)";

    @Test
    void nbtTooBigRowWords() {
        JsonObject row = rowFor(null, NBT);
        assertEquals("A mod sent too much NBT data", CrashFixWords.title(row));
        String h = CrashFixWords.fixHeadline(row);
        assertTrue(h.contains("data packet") && h.contains("2 MB"), h);
        assertFalse(h.toLowerCase().contains("memory"), h);
    }

    @Test
    void sableRowWords() {
        JsonObject row = rowFor(null, SABLE);
        assertEquals("Sable could not load its physics library", CrashFixWords.title(row));
        String h = CrashFixWords.fixHeadline(row);
        assertTrue(h.contains("OS and CPU") && h.contains("Sable"), h);
        assertFalse(h.toLowerCase().contains("memory"), h);
    }

    @Test
    void quarkRowWords() {
        JsonObject row = rowFor(null, QUARK, "quark");
        assertEquals("Quark config is from an older Minecraft version", CrashFixWords.title(row));
        String h = CrashFixWords.fixHeadline(row);
        assertTrue(h.contains("config/quark-common.toml"), h);
        assertFalse(h.contains("SERVER config"), h);
    }

    @Test
    void mekanismRowWordsKeepTheMod() {
        JsonObject row = rowFor(null, MEK, "mekanism");
        assertEquals("A Mekanism block ticked on a cleared cache", CrashFixWords.title(row));
        String h = CrashFixWords.fixHeadline(row);
        assertTrue(h.contains("keep it installed"), h);
        assertFalse(h.toLowerCase().contains("remove"), h);
    }

    @Test
    void integratedDynamicsRowBlamesNoMod() {
        JsonObject row = rowFor(null, INTDYN, "integrateddynamics");
        assertFalse(row.has("primary_mod_id"), row.toString());
        assertEquals("A registry value was never registered", CrashFixWords.title(row));
        String h = CrashFixWords.fixHeadline(row);
        assertTrue(h.contains("not the cause"), h);
        assertFalse(h.contains("Update or"), h);
    }

    @Test
    void manualDebugRowWords() {
        JsonObject row = rowFor("Manually triggered debug crash",
                "java.lang.Throwable: Manually triggered debug crash\n\tat com.example.client.ExampleKeyHandler.handle(ExampleKeyHandler.java:20)");
        assertEquals("The crash was triggered on purpose", CrashFixWords.title(row));
        assertTrue(CrashFixWords.fixHeadline(row).contains("Nothing is broken"), CrashFixWords.fixHeadline(row));
    }

    @Test
    void ruleWithoutOwnWordsKeepsTheKindWords() {
        JsonObject row = new JsonObject();
        row.addProperty("rule_id", "crash.mod.load-config");
        row.addProperty("failure_kind", "mod_load_config");
        row.addProperty("primary_mod_id", "quark");
        assertEquals("Corrupt SERVER config (quark)", CrashFixWords.title(row));
    }
}
