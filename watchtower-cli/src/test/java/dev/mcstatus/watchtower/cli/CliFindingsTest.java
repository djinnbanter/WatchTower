package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.analyze.FindingsState;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the CLI says about findings when they were not all worked out. */
class CliFindingsTest {

    @TempDir
    Path dir;

    private static final FindingSet NONE = new FindingSet(null, null, null, null, null, null);

    private static String printed(FindingsState state) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CliFindings.print(new PrintStream(bytes, true, StandardCharsets.UTF_8), NONE, state);
        return bytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void issuesNotCheckedIsNotShownAsAnEmptyList() {
        String text = printed(FindingsState.ISSUES_NOT_CHECKED);

        assertEquals(1, text.lines().filter(l -> l.startsWith("Issues")).count(), text);
        assertTrue(text.contains("Issues: not checked"), text);
        assertFalse(text.contains("Issues (0)"), text);
        assertTrue(text.contains("Advice (0):"), text);
    }

    @Test
    void aFailedFindingsStepSaysSoAndKeepsQuiet() {
        String text = printed(FindingsState.FAILED);

        assertEquals("Findings could not be worked out this time. The facts and the brief are fine.",
                text.strip());
    }

    private static String cause(FindingsState state, String error) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CliFindings.explain(new PrintStream(bytes, true, StandardCharsets.UTF_8), state, error);
        return bytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void aFailedFindingsStepPrintsItsCauseOnOneStderrLine() {
        String text = cause(FindingsState.FAILED, "IllegalStateException: supply broke");

        assertEquals("Findings error: IllegalStateException: supply broke", text.strip());
        assertEquals(1, text.lines().count());
    }

    @Test
    void aFindingsStepThatWorkedPrintsNoCause() {
        assertEquals("", cause(FindingsState.CHECKED, ""));
        assertEquals("", cause(FindingsState.ISSUES_NOT_CHECKED, ""));
    }

    @Test
    void showPrintsTheNoticeOnStdoutAndTheCauseOnStderr() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        dev.mcstatus.watchtower.core.report.engine.ReportEngine.ReportResult result =
                new dev.mcstatus.watchtower.core.report.engine.ReportEngine.ReportResult(true, "", null, null, null, NONE,
                        FindingsState.FAILED, "IllegalStateException: supply broke");

        CliFindings.show(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), result);

        assertTrue(out.toString(StandardCharsets.UTF_8).contains("Findings could not be worked out"));
        assertEquals("Findings error: IllegalStateException: supply broke" + System.lineSeparator(),
                err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void aMultiLineCauseStaysOnOneLine() {
        String text = cause(FindingsState.FAILED, "IllegalStateException: line one\nline two");

        assertEquals(1, text.lines().count(), text);
    }

    @Test
    void aFailedFindingsStepWritesNoFiles() throws Exception {
        CliFindings.write(dir, NONE, FindingsState.FAILED);

        assertFalse(Files.exists(dir.resolve(CliFindings.ISSUES_FILE)));
        assertFalse(Files.exists(dir.resolve(CliFindings.ADVICE_FILE)));
    }

    @Test
    void issuesNotCheckedWritesNoIssuesFileButStillWritesAdvice() throws Exception {
        CliFindings.write(dir, NONE, FindingsState.ISSUES_NOT_CHECKED);

        assertFalse(Files.exists(dir.resolve(CliFindings.ISSUES_FILE)));
        assertTrue(Files.isRegularFile(dir.resolve(CliFindings.ADVICE_FILE)));
    }

    @Test
    void issuesNotCheckedRemovesAStaleIssuesFile() throws Exception {
        Files.writeString(dir.resolve(CliFindings.ISSUES_FILE), "[]");

        CliFindings.write(dir, NONE, FindingsState.ISSUES_NOT_CHECKED);

        assertFalse(Files.exists(dir.resolve(CliFindings.ISSUES_FILE)));
    }
}
