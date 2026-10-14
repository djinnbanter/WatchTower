package dev.mcstatus.watchtower.core.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class PerformanceRollupWriterTest {

    @TempDir
    Path temp;

    @Test
    void backfillFromLiveHistory_bucketsMinutes() throws Exception {
        PerformanceRollupWriter writer = new PerformanceRollupWriter();
        writer.configure(temp.resolve("rollups.json"), 90, true);

        JsonObject live = new JsonObject();
        JsonObject series = new JsonObject();
        JsonArray mspt = new JsonArray();
        JsonArray tps = new JsonArray();
        long base = Instant.now().getEpochSecond() - 120;
        base = base - (base % 60);
        for (int i = 0; i < 120; i++) {
            JsonObject m = new JsonObject();
            m.addProperty("t", Instant.ofEpochSecond(base + i).toString());
            m.addProperty("v", 40.0 + (i % 3));
            mspt.add(m);
            JsonObject t = new JsonObject();
            t.addProperty("t", Instant.ofEpochSecond(base + i).toString());
            t.addProperty("v", 19.0 + (i % 2) * 0.5);
            tps.add(t);
        }
        series.add("mspt", mspt);
        series.add("tps", tps);
        live.add("series", series);

        int added = writer.backfillFromLiveHistory(live, 19.5);
        assertEquals(2, added);
        JsonObject api = writer.buildApiResponse(1);
        assertTrue(api.get("summary").getAsJsonObject().get("sample_minutes").getAsInt() >= 2);
    }

    @Test
    void buildApiResponse_disabledWhenOff() {
        PerformanceRollupWriter writer = new PerformanceRollupWriter();
        writer.configure(null, 90, false);
        JsonObject api = writer.buildApiResponse(24);
        assertFalse(api.get("enabled").getAsBoolean());
    }

    private static JsonObject row(Instant minute, double tps) {
        JsonObject r = new JsonObject();
        r.addProperty("ts", minute.toString());
        r.addProperty("tps_avg", tps);
        return r;
    }

    @Test
    void flushWritesThroughATempFileAndLeavesAValidDocument() throws Exception {
        Path file = temp.resolve("rollups.json");
        PerformanceRollupWriter writer = new PerformanceRollupWriter();
        writer.configure(file, 90, true);
        Instant base = Instant.ofEpochSecond((Instant.now().getEpochSecond() / 60) * 60 - 600);
        for (int i = 0; i < 5; i++) {
            writer.appendRow(row(base.plusSeconds(60L * i), 20.0));
        }
        writer.flushToDisk();
        writer.flushToDisk();

        assertTrue(java.nio.file.Files.isRegularFile(file));
        assertFalse(java.nio.file.Files.exists(temp.resolve("rollups.json.tmp")), "temp file must be moved into place");
        JsonObject root = com.google.gson.JsonParser
                .parseString(java.nio.file.Files.readString(file)).getAsJsonObject();
        assertEquals(5, root.getAsJsonArray("rows").size());
        assertEquals(90, root.get("retention_days").getAsInt());

        PerformanceRollupWriter reloaded = new PerformanceRollupWriter();
        reloaded.configure(file, 90, true);
        reloaded.loadFromDisk();
        assertEquals(5, reloaded.loadRowsForHours(1).size());
    }

    @Test
    void aSecondRowForTheSameMinuteReplacesTheFirst() {
        PerformanceRollupWriter writer = new PerformanceRollupWriter();
        writer.configure(temp.resolve("rollups.json"), 90, true);
        Instant base = Instant.ofEpochSecond((Instant.now().getEpochSecond() / 60) * 60 - 600);
        writer.appendRow(row(base, 20.0));
        writer.appendRow(row(base.plusSeconds(60), 19.0));
        writer.appendRow(row(base.plusSeconds(60), 12.0));
        // An older minute arriving late must replace its earlier copy too, not duplicate it.
        writer.appendRow(row(base, 15.0));

        var rows = writer.loadRowsForHours(1);
        assertEquals(2, rows.size());
        long forBase = rows.stream().filter(r -> base.toString().equals(r.get("ts").getAsString())).count();
        assertEquals(1, forBase);
        double latestMinuteTps = rows.stream()
                .filter(r -> base.plusSeconds(60).toString().equals(r.get("ts").getAsString()))
                .findFirst().orElseThrow().get("tps_avg").getAsDouble();
        assertEquals(12.0, latestMinuteTps);
    }

    @Test
    void rowsOlderThanRetentionAreDroppedOnLoadAndAppend() {
        PerformanceRollupWriter writer = new PerformanceRollupWriter();
        writer.configure(temp.resolve("rollups.json"), 1, true);
        Instant now = Instant.ofEpochSecond((Instant.now().getEpochSecond() / 60) * 60);
        writer.appendRow(row(now.minusSeconds(3L * 86400), 20.0));
        writer.appendRow(row(now.minusSeconds(60), 20.0));
        assertEquals(1, writer.loadRowsForHours(24).size());
    }

    @Test
    void fileIsWrittenWithoutIndentation() throws Exception {
        Path file = temp.resolve("rollups.json");
        PerformanceRollupWriter writer = new PerformanceRollupWriter();
        writer.configure(file, 90, true);
        Instant now = Instant.ofEpochSecond((Instant.now().getEpochSecond() / 60) * 60);
        writer.appendRow(row(now.minusSeconds(120), 19.0));
        writer.appendRow(row(now.minusSeconds(60), 20.0));
        writer.flushToDisk();

        String text = java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(text.contains("\n "), "no indented lines");
        assertTrue(text.endsWith(System.lineSeparator()));
        var rows = PerformanceRollupWriter.loadRowsFromFile(file, 1);
        assertEquals(2, rows.size());
        assertEquals(writer.loadRowsForHours(1), rows);
    }
}
