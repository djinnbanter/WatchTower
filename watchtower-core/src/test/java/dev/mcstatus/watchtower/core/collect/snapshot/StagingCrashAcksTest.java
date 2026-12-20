package dev.mcstatus.watchtower.core.collect.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A state file that is set but cannot be read must show up as a collection warning, not vanish. */
class StagingCrashAcksTest {

    @TempDir
    Path tmp;

    @Test
    void unreadableStateFileRaisesACollectionWarning() throws Exception {
        // A path the file system rejects outright: the read throws before any file is touched.
        String state = "state\u0000.json";
        JsonObject staging = new JsonObject();
        assertNull(StagingBuilder.crashAcks(state, staging));
        assertTrue(staging.has("collection_warnings"), staging.toString());
        String warning = staging.getAsJsonArray("collection_warnings").get(0).getAsString();
        assertTrue(warning.contains("crash review state"), warning);
    }

    @Test
    void noStateFileRaisesNothing() {
        JsonObject staging = new JsonObject();
        assertNull(StagingBuilder.crashAcks(null, staging));
        assertNull(StagingBuilder.crashAcks(" ", staging));
        assertEquals(false, staging.has("collection_warnings"));
    }

    @Test
    void readableStateFileReturnsAcksAndRaisesNothing() throws Exception {
        Path state = tmp.resolve("state.json");
        Files.writeString(state, "{\"acknowledged_crashes\":{\"a.txt\":{}}}");
        JsonObject staging = new JsonObject();
        assertNotNull(StagingBuilder.crashAcks(state.toString(), staging));
        assertEquals(false, staging.has("collection_warnings"));
    }
}
