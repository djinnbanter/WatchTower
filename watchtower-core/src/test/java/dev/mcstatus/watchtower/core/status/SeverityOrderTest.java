package dev.mcstatus.watchtower.core.status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.brief.BriefFormatters;
import org.junit.jupiter.api.Test;

class SeverityOrderTest {

    @Test
    void ranksEveryAlias() {
        for (String s : new String[] {"critical", "error", "danger", " Critical ", "ERROR"}) {
            assertEquals(3, SeverityOrder.rank(s), s);
        }
        assertEquals(2, SeverityOrder.rank("warning"));
        assertEquals(2, SeverityOrder.rank("warn"));
        assertEquals(1, SeverityOrder.rank("info"));
        assertEquals(0, SeverityOrder.rank("low"));
        assertEquals(0, SeverityOrder.rank(""));
        assertEquals(0, SeverityOrder.rank(null));
    }

    @Test
    void worstFirstSortsCriticalFirst() {
        assertTrue(SeverityOrder.compareWorstFirst("critical", "warning") < 0);
        assertTrue(SeverityOrder.compareWorstFirst("info", "warn") > 0);
        assertEquals(0, SeverityOrder.compareWorstFirst("error", "critical"));
    }

    @Test
    void briefAgreesWithStore() {
        assertEquals(SeverityOrder.rank("critical"), BriefFormatters.severityRank("error"));
        assertEquals(SeverityOrder.rank("warn"), BriefFormatters.severityRank("warn"));
        assertEquals(0, BriefFormatters.severityRank(null));
        assertEquals(0, BriefFormatters.severityRank("whatever"));
    }
}
