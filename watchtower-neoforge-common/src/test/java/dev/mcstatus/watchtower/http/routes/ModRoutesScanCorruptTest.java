package dev.mcstatus.watchtower.http.routes;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CorruptedJarScanner;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModRoutesScanCorruptTest {

    @Test
    void scanCorruptBodyHasOnlyCorruptCount() {
        List<CorruptedJarScanner.Hit> hits = List.of(
                new CorruptedJarScanner.Hit("mods/a.jar", "zip", "bad end header", "a", "walk"),
                new CorruptedJarScanner.Hit("mods/b.jar", "zip", "empty", "b", "walk"));
        JsonObject out = ModRoutes.scanCorruptBody(hits, false);
        assertFalse(out.has("scanned"), "old key scanned was removed (R45, 24 Nov)");
        assertTrue(out.has("corrupt_count"));
        assertEquals(2, out.get("corrupt_count").getAsInt());
        assertEquals(2, out.getAsJsonArray("corrupt").size());
        assertEquals(false, out.get("refreshing").getAsBoolean());
    }
    @Test
    void modsScanBodyHasNoNewModErrorCount() {
        com.google.gson.JsonArray errs = new com.google.gson.JsonArray();
        errs.add(new JsonObject());
        errs.add(new JsonObject());
        dev.mcstatus.watchtower.ModsScanCache.Snapshot snap = new dev.mcstatus.watchtower.ModsScanCache.Snapshot(
                java.time.Instant.parse("2026-11-24T10:00:00Z"), errs, List.of(), new com.google.gson.JsonArray());
        JsonObject out = ModRoutes.modsScanBody(new dev.mcstatus.watchtower.ModsScanCache.Answer(snap, false));
        assertFalse(out.has("new_mod_error_count"), "old key new_mod_error_count was removed (R45, 24 Nov)");
        assertEquals(2, out.get("mod_error_count").getAsInt());
    }
}
