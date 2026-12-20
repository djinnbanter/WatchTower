package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rules.CrashRuleEvaluator;
import dev.mcstatus.watchtower.core.rules.CrashRuleModels;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** R10 Task 4: the crash row gets {@code rule_id} once, from the highest-priority hit. No {@code matched_rule_id}. */
class CrashRuleIdWriteTest {

    private static CrashRuleEvaluator.Hit hit(String id, String pack, int priority) {
        return new CrashRuleEvaluator.Hit(id, pack, priority, "2026-11-08T00:00:00Z", (CrashRuleModels.EmitSpec) null);
    }

    @Test
    void ruleIdIsTheHighestPriorityHit() {
        JsonObject row = new JsonObject();
        FactsBuilder.writeRuleId(row, List.of(
                hit("crash.low", "builtin", 1200),
                hit("crash.high", "local", 5200),
                hit("crash.later-low", "builtin", 1300)));
        assertEquals("crash.high", row.get("rule_id").getAsString());
        assertEquals("local", row.get("matched_pack_id").getAsString());
        assertFalse(row.has("matched_rule_id"));
    }

    @Test
    void equalPriorityKeepsTheFirstHit() {
        JsonObject row = new JsonObject();
        FactsBuilder.writeRuleId(row, List.of(hit("crash.first", "builtin", 1000), hit("crash.second", "builtin", 1000)));
        assertEquals("crash.first", row.get("rule_id").getAsString());
    }

    @Test
    void noHitWritesNothing() {
        JsonObject row = new JsonObject();
        FactsBuilder.writeRuleId(row, List.of());
        assertTrue(row.entrySet().isEmpty());
    }

    private static CrashRuleEvaluator.Hit kindHit(String id, int priority, String kind) {
        return new CrashRuleEvaluator.Hit(id, "builtin", priority, "2026-11-08T00:00:00Z",
                new CrashRuleModels.EmitSpec(kind, null, "high", List.of(), null, false));
    }

    @Test
    void theRuleThatSetsTheKindOwnsRuleIdEvenWhenAnotherRuleRanksHigher() {
        JsonObject row = new JsonObject();
        FactsBuilder.writeRuleId(row, List.of(
                kindHit("crash.world.nbt-corrupt", 50990, "world_nbt_corrupt"),
                kindHit("crash.create.contraption-null-axis", 50200, "mod_runtime"),
                kindHit("crash.host.resource", 50970, "host_resource")), "world_nbt_corrupt");
        assertEquals("crash.world.nbt-corrupt", row.get("rule_id").getAsString());
        // A kind no hit set falls back to the highest-priority hit.
        JsonObject other = new JsonObject();
        FactsBuilder.writeRuleId(other, List.of(
                kindHit("crash.world.nbt-corrupt", 50990, "world_nbt_corrupt"),
                kindHit("crash.create.contraption-null-axis", 50200, "mod_runtime")), "loader");
        assertEquals("crash.world.nbt-corrupt", other.get("rule_id").getAsString());
    }
}
