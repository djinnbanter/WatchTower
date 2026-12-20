package dev.mcstatus.watchtower.core.ops.write;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.OpsLogTailScanner;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** MN1 task 6, fix round 1 item 3: a named client-class row is not a mod-error signal. */
class CacheBlocksClientRowTest {

    @Test
    void namedClientRowIsNotAModErrorSignal() {
        JsonArray errors = new JsonArray();
        errors.add(JsonParser.parseString("{\"mod_id\":\"examplemod\",\"total\":4,"
                + "\"by_category\":{\"client_on_server\":4},\"top_category\":\"client_on_server\"}"));
        OpsLogTailScanner.ScanResult scan = new OpsLogTailScanner.ScanResult(Instant.parse("2026-11-01T10:00:00Z"), 0,
                List.of(), errors, List.of(), List.of(), List.of(), List.of(), new JsonObject(), new JsonObject(), false);
        JsonObject block = CacheBlocks.buildRightNowBlock(new JsonObject(), scan, null, null,
                ZonedDateTime.of(2026, 11, 1, 10, 0, 0, 0, ZoneOffset.UTC));
        assertEquals(0, block.getAsJsonArray("signals").size(), block.toString());
    }
}
