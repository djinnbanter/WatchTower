package dev.mcstatus.watchtower.core.collect.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** R53 T4a: level-name aware dimension storage scan, each folder walked once. Fixture: samples/collect/level-name-space-folder. */
class DimensionStorageLevelNameTest {

    private static final Path FIX = Path.of("..", "samples", "collect", "level-name-space-folder");

    @TempDir
    Path temp;

    /** Counting stand-in for du: sums file sizes and counts calls per path. */
    private static final class CountingDu implements Function<String, Long> {
        final Map<String, Integer> calls = new HashMap<>();

        @Override
        public Long apply(String path) {
            calls.merge(Path.of(path).normalize().toString(), 1, Integer::sum);
            try (Stream<Path> walk = Files.walk(Path.of(path))) {
                return walk.filter(Files::isRegularFile).mapToLong(p -> {
                    try {
                        return Files.size(p);
                    } catch (IOException e) {
                        return 0L;
                    }
                }).sum();
            } catch (IOException e) {
                return null;
            }
        }
    }

    private static int count(JsonArray dims, String id) {
        int n = 0;
        for (var el : dims) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                n++;
            }
        }
        return n;
    }

    private void vanillaTree() throws IOException {
        Files.createDirectories(temp.resolve("world/DIM-1"));
        Files.createDirectories(temp.resolve("world/DIM1"));
        Files.writeString(temp.resolve("world/level.dat"), "O".repeat(8192));
        Files.writeString(temp.resolve("world/DIM-1/level.dat"), "N".repeat(4096));
        Files.writeString(temp.resolve("world/DIM1/level.dat"), "E".repeat(2048));
    }

    @Test
    void overworldCountedOnce() throws Exception {
        vanillaTree();
        CountingDu du = new CountingDu();
        JsonObject storage = DimensionStorageScanner.scan(temp.toString(), true, du);
        assertEquals(1, count(storage.getAsJsonArray("by_dimension"), "overworld"));
        assertEquals(8192 + 4096 + 2048, storage.get("world_bytes").getAsLong(),
                "world_bytes is du(world), nested dimensions included once");
    }

    @Test
    void worldWalkedOnce() throws Exception {
        vanillaTree();
        CountingDu du = new CountingDu();
        DimensionStorageScanner.scan(temp.toString(), true, du);
        assertEquals(1, du.calls.get(temp.resolve("world").normalize().toString()),
                "the world folder is measured once, not once per use");
    }

    @Test
    void levelNameWithSpaceAndFolder() {
        Path server = FIX.toAbsolutePath().normalize();
        CountingDu du = new CountingDu();
        JsonObject storage = DimensionStorageScanner.scan(server.toString(), true, du);
        assertTrue(storage.has("by_dimension"), "a level-name other than world must still be scanned");
        JsonArray dims = storage.getAsJsonArray("by_dimension");
        assertEquals(1, count(dims, "overworld"));
        JsonObject ow = null;
        for (var el : dims) {
            if ("overworld".equals(el.getAsJsonObject().get("id").getAsString())) {
                ow = el.getAsJsonObject();
            }
        }
        assertEquals("worlds/main pack", ow.get("path").getAsString());
    }

    @Test
    void dimensionsUnderLevelNameCountedOnce() {
        Path server = FIX.toAbsolutePath().normalize();
        CountingDu du = new CountingDu();
        JsonObject storage = DimensionStorageScanner.scan(server.toString(), true, du);
        JsonArray dims = storage.getAsJsonArray("by_dimension");
        assertEquals(1, count(dims, "nether"));
        assertEquals(1, count(dims, "end"));
        long expected = 0;
        for (String f : new String[]{"level.dat", "DIM-1/level.dat", "DIM1/level.dat"}) {
            try {
                expected += Files.size(server.resolve("worlds/main pack").resolve(f));
            } catch (IOException e) {
                fail(e);
            }
        }
        assertEquals(expected, storage.get("world_bytes").getAsLong());
        // the "worlds" folder is already a world card, not an "other folder"
        JsonArray other = storage.has("by_other") ? storage.getAsJsonArray("by_other") : new JsonArray();
        for (var el : other) {
            assertNotEquals("other:worlds", el.getAsJsonObject().get("id").getAsString());
        }
    }
}
