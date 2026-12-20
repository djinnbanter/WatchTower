package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R14 T9 fix round: a failed insight rule pass logs its own line, with its own once-flag. A fault in the advice pass
 * must not silence the insight log, and the other way round.
 */
class RulePassLogKindTest {

    private final List<String> lines = new ArrayList<>();
    private final Logger log = Logger.getLogger(AdviceRules.class.getName());
    private final Handler handler = new Handler() {
        @Override
        public void publish(LogRecord r) {
            lines.add(r.getMessage());
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };

    @BeforeEach
    void attach() {
        AdviceRules.resetLogFlags();
        log.addHandler(handler);
    }

    @AfterEach
    void detach() {
        log.removeHandler(handler);
        AdviceRules.resetLogFlags();
    }

    @Test
    void adviceAndInsightFaultsEachLogOnceInTheirOwnWords() {
        RulebookService any = new RulebookService(new Rulebook("b", "1", List.of(), Map.of(), Map.of(), Map.of(),
                Set.of()));
        AdviceRules.Pass breaks = (svc, facts) -> {
            throw new IllegalStateException("broken");
        };
        Facts bag = Facts.builder(FactCatalogue.builtin()).build();
        AdviceRules.decide(any, any, "gc", bag, (family, facts) -> AdviceDecision.none(), breaks);
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("An advice rule pass failed"), lines.get(0));

        Set<String> ids = new LinkedHashSet<>(List.of("insight.lag.sticky"));
        for (int i = 0; i < 3; i++) {
            InsightRules.decideAll(any, any, ids, bag, (id, facts) -> AdviceDecision.none(), breaks);
        }
        assertEquals(2, lines.size(), "the insight kind logs once, after an advice fault: " + lines);
        assertTrue(lines.get(1).startsWith("An insight rule pass failed"), lines.get(1));
        assertTrue(!lines.get(1).toLowerCase().contains("advice"), lines.get(1));
    }
}
