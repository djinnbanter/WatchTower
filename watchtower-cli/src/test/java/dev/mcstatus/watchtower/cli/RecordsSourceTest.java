package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RecordsSourceTest {

    @TempDir
    Path server;

    private void conf(String text) throws Exception {
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.writeString(WatchtowerFiles.conf(server), text);
    }

    private void db() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.write(WatchtowerFiles.database(server), new byte[] {1, 2, 3});
    }

    @Test
    void noKeyWithADatabaseIsDatabase() throws Exception {
        conf("LOOKBACK_HOURS=24\n");
        db();
        assertEquals(RecordsSource.DATABASE, RecordsSource.detect(server));
    }

    @Test
    void noKeyWithJsonRecordsAndNoDatabaseIsFiles() throws Exception {
        conf("LOOKBACK_HOURS=24\n");
        Files.writeString(WatchtowerFiles.opsCache(server), "{}");
        assertEquals(RecordsSource.FILES, RecordsSource.detect(server));
    }

    @Test
    void sqliteWithDbAndNoImportPendingIsDatabase() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        db();
        assertEquals(RecordsSource.DATABASE, RecordsSource.detect(server));
    }

    @Test
    void sqliteWithImportPendingIsFiles() throws Exception {
        conf("STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n");
        db();
        assertEquals(RecordsSource.FILES, RecordsSource.detect(server));
    }

    @Test
    void sqliteWithoutDbIsFiles() throws Exception {
        conf("STORAGE_ENGINE=sqlite\n");
        assertEquals(RecordsSource.FILES, RecordsSource.detect(server));
    }

    @Test
    void jsonWithExportPendingAndDbIsDatabase() throws Exception {
        conf("STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n");
        db();
        assertEquals(RecordsSource.DATABASE, RecordsSource.detect(server));
    }

    @Test
    void jsonWithExportPendingButNoDbIsFiles() throws Exception {
        conf("STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n");
        assertEquals(RecordsSource.FILES, RecordsSource.detect(server));
    }

    @Test
    void jsonWithNoExportPendingIsFilesEvenWithDb() throws Exception {
        conf("STORAGE_ENGINE=json\n");
        db();
        assertEquals(RecordsSource.FILES, RecordsSource.detect(server));
    }

    @Test
    void noEngineKeyWithADatabaseIsDatabase() throws Exception {
        // decision of 14 Dec 2026: no key and a database means SQLite
        conf("# nothing set\n");
        db();
        assertEquals(RecordsSource.DATABASE, RecordsSource.detect(server));
    }

    @Test
    void noEngineKeyWithExportPendingAndDbIsDatabase() throws Exception {
        conf("STORAGE_EXPORT=pending\n");
        db();
        assertEquals(RecordsSource.DATABASE, RecordsSource.detect(server));
    }

    @Test
    void valuesAreTrimmedAndCaseInsensitive() throws Exception {
        conf("STORAGE_ENGINE= SQLite \nSTORAGE_IMPORT= Pending \n");
        db();
        assertEquals(RecordsSource.FILES, RecordsSource.detect(server));
        conf("STORAGE_ENGINE= SQLITE \nSTORAGE_IMPORT=done\n");
        assertEquals(RecordsSource.DATABASE, RecordsSource.detect(server));
    }

    @Test
    void unknownEngineIsFilesEvenWithExportPending() throws Exception {
        conf("STORAGE_ENGINE=postgres\nSTORAGE_EXPORT=pending\n");
        db();
        assertEquals(RecordsSource.FILES, RecordsSource.detect(server));
    }

    @Test
    void unreadableConfIsFiles() throws Exception {
        Files.createDirectories(WatchtowerFiles.root(server));
        Files.write(WatchtowerFiles.conf(server), new byte[] {(byte) 0xC3, (byte) 0x28, (byte) 0xFF, (byte) 0xFE});
        db();
        assertEquals(RecordsSource.FILES, RecordsSource.detect(server));
    }

    @Test
    void missingConfWithADatabaseIsDatabase() throws Exception {
        db();
        assertEquals(RecordsSource.DATABASE, RecordsSource.detect(server));
    }

    @org.junit.jupiter.api.Test
    void recoveryWordMatchesCore() throws Exception {
        for (String raw : new String[] {"restore", "New", "json by alex", "restore by ", "restore please", "junk", "  JSON  "}) {
            conf("STORAGE_RECOVERY=" + raw + "\n");
            var parsed = dev.mcstatus.watchtower.core.storage.StorageRecoveryWord.parse(raw);
            String want = parsed.wellFormed() && java.util.Set.of("restore", "new", "json").contains(parsed.word())
                    ? parsed.word() : null;
            assertEquals(want, RecordsSource.recoveryRequested(server), raw);
        }
    }

    @org.junit.jupiter.api.Test
    void pendingMatchesStoragePending() throws Exception {
        Object[][] cases = {
            {"STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n", true, RecordsSource.FILES},
            {"STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=pending\n", false, RecordsSource.FILES},
            {"STORAGE_ENGINE=sqlite\nSTORAGE_IMPORT=  PENDING \n", true, RecordsSource.FILES},
            {"STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n", true, RecordsSource.DATABASE},
            {"STORAGE_ENGINE=json\nSTORAGE_EXPORT=pending\n", false, RecordsSource.FILES},
            {"STORAGE_ENGINE=sqlite\n", true, RecordsSource.DATABASE},
            {"STORAGE_ENGINE=json\n", true, RecordsSource.FILES},
        };
        for (Object[] c : cases) {
            Files.deleteIfExists(WatchtowerFiles.database(server));
            conf((String) c[0]);
            if ((Boolean) c[1]) {
                db();
            }
            assertEquals(c[2], RecordsSource.detect(server), c[0] + " db=" + c[1]);
        }
    }
}
