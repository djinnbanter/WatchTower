package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** A check that cannot read an odd crash row gives no answer for itself only, and says so once in the log. */
class CrashSenseChecksTest {

    @Test
    void oneBrokenCheckLeavesTheOthersAndIsLogged() {
        JsonArray mods = new JsonArray();
        // A mod row whose version is not text reads as no version (one rule for JSON reads, Json), so it no longer
        // breaks a check. The isolation is tested with checks that throw on purpose, below.
        for (String id : List.of("create", "railways")) {
            JsonObject mod = new JsonObject();
            mod.addProperty("id", id);
            mod.add("version", new JsonObject());
            mods.add(mod);
        }
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "Mod loading failed");
        crash.addProperty("exception", "org.spongepowered.asm.mixin.transformer.throwables.MixinInitialisationError: "
                + "Error initialising mixin config foo.mixins.json");
        crash.addProperty("log_excerpt", "java.lang.NoClassDefFoundError: com/simibubi/create/content/Foo\n"
                + "Found duplicate mods: create");
        CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(mods, MixinConfigIndex.empty(), true);

        List<LogRecord> warnings = new ArrayList<>();
        Logger log = Logger.getLogger(CrashClassifier.class.getName());
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(r);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        log.addHandler(h);
        CrashClassifier.Sensed first;
        try {
            first = CrashClassifier.sense(crash, ctx);
            CrashClassifier.sense(crash, ctx);
            for (int run = 0; run < 2; run++) {
                for (String name : List.of("broken-a", "broken-b")) {
                    assertNull(CrashClassifier.check(name, () -> {
                        throw new IllegalStateException("odd crash row");
                    }), "a check that threw gives no answer");
                }
            }
        } finally {
            log.removeHandler(h);
        }
        assertFalse(warnings.isEmpty(), "a check that threw is logged");
        List<String> said = warnings.stream().map(LogRecord::getMessage).toList();
        assertEquals(said.stream().distinct().count(), said.size(), "each broken check is said once: " + said);
        assertTrue(warnings.stream().allMatch(r -> r.getThrown() != null), "the first log keeps the stack");
        assertNotNull(first.candidates().get("crash.mod.load-mixin"), "the mixin check still answers");
        assertNotNull(first.candidates().get("crash.loader.failed"), "the later checks still answer");
    }

    /** sense() itself: a class version too big for an int makes the platform check throw for real, the rest answer. */
    @Test
    void senseSurvivesACheckThatReallyThrows() {
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "Mod loading failed");
        crash.addProperty("exception", "org.spongepowered.asm.mixin.transformer.throwables.MixinInitialisationError: "
                + "Error initialising mixin config foo.mixins.json");
        String bigVersion = "99999999999999999999";
        crash.addProperty("log_excerpt", "java.lang.UnsupportedClassVersionError: com/example/Foo has been compiled "
                + "by a more recent version of the Java Runtime (class file version " + bigVersion + "), this version "
                + "of the Java Runtime only recognizes class file versions up to 65");
        assertThrows(NumberFormatException.class, () -> Integer.parseInt(bigVersion),
                "the platform check reads this number as an int and so really throws");
        CrashClassifier.Sensed sensed = CrashClassifier.sense(crash,
                new CrashClassifier.ClassifyContext(new JsonArray(), MixinConfigIndex.empty(), true));
        assertNull(sensed.candidates().get("crash.platform.mismatch"), "the throwing check gives no answer");
        assertNotNull(sensed.candidates().get("crash.mod.load-mixin"), "the other checks still answer");
    }
}
