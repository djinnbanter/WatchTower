package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.ScorecardBuilder;
import dev.mcstatus.watchtower.core.collect.JvmHealthCollector;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthScanJob;
import dev.mcstatus.watchtower.core.collect.WatchtowerSnapshotLoader;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.OverviewMetaBuilder;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.storage.SwappableStores.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The six readers that degrade a stopped world catch only the stopped refusal. Any other
 * {@link IllegalStateException} from a store is a bug and must reach the caller, as it did before stopped stores were handled.
 */
class StoppedOnlyCatchesTest {

    private static final String OTHER = "not the stop";

    @TempDir
    Path server;

    private StorageHandle handle;

    @AfterEach
    void closeHandle() {
        if (handle != null) {
            handle.close();
        }
    }

    /** A store of {@code type} whose every method throws an ISE with {@code message}. */
    @SuppressWarnings("unchecked")
    private static <T> T throwing(Class<T> type, String message) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return method.getName().equals("equals") ? proxy == args[0] : System.identityHashCode(proxy);
            }
            throw new IllegalStateException(message);
        });
    }

    private void withOther(Kind kind, Class<?> type) {
        handle = StorageHandles.of(server);
        handle.install(kind, throwing(type, OTHER));
    }

    private void stopped() {
        handle = StorageHandles.of(server);
        handle.close();
    }

    private static void assertOtherPropagates(org.junit.jupiter.api.function.Executable call) {
        IllegalStateException e = assertThrows(IllegalStateException.class, call);
        assertEquals(OTHER, e.getMessage());
    }

    // snapshot loader

    @Test
    void theSnapshotLoaderLetsAnOtherErrorThrough() {
        withOther(Kind.SNAPSHOTS, dev.mcstatus.watchtower.core.collect.SnapshotStore.class);
        assertOtherPropagates(() -> WatchtowerSnapshotLoader.loadWatchtowerSnapshot(server.toString()));
    }

    @Test
    void theSnapshotLoaderReadsAStoppedWorldAsNoSnapshot() {
        stopped();
        assertNull(WatchtowerSnapshotLoader.loadWatchtowerSnapshot(server.toString()));
    }

    // Modrinth lookup (minecraft version from the snapshot)

    @Test
    void theVersionLookupLetsAnOtherErrorThrough() {
        withOther(Kind.SNAPSHOTS, dev.mcstatus.watchtower.core.collect.SnapshotStore.class);
        assertOtherPropagates(() -> ModrinthLookupService.minecraftVersionFromServerDir(server.toString()));
    }

    @Test
    void theVersionLookupReadsAStoppedWorldAsUnknown() {
        stopped();
        assertNull(ModrinthLookupService.minecraftVersionFromServerDir(server.toString()));
    }

    // Modrinth scan facts

    @Test
    void theFactsForLookupLetAnOtherErrorThrough() {
        withOther(Kind.REPORTS, dev.mcstatus.watchtower.core.report.ReportStore.class);
        assertOtherPropagates(() -> ModrinthScanJob.loadFactsForLookup(server.toString(),
                ReportConfig.fromMap(Map.of()), WatchtowerFiles.reportDir(server), noOps()));
    }

    @Test
    void theFactsForLookupFallBackToSyntheticFactsInAStoppedWorld() {
        stopped();
        JsonObject facts = ModrinthScanJob.loadFactsForLookup(server.toString(), ReportConfig.fromMap(Map.of()),
                WatchtowerFiles.reportDir(server), noOps());
        assertEquals(0, facts.getAsJsonObject("optional").getAsJsonArray("mods").size());
        assertEquals("unknown", facts.getAsJsonObject("meta").get("loader").getAsString());
    }

    private static OpsStore noOps() {
        return new dev.mcstatus.watchtower.core.ops.InMemoryOpsStore();
    }

    // JVM health average

    @Test
    void theJvmHealthAverageLetsAnOtherErrorThrough() {
        withOther(Kind.ROLLUPS, dev.mcstatus.watchtower.core.live.RollupSource.class);
        assertOtherPropagates(() -> JvmHealthCollector.averageL1JvmHealth(
                WatchtowerFiles.performanceRollups(server), 24));
    }

    @Test
    void theJvmHealthAverageIsEmptyInAStoppedWorld() {
        stopped();
        assertTrue(JvmHealthCollector.averageL1JvmHealth(WatchtowerFiles.performanceRollups(server), 24).isEmpty());
    }

    // scorecard

    @Test
    void theScorecardLetsAnOtherErrorThrough() {
        withOther(Kind.ROLLUPS, dev.mcstatus.watchtower.core.live.RollupSource.class);
        assertOtherPropagates(() -> ScorecardBuilder.build(new JsonObject(),
                WatchtowerFiles.performanceRollups(server), 18.0, 50.0, 30));
    }

    @Test
    void theScorecardStillBuildsInAStoppedWorld() {
        stopped();
        JsonObject card = ScorecardBuilder.build(new JsonObject(),
                WatchtowerFiles.performanceRollups(server), 18.0, 50.0, 30);
        assertEquals("degraded", card.get("grade").getAsString());
        assertEquals("no_rollup_history", card.getAsJsonArray("grade_reasons").get(0).getAsJsonObject()
                .get("code").getAsString());
        assertEquals(0, card.getAsJsonObject("crashes").get("unreviewed").getAsInt());
    }

    // overview meta (report freshness)

    @Test
    void theOverviewMetaLetsAnOtherErrorThrough() {
        withOther(Kind.REPORTS, dev.mcstatus.watchtower.core.report.ReportStore.class);
        assertOtherPropagates(() -> OverviewMetaBuilder.build(WatchtowerFiles.reportDir(server), server, "bare",
                new JsonObject(), new JsonObject(), "1.0.0-test", ReportConfig.fromMap(Map.of())));
    }

    @Test
    void theOverviewMetaIsNotStaleInAStoppedWorld() {
        stopped();
        JsonObject meta = OverviewMetaBuilder.build(WatchtowerFiles.reportDir(server), server, "bare",
                new JsonObject(), new JsonObject(), "1.0.0-test", ReportConfig.fromMap(Map.of()));
        assertEquals(false, meta.get("stale").getAsBoolean());
    }
}
