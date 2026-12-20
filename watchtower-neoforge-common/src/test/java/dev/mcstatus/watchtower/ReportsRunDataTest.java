package dev.mcstatus.watchtower;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.live.InMemoryMetricsStore;
import dev.mcstatus.watchtower.core.live.PerformanceRollupAccumulator;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportsRunDataTest {

    @TempDir
    Path dir;

    @Test
    void schemaOnlyOpsAndNoRollupsIsNoData() throws Exception {
        InMemoryOpsStore onlyVersion = new InMemoryOpsStore();
        onlyVersion.save(save -> save.document().addProperty("schema_version", 3));
        assertFalse(DashboardHttpServer.reportsRunHasData(onlyVersion, new InMemoryMetricsStore()));
    }

    @Test
    void opsContentOrRollupsHaveData() throws Exception {
        InMemoryOpsStore withSection = new InMemoryOpsStore();
        withSection.save(save -> save.document().addProperty("running_mods", "x"));
        assertTrue(DashboardHttpServer.reportsRunHasData(withSection, new InMemoryMetricsStore()));

        InMemoryMetricsStore withRollup = new InMemoryMetricsStore();
        withRollup.configureRollups(dir.resolve("r.json"), 14, true);
        long minute = Instant.now().getEpochSecond() / 60 * 60;
        PerformanceRollupAccumulator acc = new PerformanceRollupAccumulator();
        acc.addSample(20.0, 18.0, 4, 2.0, 6.0, 30.0, 19.5);
        JsonObject row = acc.finalizeRow(minute);
        withRollup.appendRollup(row);
        assertTrue(DashboardHttpServer.reportsRunHasData(new InMemoryOpsStore(), withRollup));
    }

    @Test
    void onlyReportsRunUsesTheStoreAwareCheck() throws Exception {
        String src = Files.readString(Path.of("src/main/java/dev/mcstatus/watchtower/http/routes/ReportRoutes.java"));
        assertTrue(methodBody(src, "private static void handleReportsRun(").contains("reportsRunHasData("));
        assertFalse(methodBody(src, "private static void handleSupportCompose(").contains("reportsRunHasData("));
    }

    private static String methodBody(String src, String signature) {
        int start = src.indexOf(signature);
        assertTrue(start >= 0, signature);
        int next = src.indexOf("\n    private static void ", start + signature.length());
        return src.substring(start, next < 0 ? src.length() : next);
    }
}
