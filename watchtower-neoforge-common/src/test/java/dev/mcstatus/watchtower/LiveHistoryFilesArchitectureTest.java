package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ratchet for sprint 24c. Chart history is two files (live-history.json and its tail). A reader
 * that builds the path itself sees only one of them, so only the files below may name either file
 * or resolve its path. Everyone else goes through {@code LiveHistoryFiles}.
 */
class LiveHistoryFilesArchitectureTest {

    private static final String CORE = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/";
    private static final String COMMON = "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/";
    private static final String MOD = "mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/";

    private static final List<String> FIXED_SOURCE_ROOTS = List.of(
            "watchtower-core/src/main/java",
            "watchtower-neoforge-common/src/main/java",
            "watchtower-cli/src/main/java");

    private static final List<String> FORBIDDEN_TEXT = List.of(
            "live-history.json",
            "live-history-tail.jsonl",
            "LIVE_HISTORY_FILENAME",
            "LIVE_HISTORY_TAIL_FILENAME",
            "liveHistory(",
            "liveHistoryTail(",
            "liveHistoryPath(");

    /** Every file under this directory may use them. */
    private static final String ALLOWED_PREFIX = CORE + "live/";

    private static final Set<String> ALLOWED_FILES = Set.of(
            CORE + "WatchtowerFiles.java",
            COMMON + "WatchtowerPaths.java",
            COMMON + "LiveMetricsService.java",
            CORE + "report/SupportComposer.java",
            CORE + "report/SupportBundleCatalog.java",
            COMMON + "DashboardHttpServer.java",
            MOD + "WatchtowerConfig.java");

    @Test
    void onlyTheHistoryFilesHelperAndItsOwnersNameTheFiles() throws IOException {
        assertTrue(Files.isDirectory(root().resolve(ALLOWED_PREFIX)), "allowed directory missing: " + ALLOWED_PREFIX);
        List<String> missing = new ArrayList<>();
        for (String rel : ALLOWED_FILES) {
            if (!Files.isRegularFile(root().resolve(rel))) missing.add(rel);
        }
        assertTrue(missing.isEmpty(), "Allowed files do not exist (typo in the guard?):\n" + String.join("\n", missing));

        List<Path> files = scannedFiles();
        assertFalse(files.isEmpty(), "no source files were scanned");
        List<String> violations = new ArrayList<>();
        for (Path file : files) {
            String rel = relative(file);
            if (rel.startsWith(ALLOWED_PREFIX) || ALLOWED_FILES.contains(rel)) {
                continue;
            }
            violations.addAll(violationsFor(rel, Files.readAllLines(file, StandardCharsets.UTF_8)));
        }
        assertTrue(violations.isEmpty(),
                "These files name the live history files directly (read them through LiveHistoryFiles):\n"
                        + String.join("\n", violations));
    }

    private static List<String> violationsFor(String rel, List<String> lines) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            for (String text : FORBIDDEN_TEXT) {
                if (lines.get(i).contains(text)) {
                    out.add(rel + ":" + (i + 1) + ": " + text);
                }
            }
        }
        return out;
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
