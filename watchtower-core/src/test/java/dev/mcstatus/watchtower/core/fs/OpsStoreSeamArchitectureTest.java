package dev.mcstatus.watchtower.core.fs;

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
            // Recovery CLI: stages the ops cache out of the database copy and installs a file store in the handle.
            CLI + "DatabaseRecords.java",
            COMMON + "WatchtowerPaths.java",
            CORE + "WatchtowerFiles.java",
            CORE + "ops/JsonOpsStore.java",
            CORE + "ops/OpsCacheReader.java",
            CORE + "ops/OpsCacheWriter.java",
            // The writers moved out of OpsCacheWriter keep its path-form wrappers (R65 task 18).
            CORE + "ops/write/ScanWriters.java",
            CORE + "ops/write/ModWriters.java",
            CORE + "ops/write/IssueWriters.java",
            CORE + "ops/write/DiskWriters.java",
            CORE + "ops/write/BackupWriters.java",
            CORE + "ops/write/ReviewWriters.java",
            CORE + "ops/write/LagWriters.java",
            CORE + "ops/write/ReconcileWriters.java",
            CORE + "ops/write/OpsCacheSave.java",
            CORE + "ops/OpsStores.java",
            CORE + "storage/StorageImport.java",
            CORE + "storage/StorageExport.java",
            CORE + "storage/StorageSources.java");

    /** Rule 1 on; rule 2 allows at most this many occurrences of the word. */
    private static final Map<String, Integer> WRAPPERS = Map.of(
            CORE + "collect/mods/ModrinthScanJob.java", 3,
            CORE + "condition/ConditionSuppress.java", 6,
            CORE + "ops/ActivityGapBackfill.java", 2,
            COMMON + "SparkAutoCaptureTrigger.java", 2);

    /** Not moved yet. Each must still break a rule. Delete a line when its file moves. */
    private static final Set<String> PENDING = Set.of();

    private static final String DASHBOARD = COMMON + "DashboardHttpServer.java";
    private static final Set<String> DASHBOARD_METHODS = Set.of();
    private static final String DASHBOARD_PATH_CALL = "WatchtowerPaths.opsCachePath(";
    private static final int DASHBOARD_PATH_CALLS = 0;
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
        assertTrue(text.contains("StorageHandles.opsStore(opsCachePath,statePath)"),
                "ActivityGapBackfill path form must hand the path to StorageHandles.opsStore(opsCachePath, statePath)");
        assertTrue(text.contains("OpsCacheWriter.applyActivityBackfillChunk(ops,"),
                "ActivityGapBackfill must write the chunk through the store form applyActivityBackfillChunk(ops, ...)");
    }

    @Test
    void drCliUsesTheStoreForm() throws IOException {
        String text = String.join("\n", lines(root().resolve(CLI + "DrCliMain.java")))
                .replaceAll("\\s+", "");
        assertTrue(text.contains("OpsCacheWriter.reconcileFromFacts(StorageHandles.opsStore("),
                "DrCliMain must call OpsCacheWriter.reconcileFromFacts(StorageHandles.opsStore(...), ...)");
    }

    /**
     * The ops/write files are in ALLOWED because their deprecated path overloads name the path. Pin how often each
     * does, as {forbidden text, opsCachePath word}, so a new direct read in any of them fails (R65 task 18).
     */
    private static final Map<String, int[]> WRITE_FILE_COUNTS = Map.ofEntries(
            Map.entry("BackupWriters", new int[] {3, 6}),
            Map.entry("CacheBlocks", new int[] {0, 0}),
            Map.entry("CrashAckStamp", new int[] {0, 0}),
            Map.entry("CrashAckSync", new int[] {0, 0}),
            Map.entry("DigestWriters", new int[] {0, 0}),
            Map.entry("DiskWriters", new int[] {6, 12}),
            Map.entry("IssueWriters", new int[] {2, 4}),
            Map.entry("KnownIssueWriters", new int[] {0, 0}),
            Map.entry("LagWriters", new int[] {3, 6}),
            Map.entry("ModErrorRestart", new int[] {0, 0}),
            Map.entry("ModWriters", new int[] {6, 12}),
            Map.entry("OpsCacheSave", new int[] {1, 3}),
            Map.entry("ReconcileWriters", new int[] {1, 2}),
            Map.entry("ReviewWriters", new int[] {3, 8}),
            Map.entry("RulePassWriters", new int[] {0, 0}),
            Map.entry("ScanWriters", new int[] {4, 8}),
            Map.entry("SilentFailMerge", new int[] {0, 0}),
            Map.entry("StoredWords", new int[] {0, 0}));

    @Test
    void writeFilesKeepTheirExactPathCounts() throws IOException {
        List<String> bad = new ArrayList<>();
        try (Stream<Path> walk = Files.list(root().resolve(CORE + "ops/write"))) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String name = file.getFileName().toString().replace(".java", "");
                int[] want = WRITE_FILE_COUNTS.get(name);
                if (want == null) {
                    bad.add(name + ": not listed in WRITE_FILE_COUNTS");
                    continue;
                }
                int text = 0;
                int word = 0;
                for (String line : lines(file)) {
                    for (String t : FORBIDDEN_TEXT) {
                        int from = 0;
                        while ((from = line.indexOf(t, from)) >= 0) {
                            text++;
                            from += t.length();
                        }
                    }
                    Matcher m = FORBIDDEN_WORD.matcher(line);
                    while (m.find()) {
                        word++;
                    }
                }
                if (text != want[0] || word != want[1]) {
                    bad.add(name + ": forbidden text " + text + " (pinned " + want[0] + "), opsCachePath "
                            + word + " (pinned " + want[1] + ")");
                }
            }
        }
        assertTrue(bad.isEmpty(), "ops/write files changed how often they name the ops-cache path:\n"
                + String.join("\n", bad));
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
                out.add(where + "opsCachePath is not allowed here");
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
        return ArchSources.repoRoot();
    }
}
