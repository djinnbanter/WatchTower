package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupportBundleSkipsDatabaseTest {

    @Test
    void databaseAndBackupCopiesAreNeverListed(@TempDir Path server) throws Exception {
        Path wt = Files.createDirectories(server.resolve("watchtower"));
        Path backups = Files.createDirectories(wt.resolve("backups"));
        Files.writeString(wt.resolve("watchtower.db"), "x");
        Files.writeString(wt.resolve("watchtower.db-wal"), "x");
        Files.writeString(wt.resolve("watchtower.db.lock"), "x");
        Files.writeString(backups.resolve("latest-safe-backup.db"), "x");
        Path ops = Files.writeString(wt.resolve("ops-cache.json"), "{}");

        JsonObject out = SupportBundleCatalog.build(new SupportBundleCatalog.Request(
                server, SupportSources.forServer(server, "files"), wt.resolve("spark")));

        String text = out.toString();
        assertFalse(text.contains("watchtower.db"), "database file named in catalog");
        assertFalse(text.contains("latest-safe-backup"), "backup copy named in catalog");
        assertTrue(text.contains("ops_cache"), "ordinary store still listed");
    }
}
