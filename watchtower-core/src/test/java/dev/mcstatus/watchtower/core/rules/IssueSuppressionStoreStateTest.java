package dev.mcstatus.watchtower.core.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.InMemoryStateStore;
import dev.mcstatus.watchtower.core.report.StateStores;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssueSuppressionStoreStateTest {

    @TempDir
    Path dir;

    private Path bound;

    @AfterEach
    void unbind() {
        if (bound != null) {
            StateStores.unbind(bound);
        }
    }

    private static JsonObject stateWithSuppression(String id) {
        JsonObject state = new JsonObject();
        JsonArray list = new JsonArray();
        JsonObject entry = new JsonObject();
        entry.addProperty("id", id);
        entry.addProperty("at", "2026-10-01T00:00:00Z");
        entry.addProperty("by", "operator");
        list.add(entry);
        state.add("suppressed_issues", list);
        return state;
    }

    @Test
    void suppressionsApplyFromBoundStore() throws Exception {
        Path state = dir.resolve(".watchtower-state.json");
        InMemoryStateStore store = new InMemoryStateStore();
        store.write(stateWithSuppression("lag.spike"));
        StateStores.bind(state, store);
        bound = state;

        IssueSuppressionStore loaded = IssueSuppressionStore.load(state, "", "");

        assertTrue(loaded.isSuppressed("lag.spike"));
        assertFalse(loaded.isSuppressed("other.issue"));
        assertFalse(Files.exists(state));
    }

    @Test
    void suppressionsJsonUnchanged() throws Exception {
        Path state = dir.resolve(".watchtower-state.json");
        IssueSuppressionStore without = IssueSuppressionStore.load(state, "conf.one", "");
        assertTrue(without.isSuppressed("conf.one"));
        assertFalse(without.isSuppressed("lag.spike"));

        Files.writeString(state, stateWithSuppression("lag.spike") + System.lineSeparator());
        IssueSuppressionStore with = IssueSuppressionStore.load(state, "conf.one", "");
        assertTrue(with.isSuppressed("conf.one"));
        assertTrue(with.isSuppressed("lag.spike"));
        assertFalse(with.isSuppressed("other.issue"));
    }

    @Test
    void emptyAndCorruptStateFilesGiveNoSuppressions() throws Exception {
        for (String text : new String[] {"", "{bad"}) {
            Path state = dir.resolve("state-" + text.length() + ".json");
            Files.writeString(state, text);
            IssueSuppressionStore loaded = IssueSuppressionStore.load(state, "conf.one", "");
            assertTrue(loaded.isSuppressed("conf.one"));
            assertFalse(loaded.isSuppressed("lag.spike"));
        }
    }
}
