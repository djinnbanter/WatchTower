package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** WatchTower must not open the lock or database files from classes outside the storage layer. */
class NoOwnReaderOfDatabaseFilesTest {

    private static final Set<String> ALLOWED = Set.of(
            "WatchtowerFiles.java", "SqliteEngine.java", "SqliteLockFile.java", "SqliteWriter.java",
            "SqliteBackup.java", "StorageQuarantine.java", "StorageRecovery.java", "WatchtowerStorage.java",
            "SqliteAuditStore.java", "SqliteSnapshotStore.java", "SqliteIncidentStore.java", "SqliteOpsStore.java",
            "SqliteReportStore.java", "SqliteStateStore.java", "SqliteMetricsStore.java",
            "StorageImport.java", "StorageExport.java", "StorageUsage.java", "StorageSources.java", "StorageApi.java",
            // the recovery CLI copies and reads the database when the game will not boot (sprint 30a spec 6.2)
            "DatabaseRecords.java");

    private static Path repoRoot() {
        Path p = Paths.get("").toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("watchtower-core"))) {
            p = p.getParent();
        }
        return p;
    }

    @Test
    void onlyAllowedClassesNameTheDatabaseFiles() throws IOException {
        Path root = repoRoot();
        Set<String> found = new TreeSet<>();
        for (String module : new String[] {"watchtower-core", "watchtower-neoforge-common", "watchtower-cli"}) {
            Path src = root.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(src)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(src)) {
                for (Path f : (Iterable<Path>) walk.filter(x -> x.toString().endsWith(".java"))::iterator) {
                    String text = Files.readString(f);
                    if (text.contains("\"watchtower.db") || text.contains("DATABASE_FILENAME")
                            || text.contains("DATABASE_LOCK_FILENAME")) {
                        found.add(f.getFileName().toString());
                    }
                }
            }
        }
        Set<String> unexpected = new TreeSet<>(found);
        unexpected.removeAll(ALLOWED);
        assertTrue(unexpected.isEmpty(), "classes outside the storage layer name the database files: " + unexpected);
        // SqliteEngine opens the database, so an empty scan means the walk missed the sources.
        assertTrue(found.contains("SqliteEngine.java"), "scan found nothing; check the source paths: " + found);
    }
}
