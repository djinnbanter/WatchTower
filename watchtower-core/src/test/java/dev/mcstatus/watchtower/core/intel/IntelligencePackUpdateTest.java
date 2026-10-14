package dev.mcstatus.watchtower.core.intel;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntelligencePackUpdateTest {

    @AfterEach
    void clear() {
        IntelligencePackCatalog.clearActive();
    }

    @Test
    void blankAddressSkipsAndDoesNotCallTheSource() throws Exception {
        Path server = tempServer("INTEL_PACK_URL=\n");
        IntelligencePackUpdate.AttemptResult result = IntelligencePackUpdate.attempt(
                server,
                Instant.parse("2026-10-11T12:00:00Z"),
                url -> {
                    throw new AssertionError("source called");
                });
        assertTrue(result.skipped());
        assertFalse(result.applied());
        assertEquals("builtin", result.display().source());
        assertNull(result.display().updatedAt());
        assertEquals(
                "No pack address is set. This server is using the pack that shipped with the mod.",
                result.message());
        assertFalse(Files.exists(WatchtowerFiles.intelActive(server)));
        assertFalse(Files.exists(WatchtowerFiles.intelStatus(server)));
        assertTrue(IntelligencePackUpdate.due(server, Instant.parse("2026-10-11T18:00:00Z")));
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
    }

    @Test
    void fileAddressStoresAParsedPack() throws Exception {
        Path pack = Files.createTempFile("wt-pack", ".json");
        String json = """
                {"pack_id":"published","version":"2","rules":[]}
                """;
        Files.writeString(pack, json);
        Path server = tempServer("INTEL_PACK_URL=" + pack.toUri() + "\n");
        Instant now = Instant.parse("2026-10-11T12:00:00Z");
        IntelligencePackUpdate.AttemptResult result = IntelligencePackUpdate.attempt(
                server, now, IntelligencePackBodies.standard());
        assertTrue(result.applied());
        assertFalse(result.skipped());
        assertEquals("downloaded", result.display().source());
        assertEquals("2026-10-11T12:00:00Z", result.display().updatedAt());
        assertEquals("published", IntelligencePackStore.readActive(server).packId());
        assertEquals(now.toEpochMilli(), IntelligencePackStore.readStatus(server).lastSuccessMs());
    }

    @Test
    void badBodyKeepsThePreviousPack() throws Exception {
        Path server = tempServer("INTEL_PACK_URL=https://packs.example/pack.json\n");
        Instant first = Instant.parse("2026-10-11T12:00:00Z");
        Instant second = Instant.parse("2026-10-11T13:00:00Z");
        String good = """
                {"pack_id":"published","version":"2","rules":[]}
                """;
        IntelligencePackUpdate.attempt(server, first, url -> good.getBytes(StandardCharsets.UTF_8));
        IntelligencePackUpdate.AttemptResult failed = IntelligencePackUpdate.attempt(
                server, second, url -> "not-json".getBytes(StandardCharsets.UTF_8));
        assertFalse(failed.applied());
        assertEquals("The pack check failed. The previous pack is still in use.", failed.message());
        assertEquals("2", IntelligencePackStore.readActive(server).version());
        assertEquals(first.toEpochMilli(), IntelligencePackStore.readStatus(server).lastSuccessMs());
        assertEquals(second.toEpochMilli(), IntelligencePackStore.readStatus(server).lastAttemptMs());
        assertEquals("downloaded", failed.display().source());
        assertEquals("2026-10-11T12:00:00Z", failed.display().updatedAt());
    }

    @Test
    void dueIsFalseUntilADayAfterTheLastAttempt() throws Exception {
        Path server = tempServer("INTEL_PACK_URL=https://packs.example/pack.json\n");
        Instant first = Instant.parse("2026-10-11T12:00:00Z");
        IntelligencePackUpdate.attempt(
                server, first, url -> "not-json".getBytes(StandardCharsets.UTF_8));
        assertFalse(IntelligencePackUpdate.due(server, first.plusSeconds(3600)));
        assertTrue(IntelligencePackUpdate.due(server, first.plusSeconds(86400)));
    }

    @Test
    void loadInstalledClearsCatalogWhenAddressIsBlank() throws Exception {
        String json = """
                {"pack_id":"published","version":"2","rules":[{"id":"a","kind":"issue","enabled_key":"WORLD_PRESSURE_ENABLED","when":{"field":"log.line"},"emit":{"type":"X","summary":"s","fix_steps":["f"]}}]}
                """;
        IntelligencePackCatalog.install(IntelligencePackSchema.parse(json));
        assertEquals(1, IntelligencePackCatalog.activeRules().size());
        Path server = tempServer("INTEL_PACK_URL=\n");
        IntelligencePackUpdate.loadInstalled(server);
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
    }

    @Test
    void loadInstalledReloadsActivePackFromDisk() throws Exception {
        String json = """
                {"pack_id":"published","version":"2","rules":[{"id":"a","kind":"issue","enabled_key":"WORLD_PRESSURE_ENABLED","when":{"field":"log.line"},"emit":{"type":"X","summary":"s","fix_steps":["f"]}}]}
                """;
        Path server = tempServer("INTEL_PACK_URL=https://packs.example/pack.json\n");
        IntelligencePackStore.writeActive(server, json);
        IntelligencePackCatalog.clearActive();
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
        IntelligencePackUpdate.loadInstalled(server);
        assertEquals(1, IntelligencePackCatalog.activeRules().size());
        assertEquals("a", IntelligencePackCatalog.activeRules().get(0).id());
    }

    @Test
    void oversizedBodyKeepsThePreviousPack() throws Exception {
        Path server = tempServer("INTEL_PACK_URL=https://packs.example/pack.json\n");
        Instant first = Instant.parse("2026-10-11T12:00:00Z");
        Instant second = Instant.parse("2026-10-11T13:00:00Z");
        String good = """
                {"pack_id":"published","version":"2","rules":[]}
                """;
        IntelligencePackUpdate.attempt(server, first, url -> good.getBytes(StandardCharsets.UTF_8));
        Path oversized = Files.createTempFile("wt-pack-oversized", ".json");
        byte[] bytes = new byte[IntelligencePackUpdate.MAX_BYTES + 1];
        Arrays.fill(bytes, (byte) '{');
        Files.write(oversized, bytes);
        Path serverWithFile = tempServer("INTEL_PACK_URL=" + oversized.toUri() + "\n");
        IntelligencePackStore.writeActive(serverWithFile, good);
        IntelligencePackStore.writeStatus(
                serverWithFile,
                new IntelligencePackStore.Status(first.toEpochMilli(), first.toEpochMilli()));
        IntelligencePackUpdate.AttemptResult failed = IntelligencePackUpdate.attempt(
                serverWithFile, second, IntelligencePackBodies.standard());
        assertFalse(failed.applied());
        assertEquals("The pack check failed. The previous pack is still in use.", failed.message());
        assertEquals("2", IntelligencePackStore.readActive(serverWithFile).version());
    }

    @Test
    void unsupportedAddressIsAFailedCheck() throws Exception {
        Path server = tempServer("INTEL_PACK_URL=ftp://packs.example/pack.json\n");
        IntelligencePackUpdate.AttemptResult result = IntelligencePackUpdate.attempt(
                server, Instant.parse("2026-10-11T12:00:00Z"), IntelligencePackBodies.standard());
        assertFalse(result.applied());
        assertEquals("The pack check failed. The previous pack is still in use.", result.message());
        assertEquals("builtin", result.display().source());
    }

    private static Path tempServer(String conf) throws Exception {
        Path server = Files.createTempDirectory("wt-intel");
        Path file = WatchtowerFiles.conf(server);
        Files.createDirectories(file.getParent());
        Files.writeString(file, conf);
        return server;
    }
}
