package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A rule that throws while it is checked: the diagnostic stays the same, the stack is logged once per rule id. */
class RuleRunnerFailureLogTest {

    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), 262_144);
    private final List<LogRecord> records = new ArrayList<>();
    private final Logger logger = Logger.getLogger(RuleRunner.class.getName());
    private final Handler handler = new Handler() {
        @Override public void publish(LogRecord r) { records.add(r); }
        @Override public void flush() { }
        @Override public void close() { }
    };

    @BeforeEach
    void attach() {
        RuleRunner.forgetLoggedFailures();
        logger.addHandler(handler);
    }

    @AfterEach
    void detach() {
        logger.removeHandler(handler);
    }

    private static final class Boom extends Cond {
        @Override Tri eval(Ctx c) { throw new IllegalStateException("boom"); }
        @Override int leaves() { return 1; }
        @Override boolean hasPresent() { return true; }
    }

    private static Rulebook bookWith(String id) {
        Rule r = new Rule(id, Source.OFFICIAL, List.of(), false, "issues", 50, Set.of(), new Boom(),
                List.of("all versions"), List.of("all loaders"), null, null, null, null);
        return new Rulebook("b", "1", List.of(r), java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), Set.of());
    }

    private static RunResult run(Rulebook b) {
        Facts f = Facts.builder(FactCatalogue.builtin()).scope(new ServerScope("1.21.1", "neoforge")).build();
        return RuleRunner.run(b, f, LIMITS, () -> 0L);
    }

    @Test
    void diagnosticIsUnchangedAndStackIsLoggedOnlyOnTheFirstRun() {
        Rulebook b = bookWith("issue.run.boom");
        RunResult first = run(b);
        assertEquals(1, first.skipped().size(), first.skipped().toString());
        Diagnostic d = first.skipped().get(0);
        assertEquals(Diagnostic.Level.WARNING, d.level());
        assertEquals("Rule issue.run.boom could not be checked (IllegalStateException).", d.message());
        assertEquals(1, records.size());
        assertEquals(Level.WARNING, records.get(0).getLevel());
        assertNotNull(records.get(0).getThrown());

        RunResult second = run(b);
        assertEquals(first.skipped(), second.skipped());
        assertEquals(1, records.size(), "a second run of the same rule does not log again");
    }

    @Test
    void anotherRuleIdLogsItsOwnStack() {
        run(bookWith("issue.run.one"));
        run(bookWith("issue.run.two"));
        assertEquals(2, records.size());
    }
}
