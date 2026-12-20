package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.StorageSources.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StorageImportForeignDatabaseTest {

    @Test
    void databaseWithoutMarksIsKept(@TempDir Path server) throws Exception {
        JsonSourcesFixture.write(server);
        try (Connection c = JsonSourcesFixture.openDatabase(server.resolve("watchtower/watchtower.db"))) {
            JsonObject doc = new JsonObject();
            doc.addProperty("schema_version", 3);
            doc.addProperty("note", "made by someone else");
            SqliteOpsDao.writeDocument(c, doc, "2026-10-24T09:00:00Z");
            assertEquals(StorageImport.Plan.KEEP_FOREIGN, StorageImport.plan(true, StorageImport.readMarks(c)));
            assertEquals("made by someone else",
                    SqliteOpsDao.load(c).document().get("note").getAsString());
            assertEquals(0, StorageImport.dbTotals(c, Source.AUDIT).count());
        }
    }
}
