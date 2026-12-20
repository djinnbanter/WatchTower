package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.http.routes.SettingsRoutes;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R12 final fix: the Settings startup check and the ops disk scan read the live limits, the ones the running
 * server installed, and not only the built-in book.
 */
class LiveLimitsReachCommonPathsTest {

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
    }

    /** Installs the shipped book with one limit changed, the way a local book would. */
    private static void installMoved(String name, Object value) {
        Rulebook b = RulebookService.builtinBook();
        Map<String, Object> nums = new LinkedHashMap<>(b.limits());
        nums.put(name, value);
        RulebookRuntime.install(new RulebookService(new Rulebook(b.id(), b.version(), b.rules(), nums, b.lists(),
                b.text(), b.factsRead(), b.minWatchtower(), b.maxWatchtower())));
    }

    private static String compressionVerdict(JsonObject audit) {
        JsonArray rows = audit.getAsJsonArray("properties");
        for (JsonElement el : rows) {
            JsonObject o = el.getAsJsonObject();
            if (o.has("key") && "network-compression-threshold".equals(o.get("key").getAsString())) {
                return o.get("verdict").getAsString();
            }
        }
        throw new AssertionError("no compression row in " + audit);
    }

    @Test
    void theSettingsStartupCheckReadsTheLiveLimits(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("server.properties"), "network-compression-threshold=1500\n",
                StandardCharsets.UTF_8);
        ServerPropertiesReader.Result props = ServerPropertiesReader.read(dir);
        RulebookRuntime.install(RulebookService.builtin());
        assertEquals("consider_lowering", compressionVerdict(SettingsRoutes.configAudit(props, null)));
        RulebookRuntime.clearForTest();
        installMoved("limit.properties.compression.lower_above", 2048);
        assertEquals("fine", compressionVerdict(SettingsRoutes.configAudit(props, null)));
    }

    @Test
    void theOpsDiskScanReadsTheLiveLimits() {
        Instant now = Instant.now();
        List<JsonObject> rows = new ArrayList<>();
        for (int h = 25; h >= 0; h--) {
            JsonObject row = new JsonObject();
            row.addProperty("ts", now.minusSeconds(h * 3600L).toString());
            row.addProperty("disk_free_gb_avg", 40.0 - (25 - h) * 0.5);
            row.addProperty("disk_use_pct_avg", 50.0);
            rows.add(row);
        }
        RulebookRuntime.install(RulebookService.builtin());
        assertEquals("ok", OpsScanService.diskProjection(rows, 27.0, 50.0, 24, 6, 5.0, now)
                .get("confidence").getAsString());
        RulebookRuntime.clearForTest();
        installMoved("limit.disk.projection_ok_hours", 100.0);
        assertEquals("low", OpsScanService.diskProjection(rows, 27.0, 50.0, 24, 6, 5.0, now)
                .get("confidence").getAsString());
    }
}
