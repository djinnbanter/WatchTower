package dev.mcstatus.watchtower.core.backup.source;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupSourceStoreTest {

    @TempDir
    Path dir;

    private static SourceResult result(int n) {
        return new SourceResult("s3", "Cloud storage", SourceResult.OK, n, "2026-12-09T03:00:00Z", 10L,
                "2026-12-09T12:00:" + String.format("%02d", n % 60) + "Z", null);
    }

    @Test
    void keepsTheLastThirtyChecksNewestFirst() throws Exception {
        BackupSourceStore store = new BackupSourceStore(dir.resolve("state.json"));
        for (int i = 1; i <= 35; i++) {
            store.record(result(i));
        }
        BackupSourceStore.Entry e = store.read().get("s3");
        assertEquals(35, e.last().count());
        assertEquals(30, e.history().size());
        assertEquals(35, e.history().get(0).count());
        assertEquals(6, e.history().get(29).count());
    }

    @Test
    void writesOneStateSectionAndNoSecrets() throws Exception {
        Path state = dir.resolve("state.json");
        BackupSourceStore store = new BackupSourceStore(state);
        store.record(new SourceResult("s3", "Cloud storage", SourceResult.ERROR, 0, null, null,
                "2026-12-09T12:00:00Z", S3SourceCheck.ERR_REFUSED_KEYS));
        JsonObject doc = StateManager.loadStateObject(state);
        assertTrue(doc.has("backup_sources"));
        JsonObject last = doc.getAsJsonObject("backup_sources").getAsJsonObject("s3").getAsJsonObject("last");
        assertEquals("refused_keys", last.get("error_code").getAsString());
        assertFalse(last.has("newest_at"));
    }

    @Test
    void forgetRemovesOneSourceAndLeavesTheRest() throws Exception {
        BackupSourceStore store = new BackupSourceStore(dir.resolve("state.json"));
        store.record(result(1));
        store.record(new SourceResult("other", "Other", SourceResult.EMPTY, 0, null, null, "2026-12-09T12:00:00Z", null));
        store.forget("s3");
        Map<String, BackupSourceStore.Entry> now = store.read();
        assertFalse(now.containsKey("s3"));
        assertTrue(now.containsKey("other"));
        store.forget("never-there");
    }
}
