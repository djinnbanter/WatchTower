package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CrashRowsTest {
    @Test
    void copiesTheSetAndKeepsTheRow() {
        JsonObject row = new JsonObject();
        Set<String> ids = new HashSet<>(Set.of("a"));
        CrashRows rows = new CrashRows(row, ids);
        ids.add("b");
        assertEquals(Set.of("a"), rows.alreadyMatched());
        assertEquals(row, rows.row());
    }
}
