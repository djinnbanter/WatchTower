package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.mcstatus.watchtower.core.audit.AuditEvent;
import org.junit.jupiter.api.Test;

/** RC fix B: a console or player command row claims no role and carries a bounded, clean actor. */
class DashboardAuditCommandTest {

    @Test
    void commandRowClaimsNoRole() {
        AuditEvent row = DashboardAudit.commandEvent("account_password_reset", "console", "watchtower", null);
        assertNull(row.role());
        assertEquals("console", row.actor());
        assertEquals("command", row.ip());
    }

    @Test
    void commandActorIsCleanedAndCappedAtSixtyFour() {
        AuditEvent row = DashboardAudit.commandEvent("e", "player:" + "a".repeat(200) + "\r\nx\u0007", "t", null);
        assertEquals(64, row.actor().length());
        assertEquals("player:" + "a".repeat(57), row.actor());
    }

    @Test
    void aBlankActorBecomesUnknown() {
        assertEquals("unknown", DashboardAudit.commandEvent("e", "  ", "t", null).actor());
    }
}
