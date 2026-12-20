package dev.mcstatus.watchtower;

import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotWriterTest {

    @TempDir Path temp;

    @Test
    void writeUsesAtomicMoveAndLeavesValidJson() throws Exception {
        Path root = temp.resolve("server");
        ServerContext server = new StubServer(root);
        WatchtowerSample.Sample sample = new WatchtowerSample.Sample(
                12.5,
                19.8,
                0,
                -1,
                -1,
                2,
                List.of(),
                null,
                null,
                List.of(),
                List.of(new WatchtowerSample.ModSample("watchtower", "1.0.0", "WatchTower")));

        SnapshotWriter.write(server, sample);

        Path watchtower = root.resolve("watchtower");
        Path snapshot = watchtower.resolve("snapshot.json");
        Path platform = watchtower.resolve("platform.json");

        assertTrue(Files.isRegularFile(snapshot), "snapshot.json must exist");
        assertTrue(Files.isRegularFile(platform), "platform.json must exist");

        String json = Files.readString(snapshot, StandardCharsets.UTF_8);
        assertDoesNotThrow(() -> JsonParser.parseString(json).getAsJsonObject(),
                "snapshot.json must be valid JSON");

        try (Stream<Path> files = Files.list(watchtower)) {
            assertTrue(files.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")),
                    "no .tmp files must be left behind after atomic write");
        }
    }

    @Test
    void anUncountedModsFolderIsLeftOutInsteadOfWrittenAsZero() throws Exception {
        Path root = temp.resolve("server");
        ServerContext server = new StubServer(root);
        WatchtowerSample.Sample sample = new WatchtowerSample.Sample(
                12.5, 19.8, 0, -1, -1, -1, List.of(), null, null, List.of(), List.of());

        SnapshotWriter.write(server, sample);

        String json = Files.readString(root.resolve("watchtower").resolve("snapshot.json"), StandardCharsets.UTF_8);
        assertFalse(JsonParser.parseString(json).getAsJsonObject().has("mod_count"),
                "a report must fall back to counting mods/ itself, not read a false 0");
    }

    private static final class StubServer implements ServerContext {
        private final Path root;

        StubServer(Path root) {
            this.root = root;
        }

        @Override
        public Path serverDirectory() {
            return root;
        }

        @Override
        public void execute(Runnable task) {
            task.run();
        }

        @Override
        public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) {
            return false;
        }

        @Override
        public boolean isModLoaded(String modId) {
            return false;
        }

        @Override
        public int playerCount() {
            return 0;
        }

        @Override
        public String modId() {
            return "watchtower";
        }

        @Override
        public String modVersion() {
            return "test";
        }

        @Override
        public String minecraftVersion() {
            return "1.21.1";
        }

        @Override
        public Logger logger() {
            return LoggerFactory.getLogger("test");
        }

        @Override
        public WatchtowerSample.Sample collectSample() {
            return null;
        }

        @Override
        public WatchtowerSample.Sample collectSampleLight() {
            return null;
        }

        @Override
        public List<OnlinePlayerView> onlinePlayers() {
            return List.of();
        }

        @Override
        public double smoothedMspt() {
            return 0;
        }

        @Override
        public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, java.time.Instant.EPOCH);
        }
    }
}
