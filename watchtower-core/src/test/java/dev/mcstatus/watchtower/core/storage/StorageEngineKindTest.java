package dev.mcstatus.watchtower.core.storage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageEngineKindTest {

    @Test
    void sqliteIsRecognisedTrimmedAndCaseInsensitive() {
        assertEquals(StorageEngineKind.SQLITE, StorageEngineKind.parse("SQLITE "));
        assertTrue(StorageEngineKind.isRecognised("SQLITE "));
    }

    @Test
    void jsonNullAndBlankAreJsonAndRecognised() {
        for (String raw : new String[] {null, "", "  ", "json", "JSON"}) {
            assertEquals(StorageEngineKind.JSON, StorageEngineKind.parse(raw), String.valueOf(raw));
            assertTrue(StorageEngineKind.isRecognised(raw), String.valueOf(raw));
        }
    }

    @Test
    void unknownValuesFallBackToJsonAndAreNotRecognised() {
        for (String raw : new String[] {"sqlite # x", "postgres"}) {
            assertEquals(StorageEngineKind.JSON, StorageEngineKind.parse(raw), raw);
            assertFalse(StorageEngineKind.isRecognised(raw), raw);
        }
    }
}
