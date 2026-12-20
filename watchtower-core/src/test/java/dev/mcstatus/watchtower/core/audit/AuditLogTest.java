package dev.mcstatus.watchtower.core.audit;

import dev.mcstatus.watchtower.core.auth.AccountRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AuditLogTest {
    @TempDir
    Path tempDir;

    @Test
    void appendThenReadReturnsNewestFirst() {
        Path log = tempDir.resolve("audit-log.jsonl");
        AuditLog.append(log, AuditEvent.of("settings_changed", "ella", "acc_1", AccountRole.OWNER,
                "tps_warn", "19.5 -> 18.5", "10.0.0.4", "ok"));
        AuditLog.append(log, AuditEvent.of("issue_acked", "marco", "acc_2", AccountRole.ADMIN,
                "DISK_LOW", null, "10.0.0.9", "ok"));

        List<AuditEvent> rows = AuditLog.read(log, 10);

        assertEquals(2, rows.size());
        assertEquals("issue_acked", rows.get(0).event());
        assertEquals("marco", rows.get(0).actor());
        assertEquals("settings_changed", rows.get(1).event());
        assertEquals("19.5 -> 18.5", rows.get(1).detail());
    }

    @Test
    void readHonoursLimit() {
        Path log = tempDir.resolve("audit-log.jsonl");
        for (int i = 0; i < 5; i++) {
            AuditLog.append(log, AuditEvent.of("api_write", "ella", "acc_1", AccountRole.OWNER,
                    "POST /api/mods/scan", null, "10.0.0.4", "ok"));
        }
        assertEquals(2, AuditLog.read(log, 2).size());
    }

    @Test
    void appendPrunesBeyondMaxEntries() throws Exception {
        Path log = tempDir.resolve("audit-log.jsonl");
        for (int i = 0; i < AuditLog.MAX_ENTRIES + 25; i++) {
            AuditLog.append(log, AuditEvent.of("api_write", "ella", "acc_1", AccountRole.OWNER,
                    "POST /api/crashes/scan", "n=" + i, "10.0.0.4", "ok"));
        }
        assertEquals(AuditLog.MAX_ENTRIES, Files.readAllLines(log).size());
        // Oldest rows are the ones dropped.
        assertEquals("n=" + (AuditLog.MAX_ENTRIES + 24), AuditLog.read(log, 1).get(0).detail());
    }

    @Test
    void appendDropsRowsOlderThanRetention() throws Exception {
        Path log = tempDir.resolve("audit-log.jsonl");
        String stale = "{\"at\":\"" + Instant.now().minus(RETENTION_PLUS, ChronoUnit.DAYS)
                + "\",\"event\":\"login_ok\",\"actor\":\"ghost\",\"result\":\"ok\"}";
        Files.writeString(log, stale + System.lineSeparator());

        AuditLog.append(log, AuditEvent.of("login_ok", "ella", "acc_1", AccountRole.OWNER,
                null, null, "10.0.0.4", "ok"));

        List<AuditEvent> rows = AuditLog.read(log, 10);
        assertEquals(1, rows.size());
        assertEquals("ella", rows.get(0).actor());
    }

    @Test
    void corruptLinesAreSkippedNotFatal() throws Exception {
        Path log = tempDir.resolve("audit-log.jsonl");
        Files.writeString(log, "not json at all" + System.lineSeparator());
        AuditLog.append(log, AuditEvent.of("logout", "ella", "acc_1", AccountRole.OWNER,
                null, null, "10.0.0.4", "ok"));

        List<AuditEvent> rows = AuditLog.read(log, 10);
        assertEquals(1, rows.size());
        assertEquals("logout", rows.get(0).event());
    }

    @Test
    void readMissingFileReturnsEmpty() {
        assertTrue(AuditLog.read(tempDir.resolve("nope.jsonl"), 10).isEmpty());
    }

    private static String drainedWarnings() {
        com.google.gson.JsonObject staging = new com.google.gson.JsonObject();
        dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings.drainInto(staging);
        return staging.has("collection_warnings") ? staging.get("collection_warnings").toString() : "";
    }

    @Test
    void unreadableLinesSurvivePrune() throws Exception {
        Path log = tempDir.resolve("audit-log.jsonl");
        String now = Instant.now().toString();
        String stale = "{\"at\":\"" + Instant.now().minus(RETENTION_PLUS, ChronoUnit.DAYS)
                + "\",\"event\":\"login_ok\",\"actor\":\"ghost\",\"result\":\"ok\"}";
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            text.append("{\"at\":\"").append(now).append("\",\"event\":\"api_write\",\"actor\":\"a").append(i)
                    .append("\",\"result\":\"ok\"}").append(System.lineSeparator());
        }
        text.append("garbage here").append(System.lineSeparator());
        text.append(stale).append(System.lineSeparator());
        Files.writeString(log, text.toString());

        AuditLog.append(log, AuditEvent.of("logout", "ella", "acc_1", AccountRole.OWNER,
                null, null, "10.0.0.4", "ok"));

        List<String> lines = Files.readAllLines(log);
        assertTrue(lines.contains("garbage here"), lines.toString());
        assertFalse(lines.stream().anyMatch(l -> l.contains("ghost")), "the expired row is dropped");
        assertEquals(4, AuditLog.read(log, 10).size());
    }

    @Test
    void writeFailureRaisesAWarning() throws Exception {
        drainedWarnings();
        Path blocker = tempDir.resolve("not-a-folder");
        Files.writeString(blocker, "x");
        Path log = blocker.resolve("audit-log.jsonl");
        AuditEvent event = AuditEvent.of("logout", "ella", "acc_1", AccountRole.OWNER, null, null, "10.0.0.4", "ok");

        AuditLog.append(log, event);

        String first = drainedWarnings();
        assertTrue(first.contains("The audit log could not be written"), first);
        for (int i = 0; i < 10; i++) {
            AuditLog.append(log, event);
        }
        String again = drainedWarnings();
        int hits = again.split("The audit log could not be written", -1).length - 1;
        assertEquals(1, hits, again);
    }

    @Test
    void successRaisesNothing() {
        drainedWarnings();
        AuditLog.append(tempDir.resolve("audit-log.jsonl"), AuditEvent.of("logout", "ella", "acc_1",
                AccountRole.OWNER, null, null, "10.0.0.4", "ok"));
        assertEquals("", drainedWarnings());
    }

    private static String recentRow(String actor) {
        return "{\"at\":\"" + Instant.now() + "\",\"event\":\"api_write\",\"actor\":\"" + actor + "\",\"result\":\"ok\"}";
    }

    @Test
    void anInvalidByteDoesNotStopRetention() throws Exception {
        drainedWarnings();
        Path log = tempDir.resolve("audit-log.jsonl");
        String stale = "{\"at\":\"" + Instant.now().minus(RETENTION_PLUS, ChronoUnit.DAYS)
                + "\",\"event\":\"login_ok\",\"actor\":\"ghost\",\"result\":\"ok\"}";
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write((recentRow("before") + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        out.write(new byte[] {'x', (byte) 0xC3, '\n'});
        out.write((stale + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Files.write(log, out.toByteArray());

        AuditLog.append(log, AuditEvent.of("logout", "ella", "acc_1", AccountRole.OWNER, null, null, "10.0.0.4", "ok"));

        assertEquals("", drainedWarnings());
        String text = Files.readString(log, java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(text.contains("ghost"), "the expired row is dropped");
        assertTrue(text.contains("before"));
        assertEquals(2, AuditLog.read(log, 10).size(), "the rows around the bad byte can still be read");
    }

    @Test
    void anInvalidByteDoesNotStopTheCap() throws Exception {
        Path log = tempDir.resolve("audit-log.jsonl");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(new byte[] {'x', (byte) 0xC3, '\n'});
        for (int i = 0; i < AuditLog.MAX_ENTRIES + 50; i++) {
            out.write((recentRow("n" + i) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Files.write(log, out.toByteArray());

        AuditLog.append(log, AuditEvent.of("logout", "ella", "acc_1", AccountRole.OWNER, null, null, "10.0.0.4", "ok"));

        assertEquals(AuditLog.MAX_ENTRIES, Files.readAllLines(log, java.nio.charset.StandardCharsets.UTF_8).size());
    }

    @Test
    void theCapCountsKeptGarbageLines() throws Exception {
        Path log = tempDir.resolve("audit-log.jsonl");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < AuditLog.MAX_ENTRIES + 30; i++) {
            text.append("garbage ").append(i).append(System.lineSeparator());
        }
        Files.writeString(log, text.toString());

        AuditLog.append(log, AuditEvent.of("logout", "ella", "acc_1", AccountRole.OWNER, null, null, "10.0.0.4", "ok"));

        List<String> lines = Files.readAllLines(log);
        assertEquals(AuditLog.MAX_ENTRIES, lines.size());
        assertTrue(lines.get(lines.size() - 1).contains("logout"), "the new row is the newest line");
        assertFalse(lines.contains("garbage 0"), "the oldest garbage line is dropped first");
    }

    @Test
    void aFailureWarningNeverCarriesTheRawExceptionText() throws Exception {
        drainedWarnings();
        Path log = tempDir.resolve("audit-log.jsonl");
        AuditLog.pruneFailureForTest = new java.io.IOException("C:/secret/folder/audit-log.jsonl: boom");
        try {
            AuditLog.append(log, AuditEvent.of("logout", "ella", "acc_1", AccountRole.OWNER, null, null, "10.0.0.4", "ok"));
        } finally {
            AuditLog.pruneFailureForTest = null;
        }
        String warnings = drainedWarnings();
        assertTrue(warnings.contains("old rows could not be cleared"), warnings);
        assertFalse(warnings.contains("secret"), warnings);
        assertFalse(warnings.contains("boom"), warnings);
        assertTrue(warnings.contains("the disk reported an error"), warnings);
    }

    @Test
    void aPruneFailureHasItsOwnText() throws Exception {
        drainedWarnings();
        Path log = tempDir.resolve("audit-log.jsonl");
        AuditLog.pruneFailureForTest = new java.io.IOException("disk is full");
        try {
            AuditLog.append(log, AuditEvent.of("logout", "ella", "acc_1", AccountRole.OWNER, null, null, "10.0.0.4", "ok"));
        } finally {
            AuditLog.pruneFailureForTest = null;
        }
        String warnings = drainedWarnings();
        assertTrue(warnings.contains("old rows could not be cleared"), warnings);
        assertFalse(warnings.contains("could not be written"), warnings);
        assertTrue(Files.readString(log).contains("logout"), "the row itself was written");
    }

    private static final long RETENTION_PLUS = AuditLog.RETENTION_DAYS + 1L;
}
