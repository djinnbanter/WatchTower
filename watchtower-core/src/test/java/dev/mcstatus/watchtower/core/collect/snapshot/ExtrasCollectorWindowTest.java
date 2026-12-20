package dev.mcstatus.watchtower.core.collect.snapshot;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExtrasCollectorWindowTest {

    private static final Instant NOW = Instant.parse("2026-11-22T10:00:00Z");
    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final DateTimeFormatter SYSLOG = DateTimeFormatter.ofPattern("MMM d HH:mm:ss", Locale.ENGLISH);

    private TimeZone savedZone;

    @BeforeEach
    void saveZone() {
        savedZone = TimeZone.getDefault();
    }

    @AfterEach
    void restoreZone() {
        TimeZone.setDefault(savedZone);
    }

    private static String sysLine(Instant at, String ip) {
        return ZonedDateTime.ofInstant(at, UTC).format(SYSLOG)
                + " host sshd[12]: Failed password for root from " + ip + " port 22 ssh2";
    }

    @Test
    void authLogOldLinesNotCounted() {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            lines.add(sysLine(NOW.minusSeconds(4 * 86400L + i), "203.0.113.9"));
        }
        lines.add(sysLine(NOW.minusSeconds(3600), "203.0.113.10"));
        lines.add(sysLine(NOW.minusSeconds(3500), "203.0.113.11"));
        Set<String> ips = new HashSet<>();
        assertEquals(2, ExtrasCollector.countSshFailuresLines(lines, NOW.minusSeconds(86400), NOW, UTC, ips));
        assertEquals(Set.of("203.0.113.10", "203.0.113.11"), ips);
    }

    @Test
    void syslogTimeAcrossNewYear() {
        Instant now = Instant.parse("2027-01-01T01:00:00Z");
        List<String> lines = List.of(
                "Dec 31 23:30:00 host sshd[1]: Failed password for root from 198.51.100.1 port 22 ssh2");
        // 90 minutes old, so inside a 24 h window; read as the coming Dec 31 it would be 364 days ahead.
        assertEquals(1, ExtrasCollector.countSshFailuresLines(lines, now.minusSeconds(86400), now, UTC, new HashSet<>()));
    }

    @Test
    void isoLinesWindowed() {
        List<String> lines = List.of(
                "2026-11-10T08:00:00+00:00 host sshd[1]: Failed password for root from 198.51.100.2 port 22 ssh2",
                "2026-11-22T09:30:00+00:00 host sshd[1]: Failed password for root from 198.51.100.3 port 22 ssh2");
        assertEquals(1, ExtrasCollector.countSshFailuresLines(lines, NOW.minusSeconds(86400), NOW, UTC, new HashSet<>()));
    }

    @Test
    void lineWithoutTimeSkipped() {
        List<String> lines = List.of("sshd: Failed password for root from 198.51.100.4 port 22 ssh2");
        assertEquals(0, ExtrasCollector.countSshFailuresLines(lines, NOW.minusSeconds(86400), NOW, UTC, new HashSet<>()));
    }

    @Test
    void craftyAuditCountWindowed() {
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"));
        DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss,SSS", Locale.ENGLISH);
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            lines.add("{\"time\":\"" + ZonedDateTime.ofInstant(NOW.minusSeconds(2 * 86400L + i), UTC).format(f)
                    + "\",\"action\":\"login_failed\",\"source_ip\":\"203.0.113.5\"}");
        }
        lines.add("{\"time\":\"" + ZonedDateTime.ofInstant(NOW.minusSeconds(3600), UTC).format(f)
                + "\",\"action\":\"login_failed\",\"source_ip\":\"203.0.113.6\"}");
        Set<String> ips = new HashSet<>();
        assertEquals(1, ExtrasCollector.countCraftyFailures(lines, NOW.minusSeconds(86400), ips));
        assertTrue(ips.contains("203.0.113.6"));
    }

    @Test
    void collectSecurityPassesTheWindowToCrafty() throws Exception {
        java.nio.file.Path audit = java.nio.file.Files.createTempFile("crafty-audit", ".log");
        try {
            java.nio.file.Files.writeString(audit,
                    "{\"time\":\"2026-07-01 10:00:00,000\",\"action\":\"login_failed\",\"source_ip\":\"203.0.113.5\"}\n");
            ZonedDateTime after = ZonedDateTime.parse("2026-07-26T00:00:00Z");
            assertEquals(0, ExtrasCollector.collectSecurity(after, audit.toString(), List.of())
                    .get("failed_crafty").getAsInt());
            ZonedDateTime before = ZonedDateTime.parse("2026-06-01T00:00:00Z");
            assertEquals(1, ExtrasCollector.collectSecurity(before, audit.toString(), List.of())
                    .get("failed_crafty").getAsInt());
        } finally {
            java.nio.file.Files.deleteIfExists(audit);
        }
    }
}
