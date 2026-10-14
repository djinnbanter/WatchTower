package dev.mcstatus.watchtower.core.intel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IntelligencePackSchemaTest {

    @Test
    void parsesIssueAndCrashRulesWithFixSteps() {
        String json = """
                {
                  "pack_id": "watchtower-builtin",
                  "version": "1",
                  "rules": [
                    {
                      "id": "world-pressure-items",
                      "kind": "issue",
                      "enabled_key": "WORLD_PRESSURE_ENABLED",
                      "when": { "field": "world.item_entities" },
                      "emit": {
                        "type": "WORLD_PRESSURE",
                        "summary": "The world is overloaded.",
                        "fix_steps": ["Look at the busiest chunks."]
                      }
                    },
                    {
                      "id": "example-crash",
                      "kind": "crash",
                      "enabled_key": "LOG_STALE_ENABLED",
                      "when": { "field": "crash.text" },
                      "emit": {
                        "type": "MOD_LOAD",
                        "summary": "A mod failed to load.",
                        "fix_steps": ["Remove the mod named in the report."]
                      }
                    }
                  ]
                }
                """;
        IntelligencePackSchema.LoadResult result = IntelligencePackSchema.parse(json);
        assertEquals("watchtower-builtin", result.packId());
        assertEquals("1", result.version());
        assertEquals(2, result.rules().size());
        assertEquals("issue", result.rules().get(0).kind());
        assertEquals("Look at the busiest chunks.", result.rules().get(0).fixSteps().get(0));
        assertEquals("crash", result.rules().get(1).kind());
        assertTrue(result.warnings().isEmpty());
    }

    @Test
    void rejectsExecAndUnknownField() {
        assertThrows(IllegalArgumentException.class, () -> IntelligencePackSchema.parse("""
                {"pack_id":"p","version":"1","rules":[{"id":"a","kind":"issue","enabled_key":"WORLD_PRESSURE_ENABLED","when":{"exec":"rm"},"emit":{"type":"X","summary":"s","fix_steps":["f"]}}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> IntelligencePackSchema.parse("""
                {"pack_id":"p","version":"1","rules":[{"id":"a","kind":"issue","enabled_key":"WORLD_PRESSURE_ENABLED","when":{"field":"host.secret"},"emit":{"type":"X","summary":"s","fix_steps":["f"]}}]}
                """));
    }

    @Test
    void unknownSwitchWarnsAndKeepsTheRule() {
        IntelligencePackSchema.LoadResult result = IntelligencePackSchema.parse("""
                {"pack_id":"p","version":"1","rules":[{"id":"a","kind":"issue","enabled_key":"NOT_A_SWITCH","when":{"field":"log.line"},"emit":{"type":"X","summary":"s","fix_steps":["f"]}}]}
                """);
        assertEquals(1, result.rules().size());
        assertFalse(result.warnings().isEmpty());
    }

    @Test
    void rejectsA65thRule() {
        StringBuilder rules = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            if (i > 0) {
                rules.append(',');
            }
            rules.append("""
                    {"id":"r%d","kind":"issue","enabled_key":"WORLD_PRESSURE_ENABLED","when":{"field":"log.line"},"emit":{"type":"X","summary":"s","fix_steps":["f"]}}
                    """.formatted(i));
        }
        assertThrows(IllegalArgumentException.class, () -> IntelligencePackSchema.parse(
                "{\"pack_id\":\"p\",\"version\":\"1\",\"rules\":[" + rules + "]}"));
    }
}
