package dev.mcstatus.watchtower.core.intel;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A converter bug must never stop a pack from loading or installing. */
class IntelligencePackConverterFailureTest {

    @AfterEach
    void restore() {
        IntelligencePackSchema.droppedCheck = LegacyIntelPackConverter::droppedRuleWarnings;
        IntelligencePackCatalog.clearActive();
    }

    /** A rule list that fails when anything reads it, like a converter bug would. */
    private static final class BrokenList extends AbstractList<IntelligencePackSchema.Rule> {
        @Override
        public IntelligencePackSchema.Rule get(int index) {
            throw new IllegalStateException("broken on purpose");
        }

        @Override
        public int size() {
            return 1;
        }
    }

    @Test
    void parseGivesOneWarningAndNoThrowWhenTheConverterFails() {
        IntelligencePackSchema.droppedCheck = (id, rules) -> {
            throw new IllegalStateException("broken on purpose");
        };
        String json = """
                {"pack_id":"p","version":"1","rules":[
                 {"id":"r1","kind":"issue","enabled_key":"WORLD_PRESSURE_ENABLED",
                  "when":{"field":"world.item_entities"},
                  "emit":{"type":"X","summary":"s","fix_steps":["a"]}}]}
                """;
        IntelligencePackSchema.LoadResult r = assertDoesNotThrow(() -> IntelligencePackSchema.parse(json));
        long ours = r.warnings().stream().filter(w -> w.startsWith("Could not check pack p")).count();
        assertEquals(1, ours, r.warnings().toString());
        assertEquals(1, r.rules().size());
    }

    @Test
    void installLogsOneWarningAndDoesNotThrowWhenTheConverterFails() {
        List<String> logged = new ArrayList<>();
        Logger log = Logger.getLogger(IntelligencePackCatalog.class.getName());
        Handler h = new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    logged.add(r.getMessage());
                }
            }

            @Override
            public void flush() { }

            @Override
            public void close() { }
        };
        log.addHandler(h);
        try {
            var pack = new IntelligencePackSchema.LoadResult("p", "1", new BrokenList(), List.of());
            assertDoesNotThrow(() -> IntelligencePackCatalog.install(pack));
        } finally {
            log.removeHandler(h);
        }
        assertEquals(1, logged.stream().filter(m -> m.contains("pack p")).count(), logged.toString());
        assertTrue(IntelligencePackCatalog.activeRules().isEmpty());
    }
}
