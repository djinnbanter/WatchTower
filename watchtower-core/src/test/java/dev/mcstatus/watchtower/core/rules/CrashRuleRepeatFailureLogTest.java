package dev.mcstatus.watchtower.core.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.JsonArray;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A crash rule that keeps failing must not fill the log: the stack once, then one line per 100 repeats. */
class CrashRuleRepeatFailureLogTest {

    @TempDir
    Path temp;

    private static List<LogRecord> capture(Runnable body) {
        Logger log = Logger.getLogger(CrashRuleEvaluator.class.getName());
        List<LogRecord> seen = new ArrayList<>();
        Handler h = new Handler() {
            @Override public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    seen.add(r);
                }
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        log.addHandler(h);
        try {
            body.run();
        } finally {
            log.removeHandler(h);
        }
        return seen;
    }

    private static CrashClassifier.Classification unknown() {
        return new CrashClassifier.Classification("unknown", CrashClassifier.FK_UNKNOWN, null, null, null,
                new JsonArray());
    }

    @Test
    void anEngineRunThatKeepsThrowingLogsTheStackOnceThenOneLineEvery100() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(temp, false);
        // A null context makes the fact builder throw on every call.
        List<LogRecord> seen = capture(() -> {
            for (int i = 0; i < 250; i++) {
                CrashRuleEvaluator.evaluate(reg, null, unknown());
            }
        });
        // Calls 1, 101 and 201.
        assertEquals(3, seen.size(), seen.toString());
        assertNotNull(seen.get(0).getThrown(), "the first failure keeps its stack");
        assertNull(seen.get(1).getThrown(), "a repeat is one plain line");
        assertNull(seen.get(2).getThrown(), "a repeat is one plain line");
    }

    @Test
    void aFailingEngineRunLeavesNoFindingsAndKeepsTheKind() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(temp, false);
        CrashClassifier.Classification java = unknown();
        // A null context makes the fact builder throw.
        CrashRuleEvaluator.EvalResult r = CrashRuleEvaluator.evaluate(reg, null, java);
        assertEquals(List.of(), r.findings());
        assertEquals(List.of(), r.hits());
        assertEquals(false, r.kindChanged());
        assertEquals(CrashClassifier.FK_UNKNOWN, r.merged().failureKind());
    }

    @Test
    void eachRuleKeepsItsOwnCount() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(temp, false);
        List<LogRecord> seen = capture(() -> {
            for (int i = 0; i < 150; i++) {
                CrashRuleEvaluator.logRepeated(reg, "rule.one", "Rule one failed.", null);
            }
            CrashRuleEvaluator.logRepeated(reg, "rule.two", "Rule two failed.", null);
        });
        // rule.one: calls 1 and 101. rule.two: call 1.
        assertEquals(3, seen.size(), seen.toString());
        assertEquals(2, seen.stream().filter(r -> r.getMessage().contains("Rule one")).count());
        assertEquals(1, seen.stream().filter(r -> r.getMessage().contains("Rule two")).count());
    }

    @Test
    void aStalledSkipIsLoggedOnceThroughLogRepeated() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(temp, false);
        var skip = new dev.mcstatus.watchtower.core.findings.SkippedRule("crash.x.slow", List.of(),
                dev.mcstatus.watchtower.core.findings.SkippedRule.STALLED, "did not finish (STALLED)");
        var set = new dev.mcstatus.watchtower.core.findings.FindingSet(null, null, null, null, List.of(skip), null);
        List<LogRecord> seen = capture(() -> {
            for (int i = 0; i < 5; i++) {
                CrashRuleEvaluator.logSkipped(reg, set);
            }
        });
        assertEquals(1, seen.size(), seen.toString());
        assertEquals(true, seen.get(0).getMessage().contains("did not finish (STALLED)"));
    }

    @Test
    void aTimeoutNoteThatHoldsThePauseSentenceIsNotLoggedAgain() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(temp, false);
        var paused = new dev.mcstatus.watchtower.core.findings.SkippedRule("crash.x.slow", List.of(),
                dev.mcstatus.watchtower.core.findings.SkippedRule.TIMEOUT,
                "Rule crash.x.slow hit the regex time limit (TIMEOUT), time-out 3 of 3. The rule is paused for 60 minutes.");
        var strike = new dev.mcstatus.watchtower.core.findings.SkippedRule("crash.x.slow", List.of(),
                dev.mcstatus.watchtower.core.findings.SkippedRule.TIMEOUT,
                "Rule crash.x.slow hit the regex time limit (TIMEOUT), time-out 1 of 3.");
        var set = new dev.mcstatus.watchtower.core.findings.FindingSet(null, null, null, null, List.of(paused, strike), null);
        List<LogRecord> seen = capture(() -> CrashRuleEvaluator.logSkipped(reg, set));
        assertEquals(1, seen.size(), seen.toString());
        assertEquals(false, seen.get(0).getMessage().contains("is paused for"));
    }
}
