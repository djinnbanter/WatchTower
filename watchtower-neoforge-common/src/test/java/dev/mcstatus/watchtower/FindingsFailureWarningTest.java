package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.mcstatus.watchtower.core.analyze.FindingsState;
import dev.mcstatus.watchtower.core.report.engine.ReportEngine;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The mod says why a report's findings are missing. The log line is checked through the consumer it is handed to. */
class FindingsFailureWarningTest {

    private static ReportEngine.ReportResult result(FindingsState state, String error) {
        return new ReportEngine.ReportResult(true, "ok", null, null, null, null, state, error);
    }

    @Test
    void aFailedFindingsStepLogsOneWarningWithTheCause() {
        List<String> logged = new ArrayList<>();

        InitialDiscoveryRunner.warnIfFindingsFailed(
                result(FindingsState.FAILED, "IllegalStateException: supply broke"), logged::add);

        assertEquals(List.of("WatchTower could not work out report findings: IllegalStateException: supply broke"),
                logged);
    }

    @Test
    void aReportWhoseFindingsWorkedLogsNothing() {
        List<String> logged = new ArrayList<>();

        InitialDiscoveryRunner.warnIfFindingsFailed(result(FindingsState.CHECKED, ""), logged::add);
        InitialDiscoveryRunner.warnIfFindingsFailed(result(FindingsState.ISSUES_NOT_CHECKED, ""), logged::add);
        InitialDiscoveryRunner.warnIfFindingsFailed(null, logged::add);

        assertTrue(logged.isEmpty(), logged.toString());
    }
}
