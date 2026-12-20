package dev.mcstatus.watchtower.core.fs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ratchet for sprint 24d (record store seams). State callers must reach the state document through
 * {@link dev.mcstatus.watchtower.core.report.StateStores}, not by naming {@code StateFile} APIs.
 * This scans main sources for those names. Later tasks extend the same guard for audit, incidents,
 * reports and snapshots.
 *
 * <p>Rule 1: none of {@link #FORBIDDEN_TEXT} appears outside {@link #ALLOWED}.
 * <p>Rule 2: main code outside {@link #TEST_STORE_HOMES} must not construct an in-memory state store
 * or call {@code StateStores.bind}.
 *
 * <p>Files in {@link #PENDING} have not moved yet and must still break rule 1. When a task moves a
 * file, delete its line from {@link #PENDING}.
 */
class RecordStoresArchitectureTest {

    private static final String CORE = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/";
    private static final String COMMON = "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/";

    /** Core, common and cli are fixed; every loader module under mods/ with a src/main/java is added at run time. */
    private static final List<String> FIXED_SOURCE_ROOTS = List.of(
            "watchtower-core/src/main/java",
            "watchtower-neoforge-common/src/main/java",
            "watchtower-cli/src/main/java");

    /** Test-only stores: main code outside {@link #TEST_STORE_HOMES} must not build or bind one. */
    private static final List<String> TEST_STORE_TEXT = List.of(
            "new InMemoryStateStore(",
            "StateStores.bind(",
            "new InMemoryAuditStore(",
            "AuditStores.bind(",
            "new InMemoryIncidentStore(",
            "IncidentStores.bind(",
            "new InMemoryReportStore(",
            "ReportStores.bind(",
            "new InMemorySnapshotStore(",
            "SnapshotStores.bind(");

    private static final Set<String> TEST_STORE_HOMES = Set.of(
            CORE + "report/InMemoryStateStore.java",
            CORE + "report/StateStores.java",
            CORE + "audit/InMemoryAuditStore.java",
            CORE + "audit/AuditStores.java",
            CORE + "incident/InMemoryIncidentStore.java",
            CORE + "incident/IncidentStores.java",
            CORE + "report/InMemoryReportStore.java",
            CORE + "report/ReportStores.java",
            CORE + "collect/InMemorySnapshotStore.java",
            CORE + "collect/SnapshotStores.java");

    /**
     * Texts one file may use under both rules; every other forbidden text still counts there.
     * WatchtowerStorage binds the five SQLite record stores at boot.
     */
    private static final java.util.Map<String, Set<String>> TEXT_ALLOWANCES = java.util.Map.of(
            COMMON + "WatchtowerStorage.java", Set.of(
                    "StateStores.bind(",
                    "AuditStores.bind(",
                    "IncidentStores.bind(",
                    "ReportStores.bind(",
                    "SnapshotStores.bind("),
            // Recovery CLI: binds file stores over the staged copy of the database for the length of one dr run.
            "watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/DatabaseRecords.java", Set.of(
                    "StateStores.bind(",
                    "IncidentStores.bind(",
                    "ReportStores.bind(",
                    "SnapshotStores.bind("));

    /** Rule 1. Matched as plain substrings. */
    private static final List<String> FORBIDDEN_TEXT = List.of(
            "StateFile.load(",
            "StateFile.write(",
            "StateFile.writeUnlocked(",
            "new InMemoryStateStore(",
            "StateStores.bind(",
            "AuditLog.append(",
            "AuditLog.read(",
            "new InMemoryAuditStore(",
            "AuditStores.bind(",
            "IncidentWriter.write(",
            "IncidentReader.listSummaries(",
            "IncidentReader.loadById(",
            "IncidentReader.load(",
            "new InMemoryIncidentStore(",
            "IncidentStores.bind(",
            "ReportArtifactFinder.listFactsFiles(",
            "findLatestFacts(",
            "findLatestBrief(",
            "WatchtowerFiles.FACTS_PREFIX",
            "WatchtowerFiles.BRIEF_PREFIX",
            "new InMemoryReportStore(",
            "ReportStores.bind(",
            "WatchtowerFiles.snapshot(",
            "WatchtowerFiles.platform(",
            "WatchtowerPaths.snapshotPath(",
            "WatchtowerPaths.platformPath(",
            "new InMemorySnapshotStore(",
            "SnapshotStores.bind(",
            "ReportRetentionPolicy.prune(");

    /** Rule 1 off for these paths only. */
    private static final Set<String> ALLOWED = Set.of(
            CORE + "report/state/StateFile.java",
            CORE + "report/JsonStateStore.java",
            CORE + "report/InMemoryStateStore.java",
            CORE + "report/StateStores.java",
            CORE + "audit/AuditLog.java",
            CORE + "audit/JsonAuditStore.java",
            CORE + "audit/InMemoryAuditStore.java",
            CORE + "audit/AuditStores.java",
            CORE + "incident/IncidentWriter.java",
            CORE + "incident/IncidentReader.java",
            CORE + "incident/JsonIncidentStore.java",
            CORE + "incident/InMemoryIncidentStore.java",
            CORE + "incident/IncidentStores.java",
            CORE + "collect/ReportArtifactFinder.java",
            CORE + "report/ReportRetentionPolicy.java",
            CORE + "report/JsonReportStore.java",
            CORE + "report/ReportNames.java",
            CORE + "report/InMemoryReportStore.java",
            CORE + "report/ReportStores.java",
            CORE + "collect/JsonSnapshotStore.java",
            CORE + "collect/InMemorySnapshotStore.java",
            CORE + "collect/SnapshotStores.java",
            CORE + "WatchtowerFiles.java",
            COMMON + "WatchtowerPaths.java",
            // Recovery CLI: binds file stores over the staged copy of watchtower.db so the report code reads it unchanged.
            "watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/DatabaseRecords.java",
            "watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/DrReportConfig.java",
            "watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/HeadlessReportConfig.java",
            CORE + "storage/StorageImport.java",
            CORE + "storage/StorageExport.java",
            CORE + "storage/StorageSources.java");

    /** Not moved yet. Each must still break rule 1. Delete a line when its file moves. */
    private static final Set<String> PENDING = Set.of();

    private static final String DASHBOARD = COMMON + "DashboardHttpServer.java";
    private static final Set<String> DASHBOARD_METHODS = Set.of();
    private static final String DASHBOARD_SNAPSHOT_PATH_CALL = "WatchtowerPaths.snapshotPath(";
    private static final int DASHBOARD_SNAPSHOT_PATH_CALLS = 0;
    private static final Pattern HANDLER_LINE = Pattern.compile("^    private void (handle\\w*)");

    // ---- tests -------------------------------------------------------------------------------

    @Test
    void movedFilesDoNotCallStateFileDirectly() throws IOException {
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
                "These files call StateFile or bind an in-memory state store (move them to StateStores, or add them to PENDING):\n"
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
            List<String> fileLines = lines(file);
            Set<String> allowed = TEXT_ALLOWANCES.getOrDefault(rel, Set.of());
            for (int i = 0; i < fileLines.size(); i++) {
                for (String text : TEST_STORE_TEXT) {
                    if (fileLines.get(i).contains(text) && !allowed.contains(text)) {
                        violations.add(rel + ":" + (i + 1) + ": " + text);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "Main code must not build an in-memory state store or bind a store (tests only):\n"
                        + String.join("\n", violations));
    }

    // ---- rules -------------------------------------------------------------------------------

    /** Every violation of rule 1 for this file, as "path:line: text". */
    private static List<String> violationsFor(String rel, List<String> fileLines) {
        if (rel.equals(DASHBOARD)) {
            return dashboardViolations(rel, fileLines);
        }
        List<String> out = new ArrayList<>();
        Set<String> allowed = TEXT_ALLOWANCES.getOrDefault(rel, Set.of());
        for (int i = 0; i < fileLines.size(); i++) {
            String line = fileLines.get(i);
            for (String text : FORBIDDEN_TEXT) {
                if (line.contains(text) && !allowed.contains(text)) {
                    out.add(rel + ":" + (i + 1) + ": " + text);
                }
            }
        }
        return out;
    }

    /**
     * DashboardHttpServer keeps {@code WatchtowerPaths.snapshotPath(} in exactly the Support/Reports handlers
     * that pass a path into support catalog. Other snapshot needles stay forbidden everywhere in it.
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
            for (String text : FORBIDDEN_TEXT) {
                if (text.equals(DASHBOARD_SNAPSHOT_PATH_CALL)) {
                    continue;
                }
                if (line.contains(text)) {
                    out.add(where + text);
                }
            }
            int fromIndex = 0;
            while ((fromIndex = line.indexOf(DASHBOARD_SNAPSHOT_PATH_CALL, fromIndex)) >= 0) {
                calls++;
                fromIndex += DASHBOARD_SNAPSHOT_PATH_CALL.length();
                if (method == null || !DASHBOARD_METHODS.contains(method)) {
                    out.add(where + DASHBOARD_SNAPSHOT_PATH_CALL + " in "
                            + (method == null ? "no handler" : method)
                            + ", allowed only in " + String.join(", ", new java.util.TreeSet<>(DASHBOARD_METHODS)));
                }
            }
        }
        if (calls != DASHBOARD_SNAPSHOT_PATH_CALLS) {
            out.add(rel + ":1: " + calls + " calls to " + DASHBOARD_SNAPSHOT_PATH_CALL
                    + ", must be exactly " + DASHBOARD_SNAPSHOT_PATH_CALLS);
        }
        return out;
    }

    // ---- plumbing ----------------------------------------------------------------------------

    /** Fails with a clear message when a listed path is missing, so a typo cannot weaken the guard. */
    private static void checkListsAreReal() {
        List<String> missing = new ArrayList<>();
        for (String rel : ALLOWED) {
            if (!Files.isRegularFile(root().resolve(rel))) {
                missing.add("ALLOWED: " + rel);
            }
        }
        for (String rel : PENDING) {
            if (!Files.isRegularFile(root().resolve(rel))) {
                missing.add("PENDING: " + rel);
            }
        }
        for (String rel : TEXT_ALLOWANCES.keySet()) {
            if (!Files.isRegularFile(root().resolve(rel))) {
                missing.add("TEXT_ALLOWANCES: " + rel);
            }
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
