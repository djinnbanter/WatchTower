package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The built-in kind rules read the crash text. Java only hands them what a rule cannot work out. */
class CrashKindRulesTest {

    private static final Path KIND_RULES = Path.of("..", "rulebook", "rules", "crash");

    /** The only signals left, each one needs code (counting matches, pairing text on one line, comparing versions). */
    private static final Set<String> CODE_SIGNALS = Set.of(
            "crash.mixin.single-config", "crash.mixin.conflict-line", "crash.ecosystem.create-railways-mismatch");

    private static CrashClassifier.ClassifyContext ctx(boolean boot, JsonArray mods) {
        return new CrashClassifier.ClassifyContext(mods, dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex.empty(), boot);
    }

    private static JsonObject crash(String key, String value) {
        JsonObject o = new JsonObject();
        o.addProperty(key, value);
        return o;
    }

    /** pregen and fired are both live rules, so looking up fired must find fired, never pregen. */
    @Test
    void aLiveRuleIsFoundByItsOwnIdAndNeverAsARename() {
        CrashRuleRegistry registry = CrashRuleRegistry.load(null, true);
        assertEquals("crash.watchdog.fired", registry.findRule(null, "crash.watchdog.fired").rule().id());
        assertEquals("crash.watchdog.pregen", registry.findRule(null, "crash.watchdog.pregen").rule().id());
    }

    /**
     * The old check skipped only the PonderWorld match. A crash that also misses a Flywheel class is still a
     * Create family mismatch, as it was before the kinds moved into rules.
     */
    @Test
    void ponderWorldSkipsOnlyItsOwnMatch() {
        JsonArray mods = new JsonArray();
        JsonObject create = new JsonObject();
        create.addProperty("id", "create");
        mods.add(create);
        JsonObject crash = new JsonObject();
        crash.addProperty("description", "Rendering overlay");
        crash.addProperty("log_excerpt", "java.lang.ClassNotFoundException: com/simibubi/create/foundation/ponder/PonderWorld\n"
                + "Caused by: java.lang.NoClassDefFoundError: com/jozufozu/flywheel/api/visual/Visual");
        CrashClassifier.Classified both = CrashClassifier.classifyFull(crash, ctx(false, mods));
        assertEquals(CrashClassifier.FK_MOD_LOAD_ECOSYSTEM, both.classification().failureKind());
        assertEquals("crash.mod.load-ecosystem", both.ruleId());

        JsonObject ponderOnly = new JsonObject();
        ponderOnly.addProperty("description", "Rendering overlay");
        ponderOnly.addProperty("log_excerpt", "java.lang.ClassNotFoundException: com/simibubi/create/foundation/ponder/PonderWorld");
        assertFalse(CrashClassifier.FK_MOD_LOAD_ECOSYSTEM.equals(
                CrashClassifier.classifyFull(ponderOnly, ctx(false, mods)).classification().failureKind()));

        JsonObject otherCreate = new JsonObject();
        otherCreate.addProperty("description", "Rendering overlay");
        otherCreate.addProperty("log_excerpt", "java.lang.ClassNotFoundException: com/simibubi/create/foundation/ponder/PonderWorldScene");
        assertEquals(CrashClassifier.FK_MOD_LOAD_ECOSYSTEM,
                CrashClassifier.classifyFull(otherCreate, ctx(false, mods)).classification().failureKind());
    }

    /**
     * Three loader texts no Java check ever caught. They read as they did before the kinds moved into rules
     * (unknown), not as kinds with no hints behind them.
     */
    @Test
    void textsNoOldCheckCaughtStayUnknown() {
        JsonObject dup = new JsonObject();
        dup.addProperty("failure_message", "Duplicate registry entry foo:bar");
        dup.addProperty("exception", "java.lang.IllegalStateException: Duplicate registry entry foo:bar");
        JsonObject major = new JsonObject();
        major.addProperty("failure_message", "Unsupported class file major version 65");
        major.addProperty("exception", "java.lang.IllegalArgumentException: Unsupported class file major version 65");
        JsonObject loose = new JsonObject();
        loose.addProperty("exception", "java.lang.UnsupportedClassVersionError: com/example/Foo has been compiled by a"
                + " more recent version of the Java Runtime (it was built for class file 65.0)");
        JsonObject mandatory = new JsonObject();
        mandatory.addProperty("failure_message", "Missing or unsupported mandatory dependencies: create >=6.0");
        for (JsonObject crash : List.of(dup, major, loose, mandatory)) {
            CrashClassifier.Classified c = CrashClassifier.classifyFull(crash, CrashClassifier.ClassifyContext.empty());
            assertEquals(CrashClassifier.FK_UNKNOWN, c.classification().failureKind(), crash.toString());
            assertEquals(null, c.ruleId(), crash.toString());
        }
    }

    @Test
    void theNbtRuleEmitsItsOwnKind() {
        CrashRuleRegistry registry = CrashRuleRegistry.load(null, true);
        String kind = registry.packs().stream().flatMap(p -> p.rules().stream())
                .filter(r -> r.id().equals("crash.world.nbt-corrupt"))
                .map(r -> r.emit().failureKind()).findFirst().orElseThrow();
        assertEquals("world_nbt_corrupt", kind);
    }

    @Test
    void onlyThreeRulesReadSignalsAndTheRestReadText() throws IOException {
        int signalRules = 0;
        try (Stream<Path> files = Files.walk(KIND_RULES)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".yaml")).toList()) {
                String yaml = Files.readString(p);
                if (yaml.contains("crash.signals")) {
                    signalRules++;
                    // A rule that reads a signal names only the code signals, never its own id.
                    for (String line : yaml.split("\\R")) {
                        if (line.contains("contains:") && line.contains("crash.")) {
                            String id = line.substring(line.indexOf("contains:") + 9).strip();
                            assertTrue(CODE_SIGNALS.contains(id), p + " reads signal " + id);
                        }
                    }
                }
            }
        }
        assertTrue(signalRules <= 3, "rules reading crash.signals: " + signalRules);
    }

    @Test
    void sensedSignalsHoldOnlyCodeSignals() {
        JsonObject c = crash("failure_message", "Mod othermod requires examplemod 2.0 or above");
        c.addProperty("exception", "net.neoforged.fml.ModLoadingException");
        CrashClassifier.Sensed sensed = CrashClassifier.sense(c, ctx(true, new JsonArray()));
        assertTrue(CODE_SIGNALS.containsAll(sensed.signals()), sensed.signals().toString());
        assertTrue(sensed.modLoad(), "ModLoadingException is a mod-load signal");
        assertFalse(sensed.scan().isEmpty());
    }

    @Test
    void textAloneDecidesTheKindWithNoSignals() {
        // Each row is a crash whose kind comes from its own text; the checks below prove no id was handed over.
        String[][] rows = {
                {"quote", "Caused by: ConfigLoadingException: Failed loading config file mod-server.toml of type SERVER "
                        + "for modid examplemod\nParsingException: bad toml", "mod_load_config"},
                {"quote", "java.lang.IllegalStateException: Non [a-z0-9/._-] character in path of location: ex:Bad Path"
                        + "\nResourceLocationException: Non [a-z0-9/._-] character in path of location: ex:Bad", "mod_load_asset"},
                {"quote", "A feature cycle was found while building the biome features", "mod_load_worldgen"},
                {"quote", "java.lang.UnsupportedOperationException: Someone accessed the state neighbor table directly, "
                        + "FerriteCore", "mod_load_compat"},
                {"quote", "java.nio.file.FileSystemException: world\session.lock: The process cannot access the file "
                        + "because it is being used by another process", "env_lock"},
        };
        for (String[] row : rows) {
            JsonObject c = crash(row[0], row[1]);
            CrashClassifier.Classification got = CrashClassifier.classify(c, ctx(false, new JsonArray()));
            assertEquals(row[2], got.failureKind(), row[1]);
            CrashClassifier.Sensed sensed = CrashClassifier.sense(c, ctx(false, new JsonArray()));
            assertEquals(List.of(), sensed.signals(), row[2]);
        }
    }

    @Test
    void scriptVersusDependencySplitLivesInTheRules() {
        JsonObject script = crash("exception", "net.neoforged.fml.ModLoadingException: KubeJS script failed");
        script.addProperty("failure_message", "KubeJS script error");
        assertEquals("mod_load_script",
                CrashClassifier.classify(script, ctx(false, new JsonArray())).failureKind());
        JsonObject dep = crash("exception", "net.neoforged.fml.ModLoadingException: Mod examplemod failed");
        // Was mod_load_dependency. LL4 G5: "failed" alone does not say a dependency is missing.
        assertEquals("mod_load_failed",
                CrashClassifier.classify(dep, ctx(false, new JsonArray())).failureKind());
    }
}
