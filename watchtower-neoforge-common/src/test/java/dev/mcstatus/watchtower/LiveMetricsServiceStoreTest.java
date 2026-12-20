package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.JsonMetricsStore;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveMetricsServiceStoreTest {

    @Test
    void serviceUsesTheStoreItWasBuiltWith() {
        InMemoryMetricsStore memory = new InMemoryMetricsStore();
        assertSame(memory, new LiveMetricsService(memory).metrics());
    }

    @Test
    void defaultServiceUsesAJsonStore() {
        assertInstanceOf(JsonMetricsStore.class, LiveMetricsService.get().metrics());
    }

    @Test
    void liveResponseComesFromTheStore() {
        InMemoryMetricsStore memory = new InMemoryMetricsStore();
        memory.configureLive(1, 24, 30, null);
        JsonObject snap = new JsonObject();
        snap.addProperty("tps", 19.25);
        snap.addProperty("mspt", 31.5);
        snap.addProperty("players_online", 4);
        memory.appendLive(snap);

        JsonObject body = new LiveMetricsService(memory).getLiveResponse();

        assertEquals(snap, body.getAsJsonObject("latest"));
    }

    @Test
    void systemReadingAddsOnePointPerSlowSeries() {
        InMemoryMetricsStore memory = new InMemoryMetricsStore();
        memory.configureLive(1, 24, 30, null);
        LiveMetricsService service = new LiveMetricsService(memory);
        long epoch = java.time.Instant.now().getEpochSecond() - 5;

        service.recordSystemBasics(new JsonObject(), epoch);
        JsonObject none = memory.liveSamplesForMinutes(5, 100);
        for (String name : new String[] {"mem_available_gb", "mem_used_gb", "mem_total_gb", "disk_use_pct"}) {
            assertEquals(0, none.getAsJsonArray(name).size(), name);
        }

        JsonObject sys = new JsonObject();
        sys.addProperty("mem_available_gb", 8.5);
        sys.addProperty("mem_used_gb", 7.5);
        sys.addProperty("mem_total_gb", 16.0);
        sys.addProperty("disk_use_pct", 41.0);
        service.recordSystemBasics(sys, epoch);
        JsonObject samples = memory.liveSamplesForMinutes(5, 100);
        for (String name : new String[] {"mem_available_gb", "mem_used_gb", "mem_total_gb", "disk_use_pct"}) {
            assertEquals(1, samples.getAsJsonArray(name).size(), name);
        }
    }

    @Test
    void entitySnapshotBeforeAnyCensusIsUnknown() throws Exception {
        LiveMetricsService service = new LiveMetricsService(new InMemoryMetricsStore());
        LiveMetricsService.EntitySnapshot snap = assertDoesNotThrow(service::entitySnapshot);
        assertEquals(-1L, snap.entities());

        String text = Files.readString(
                Path.of("src/main/java/dev/mcstatus/watchtower/LiveMetricsService.java"),
                StandardCharsets.UTF_8);
        String body = method(text, "public EntitySnapshot entitySnapshot()");
        assertFalse(body.contains("collectSampleLight"));
        assertFalse(body.contains("collectWorldCensus"));
    }

    @Test
    void lightScanHidesStaleCensusRows() {
        LiveMetricsService service = new LiveMetricsService(new InMemoryMetricsStore());
        JsonObject census = censusRow("minecraft:overworld", 100, 50);
        service.publishEntityScanForTest(100, 50, census, true);
        LiveMetricsService.EntitySnapshot fromCensus = service.entitySnapshot();
        assertNotNull(fromCensus.census());
        assertEquals(100L, fromCensus.entities());
        assertEquals(50L, fromCensus.chunks());

        service.publishEntityScanForTest(12, 3, census, false);
        LiveMetricsService.EntitySnapshot fromLight = service.entitySnapshot();
        assertNull(fromLight.census());
        assertEquals(12L, fromLight.entities());
        assertEquals(3L, fromLight.chunks());
        assertNotNull(service.latestWorldCensus());
    }

    @Test
    void lightScanKeepsItsOwnDimensionRows() {
        LiveMetricsService service = new LiveMetricsService(new InMemoryMetricsStore());
        service.publishEntityScanForTest(100, 50, censusRow("minecraft:overworld", 100, 50), true);
        assertTrue(service.entitySnapshot().lightDimensions().isEmpty(),
                "after a census the rows come from the census");

        service.publishLightScanForTest(12, 3, java.util.List.of(
                new dev.mcstatus.watchtower.runtime.WatchtowerSample.DimensionSample(
                        "minecraft:overworld", 20.0, 10.0, 12, 3)));
        LiveMetricsService.EntitySnapshot fromLight = service.entitySnapshot();
        assertNull(fromLight.census(), "older census rows are not paired with the light totals");
        assertEquals(1, fromLight.lightDimensions().size(),
                "the minute snapshot still gets dimension rows after a light count");
        assertEquals(12L, fromLight.lightDimensions().get(0).entities());
        assertEquals(12L, fromLight.entities());
    }

    @Test
    void censusTotalsComeFromTheCensusObject() {
        LiveMetricsService service = new LiveMetricsService(new InMemoryMetricsStore());
        JsonObject census = censusRow("minecraft:the_nether", 80, 9);
        service.publishEntityScanForTest(1, 1, census, true);
        LiveMetricsService.EntitySnapshot snap = service.entitySnapshot();
        assertEquals(80L, snap.entities());
        assertEquals(9L, snap.chunks());
        assertEquals(80L, snap.census().getAsJsonArray("dimensions").get(0).getAsJsonObject()
                .get("entities").getAsLong());
    }

    private static JsonObject censusRow(String id, long entities, long chunks) {
        JsonObject row = new JsonObject();
        row.addProperty("id", id);
        row.addProperty("entities", entities);
        row.addProperty("loaded_chunks", chunks);
        JsonArray dimensions = new JsonArray();
        dimensions.add(row);
        JsonObject census = new JsonObject();
        census.add("dimensions", dimensions);
        return census;
    }

    @Test
    void logLinesMatchTheSpec() {
        assertEquals(
                "Chart history and minute summaries are being saved in the database.",
                LiveMetricsService.SQLITE_BIND_LOG);
        assertEquals(
                "LIVE_RAW_HOURS is %d. This server keeps %d hours of full chart detail.",
                LiveMetricsService.LIVE_RAW_HOURS_CLAMP_LOG);
    }

    private static String method(String text, String signature) {
        int start = text.indexOf(signature);
        assertTrue(start >= 0, "missing " + signature);
        int brace = text.indexOf('{', start);
        int depth = 0;
        for (int i = brace; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        throw new AssertionError("unclosed " + signature);
    }
}
