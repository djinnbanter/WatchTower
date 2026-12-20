package dev.mcstatus.watchtower;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FailedLoginAuditTest {

    private record Row(String username, String ip, int count) {
    }

    @Test
    void oneRowPerAddressPerMinuteWithACount() {
        List<Row> rows = new ArrayList<>();
        FailedLoginAudit audit = new FailedLoginAudit((u, ip, n) -> rows.add(new Row(u, ip, n)));
        for (int i = 0; i < 50; i++) {
            audit.record("1.2.3.4", "guess" + i, 1000 + i);
        }
        audit.record("5.6.7.8", "other", 1010);
        assertEquals(0, rows.size());
        audit.flush(1059);
        assertEquals(0, rows.size());
        audit.flush(1071);
        assertEquals(2, rows.size());
        assertEquals(new Row("guess0", "1.2.3.4", 50), rows.stream().filter(r -> r.ip().equals("1.2.3.4")).findFirst().orElseThrow());
        // a failure after the window starts the next row and writes the old one
        audit.record("1.2.3.4", "late", 2000);
        audit.record("1.2.3.4", "late", 2100);
        assertEquals(3, rows.size());
        audit.flushAll();
        assertEquals(4, rows.size());
    }

    @Test
    void nameIsCutToSixtyFourAndLosesControlCharacters() {
        List<Row> rows = new ArrayList<>();
        FailedLoginAudit audit = new FailedLoginAudit((u, ip, n) -> rows.add(new Row(u, ip, n)));
        audit.record("1.1.1.1", "bo\r\nss\u0007" + "x".repeat(5000), 10);
        audit.flushAll();
        assertEquals(64, rows.get(0).username().length());
        assertEquals("boss" + "x".repeat(60), rows.get(0).username());
    }
}
