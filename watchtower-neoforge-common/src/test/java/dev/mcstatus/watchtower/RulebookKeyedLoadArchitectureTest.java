package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R15 T13 (RC L406, ruling D25): every production caller loads the rulebook sources with the public keys, so the
 * official copy in {@code current/} is always checked against its signature. The no-key {@code RulebookSources.load}
 * overloads stay for tests only. This scans {@code src/main} in core, common, the mods and the CLI.
 */
class RulebookKeyedLoadArchitectureTest {

    private static final String CALL = "RulebookSources.load(";

    /**
     * Files allowed a no-key call, with how many. None: R15 T15 switched the last one, the crash registry's
     * pre-service fallback, to the keyed load (ruling D30).
     */
    private static final Map<String, Integer> ALLOWED = Map.of();

    private static final String CRASH_CALL = "CrashRuleRegistry.load(";

    /**
     * Files allowed the 3-argument {@code CrashRuleRegistry.load}, which has no keys and so drops an official copy
     * without a word (R15 T15, D30 addendum). One reviewed entry: {@code CrashKindRules.java:76} passes a null
     * serverDir, so no disk is read and there is no official copy to check.
     * <p>
     * The other three are 3-argument calls that still carry the keys: {@code FactsGather} and the first call in
     * {@code RulebookRuntime.crashRegistry} pass the running {@code RulebookService}, which holds them, and the second
     * call in {@code crashRegistry} passes {@code RulebookKeys.fromClasspath()} as the third argument. Custom crash
     * rule packs were removed in this build, so these calls lost their fourth argument and the counter cannot tell
     * them from the key-less form.
     */
    private static final Map<String, Integer> ALLOWED_CRASH_NO_KEY =
            Map.of("CrashKindRules.java", 1, "FactsGather.java", 1, "RulebookRuntime.java", 2);

    @Test
    void productionCallersPassTheKeys() throws Exception {
        Path root = repoRoot();
        List<Path> roots = new ArrayList<>(List.of(
                root.resolve("watchtower-core/src/main/java"),
                root.resolve("watchtower-neoforge-common/src/main/java"),
                root.resolve("watchtower-cli/src/main/java")));
        try (Stream<Path> mods = Files.list(root.resolve("mods"))) {
            mods.map(m -> m.resolve("src/main/java")).filter(Files::isDirectory).forEach(roots::add);
        }
        for (Path r : roots) {
            assertTrue(Files.isDirectory(r), "scan root missing: " + r);
        }
        Map<String, Integer> noKey = new TreeMap<>();
        List<String> where = new ArrayList<>();
        int keyed = 0;
        for (Path r : roots) {
            for (Path f : javaFiles(r)) {
                String src = Files.readString(f, StandardCharsets.UTF_8);
                int at = src.indexOf(CALL);
                while (at >= 0) {
                    int args = argumentCount(src, at + CALL.length());
                    if (args == 4) {
                        keyed++;
                    } else {
                        String name = f.getFileName().toString();
                        noKey.merge(name, 1, Integer::sum);
                        where.add(root.relativize(f).toString().replace('\\', '/') + ":" + lineOf(src, at)
                                + " (" + args + " arguments)");
                    }
                    at = src.indexOf(CALL, at + CALL.length());
                }
            }
        }
        Map<String, Integer> unexpected = new TreeMap<>(noKey);
        ALLOWED.forEach((file, count) -> unexpected.computeIfPresent(file, (k, v) -> v <= count ? null : v - count));
        assertEquals(Map.of(), unexpected, "no-key RulebookSources.load in src/main: " + where);
        assertTrue(keyed >= 4, "expected the keyed loads (boot, routes, reload migration, support pack, CLI), found "
                + keyed);
    }

    @Test
    void productionCrashRegistryLoadsPassTheKeys() throws Exception {
        Path root = repoRoot();
        List<Path> roots = new ArrayList<>(List.of(
                root.resolve("watchtower-core/src/main/java"),
                root.resolve("watchtower-neoforge-common/src/main/java"),
                root.resolve("watchtower-cli/src/main/java")));
        try (Stream<Path> mods = Files.list(root.resolve("mods"))) {
            mods.map(m -> m.resolve("src/main/java")).filter(Files::isDirectory).forEach(roots::add);
        }
        Map<String, Integer> noKey = new TreeMap<>();
        List<String> where = new ArrayList<>();
        for (Path r : roots) {
            assertTrue(Files.isDirectory(r), "scan root missing: " + r);
            for (Path f : javaFiles(r)) {
                String src = Files.readString(f, StandardCharsets.UTF_8);
                int at = src.indexOf(CRASH_CALL);
                while (at >= 0) {
                    int args = argumentCount(src, at + CRASH_CALL.length());
                    if (args == 3) {
                        noKey.merge(f.getFileName().toString(), 1, Integer::sum);
                        where.add(root.relativize(f).toString().replace('\\', '/') + ":" + lineOf(src, at));
                    }
                    at = src.indexOf(CRASH_CALL, at + CRASH_CALL.length());
                }
            }
        }
        Map<String, Integer> unexpected = new TreeMap<>(noKey);
        ALLOWED_CRASH_NO_KEY.forEach((file, count) ->
                unexpected.computeIfPresent(file, (k, v) -> v <= count ? null : v - count));
        assertEquals(Map.of(), unexpected, "3-argument CrashRuleRegistry.load in src/main: " + where);
    }

    private static List<Path> javaFiles(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
    }

    /** Top-level arguments of the call whose opening parenthesis ends just before {@code from}. */
    private static int argumentCount(String src, int from) {
        int depth = 0;
        int commas = 0;
        boolean any = false;
        for (int i = from; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) {
                    return any ? commas + 1 : 0;
                }
                depth--;
            } else if (c == ',' && depth == 0) {
                commas++;
            } else if (c == '"') {
                i = src.indexOf('"', i + 1);
            }
            if (!Character.isWhitespace(c)) {
                any = true;
            }
        }
        return -1;
    }

    private static int lineOf(String src, int at) {
        int line = 1;
        for (int i = 0; i < at; i++) {
            if (src.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.isRegularFile(p.resolve("settings.gradle"))
                && !Files.isRegularFile(p.resolve("settings.gradle.kts"))) {
            p = p.getParent();
        }
        assertTrue(p != null, "repo root not found");
        return p;
    }
}
