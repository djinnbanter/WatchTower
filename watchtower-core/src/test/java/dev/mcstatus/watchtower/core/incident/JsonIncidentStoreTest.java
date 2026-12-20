package dev.mcstatus.watchtower.core.incident;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** What is specific to the file adapter. */
class JsonIncidentStoreTest {

    @TempDir
    Path temp;

    private static JsonObject fixedDoc() {
        JsonObject o = new JsonObject();
        o.addProperty("id", "2026-10-15T09-30-00Z");
        o.addProperty("pinned_at", "2026-10-15T10:30:00+01:00");
        o.addProperty("source", "lag_spike");
        o.addProperty("trigger", "tps");
        return o;
    }

    private static JsonObject copy(JsonObject from) {
        return from.deepCopy();
    }

    @Test
    void bytesMatchIncidentWriter() throws Exception {
        Path storeDir = temp.resolve("store");
        Path refDir = temp.resolve("ref");
        JsonObject doc = fixedDoc();

        new JsonIncidentStore(storeDir).write(copy(doc), 100);
        IncidentWriter.write(refDir, copy(doc), 100);

        Path storeFile = storeDir.resolve(doc.get("id").getAsString() + ".json");
        Path refFile = refDir.resolve(doc.get("id").getAsString() + ".json");
        assertArrayEquals(Files.readAllBytes(refFile), Files.readAllBytes(storeFile));

        try (Stream<Path> listed = Files.list(storeDir)) {
            assertFalse(listed.anyMatch(p -> p.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void mtimeOrderNotIdOrder() throws Exception {
        Path incidentsDir = temp.resolve("incidents");
        JsonIncidentStore store = new JsonIncidentStore(incidentsDir);

        store.write(copy(incident("b", "2026-10-15T10:00:01+01:00")), 100);
        store.write(copy(incident("a", "2026-10-15T10:00:02+01:00")), 100);

        Files.setLastModifiedTime(incidentsDir.resolve("b.json"), FileTime.fromMillis(1_000));
        Files.setLastModifiedTime(incidentsDir.resolve("a.json"), FileTime.fromMillis(2_000));

        List<JsonObject> listed = store.listSummaries(10);
        assertEquals("a", listed.get(0).get("id").getAsString());

        store.trim(1);
        listed = store.listSummaries(10);
        assertEquals(1, listed.size());
        assertEquals("a", listed.get(0).get("id").getAsString());
        assertEquals(null, store.load("b"));
    }

    private static JsonObject incident(String id, String pinnedAt) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("pinned_at", pinnedAt);
        return o;
    }

    @Test
    void malformedFileIsSkippedNotFatal() throws Exception {
        Path dir = Files.createDirectories(temp.resolve("bad"));
        Files.writeString(dir.resolve("good.json"), "{\"id\":\"good\",\"source\":\"auto\"}");
        Files.writeString(dir.resolve("broken.json"), "{ nope");
        Files.writeString(dir.resolve("array.json"), "[1]");
        Files.writeString(dir.resolve("noid.json"), "{\"source\":\"auto\"}");
        JsonIncidentStore store = new JsonIncidentStore(dir);

        List<JsonObject> list = store.listSummaries(Integer.MAX_VALUE);

        assertEquals(1, list.size());
        assertEquals("good", list.get(0).get("id").getAsString());
        org.junit.jupiter.api.Assertions.assertNull(store.load("broken"));
    }
}
