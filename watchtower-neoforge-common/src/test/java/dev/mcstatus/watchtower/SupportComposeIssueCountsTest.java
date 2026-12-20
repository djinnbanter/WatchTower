package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** R52 T4b: a finished support compose reports its real issue counts, and a failed one leaves them alone. */
class SupportComposeIssueCountsTest {

    private static SupportComposer.ComposeResult result(String factsJson) {
        return new SupportComposer.ComposeResult(Path.of("pack.zip"), "support-1", factsJson, "brief", 10L, true);
    }

    @Test
    void realIssueCounts() {
        String facts = "{\"issues\":["
                + "{\"id\":\"DISK_HIGH\",\"severity\":\"warning\",\"message\":\"Disk is nearly full\"},"
                + "{\"id\":\"LAG_SPIKE\",\"severity\":\"critical\",\"message\":\"Ticks are slow\"}]}";

        FactsReader.IssueCounts counts = SupportComposeRunner.issueCountsOf(
                new SupportComposeRunner.ComposeOutcome(true, "ready", result(facts)));

        assertEquals(2, counts.activeCount());
        assertEquals(2, counts.activeIssues().size());
    }

    @Test
    void failedComposeLeavesCountsAlone() {
        assertNull(SupportComposeRunner.issueCountsOf(new SupportComposeRunner.ComposeOutcome(false, "nope", null)));
        assertNull(SupportComposeRunner.issueCountsOf(
                new SupportComposeRunner.ComposeOutcome(true, "ready", result(null))));
        assertNull(SupportComposeRunner.issueCountsOf(
                new SupportComposeRunner.ComposeOutcome(true, "ready", result("not json"))));
    }
}
