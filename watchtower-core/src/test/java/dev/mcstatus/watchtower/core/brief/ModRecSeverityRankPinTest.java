package dev.mcstatus.watchtower.core.brief;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Pins the ranks the mod recommendation sort had before the shared order: only critical, warning and info are known. */
class ModRecSeverityRankPinTest {

    @Test
    void ranksAreUnchanged() {
        assertEquals(4, BriefFormatters.modRecSeverityRank("critical"));
        assertEquals(4, BriefFormatters.modRecSeverityRank("Critical"));
        assertEquals(3, BriefFormatters.modRecSeverityRank("warning"));
        assertEquals(2, BriefFormatters.modRecSeverityRank("info"));
        // Words the sort never knew stay at the unknown rank, as before.
        assertEquals(1, BriefFormatters.modRecSeverityRank("error"));
        assertEquals(1, BriefFormatters.modRecSeverityRank("danger"));
        assertEquals(1, BriefFormatters.modRecSeverityRank("warn"));
        assertEquals(1, BriefFormatters.modRecSeverityRank("low"));
        assertEquals(1, BriefFormatters.modRecSeverityRank(""));
    }
}
