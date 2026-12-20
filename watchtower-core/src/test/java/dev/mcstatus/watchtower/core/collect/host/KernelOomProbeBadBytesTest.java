package dev.mcstatus.watchtower.core.collect.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class KernelOomProbeBadBytesTest {

    @Test
    void badBytesInAKernelLogTailAreReported() throws Exception {
        CollectionWarnings.drainInto(new JsonObject());
        Path log = Path.of("..", "samples", "collect", "bad-bytes", "server", "logs", "latest.log");
        assertEquals(6, KernelOomProbe.readTail(log, 500).size());
        JsonObject staging = new JsonObject();
        CollectionWarnings.drainInto(staging);
        assertEquals(1, staging.getAsJsonArray("collection_warnings").size());
        assertTrue(staging.getAsJsonArray("collection_warnings").get(0).getAsString().contains("3 unreadable"));
    }
}
