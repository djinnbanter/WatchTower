package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BootStartupProfileBadBytesTest {

    @TempDir
    Path dir;

    @Test
    void badBytesInLatestLogAreReported() throws Exception {
        CollectionWarnings.drainInto(new JsonObject());
        Path logs = Files.createDirectories(dir.resolve("logs"));
        Files.copy(Path.of("..", "samples", "collect", "bad-bytes", "server", "logs", "latest.log"),
                logs.resolve("latest.log"));
        BootStartupProfileScheduler.runOnce(JobsTestKit.server(dir, null));
        JsonObject staging = new JsonObject();
        CollectionWarnings.drainInto(staging);
        assertEquals(1, staging.getAsJsonArray("collection_warnings").size());
        assertTrue(staging.getAsJsonArray("collection_warnings").get(0).getAsString().contains("3 unreadable"));
    }
}
