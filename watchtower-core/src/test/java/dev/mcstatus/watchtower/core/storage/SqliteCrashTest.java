package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A real child JVM is killed hard in the middle of writing; the next open must be clean. */
class SqliteCrashTest {

    private static final int ROWS = 50;
    private static final long EPOCH_BASE = 1_700_000_000L;

    @TempDir
    Path dir;

    @Test
    void killedMidWriteReopensCleanlyWithAllCommittedRows() throws Exception {
        Path stderrFile = dir.resolve("child-stderr.txt");
        Path serverDir = dir.resolve("server");
        Files.createDirectories(serverDir);
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb = new ProcessBuilder(
                java,
                "-cp", System.getProperty("java.class.path"),
                "-Dwatchtower.test.sqliteDriverJar=" + System.getProperty("watchtower.test.sqliteDriverJar"),
                // the parent's resolved folder: the child has no worker id and must share this fork's folder
                "-Dwatchtower.test.nativeDir=" + SqliteTestSupport.nativeDir(),
                SqliteCrashChild.class.getName(),
                serverDir.toString(),
                String.valueOf(ROWS * 1000));
        pb.redirectError(stderrFile.toFile());
        Process child = pb.start();
        try {
            BufferedReader out = new BufferedReader(
                    new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            boolean reached = false;
            while (System.nanoTime() < deadline) {
                if (!out.ready()) {
                    if (!child.isAlive()) {
                        break;
                    }
                    Thread.sleep(10);
                    continue;
                }
                String line = out.readLine();
                if (line == null) {
                    break;
                }
                if (line.equals("COMMITTED " + ROWS)) {
                    reached = true;
                    break;
                }
            }
            if (!reached) {
                child.destroyForcibly();
                child.waitFor();
                throw new AssertionError("child never reported COMMITTED " + ROWS + "; stderr: "
                        + Files.readString(stderrFile));
            }
        } finally {
            child.destroyForcibly();
            child.waitFor();
        }

        // The killed child's last beat is fresh; wait out the stale window instead of the 12 s poll.
        Thread.sleep(SqliteLockFile.Timing.DEFAULT.staleAfterMs() + 100);

        SqliteOpenRequest request = SqliteOpenRequest.defaults(serverDir, SqliteTestSupport.realSource())
                .withNativeDir(SqliteTestSupport.nativeDir());
        StorageOpenResult res = SqliteEngine.open(request);
        assertTrue(res.isOpen(), String.valueOf(res.message()));
        SqliteEngine engine = res.engine();
        assertNotNull(engine);
        try {
            Connection c = engine.connection();
            List<SqliteLiveDao.LivePointRow> rows = SqliteLiveDao.points(c, 1, 0, Long.MAX_VALUE);
            assertTrue(rows.size() >= ROWS, "rows readable: " + rows.size());
            for (int i = 1; i <= ROWS; i++) {
                final long epoch = EPOCH_BASE + i;
                final double value = i;
                assertTrue(rows.stream().anyMatch(r -> r.epochSec() == epoch && r.value() == value),
                        "committed row " + i + " missing");
            }
            try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA quick_check")) {
                assertTrue(rs.next());
                assertEquals("ok", rs.getString(1));
            }
            try (Stream<Path> files = Files.walk(serverDir)) {
                List<String> bad = files
                        .map(p -> p.getFileName().toString().toLowerCase())
                        .filter(n -> n.contains("corrupt") || n.contains("quarantine"))
                        .toList();
                assertTrue(bad.isEmpty(), "quarantine files: " + bad);
            }
        } finally {
            engine.close();
        }

        Path lockPath = serverDir.resolve(WatchtowerFiles.DATABASE_LOCK_FILENAME);
        String line = Files.readString(lockPath, StandardCharsets.UTF_8).trim();
        assertTrue(line.endsWith("beat=0"), "lock line after clean close: " + line);
        assertFalse(SqliteLockFile.looksHeld(lockPath, System.currentTimeMillis()));
    }
}
