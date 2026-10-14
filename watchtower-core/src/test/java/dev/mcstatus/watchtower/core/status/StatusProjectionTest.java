package dev.mcstatus.watchtower.core.status;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StatusProjectionTest {

    @Test
    void removingTheOnlyCriticalIssueRewindsToHealthy() {
        JsonArray withCritical = new JsonArray();
        withCritical.add(issue("critical", false));
        assertEquals("critical", StatusProjection.project(withCritical, 0, false).status());
        assertEquals("Critical", StatusProjection.project(withCritical, 0, false).gradeWord());

        JsonArray cleared = new JsonArray();
        StatusProjection.Result rewound = StatusProjection.project(cleared, 0, false);
        assertEquals("ok", rewound.status());
        assertEquals("healthy", rewound.grade());
        assertEquals("Healthy", rewound.gradeWord());
    }

    @Test
    void emptyInputsAreHealthy() {
        StatusProjection.Result result = StatusProjection.project(new JsonArray(), 0, false);
        assertEquals("ok", result.status());
        assertEquals("Healthy", result.gradeWord());
    }

    @Test
    void emptyRollupIsDegraded() {
        StatusProjection.Result result = StatusProjection.project(new JsonArray(), 0, true);
        assertEquals("warning", result.status());
        assertEquals("degraded", result.grade());
        assertEquals("Degraded", result.gradeWord());
    }

    @Test
    void unreviewedCrashIsCritical() {
        StatusProjection.Result result = StatusProjection.project(new JsonArray(), 1, false);
        assertEquals("critical", result.status());
        assertEquals("Critical", result.gradeWord());
    }

    @Test
    void criticalBeatsEmptyRollup() {
        JsonArray issues = new JsonArray();
        issues.add(issue("critical", false));
        assertEquals("critical", StatusProjection.project(issues, 0, true).status());
    }

    @Test
    void historicalWarningIsDegraded() {
        JsonArray issues = new JsonArray();
        issues.add(issue("warning", true));
        StatusProjection.Result result = StatusProjection.project(issues, 0, false);
        assertEquals("warning", result.status());
        assertEquals("Degraded", result.gradeWord());
    }

    @Test
    void nullIssuesAreHealthyWhenNothingElseIsWrong() {
        assertEquals("Healthy", StatusProjection.project(null, 0, false).gradeWord());
    }

    @Test
    void missingSeverityDoesNotRaiseTheGrade() {
        JsonArray issues = new JsonArray();
        issues.add(new JsonObject());
        assertEquals("ok", StatusProjection.project(issues, 0, false).status());
    }

    @Test
    void wordForStatusMatchesTheThreeWords() {
        assertEquals("Critical", StatusProjection.wordForStatus("critical"));
        assertEquals("Degraded", StatusProjection.wordForStatus("warning"));
        assertEquals("Healthy", StatusProjection.wordForStatus("ok"));
        assertEquals("Healthy", StatusProjection.wordForStatus(null));
    }

    private static JsonObject issue(String severity, boolean historical) {
        JsonObject issue = new JsonObject();
        issue.addProperty("severity", severity);
        issue.addProperty("historical", historical);
        return issue;
    }
}
