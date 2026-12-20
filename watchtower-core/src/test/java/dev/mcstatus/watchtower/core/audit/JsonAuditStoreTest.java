package dev.mcstatus.watchtower.core.audit;

import dev.mcstatus.watchtower.core.auth.AccountRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What is specific to the file adapter. */
class JsonAuditStoreTest {

    @TempDir
    Path temp;

    @Test
    void bytesMatchAuditLog() throws Exception {
        Path storePath = temp.resolve("store-audit.jsonl");
        Path refPath = temp.resolve("ref-audit.jsonl");
        // Relative to now: AuditLog prunes rows older than RETENTION_DAYS on append, and a fixed date drifts out of
        // the window, leaving two empty files that match for the wrong reason.
        String at = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString();
        AuditEvent event = new AuditEvent(
                at,
                "settings_changed",
                "ella",
                "acc_1",
                AccountRole.OWNER.wire(),
                "tps_warn",
                "19.5 -> 18.5",
                "10.0.0.4",
                "ok");

        new JsonAuditStore(storePath).append(event);
        AuditLog.append(refPath, event);

        byte[] ref = Files.readAllBytes(refPath);
        assertTrue(ref.length > 0, "the reference audit log kept no row");
        assertTrue(Files.readString(refPath).contains("\"settings_changed\""), "the reference audit log lost the event");
        assertArrayEquals(ref, Files.readAllBytes(storePath));
    }

    @Test
    void badLineIsSkipped() throws Exception {
        Path log = temp.resolve("audit-log.jsonl");
        String valid = "{\"at\":\"2026-03-15T12:00:00Z\",\"event\":\"logout\",\"actor\":\"ella\","
                + "\"actorId\":\"acc_1\",\"role\":\"owner\",\"result\":\"ok\"}";
        Files.writeString(log, "not json at all" + System.lineSeparator() + valid + System.lineSeparator());

        List<AuditEvent> rows = new JsonAuditStore(log).recent(10);

        assertEquals(1, rows.size());
        assertEquals("logout", rows.get(0).event());
    }

    @Test
    void appendFailureDoesNotThrow() throws Exception {
        Path parentAsFile = temp.resolve("blocker");
        Files.writeString(parentAsFile, "not a directory");
        Path auditPath = parentAsFile.resolve("audit-log.jsonl");

        assertDoesNotThrow(() -> new JsonAuditStore(auditPath).append(
                AuditEvent.of("login_ok", "ella", "acc_1", AccountRole.OWNER, null, null, "10.0.0.4", "ok")));
    }
}
