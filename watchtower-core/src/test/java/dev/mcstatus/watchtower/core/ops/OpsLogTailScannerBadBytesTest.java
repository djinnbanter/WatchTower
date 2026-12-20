package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class OpsLogTailScannerBadBytesTest {

    @Test
    void badBytesInTheTailAreReported() throws Exception {
        CollectionWarnings.drainInto(new JsonObject());
        OpsLogTailScanner.scanTail("../samples/collect/bad-bytes/server", 2000, 100, Instant.now());
        JsonObject staging = new JsonObject();
        CollectionWarnings.drainInto(staging);
        assertEquals(1, staging.getAsJsonArray("collection_warnings").size());
        assertTrue(staging.getAsJsonArray("collection_warnings").get(0).getAsString().contains("3 unreadable"));
    }
}
