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

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ratchet for sprint 24b (metrics store seam). Callers must reach live history and performance
 * rollups through a MetricsStore, not by parsing the rollup file or building the engine classes.
 * This scans main sources for text that does either.
 *
 * <p>Files under the core {@code live/} package are {@link #ALLOWED_PREFIX allowed}. Files in
 * {@link #PENDING} have not moved yet and must still contain forbidden text. When a task moves a
 * file, delete its line from {@link #PENDING}; leaving it there fails {@code pendingFilesStillNeedMoving}.
 */
class MetricsStoreSeamArchitectureTest {

    private static final String CORE = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/";
    private static final String COMMON = "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/";

    private static final List<String> FIXED_SOURCE_ROOTS = List.of(
            "watchtower-core/src/main/java",
            "watchtower-neoforge-common/src/main/java",
            "watchtower-cli/src/main/java");

    /** Plain substrings, any line. */
    private static final List<String> FORBIDDEN_TEXT = List.of(
            "loadRowsFromFile(",
            "summarizeFromFile(",
            "new FileRollupSource(",
            "new LiveHistoryStore(",
            "new PerformanceRollupWriter(",
            ".rollupWriter()",
            "LiveMetricsService.get().store()");

    /** Plain substrings only {@link #OWNER} may use (outside the core live/ package). */
    private static final List<String> OWNER_ONLY_TEXT = List.of(
            "new JsonMetricsStore(",
            "MetricsStores.bind(",
            "MetricsStores.unbind(");

    /** The one owner of the running store. */
    private static final String OWNER = COMMON + "LiveMetricsService.java";

    /** Every file under this directory may use the engine directly. */
    private static final String ALLOWED_PREFIX = CORE + "live/";

    /** Not moved yet. Each must still contain forbidden text. Delete a line when its file moves. */
    private static final Set<String> PENDING = Set.of();

    private static final String LIVE_SERVICE = COMMON + "LiveMetricsService.java";
    private static final String TICK_START = "public void recordTick(ServerContext server)";
    private static final String TICK_END = "private void requestRollupFlush()";
    private static final List<String> TICK_FORBIDDEN = List.of(
            "flushRollups(",
            "appendSystemBasics(",
            "recordSystemBasics(",
            "flushLive(",
            "writeLiveSnapshot(",
            "rollupsForHours(",
            "rollupSummary(",
            "rollupWriter.flushToDisk()",
            "loadRowsFromFile",
            "OpsCacheWriter.",
            "MetricsStores.rollupsAt(");

    // ---- tests -------------------------------------------------------------------------------

    @Test
    void movedFilesDoNotParseRollupsOrReachIntoTheService() throws IOException {
        checkListsAreReal();
        List<String> violations = new ArrayList<>();
        for (Path file : scannedFiles()) {
            String rel = relative(file);
            if (PENDING.contains(rel) || rel.startsWith(ALLOWED_PREFIX)) {
                continue;
            }
            violations.addAll(violationsFor(rel, lines(file)));
        }
        assertTrue(violations.isEmpty(),
                "These files parse rollups or reach into the metrics service (move them to MetricsStore, or add them to PENDING):\n"
                        + String.join("\n", violations));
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
                "These files in PENDING no longer contain forbidden text:\n" + String.join("\n", moved));
    }

    @Test
    void nothingIsPending() {
        assertTrue(PENDING.isEmpty(), "Every file has moved to MetricsStore; PENDING stays empty: " + PENDING);
    }

    @Test
    void tickPathDoesNotFlushOrReadRollups() throws IOException {
        List<String> lines = lines(root().resolve(LIVE_SERVICE));
        int start = -1;
        int end = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (start < 0 && lines.get(i).contains(TICK_START)) {
                start = i;
            } else if (start >= 0 && lines.get(i).contains(TICK_END)) {
                end = i;
                break;
            }
        }
        assertTrue(start >= 0, "LiveMetricsService must still declare: " + TICK_START);
        assertTrue(end > start, "LiveMetricsService must still declare, after recordTick: " + TICK_END);
        List<String> violations = new ArrayList<>();
        for (int i = start; i < end; i++) {
            for (String text : TICK_FORBIDDEN) {
                if (lines.get(i).contains(text)) {
                    violations.add(LIVE_SERVICE + ":" + (i + 1) + ": " + text);
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "The tick path must not flush or read rollups:\n" + String.join("\n", violations));
    }

    @Test
    void serviceBindsAndUnbindsItsStore() throws IOException {
        String text = String.join("\n", lines(root().resolve(LIVE_SERVICE)));
        String bind = methodBody(text, "public void bindServer(");
        int loadConfig = bind.indexOf("loadRollupConfig(server)");
        assertTrue(loadConfig >= 0, "bindServer must still call loadRollupConfig(server)");
        assertTrue(bind.indexOf("MetricsStores.bind(", loadConfig) > loadConfig,
                "bindServer must call MetricsStores.bind( after loadRollupConfig(server)");
        String unbind = methodBody(text, "public void unbindServer()");
        int flushLive = unbind.indexOf("flushLive()");
        assertTrue(flushLive >= 0, "unbindServer must still call flushLive()");
        assertTrue(unbind.indexOf("MetricsStores.unbind(", flushLive) > flushLive,
                "unbindServer must call MetricsStores.unbind( after flushLive()");
    }

    private static String methodBody(String text, String signature) {
        int start = text.indexOf(signature);
        assertTrue(start >= 0, "LiveMetricsService must declare: " + signature);
        int next = text.indexOf("\n    public ", start + signature.length());
        int nextPrivate = text.indexOf("\n    private ", start + signature.length());
        int end = text.length();
        if (next >= 0) end = Math.min(end, next);
        if (nextPrivate >= 0) end = Math.min(end, nextPrivate);
        return text.substring(start, end);
    }

    // ---- rules -------------------------------------------------------------------------------

    /** Every violation for this file, as "path:line: text". */
    private static List<String> violationsFor(String rel, List<String> lines) {
        if (rel.startsWith(ALLOWED_PREFIX)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            for (String text : FORBIDDEN_TEXT) {
                if (lines.get(i).contains(text)) {
                    out.add(rel + ":" + (i + 1) + ": " + text);
                }
            }
            if (!rel.equals(OWNER)) {
                for (String text : OWNER_ONLY_TEXT) {
                    if (lines.get(i).contains(text)) {
                        out.add(rel + ":" + (i + 1) + ": " + text + " (only LiveMetricsService may)");
                    }
                }
            }
        }
        return out;
    }

    // ---- plumbing ----------------------------------------------------------------------------

    /** Fails with a clear message when a listed path is missing, so a typo cannot weaken the guard. */
    private static void checkListsAreReal() {
        List<String> missing = new ArrayList<>();
        for (String rel : PENDING) {
            if (!Files.isRegularFile(root().resolve(rel))) missing.add("PENDING: " + rel);
        }
        assertTrue(Files.isDirectory(root().resolve(ALLOWED_PREFIX)), "ALLOWED directory missing: " + ALLOWED_PREFIX);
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
