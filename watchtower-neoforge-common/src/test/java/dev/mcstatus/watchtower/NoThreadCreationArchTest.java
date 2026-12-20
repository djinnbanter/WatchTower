package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R49 (plan Task 4, stage-1 D5): every WatchTower thread comes from {@code Jobs}. Main code of common, both mods
 * and the CLI may not make threads or executors itself, and may not run work on the common pool
 * ({@code CompletableFuture.supplyAsync}/{@code runAsync} with no executor). Core is held to the same rule, with
 * the files a later sprint moves listed below with their owner.
 *
 * <p>The allowlist is exact: one file and one construct per line, each with its reason. A line that no longer
 * matches anything fails too, so the list shrinks as sites move. {@code HttpClient} builders are not threads for
 * this test (R52).
 *
 * <p>Storage threads that stay outside Jobs (D-52), each made by {@code JobExecutorFactory.real().newThread} so the
 * rule on a plain {@code new Thread} still holds: the database writer and its watchdog, the lock heartbeat, the
 * quick-check cap timer, the disk writer, and the stop backup ({@code watchtower-storage-stop-backup}). The stop
 * backup is the fifth: storage closes after the Jobs stop, which refuses new jobs, and a clean stop must still
 * leave its last backup, so it runs on a daemon thread of its own that the close waits on for at most 60 seconds.
 */
class NoThreadCreationArchTest {

    /** Module main source roots, relative to the common module (the test's working folder). */
    private static final List<String> ROOTS = List.of(
            "src/main/java",
            "../mods/neoforge-1.21/src/main/java",
            "../mods/neoforge-1.20/src/main/java",
            "../watchtower-cli/src/main/java",
            "../watchtower-core/src/main/java");

    /** The constructs that make a thread or an executor, or borrow the common pool. */
    private static final Map<String, Pattern> BANNED = new LinkedHashMap<>();

    static {
        BANNED.put("Executors.new", Pattern.compile("\\bExecutors\\s*\\.\\s*new\\w*\\s*\\("));
        BANNED.put("Thread.ofVirtual", Pattern.compile("\\bThread\\s*\\.\\s*ofVirtual\\s*\\("));
        BANNED.put("Thread.ofPlatform", Pattern.compile("\\bThread\\s*\\.\\s*ofPlatform\\s*\\("));
        BANNED.put("Thread.startVirtualThread", Pattern.compile("\\bThread\\s*\\.\\s*startVirtualThread\\s*\\("));
        BANNED.put("new Thread(", Pattern.compile("\\bnew\\s+(?:java\\.lang\\.)?Thread\\s*\\("));
        BANNED.put("new ThreadPoolExecutor",
                Pattern.compile("\\bnew\\s+(?:java\\.util\\.concurrent\\.)?ThreadPoolExecutor\\s*\\("));
        BANNED.put("new ScheduledThreadPoolExecutor",
                Pattern.compile("\\bnew\\s+(?:java\\.util\\.concurrent\\.)?ScheduledThreadPoolExecutor\\s*\\("));
        BANNED.put("new ForkJoinPool", Pattern.compile("\\bnew\\s+(?:java\\.util\\.concurrent\\.)?ForkJoinPool\\s*\\("));
        BANNED.put("ForkJoinPool.commonPool", Pattern.compile("\\bForkJoinPool\\s*\\.\\s*commonPool\\s*\\("));
        BANNED.put("parallel stream", Pattern.compile("\\.\\s*(?:parallelStream|parallel)\\s*\\(\\s*\\)"));
        BANNED.put("new Timer(", Pattern.compile("\\bnew\\s+(?:java\\.util\\.)?Timer\\s*\\("));
    }

    /** {@code CompletableFuture.supplyAsync(} / {@code runAsync(}; flagged when the call has one argument. */
    private static final Pattern COMMON_POOL =
            Pattern.compile("\\bCompletableFuture\\s*\\.\\s*(supplyAsync|runAsync)\\s*\\(");
    /**
     * The {@code CompletionStage} {@code *Async} methods: with no executor argument they run on the common pool.
     * Each name maps to its argument count without the executor.
     */
    private static final Map<String, Integer> STAGE_ASYNC = Map.ofEntries(
            Map.entry("thenApplyAsync", 1), Map.entry("thenAcceptAsync", 1), Map.entry("thenRunAsync", 1),
            Map.entry("thenComposeAsync", 1), Map.entry("whenCompleteAsync", 1), Map.entry("handleAsync", 1),
            Map.entry("exceptionallyAsync", 1), Map.entry("exceptionallyComposeAsync", 1),
            Map.entry("thenCombineAsync", 2), Map.entry("thenAcceptBothAsync", 2), Map.entry("runAfterBothAsync", 2),
            Map.entry("applyToEitherAsync", 2), Map.entry("acceptEitherAsync", 2), Map.entry("runAfterEitherAsync", 2));
    private static final Pattern STAGE_ASYNC_CALL = Pattern.compile("\\.\\s*(\\w+Async)\\s*\\(");
    private static final String COMMON_POOL_KEY = "common pool (supplyAsync/runAsync with no executor)";

    /** {@code file (relative to its source root) + construct} that may stay, with why. */
    private static final Map<String, String> ALLOWED = new LinkedHashMap<>();

    static {
        // Jobs itself: the real adapter is where threads are made.
        allow("dev/mcstatus/watchtower/runtime/JobExecutorFactory.java", "new ScheduledThreadPoolExecutor",
                "Jobs' real adapter (R49 D3)");
        allow("dev/mcstatus/watchtower/runtime/JobExecutorFactory.java", "new Thread(", "Jobs' real adapter (R49 D3)");
        allow("dev/mcstatus/watchtower/runtime/JobExecutorFactory.java", "Thread.ofVirtual", "Jobs' real adapter (R49 D3)");
        // Common: executors built on Jobs threads and registered with Jobs, or kept outside it on purpose.
        allow("dev/mcstatus/watchtower/WatchtowerDiskWriter.java", "new ThreadPoolExecutor",
                "the disk writer runs outside Jobs (D-52); its thread comes from JobExecutorFactory.real().newThread");
        allow("dev/mcstatus/watchtower/StaleWhileRefresh.java", "new ThreadPoolExecutor",
                "one thread per cache on jobs.threadFactory, registered with jobs.executor (R49 D10)");
        allow("dev/mcstatus/watchtower/BoundedHttpPool.java", "new ThreadPoolExecutor",
                "HTTP pool on jobs.poolThreadFactory, registered with jobs.poolExecutor (R49 T4b)");
        // Core (D5): the storage threads that stay outside Jobs (D13), and the disk refresh.
        allow("dev/mcstatus/watchtower/core/storage/SqliteEngine.java", "Executors.new",
                "the quick-check cap timer runs at open, before any Jobs exist for the handle, and ends with the check (D-52, D13)");
        allow("dev/mcstatus/watchtower/core/storage/SqliteEngine.java", "new Thread(",
                "the quick-check cap timer, when the handle gave no factory (D-52, D13)");
        allow("dev/mcstatus/watchtower/core/storage/SqliteLockFile.java", "Executors.new",
                "the storage lock heartbeat guards the database open and must outlive the Jobs stop budget (D-52, D13)");
        allow("dev/mcstatus/watchtower/core/storage/SqliteLockFile.java", "new Thread(",
                "the storage lock heartbeat guards the database open and must outlive the Jobs stop budget (D-52, D13)");
        allow("dev/mcstatus/watchtower/core/storage/SqliteWriter.java", "Executors.new",
                "the writer and its watchdog own the database and must outlive the Jobs stop budget (D-52, D13)");
        allow("dev/mcstatus/watchtower/core/storage/SqliteWriter.java", "new Thread(",
                "the writer and its watchdog, when the handle gave no factory (D-52, D13)");
        // The disk refresh is a static collector the CLI uses as well, so it has no Jobs handle. It stays one named
        // daemon thread as before R50; moving it onto Jobs is a tidy-up (R50 final review M3).
        allow("dev/mcstatus/watchtower/core/collect/HostMetricsCollector.java", "Executors.new",
                "disk refresh: one daemon thread for a static collector with no Jobs handle (R50 final review M3)");
        allow("dev/mcstatus/watchtower/core/collect/HostMetricsCollector.java", "new Thread(",
                "disk refresh: one daemon thread for a static collector with no Jobs handle (R50 final review M3)");
        allow("dev/mcstatus/watchtower/neoforge/DyingCrashPage.java", "new Thread(",
                "crash page in a dying JVM: the shutdown hook and its 5 s bounded daemon worker; Jobs refuses work once"
                        + " the server stops (crash report page, Task 9)");
        // R50 D14: the one default factory for callers with no Jobs (CLI, static collectors): daemon output readers.
        allow("dev/mcstatus/watchtower/core/fs/ProcessRunner.java", "new Thread(",
                "default daemon reader threads for callers without Jobs (R50 D14); the server passes a Jobs factory");
    }

    private static void allow(String file, String construct, String reason) {
        assertTrue(BANNED.containsKey(construct) || COMMON_POOL_KEY.equals(construct), "unknown construct " + construct);
        ALLOWED.put(file + " | " + construct, reason);
    }

    @Test
    void noThreadIsMadeOutsideJobs() throws IOException {
        List<String> found = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        int files = 0;
        requireRoots(ROOTS);
        for (String root : ROOTS) {
            Path base = Path.of(root);
            List<Path> sources;
            try (Stream<Path> walk = Files.walk(base)) {
                sources = walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
            }
            for (Path src : sources) {
                files++;
                String rel = base.relativize(src).toString().replace('\\', '/');
                if (rel.startsWith("dev/mcstatus/watchtower/runtime/Jobs")) {
                    continue;
                }
                String code = codeOnly(Files.readString(src, StandardCharsets.UTF_8));
                for (Hit h : scan(code)) {
                    record(found, used, rel, h.construct(), code, h.at());
                }
            }
        }
        assertTrue(files > 500, "scanned " + files + " source files; are the roots right?");
        assertTrue(found.isEmpty(), "make these threads through Jobs (runtime/Jobs), or add an allowlist line"
                + " with its reason:\n  " + String.join("\n  ", found));
        List<String> stale = ALLOWED.keySet().stream().filter(k -> !used.contains(k)).toList();
        assertTrue(stale.isEmpty(), "allowlist lines that match nothing now; remove them:\n  "
                + String.join("\n  ", stale));
    }

    @Test
    void theCheckSeesEachConstruct() {
        String sample = String.join("\n",
                "class X {",
                "  // new Thread( in a comment is fine",
                "  String s = \"Executors.newFixedThreadPool(2)\";",
                "  void a() { Executors.newSingleThreadExecutor(); }",
                "  void b() { Thread.ofVirtual().start(r); }",
                "  void c() { new Thread(r, \"x\"); }",
                "  void d() { new ThreadPoolExecutor(1, 1, 0, null, null); }",
                "  void e() { CompletableFuture.supplyAsync(() -> f(1, 2)); }",
                "  void g() { CompletableFuture.supplyAsync(() -> 1, pool); }",
                "}");
        String code = codeOnly(sample);
        assertTrue(!code.contains("in a comment") && !code.contains("newFixedThreadPool"), "comments and strings are skipped");
        for (String key : List.of("Executors.new", "Thread.ofVirtual", "new Thread(", "new ThreadPoolExecutor")) {
            Matcher m = BANNED.get(key).matcher(code);
            assertTrue(m.find(), key);
            assertTrue(!m.find(), key + " found once");
        }
        Matcher m = COMMON_POOL.matcher(code);
        assertTrue(m.find());
        assertTrue(topLevelArgs(code, m.end() - 1) == 1, "no executor");
        assertTrue(m.find());
        assertTrue(topLevelArgs(code, m.end() - 1) == 2, "with an executor");
    }

    /** One banned construct found in blanked code: its allowlist key and where it starts. */
    record Hit(String construct, int at) {
    }

    /** Every banned construct in {@code code} (already passed through {@link #codeOnly}). */
    static List<Hit> scan(String code) {
        List<Hit> hits = new ArrayList<>();
        for (Map.Entry<String, Pattern> b : BANNED.entrySet()) {
            Matcher m = b.getValue().matcher(code);
            while (m.find()) {
                hits.add(new Hit(b.getKey(), m.start()));
            }
        }
        Matcher m = COMMON_POOL.matcher(code);
        while (m.find()) {
            if (topLevelArgs(code, m.end() - 1) <= 1) {
                hits.add(new Hit(COMMON_POOL_KEY, m.start()));
            }
        }
        Matcher a = STAGE_ASYNC_CALL.matcher(code);
        while (a.find()) {
            Integer plain = STAGE_ASYNC.get(a.group(1));
            if (plain != null && topLevelArgs(code, a.end() - 1) <= plain) {
                hits.add(new Hit(COMMON_POOL_KEY, a.start()));
            }
        }
        hits.sort(java.util.Comparator.comparingInt(Hit::at));
        return hits;
    }

    /** Every listed root must exist, so a moved module cannot drop out of the scan unseen. */
    static void requireRoots(List<String> roots) {
        for (String root : roots) {
            assertTrue(Files.isDirectory(Path.of(root)), "source root missing: " + root + "; update ROOTS");
        }
    }

    @Test
    void theCheckSeesTheWiderConstructs() {
        // Fix round 2 (review M3): fully qualified names, the common pool reached other ways, parallel streams.
        String sample = String.join("\n",
                "class Y {",
                "  void a() { new java.lang.Thread(r); }",
                "  void b() { new java.util.concurrent.ThreadPoolExecutor(1, 1, 0, null, null); }",
                "  void c() { java.util.concurrent.ForkJoinPool.commonPool().submit(r); }",
                "  void d() { list.parallelStream().count(); }",
                "  void e() { list.stream().parallel().count(); }",
                "  void f() { future.thenApplyAsync(x -> x + 1); }",
                "  void g() { future.thenApplyAsync(x -> x + 1, pool); }",
                "  void h() { future.thenCombineAsync(other, (a, b) -> a); }",
                "  void i() { future.thenCombineAsync(other, (a, b) -> a, pool); }",
                "  void j() { future.whenCompleteAsync((v, t) -> { }); }",
                "  void k() { client.sendAsync(req, handler); }",
                "}");
        List<String> keys = scan(codeOnly(sample)).stream().map(Hit::construct).toList();
        assertEquals(List.of("new Thread(", "new ThreadPoolExecutor", "ForkJoinPool.commonPool",
                "parallel stream", "parallel stream", COMMON_POOL_KEY, COMMON_POOL_KEY, COMMON_POOL_KEY), keys);
    }

    @Test
    void aMissingRootFails() {
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class,
                () -> requireRoots(List.of("src/main/java", "../no-such-module/src/main/java")));
    }

    private static void record(List<String> found, Set<String> used, String rel, String construct, String code, int at) {
        String key = rel + " | " + construct;
        if (ALLOWED.containsKey(key)) {
            used.add(key);
            return;
        }
        found.add(key + " (line " + lineOf(code, at) + ")");
    }

    private static int lineOf(String code, int at) {
        int line = 1;
        for (int i = 0; i < at; i++) {
            if (code.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /** Counts the arguments of the call whose {@code (} is at {@code open}. */
    private static int topLevelArgs(String code, int open) {
        int depth = 0;
        int args = 0;
        boolean any = false;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(' || c == '{' || c == '[') {
                depth++;
                continue;
            }
            if (c == ')' || c == '}' || c == ']') {
                depth--;
                if (depth == 0) {
                    return any ? args + 1 : 0;
                }
                continue;
            }
            if (depth == 1 && c == ',') {
                args++;
            } else if (depth >= 1 && !Character.isWhitespace(c)) {
                any = true;
            }
        }
        return args + 1;
    }

    /** The source with comments and string and char literals blanked; line breaks kept so line numbers hold. */
    static String codeOnly(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            char next = i + 1 < n ? src.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && next == '*') {
                i += 2;
                while (i < n && !(src.charAt(i) == '*' && i + 1 < n && src.charAt(i + 1) == '/')) {
                    if (src.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i += 2;
            } else if (c == '"' && src.startsWith("\"\"\"", i)) {
                i += 3;
                while (i < n && !src.startsWith("\"\"\"", i)) {
                    if (src.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i += 3;
                out.append("\"\"");
            } else if (c == '"' || c == '\'') {
                i++;
                while (i < n && src.charAt(i) != c && src.charAt(i) != '\n') {
                    if (src.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
                i++;
                out.append(c).append(c);
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
