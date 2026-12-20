package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteStoreFixtureTest {

    @TempDir
    Path dir;

    @Test
    void fixtureOpensAtVersionThreeAndRunsAJob() throws Exception {
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        try {
            Connection read = fixture.readConnection();
            assertEquals(3, SqliteSchema.readUserVersion(read));
            assertTrue(SqliteSchema.hasVersion1Tables(read));
            try (java.sql.Statement s = read.createStatement();
                 java.sql.ResultSet rs = s.executeQuery("PRAGMA journal_mode")) {
                assertTrue(rs.next());
                assertEquals("wal", rs.getString(1));
            }
            String thread = fixture.writer().submitJob(() -> Thread.currentThread().getName())
                .await(fixture.writer().submitTimeoutMs(), 10_000);
            assertEquals("watchtower-storage-writer", thread);
        } finally {
            fixture.close();
        }
    }

    @Test
    void closeIsSafeToRepeatAndReleasesTheFile() throws Exception {
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        Connection read = fixture.readConnection();
        assertNotSame(read, fixture.readConnection());
        fixture.close();
        fixture.close();
        assertTrue(read.isClosed());
    }
}
