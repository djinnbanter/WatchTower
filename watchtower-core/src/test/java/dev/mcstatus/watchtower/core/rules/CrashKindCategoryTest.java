package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The category each kind rule hands a crash row. It must be the category the kind had before the kinds moved into
 * rules, and the same one the Java check for that rule gives. The DR twin pins the same table.
 */
class CrashKindCategoryTest {

    /** The category of each kind at HEAD 1b80092, read from the old CrashClassifier branches. */
    static final Map<String, String> HEAD_CATEGORY = new LinkedHashMap<>();

    static {
        HEAD_CATEGORY.put("crash.world.nbt-corrupt", "host_resource");
        HEAD_CATEGORY.put("crash.watchdog.pregen", "host_resource");
        HEAD_CATEGORY.put("crash.watchdog.fired", "host_resource");
        HEAD_CATEGORY.put("crash.host.resource", "host_resource");
        HEAD_CATEGORY.put("crash.mod.load-mixin", "mod");
        HEAD_CATEGORY.put("crash.mod.load-mixin-conflict", "mod");
        HEAD_CATEGORY.put("crash.mod.load-config", "mod");
        HEAD_CATEGORY.put("crash.mod.load-asset", "mod");
        HEAD_CATEGORY.put("crash.mod.load-duplicate", "mod");
        HEAD_CATEGORY.put("crash.mod.load-provider-mismatch", "mod");
        HEAD_CATEGORY.put("crash.mod.load-worldgen", "mod");
        HEAD_CATEGORY.put("crash.mod.load-compat", "mod");
        HEAD_CATEGORY.put("crash.mod.load-ecosystem", "mod");
        HEAD_CATEGORY.put("crash.mod.load-kubejs-datapack", "mod");
        HEAD_CATEGORY.put("crash.platform.mismatch", "loader");
        HEAD_CATEGORY.put("crash.env.lock", "host_resource");
        HEAD_CATEGORY.put("crash.mod.load-dependency", "mod");
        HEAD_CATEGORY.put("crash.mod.load-script", "mod");
        HEAD_CATEGORY.put("crash.mod.runtime", "mod");
        HEAD_CATEGORY.put("crash.loader.failed", "loader");
    }

    @Test
    void everyKindRuleKeepsItsHeadCategory() {
        for (Map.Entry<String, String> e : HEAD_CATEGORY.entrySet()) {
            assertTrue(CrashKindRules.isKindRule(e.getKey()), e.getKey() + " is a kind rule");
            assertEquals(e.getValue(), CrashKindRules.categoryOf(e.getKey()), e.getKey());
        }
    }

    @Test
    void dynamicNativeLibraryResolvesToHostResource() {
        CrashRuleRegistry registry = CrashRuleRegistry.load(null, true);
        CrashRuleModels.CrashRule nativeLib = registry.packs().stream()
                .flatMap(p -> p.rules().stream())
                .filter(r -> "crash.host.native-library".equals(r.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("crash.host.native-library missing from registry"));
        assertTrue(CrashKindRules.isKindRule(nativeLib));
        assertEquals("host_resource", CrashKindRules.categoryOf(nativeLib));
    }

    @Test
    void theTableAgreesWithEveryJavaCheckItStandsInFor() throws Exception {
        Set<String> seen = new LinkedHashSet<>();
        for (JsonObject entry : crashes()) {
            JsonArray mods = entry.getAsJsonArray("mods");
            boolean boot = entry.get("boot_failed").getAsBoolean();
            CrashClassifier.ClassifyContext ctx = new CrashClassifier.ClassifyContext(
                    mods, MixinConfigIndex.fromMods(mods), boot, null);
            CrashClassifier.Sensed sensed = CrashClassifier.sense(entry.getAsJsonObject("row").deepCopy(), ctx);
            for (Map.Entry<String, CrashClassifier.Classification> c : sensed.candidates().entrySet()) {
                if (!CrashKindRules.isKindRule(c.getKey())) {
                    continue;
                }
                seen.add(c.getKey());
                assertEquals(c.getValue().category(), CrashKindRules.categoryOf(c.getKey()),
                        c.getKey() + " table category vs the Java check");
            }
        }
        // The crashes below reach every check that has one, so a table entry cannot drift unseen.
        assertTrue(seen.containsAll(Set.of("crash.platform.mismatch", "crash.env.lock", "crash.host.resource",
                "crash.watchdog.fired", "crash.mod.runtime", "crash.loader.failed")), "checks reached: " + seen);
    }

    /** The narrator recording's rows, plus two crashes in the exact wording of the platform and lock checks. */
    private static java.util.List<JsonObject> crashes() throws Exception {
        java.util.List<JsonObject> out = new java.util.ArrayList<>();
        JsonObject rec = JsonParser.parseString(Files.readString(root().resolve(
                "samples/rulebook-conformance/narrator-expected.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        for (Map.Entry<String, JsonElement> e : rec.entrySet()) {
            out.add(e.getValue().getAsJsonObject());
        }
        out.add(entry("{\"file\":\"a.txt\",\"exception\":\"java.lang.UnsupportedClassVersionError: com/example/Foo has been"
                + " compiled by a more recent version of the Java Runtime (class file version 65.0), this version of"
                + " the Java Runtime only recognizes class file versions up to 61.0\"}"));
        out.add(entry("{\"file\":\"b.txt\",\"exception\":\"java.nio.file.FileSystemException: C:\\\\srv\\\\world\\\\session.lock:"
                + " The process cannot access the file because it is being used by another process\"}"));
        return out;
    }

    private static JsonObject entry(String row) {
        JsonObject e = new JsonObject();
        e.add("row", JsonParser.parseString(row));
        e.add("mods", new JsonArray());
        e.addProperty("boot_failed", false);
        return e;
    }

    private static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 5 && dir != null; i++, dir = dir.getParent()) {
            if (Files.exists(dir.resolve("samples/rulebook-conformance"))) {
                return dir;
            }
        }
        throw new IllegalStateException("repo root not found");
    }
}
