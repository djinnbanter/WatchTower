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
 * Ratchet for sprint 25. SQLite code stays in the core {@code storage} package; the only callers of
 * the open and close entry points are the bootstrap; the tick path never touches storage.
 * A scan that finds no files, or misses a marker, fails.
 */
class StorageSeamArchitectureTest {

    private static final String STORAGE_PKG = "watchtower-core/src/main/java/dev/mcstatus/watchtower/core/storage/";
    private static final String BOOTSTRAP = "WatchtowerBootstrap.java";
    /** The bootstrap's storage step (sprint 27b): it opens storage, and only the bootstrap calls it. */
    private static final String BOOT_STORAGE = "WatchtowerBootStorage.java";
    private static final String BOOT_STORAGE_CALL = "WatchtowerBootStorage.openThenLoadSchedule(";
    private static final String FIRST_STORE_USER = "LiveMetricsService.get().bindServer(";
    private static final String LIVE_SERVICE =
            "watchtower-neoforge-common/src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java";
    private static final String TICK_START = "recordTick";
    private static final String TICK_END = "private void requestRollupFlush";

    private static final String STORAGE_CLASS_FILE = "WatchtowerStorage.java";

    /**
     * File names allowed to call {@code WatchtowerStorage.engine(}. Each reads it on purpose: the live metrics
     * wiring, the Storage API, and Support (to say where its records came from).
     */
    private static final Set<String> ENGINE_READERS = Set.of(
            "LiveMetricsService.java", "StorageApi.java", "SupportComposeService.java");

    /** Recovery CLI: holds a read-only connection to a copy of the database and hands it to the core staging code. */
    private static final String CLI_COPY_READER =
            "watchtower-cli/src/main/java/dev/mcstatus/watchtower/cli/DatabaseRecords.java";

    private static final List<String> FIXED_SOURCE_ROOTS = List.of(
            "watchtower-core/src/main/java",
            "watchtower-neoforge-common/src/main/java",
            "watchtower-cli/src/main/java");

    @Test
    void sqliteCodeStaysInTheStoragePackage() throws IOException {
        List<Path> files = scannedFiles();
        List<String> violations = new ArrayList<>();
        for (Path file : files) {
            String rel = relative(file);
            boolean inStorage = rel.startsWith(STORAGE_PKG);
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                String at = rel + ":" + (i + 1) + ": ";
                if (line.contains("DriverManager")) {
                    violations.add(at + "DriverManager");
                }
                if (line.contains("org.sqlite") && !(inStorage && onlyInsideQuotes(line, "org.sqlite"))) {
                    violations.add(at + "org.sqlite");
                }
                if (!inStorage && !rel.equals(CLI_COPY_READER) && (line.contains("import java.sql") || line.contains("java.sql."))) {
                    violations.add(at + "java.sql");
                }
            }
        }
        assertTrue(violations.isEmpty(), "SQLite code outside core/storage:\n" + String.join("\n", violations));
    }

    /**
     * The open must follow {@code ensureReady} (which writes the conf it reads) and come before the first store
     * user. {@code LiveMetricsService.get().bindServer(} is the first call after it that reaches storage (it reads
     * the open engine); everything between them only resets counters.
     */
    @Test
    void bootstrapOpensStorageAfterSetupAndBeforeTheFirstStoreUser() throws IOException {
        Path bootstrap = root().resolve("mods/neoforge-1.21/src/main/java/dev/mcstatus/watchtower/neoforge/" + BOOTSTRAP);
        List<String> lines = Files.readAllLines(bootstrap, StandardCharsets.UTF_8);
        int setup = indexOf(lines, "WatchtowerSetup.ensureReady(");
        int open = indexOf(lines, BOOT_STORAGE_CALL);
        int firstUser = indexOf(lines, FIRST_STORE_USER);
        assertTrue(setup >= 0, BOOTSTRAP + " must call WatchtowerSetup.ensureReady(");
        assertTrue(open >= 0, BOOTSTRAP + " must call " + BOOT_STORAGE_CALL);
        assertTrue(firstUser >= 0, BOOTSTRAP + " must call " + FIRST_STORE_USER);
        assertTrue(setup < open, BOOT_STORAGE_CALL + " must come after WatchtowerSetup.ensureReady(");
        assertTrue(open < firstUser, BOOT_STORAGE_CALL + " must come before " + FIRST_STORE_USER);
    }

    private static int indexOf(List<String> lines, String text) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(text)) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void onlyTheBootstrapOpensAndClosesStorage() throws IOException {
        boolean sawOpen = false;
        boolean sawClose = false;
        boolean bootStorageOpens = false;
        List<String> violations = new ArrayList<>();
        for (Path file : scannedFiles()) {
            String rel = relative(file);
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            String name = file.getFileName().toString();
            boolean isBootstrap = name.equals(BOOTSTRAP);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                boolean opens = line.contains("WatchtowerStorage.open(");
                if (name.equals(BOOT_STORAGE) && opens) {
                    bootStorageOpens = true;
                    continue;
                }
                if (line.contains(BOOT_STORAGE_CALL)) {
                    if (isBootstrap) {
                        sawOpen = true;
                    } else if (!name.equals(BOOT_STORAGE)) {
                        violations.add(rel + ":" + (i + 1) + ": " + line.strip());
                    }
                }
                boolean bootClose = line.contains("WatchtowerBootStorage.close(");
                if (name.equals(BOOT_STORAGE) && line.contains("WatchtowerStorage.close(")) {
                    continue; // the boot owner closes the engine for the bootstrap
                }
                boolean closes = bootClose || line.contains("WatchtowerStorage.close(");
                if (opens || closes) {
                    if (isBootstrap) {
                        sawOpen |= opens;
                        sawClose |= closes;
                    } else {
                        violations.add(rel + ":" + (i + 1) + ": " + line.strip());
                    }
                }
            }
        }
        assertTrue(bootStorageOpens, BOOT_STORAGE + " must call WatchtowerStorage.open(");
        assertTrue(sawOpen, "WatchtowerBootstrap must call " + BOOT_STORAGE_CALL);
        assertTrue(sawClose, "WatchtowerBootstrap must call WatchtowerBootStorage.close(");
        assertTrue(violations.isEmpty(), "Only WatchtowerBootstrap may call these:\n" + String.join("\n", violations));
    }

    @Test
    void noStaticImportsOfWatchtowerStorage() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : scannedFiles()) {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.contains("import static") && line.contains("WatchtowerStorage")) {
                    violations.add(relative(file) + ":" + (i + 1) + ": " + line.strip());
                }
            }
        }
        assertTrue(violations.isEmpty(), "A static import hides the call from the guard:\n" + String.join("\n", violations));
    }

    @Test
    void engineAccessorIsOnlyReadByAllowListedFiles() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : scannedFiles()) {
            String name = file.getFileName().toString();
            if (name.equals(STORAGE_CLASS_FILE) || ENGINE_READERS.contains(name)) {
                continue;
            }
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).contains("WatchtowerStorage.engine(")) {
                    violations.add(relative(file) + ":" + (i + 1) + ": " + lines.get(i).strip());
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "Add the file to ENGINE_READERS on purpose, or stop reading the engine:\n" + String.join("\n", violations));
    }

    @Test
    void tickPathNeverTouchesStorage() throws IOException {
        List<String> lines = Files.readAllLines(root().resolve(LIVE_SERVICE), StandardCharsets.UTF_8);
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
        assertTrue(start >= 0, "LiveMetricsService must still mention: " + TICK_START);
        assertTrue(end > start, "LiveMetricsService must still declare, after recordTick: " + TICK_END);
        List<String> violations = new ArrayList<>();
        for (int i = start; i < end; i++) {
            if (lines.get(i).contains("WatchtowerStorage") || lines.get(i).contains("core.storage")) {
                violations.add(LIVE_SERVICE + ":" + (i + 1));
            }
        }
        assertTrue(violations.isEmpty(), "The tick path must not touch storage:\n" + String.join("\n", violations));
    }

    /** True when every occurrence of {@code needle} sits between double quotes on this line. */
    private static boolean onlyInsideQuotes(String line, String needle) {
        int from = 0;
        while (true) {
            int at = line.indexOf(needle, from);
            if (at < 0) {
                return true;
            }
            int quotes = 0;
            for (int i = 0; i < at; i++) {
                if (line.charAt(i) == '"' && (i == 0 || line.charAt(i - 1) != '\\')) {
                    quotes++;
                }
            }
            if (quotes % 2 == 0) {
                return false;
            }
            from = at + needle.length();
        }
    }

    private static List<Path> scannedFiles() throws IOException {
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
        List<Path> files = new ArrayList<>();
        for (String sourceRoot : roots) {
            Path dir = root().resolve(sourceRoot);
            assertTrue(Files.isDirectory(dir), "source root present: " + sourceRoot);
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.filter(p -> p.toString().endsWith(".java")).sorted().forEach(files::add);
            }
        }
        assertTrue(files.size() > 50, "scan found too few files: " + files.size());
        return files;
    }

    private static String relative(Path file) {
        return root().relativize(file).toString().replace('\\', '/');
    }

    private static Path root() {
        return ArchSources.repoRoot();
    }
}
