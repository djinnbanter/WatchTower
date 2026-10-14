package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ratchet for sprint 24a (ops store seam). Callers must reach ops-cache.json through an OpsStore,
 * not by naming the file path. This scans main sources for text that names the path.
 *
 * <p>Rule 1: none of {@link #FORBIDDEN_TEXT} appears (plain substring, any line).
 * <p>Rule 2: the whole word {@code opsCachePath} appears at most as often as the file's allowance
 * (0 unless the file is in {@link #WRAPPERS}).
 *
 * <p>Files in {@link #PENDING} have not moved yet and must still break a rule. When a task moves a
 * file, delete its line from {@link #PENDING}; leaving it there fails {@code pendingFilesStillNeedMoving}.
 */
class OpsStoreSeamArchitectureTest {

    private static final String CORE = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/";
    private static final String COMMON = "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/";
    private static final String MODS = "mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/";
    private static final String CLI = "watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/";

    /** Core, common and cli are fixed; every loader module under mods/ with a src/main/java is added at run time. */
    private static final List<String> FIXED_SOURCE_ROOTS = List.of(
            "watchtower-core/src/main/java",
            "watchtower-neoforge-common/src/main/java",
            "watchtower-cli/src/main/java");

    /** Test-only stores: main code outside {@link #TEST_STORE_HOMES} must not build or bind one. */
    private static final List<String> TEST_STORE_TEXT = List.of(
            "new InMemoryOpsStore(",
            "OpsStores.bind(");

    private static final Set<String> TEST_STORE_HOMES = Set.of(
            CORE + "ops/InMemoryOpsStore.java",
            CORE + "ops/OpsStores.java");

    /** Rule 1. Matched as plain substrings. */
    private static final List<String> FORBIDDEN_TEXT = List.of(
            "WatchtowerPaths.opsCachePath(",
            "WatchtowerFiles.opsCache(",
            "OPS_CACHE_FILENAME",
            "OpsCacheReader.load(",
            "new JsonOpsStore(");

    /** Rule 2. Whole word, counted per occurrence, comments included. */
    private static final Pattern FORBIDDEN_WORD = Pattern.compile("\\bopsCachePath\\b");

    /** Both rules off. */
    private static final Set<String> ALLOWED = Set.of(
            CLI + "DrCliMain.java",
            COMMON + "SupportComposeService.java",
            COMMON + "WatchtowerPaths.java",
            CORE + "WatchtowerFiles.java",
            CORE + "ops/JsonOpsStore.java",
            CORE + "ops/OpsCacheReader.java",
            CORE + "ops/OpsCacheWriter.java",
            CORE + "ops/OpsStores.java",
            CORE + "report/SupportBundleCatalog.java",
            CORE + "report/SupportBundlePackager.java",
            CORE + "report/SupportComposer.java",
            CORE + "report/SupportQualityGate.java");

    /** Rule 1 on; rule 2 allows at most this many occurrences of the word. */
    private static final Map<String, Integer> WRAPPERS = Map.of(
            CORE + "collect/ModrinthScanJob.java", 3,
            CORE + "condition/ConditionSuppress.java", 6,
            CORE + "ops/ActivityGapBackfill.java", 2,
            COMMON + "SparkAutoCaptureTrigger.java", 2);

    /** Not moved yet. Each must still break a rule. Delete a line when its file moves. */
    private static final Set<String> PENDING = Set.of();

    private static final String DASHBOARD = COMMON + "DashboardHttpServer.java";
    private static final Set<String> DASHBOARD_METHODS = Set.of(
            "handleSupportCatalog",
            "handleSupportQualityGate",
            "handleSupportCompose",
            "handleReportsRun");
    private static final String DASHBOARD_PATH_CALL = "WatchtowerPaths.opsCachePath(";
    private static final int DASHBOARD_PATH_CALLS = 4;
    private static final Pattern HANDLER_LINE = Pattern.compile("^    private void (handle\\w*)");

    // ---- tests -------------------------------------------------------------------------------

    @Test
    void movedFilesDoNotNameTheOpsCachePath() throws IOException {
        checkListsAreReal();
        List<String> violations = new ArrayList<>();
        for (Path file : scannedFiles()) {
            String rel = relative(file);
            if (PENDING.contains(rel) || ALLOWED.contains(rel)) {
                continue;
            }
            violations.addAll(violationsFor(rel, lines(file)));
        }
        assertTrue(violations.isEmpty(),
                "These files name the ops-cache path (move them to OpsStore, or add them to PENDING):\n"
                        + String.join("\n", violations));
    }

    @Test
    void mainCodeDoesNotBindOrBuildTestStores() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : scannedFiles()) {
            String rel = relative(file);
            if (TEST_STORE_HOMES.contains(rel)) {
                continue;
            }
            List<String> lines = lines(file);
            for (int i = 0; i < lines.size(); i++) {
                for (String text : TEST_STORE_TEXT) {
                    if (lines.get(i).contains(text)) {
                        violations.add(rel + ":" + (i + 1) + ": " + text);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "Main code must not build an in-memory store or bind a store (tests only):\n"
                        + String.join("\n", violations));
    }

    @Test
    void nothingIsPending() {
        assertTrue(PENDING.isEmpty(), "Every caller has moved to OpsStore; PENDING must stay empty: " + PENDING);
    }

    @Test
    void pendingFilesStillNeedMoving() throws IOException {
        checkListsAreReal();
        List<String> moved = new ArrayList<>();
        for (String rel : PENDING) {
            if (violationsFor(rel, lines(root().resolve(rel))).isEmpty()) {
                moved.add(rel + ":1: already clean, delete it from PENDING");
            }
        }
        assertTrue(moved.isEmpty(),
                "These files in PENDING no longer break a rule:\n" + String.join("\n", moved));
    }

    @Test
    void activityGapBackfillPathFormDelegates() throws IOException {
        String text = String.join("\n", lines(root().resolve(CORE + "ops/ActivityGapBackfill.java")))
                .replaceAll("\\s+", "");
        assertTrue(text.contains("OpsStores.at(opsCachePath,statePath)"),
                "ActivityGapBackfill path form must hand the path to OpsStores.at(opsCachePath, statePath)");
        assertTrue(text.contains("OpsCacheWriter.applyActivityBackfillChunk(ops,"),
                "ActivityGapBackfill must write the chunk through the store form applyActivityBackfillChunk(ops, ...)");
    }

    @Test
    void drCliUsesTheStoreForm() throws IOException {
        String text = String.join("\n", lines(root().resolve(CLI + "DrCliMain.java")))
                .replaceAll("\\s+", "");
        assertTrue(text.contains("OpsCacheWriter.reconcileFromFacts(OpsStores.at("),
                "DrCliMain must call OpsCacheWriter.reconcileFromFacts(OpsStores.at(...), ...)");
    }

    // ---- rules -------------------------------------------------------------------------------

    /** Every violation of the rules that apply to this file, as "path:line: text". */
    private static List<String> violationsFor(String rel, List<String> lines) {
        if (ALLOWED.contains(rel)) {
            return List.of();
        }
        if (rel.equals(DASHBOARD)) {
            return dashboardViolations(rel, lines);
        }
        List<String> out = new ArrayList<>();
        int allowance = WRAPPERS.getOrDefault(rel, 0);
        List<String> wordHits = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            for (String text : FORBIDDEN_TEXT) {
                if (line.contains(text)) {
                    out.add(rel + ":" + (i + 1) + ": " + text);
                }
            }
            Matcher m = FORBIDDEN_WORD.matcher(line);
            while (m.find()) {
                wordHits.add(rel + ":" + (i + 1) + ": opsCachePath");
            }
        }
        if (wordHits.size() > allowance) {
            out.addAll(wordHits);
            if (allowance > 0) {
                out.add(rel + ":1: " + wordHits.size() + " uses of opsCachePath, limit " + allowance);
            }
        }
        return out;
    }

    /**
     * DashboardHttpServer keeps the path in exactly four Support/Reports handlers. The other three
     * rule-1 strings stay forbidden everywhere in it.
     */
    private static List<String> dashboardViolations(String rel, List<String> lines) {
        List<String> out = new ArrayList<>();
        int calls = 0;
        String method = null;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            Matcher handler = HANDLER_LINE.matcher(line);
            if (handler.find()) {
                method = handler.group(1);
            }
            String where = rel + ":" + (i + 1) + ": ";
            for (String text : List.of("WatchtowerFiles.opsCache(", "OPS_CACHE_FILENAME", "new JsonOpsStore(",
                    "OpsCacheReader.load(")) {
                if (line.contains(text)) {
                    out.add(where + text);
                }
            }
            int fromIndex = 0;
            boolean callOnLine = false;
            while ((fromIndex = line.indexOf(DASHBOARD_PATH_CALL, fromIndex)) >= 0) {
                calls++;
                callOnLine = true;
                fromIndex += DASHBOARD_PATH_CALL.length();
                if (method == null || !DASHBOARD_METHODS.contains(method)) {
                    out.add(where + DASHBOARD_PATH_CALL + " in " + (method == null ? "no handler" : method)
                            + ", allowed only in " + String.join(", ", new java.util.TreeSet<>(DASHBOARD_METHODS)));
                }
            }
            if (!callOnLine && FORBIDDEN_WORD.matcher(line).find()) {
                out.add(where + "opsCachePath outside the four allowed calls");
            }
        }
        if (calls != DASHBOARD_PATH_CALLS) {
            out.add(rel + ":1: " + calls + " calls to " + DASHBOARD_PATH_CALL
                    + ", must be exactly " + DASHBOARD_PATH_CALLS);
        }
        return out;
    }

    // ---- plumbing ----------------------------------------------------------------------------

    /** Fails with a clear message when a listed path is missing, so a typo cannot weaken the guard. */
    private static void checkListsAreReal() {
        List<String> missing = new ArrayList<>();
        for (String rel : ALLOWED) {
            if (!Files.isRegularFile(root().resolve(rel))) missing.add("ALLOWED: " + rel);
        }
        for (String rel : WRAPPERS.keySet()) {
            if (!Files.isRegularFile(root().resolve(rel))) missing.add("WRAPPERS: " + rel);
        }
        for (String rel : PENDING) {
            if (!Files.isRegularFile(root().resolve(rel))) missing.add("PENDING: " + rel);
        }
        assertTrue(missing.isEmpty(), "Listed files do not exist (typo in the guard?):\n" + String.join("\n", missing));
    }

    private static List<Path> scannedFiles() throws IOException {
        List<Path> files = new ArrayList<>();
        for (String sourceRoot : sourceRoots()) {
            Path dir = root().resolve(sourceRoot);
            assertTrue(Files.isDirectory(dir), "source root present: " + sourceRoot);
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.filter(p -> p.toString().endsWith(".java")).sorted().forEach(files::add);
            }
        }
        return files;
    }

    private static List<String> sourceRoots() throws IOException {
        List<String> roots = new ArrayList<>(FIXED_SOURCE_ROOTS);
        Path mods = root().resolve("mods");
        assertTrue(Files.isDirectory(mods), "mods directory present");
        List<String> loaders = new ArrayList<>();
        try (Stream<Path> children = Files.list(mods)) {
            children.filter(p -> Files.isDirectory(p.resolve("src/main/java")))
                    .forEach(p -> loaders.add("mods/" + p.getFileName() + "/src/main/java"));
        }
        loaders.sort(null);
        assertTrue(loaders.contains("mods/neoforge-1.21/src/main/java"), "the neoforge-1.21 loader is scanned");
        roots.addAll(loaders);
        return roots;
    }

    private static List<String> lines(Path file) throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8);
    }

    private static String relative(Path file) {
        return root().relativize(file).toString().replace('\\', '/');
    }

    /** Repo root: {@code ..} from a module directory, {@code .} when Gradle runs from the root. */
    private static Path root() {
        for (String candidate : new String[] {"..", "."}) {
            Path p = Path.of(candidate).toAbsolutePath().normalize();
            if (Files.isDirectory(p.resolve("watchtower-core/src/main/java"))) {
                return p;
            }
        }
        throw new AssertionError("repo root not found from " + Path.of("").toAbsolutePath());
    }
}
