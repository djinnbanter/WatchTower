package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.RotatedModLogCatchUp;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.runtime.OnlinePlayerView;
import dev.mcstatus.watchtower.runtime.ServerContext;
import dev.mcstatus.watchtower.runtime.WatchtowerSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The rotated-log catch-up reads old archives, so only the always-on job runs it. The dashboard route and the activity
 * scan call the plain {@code scanOpsLog(server)}, which must leave the archives alone.
 */
class OpsScanCatchUpCallSiteTest {

    private static final DateTimeFormatter LOG_TS = DateTimeFormatter.ofPattern("dMMMyyyy HH:mm:ss", Locale.ENGLISH);

    @TempDir
    Path serverDir;

    @BeforeEach
    void reset() {
        FactsCache.resetForTests();
        RotatedModLogCatchUp.resetForTest();
    }

    @AfterEach
    void after() {
        RotatedModLogCatchUp.resetForTest();
    }

    private void archive(String mod) throws Exception {
        Path logs = Files.createDirectories(serverDir.resolve("logs"));
        String line = "[" + LocalDateTime.now(ZoneId.systemDefault()).minusHours(1).format(LOG_TS)
                + "] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Access transformer file "
                + "META-INF/accesstransformer.cfg provided by mod " + mod + " does not exist!\n";
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(logs.resolve("2026-11-21-1.log.gz")))) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void olderArchive(String mod) throws Exception {
        Path file = serverDir.resolve("logs").resolve("2026-11-20-1.log.gz");
        String line = "[" + LocalDateTime.now(ZoneId.systemDefault()).minusHours(5).format(LOG_TS)
                + "] [main/ERROR] [net.neoforged.fml.loading.moddiscovery.ModFile/LOADING]: Access transformer file "
                + "META-INF/accesstransformer.cfg provided by mod " + mod + " does not exist!\n";
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
        }
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 4 * 3_600_000L));
    }

    private static int total(JsonObject doc, String mod) {
        if (!doc.has(OpsCacheSchema.MOD_LOG_ERRORS)) {
            return 0;
        }
        JsonArray rows = doc.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS).getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES);
        for (JsonElement e : rows) {
            if (mod.equals(e.getAsJsonObject().get("mod_id").getAsString())) {
                return e.getAsJsonObject().get("total").getAsInt();
            }
        }
        return 0;
    }

    @Test
    void theJobPathReadsTheArchivesAndTheRoutePathDoesNot() throws Exception {
        archive("pride");
        OpsStore store = StorageHandles.opsStoreForServer(serverDir);

        OpsScanService.scanOpsLog(new Stub(serverDir));
        assertEquals(0, total(store.readDocument(), "pride"), "the route and activity path: no catch-up");

        OpsScanService.scanOpsLog(new Stub(serverDir), false);
        assertEquals(0, total(store.readDocument(), "pride"), "explicit false: no catch-up");

        OpsScanService.scanOpsLog(new Stub(serverDir), true);
        assertEquals(1, total(store.readDocument(), "pride"), "the job path: catch-up ran");

        OpsScanService.scanOpsLog(new Stub(serverDir), true);
        assertEquals(1, total(store.readDocument(), "pride"), "and not twice");
    }

    @Test
    void aRouteScanThatSetsTheCursorBeforeTheFirstJobPassDoesNotMakeItAnUpgrade() throws Exception {
        archive("pride");
        // With a cursor on latest.log the newest rotation is only guessed at; the older one is read in full.
        olderArchive("pride");
        Files.writeString(serverDir.resolve("logs").resolve("latest.log"),
                "[" + LocalDateTime.now(ZoneId.systemDefault()).minusMinutes(5).format(LOG_TS)
                        + "] [main/INFO] [net.minecraft.server.Main/]: Starting\n");
        OpsStore store = StorageHandles.opsStoreForServer(serverDir);

        OpsScanService.scanOpsLog(new Stub(serverDir));
        assertEquals(0, total(store.readDocument(), "pride"), "the route path leaves the archive alone");
        OpsScanService.scanOpsLog(new Stub(serverDir), true);
        assertEquals(1, total(store.readDocument(), "pride"), "a fresh install: the job reads the older archive");
    }

    private static WatchtowerSample.Sample emptySample() {
        return new WatchtowerSample.Sample(
                50, 20, 0, -1, -1, 0, List.of(),
                new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH),
                new WatchtowerSample.HeapMb(100, 200, 512),
                List.of(),
                List.of());
    }

    private static final class Stub implements ServerContext {
        private final Path dir;

        Stub(Path dir) {
            this.dir = dir;
        }

        @Override public Path serverDirectory() { return dir; }
        @Override public void execute(Runnable task) { task.run(); }
        @Override public boolean runSparkCommand(dev.mcstatus.watchtower.runtime.SparkCommand command) { return false; }
        @Override public boolean isModLoaded(String modId) { return false; }
        @Override public int playerCount() { return 0; }
        @Override public String modId() { return "watchtower"; }
        @Override public String modVersion() { return "test"; }
        @Override public String minecraftVersion() { return "1.21.1"; }
        @Override public Logger logger() { return LoggerFactory.getLogger("OpsScanCatchUpCallSiteTest"); }
        @Override public List<OnlinePlayerView> onlinePlayers() { return new ArrayList<>(); }
        @Override public WatchtowerSample.Sample collectSample() { return emptySample(); }
        @Override public WatchtowerSample.Sample collectSampleLight() { return emptySample(); }
        @Override public double smoothedMspt() { return 50; }
        @Override public WatchtowerSample.SessionMspt sessionMspt() {
            return new WatchtowerSample.SessionMspt(0, 0, 0, 0, Instant.EPOCH);
        }
    }
}
