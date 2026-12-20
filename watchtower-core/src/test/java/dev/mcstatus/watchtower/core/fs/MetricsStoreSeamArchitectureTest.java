package dev.mcstatus.watchtower.core.fs;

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

    /** Recovery CLI: installs a rollups file source in the handle over the staged copy of the database for one dr run. */
    private static final Set<String> EXTRA_BINDERS = Set.of(
            "watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/DatabaseRecords.java");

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
            ".flushToDisk(",
            "new PerformanceRollupWriter(",
            "OpsCacheWriter.",
            "OpsCacheSave.",
            "DiskWriters.",
            "IssueWriters.",
            "LagWriters.",
            "ModWriters.",
            "ReviewWriters.",
            "ScanWriters.",
            "BackupWriters.",
            "ReconcileWriters.",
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

    /**
     * The ops-cache writers (core.ops.write) are public since R65 task 18. Only code inside core/ops may use them;
     * everything else (live/, the tick, a job) goes through OpsCacheWriter or the ops store (T20 fix, review I1).
     */
    @Test
    void opsWritePackageIsUsedOnlyInsideCoreOps() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : scannedFiles()) {
            String rel = relative(file);
            if (rel.startsWith(CORE + "ops/")) {
                continue;
            }
            List<String> rows = lines(file);
            for (int i = 0; i < rows.size(); i++) {
                String trimmed = rows.get(i).trim();
                if (trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*")) {
                    continue;
                }
                if (rows.get(i).contains("core.ops.write")) {
                    violations.add(rel + ":" + (i + 1) + ": core.ops.write (only core/ops may use the ops-cache writers)");
                }
            }
        }
        assertTrue(violations.isEmpty(), "Code outside core/ops reaches the ops-cache writers:\n" + String.join("\n", violations));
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
            for (String text : tickServiceForbidden()) {
                if (lines.get(i).contains(text)) {
                    violations.add(LIVE_SERVICE + ":" + (i + 1) + ": " + text);
                }
            }
        }
        // The minute closes in LiveRollups and the counts refresh in LiveCensus, both on the tick (R65 task 19).
        for (String moved : List.of(COMMON + "live/LiveRollups.java", COMMON + "live/LiveCensus.java")) {
            List<String> movedLines = lines(root().resolve(moved));
            for (int i = 0; i < movedLines.size(); i++) {
                for (String text : TICK_FORBIDDEN) {
                    if (movedLines.get(i).contains(text)) {
                        violations.add(moved + ":" + (i + 1) + ": " + text);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "The tick path must not flush or read rollups:\n" + String.join("\n", violations));
    }

    /**
     * Words no live/ file may carry outside a job. The tick calls these classes, so a disk write here is a disk
     * write on the server tick (R65 task 19 review I1).
     */
    private static final List<String> LIVE_FILE_FORBIDDEN = List.of(
            "Files.",
            "FileChannel",
            "WatchtowerDiskWriter.",
            ".flushRollups(",
            ".flushLive(",
            ".writeLiveSnapshot(",
            ".storage()",
            "collectSystemBasics",
            "DimensionStorageScanner.scan",
            "ThermalCollector.collect",
            "ExtrasCollector.collectStorage");

    /**
     * Code that is allowed to hold the slow work, and why: the bodies passed to {@code launcher.launch(} run as
     * world jobs on a worker thread, never on the tick; {@code refreshHostEnvironment} runs once when a server
     * binds, before the first tick; {@code recordSystemBasics} is the hand-off to the sink and is called only from those
     * two (a call to it anywhere else stays in the scan and fails on the recordSystemBasics( token). All three are cut out of the text before it is scanned.
     */
    private static final List<String> LIVE_JOB_SCOPES = List.of("launcher.launch(", "public void refreshHostEnvironment(",
            "public void recordSystemBasics(");

    /** The tick path inside the service also may not write a file or reach the store through the server. */
    private static List<String> tickServiceForbidden() {
        List<String> all = new ArrayList<>(TICK_FORBIDDEN);
        all.add("Files.");
        all.add(".storage()");
        return all;
    }

    @Test
    void everyLiveFileIsFreeOfDiskWritesOutsideJobs() throws IOException {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> s = Files.list(root().resolve(COMMON + "live"))) {
            s.filter(p -> p.toString().endsWith(".java")).sorted().forEach(files::add);
        }
        assertTrue(files.size() >= 7, "the live package is where the tick code moved to; found " + files.size());
        List<String> violations = new ArrayList<>();
        for (Path file : files) {
            String text = String.join("\n", lines(file));
            for (String scope : LIVE_JOB_SCOPES) {
                text = cutScope(text, scope, relative(file));
            }
            String[] rows = text.split("\n", -1);
            for (int i = 0; i < rows.length; i++) {
                for (String forbidden : LIVE_FILE_FORBIDDEN) {
                    if (rows[i].contains(forbidden) && !rows[i].trim().startsWith("*") && !rows[i].trim().startsWith("//")) {
                        violations.add(relative(file) + " (after job scopes are cut) line " + (i + 1) + ": " + forbidden);
                    }
                }
                // LiveSink only declares the append methods; the tick words are calls, so the declaration is not scanned for them
                for (String forbidden : relative(file).endsWith("/LiveSink.java") ? List.<String>of() : TICK_FORBIDDEN) {
                    if (rows[i].contains(forbidden) && !rows[i].trim().startsWith("*") && !rows[i].trim().startsWith("//")) {
                        violations.add(relative(file) + " (after job scopes are cut) line " + (i + 1) + ": " + forbidden);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "A live/ file does slow or disk work outside a job; run it in a launched job or hand it to the disk writer:\n"
                        + String.join("\n", violations));
    }

    /** Removes every balanced {@code (...)} call or {@code {...}} body that starts at {@code scope}; keeps line count. */
    static String cutScope(String text, String scope, String fileName) {
        boolean[] code = codeMask(text);
        StringBuilder out = new StringBuilder();
        int from = 0;
        while (true) {
            int at = text.indexOf(scope, from);
            while (at >= 0 && !code[at]) {
                at = text.indexOf(scope, at + 1);
            }
            if (at < 0) {
                out.append(text, from, text.length());
                return out.toString();
            }
            out.append(text, from, at);
            boolean call = scope.endsWith("(") && !scope.startsWith("public");
            int i = at + scope.length();
            int depth = call ? 1 : 0;
            boolean bodyStarted = false;
            boolean closed = false;
            for (; i < text.length(); i++) {
                if (!code[i]) {
                    continue;
                }
                char c = text.charAt(i);
                if (call) {
                    depth += c == '(' ? 1 : c == ')' ? -1 : 0;
                    if (depth == 0) {
                        i++;
                        closed = true;
                        break;
                    }
                } else {
                    if (c == '{') {
                        depth++;
                        bodyStarted = true;
                    } else if (c == '}') {
                        depth--;
                        if (bodyStarted && depth == 0) {
                            i++;
                            closed = true;
                            break;
                        }
                    }
                }
            }
            if (!closed) {
                throw new IllegalStateException(fileName + ": the region cut at '" + scope
                        + "' (offset " + at + ") never balances, so the scan would skip the rest of the file");
            }
            for (int k = at; k < i && k < text.length(); k++) {
                if (text.charAt(k) == '\n') {
                    out.append('\n');
                }
            }
            from = i;
        }
    }

    /** True where a character is real code: not inside a string, char literal or comment (escapes honoured). */
    private static boolean[] codeMask(String text) {
        boolean[] code = new boolean[text.length() + 1];
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            char d = i + 1 < n ? text.charAt(i + 1) : '\0';
            if (c == '/' && d == '/') {
                while (i < n && text.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && d == '*') {
                i += 2;
                while (i < n && !(text.charAt(i) == '*' && i + 1 < n && text.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(n, i + 2);
            } else if (c == '"' || c == '\'') {
                i++;
                while (i < n && text.charAt(i) != c) {
                    i += text.charAt(i) == '\\' ? 2 : 1;
                }
                i = Math.min(n, i + 1);
            } else {
                code[i] = true;
                i++;
            }
        }
        return code;
    }

    // ---- cutScope itself (R65 T19 re-review M1): strings, chars and comments do not count, an open cut fails loudly

    private static final String SCRATCH_TAIL = "\nFiles.write(p, bytes);\n";

    @Test
    void cutScopeIgnoresAParenInAString() {
        String cut = cutScope("launcher.launch(\"job (x\", () -> { run(); });" + SCRATCH_TAIL, "launcher.launch(", "Scratch.java");
        assertTrue(cut.contains("Files.write"), "code after the job is still scanned: " + cut);
        assertTrue(!cut.contains("run()"), "the job body is cut: " + cut);
    }

    @Test
    void cutScopeIgnoresAParenInACommentAndAChar() {
        String line = cutScope("launcher.launch(() -> { // close ) early\n run(); });" + SCRATCH_TAIL, "launcher.launch(", "Scratch.java");
        assertTrue(line.contains("Files.write") && !line.contains("run()"), "line comment: " + line);
        String block = cutScope("launcher.launch(/* ( */ () -> { run(); });" + SCRATCH_TAIL, "launcher.launch(", "Scratch.java");
        assertTrue(block.contains("Files.write") && !block.contains("run()"), "block comment: " + block);
        String chr = cutScope("launcher.launch(() -> { char c = ')'; run(); });" + SCRATCH_TAIL, "launcher.launch(", "Scratch.java");
        assertTrue(chr.contains("Files.write") && !chr.contains("run()"), "char literal: " + chr);
    }

    @Test
    void cutScopeFailsLoudlyWhenACutNeverCloses() {
        IllegalStateException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> cutScope("launcher.launch(() -> { run();" + SCRATCH_TAIL, "launcher.launch(", "Broken.java"));
        assertTrue(e.getMessage().contains("Broken.java"), "the message names the file: " + e.getMessage());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> cutScope("public void recordSystemBasics(int a) {" + SCRATCH_TAIL, "public void recordSystemBasics(", "Broken2.java"));
    }

    @Test
    void cutScopeKeepsTheLineCountAndIgnoresAScopeNamedInAComment() {
        String text = "// launcher.launch(  in a comment\nlauncher.launch(() -> {\n run();\n});\nFiles.write(p);\n";
        String cut = cutScope(text, "launcher.launch(", "Scratch.java");
        assertTrue(cut.contains("// launcher.launch(") && cut.contains("Files.write"), cut);
        assertTrue(cut.split("\n", -1).length == text.split("\n", -1).length, "line numbers stay put");
    }

    @Test
    void serviceBindsAndUnbindsItsStore() throws IOException {
        String text = String.join("\n", lines(root().resolve(LIVE_SERVICE)));
        String bind = methodBody(text, "public void bindServer(");
        int loadConfig = bind.indexOf("loadRollupConfig(server)");
        assertTrue(loadConfig >= 0, "bindServer must still call loadRollupConfig(server)");
        assertTrue(bind.indexOf("handle.install(", loadConfig) > loadConfig,
                "bindServer must call handle.install( after loadRollupConfig(server)");
        String unbind = methodBody(text, "public void unbindServer()");
        int flushLive = unbind.indexOf("flushLive()");
        assertTrue(flushLive >= 0, "unbindServer must still call flushLive()");
        assertTrue(unbind.indexOf("handle.unbind(", flushLive) > flushLive,
                "unbindServer must call handle.unbind( after flushLive()");
    }

    /** R51 T5e-2 (D29, D30): the live-metrics owner and the storage API read the handle, not the statics. */
    @Test
    void movedFilesUseTheHandleNotTheStatics() throws IOException {
        List<String> bad = new ArrayList<>();
        for (String name : List.of("LiveMetricsService", "LiveHostSampler", "StorageApi", "StorageRoutes",
                "StorageRecovery")) {
            Path file = root().resolve(COMMON + name + ".java");
            List<String> found = lines(file);
            for (int i = 0; i < found.size(); i++) {
                String line = found.get(i);
                String code = line.strip();
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) continue;
                for (String needle : List.of("WatchtowerStorage.engine(", "WatchtowerStorage.degraded(",
                        "WatchtowerStorage.health(", "MetricsStores.",
                        "instanceof SqliteMetricsStore", "instanceof JsonMetricsStore")) {
                    if (line.contains(needle)) bad.add(name + ":" + (i + 1) + ": " + code);
                }
            }
        }
        assertTrue(bad.isEmpty(), "use the storage handle instead:\n" + String.join("\n", bad));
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
            if (!rel.equals(OWNER) && !EXTRA_BINDERS.contains(rel)) {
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
        return ArchSources.repoRoot();
    }
}
