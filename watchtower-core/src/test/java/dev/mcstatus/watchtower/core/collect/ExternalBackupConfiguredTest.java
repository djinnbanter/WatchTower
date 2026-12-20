package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.collect.panel.ExternalBackupDetector;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** D12 (AMP evidence, 25 Nov 2026): the default heartbeat path alone must not count as a configured external backup. */
class ExternalBackupConfiguredTest {

    private static ReportConfig config(Map<String, String> env) {
        return ReportConfig.fromMap(env);
    }

    @Test
    void noKeyAtAllIsNotConfigured(@TempDir Path dir) {
        ReportConfig c = config(new HashMap<>());
        assertFalse(c.isExternalBackupConfigured());
        assertFalse(ExternalBackupDetector.isConfigured(dir.toString(), c));
        assertEquals("unconfigured", ExternalBackupDetector.read(dir.toString(), c, "file").get("status").getAsString());
    }

    @Test
    void aBlankMarkerIsNotConfigured(@TempDir Path dir) {
        Map<String, String> env = new HashMap<>();
        env.put("BACKUP_EXTERNAL_MARKER", "");
        assertFalse(ExternalBackupDetector.isConfigured(dir.toString(), config(env)));
    }

    @Test
    void aHeartbeatFileAtTheDefaultPathMakesItConfigured(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("watchtower"));
        Files.writeString(dir.resolve("watchtower/backup-heartbeat.json"), "{\"status\":\"success\"}");
        assertTrue(ExternalBackupDetector.isConfigured(dir.toString(), config(new HashMap<>())));
    }

    /** Opus review 28 Nov: the backup status fallback (no backup_external block yet) must agree with the scan. */
    @Test
    void theStatusFallbackSeesTheDefaultPathHeartbeat(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("watchtower"));
        Files.writeString(dir.resolve("watchtower/backup-heartbeat.json"), "{\"status\":\"success\"}");
        Map<String, String> env = new HashMap<>();
        env.put("SERVER_DIR", dir.toString());
        assertTrue(dev.mcstatus.watchtower.core.analyze.BackupStatusResolver
                .resolve(null, null, config(env)).externalConfigured());
    }

    @Test
    void aMarkerTheOwnerSetIsConfiguredEvenWithoutAFile(@TempDir Path dir) {
        Map<String, String> env = new HashMap<>();
        env.put("BACKUP_EXTERNAL_MARKER", "watchtower/my-heartbeat.json");
        ReportConfig c = config(env);
        assertTrue(c.isExternalBackupConfigured());
        assertEquals("missing", ExternalBackupDetector.read(dir.toString(), c, "file").get("status").getAsString());
    }

    @Test
    void aWebhookTokenIsConfigured(@TempDir Path dir) {
        Map<String, String> env = new HashMap<>();
        env.put("BACKUP_WEBHOOK_TOKEN", "secret");
        assertTrue(ExternalBackupDetector.isConfigured(dir.toString(), config(env)));
    }
}
