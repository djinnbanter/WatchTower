package dev.mcstatus.watchtower.core.collect.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** A log with unreadable bytes is read around them, and the count reaches the collection warnings. */
class UptimeSummaryBadBytesTest {

    @Test
    void badBytesInLatestLogAreReported() {
        CollectionWarnings.drainInto(new JsonObject());
        Path server = Path.of("..", "samples", "collect", "bad-bytes", "server");
        UptimeSummaryBuilder.build(server, new JsonObject());
        JsonObject staging = new JsonObject();
        CollectionWarnings.drainInto(staging);
        assertEquals(1, staging.getAsJsonArray("collection_warnings").size());
        String msg = staging.getAsJsonArray("collection_warnings").get(0).getAsString();
        assertTrue(msg.contains("latest.log") && msg.contains("3 unreadable"), msg);
    }
}
