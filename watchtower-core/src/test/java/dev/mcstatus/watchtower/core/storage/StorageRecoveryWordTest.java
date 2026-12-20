package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StorageRecoveryWordTest {

    @Test
    void parsesEveryWord() {
        StorageRecoveryWord.Parsed p = StorageRecoveryWord.parse("restore");
        assertEquals("restore", p.word());
        assertNull(p.chosenBy());
        assertTrue(p.wellFormed());

        p = StorageRecoveryWord.parse("New");
        assertEquals("new", p.word());
        assertTrue(p.wellFormed());

        p = StorageRecoveryWord.parse("json by alex");
        assertEquals("json", p.word());
        assertEquals("alex", p.chosenBy());
        assertTrue(p.wellFormed());

        p = StorageRecoveryWord.parse("restore by ");
        assertEquals("restore", p.word());
        assertNull(p.chosenBy());
        assertFalse(p.wellFormed());

        p = StorageRecoveryWord.parse("restore please");
        assertEquals("restore", p.word());
        assertFalse(p.wellFormed());

        p = StorageRecoveryWord.parse("banana by bob");
        assertEquals("banana", p.word());
        assertEquals("bob", p.chosenBy());
        assertTrue(p.wellFormed());
    }

    @Test
    void tabSplitsLikeASpace() {
        StorageRecoveryWord.Parsed p = StorageRecoveryWord.parse("json\tby alex");
        assertEquals("json", p.word());
        assertEquals("alex", p.chosenBy());
        assertTrue(p.wellFormed());
    }
}
