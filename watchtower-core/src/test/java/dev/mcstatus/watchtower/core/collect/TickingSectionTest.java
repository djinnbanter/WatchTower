package dev.mcstatus.watchtower.core.collect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FactsBuilder;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rules.CrashRuleEvaluator;
import dev.mcstatus.watchtower.core.rules.CrashRuleEvaluator.EvalContext;
import dev.mcstatus.watchtower.core.rules.CrashRuleRegistry;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TickingSectionTest {

    private static final String BLOCK_REPORT = "Description: Ticking block entity\n\n"
            + "java.lang.NullPointerException: x\n\n"
            + "-- Block entity being ticked --\nDetails:\n"
            + "\tName: create:encased_fluid_pipe // com.simibubi.create.X\n"
            + "\tBlock location: World: (-156,215,-1534), Section: (at 4,7,2 in -10,13,-96; chunk ...)\n";

    @Test
    void blockEntitySection() {
        TickingSection t = TickingSection.parse(BLOCK_REPORT).orElseThrow();
        assertEquals("block_entity", t.kind());
        assertEquals("create:encased_fluid_pipe", t.typeId());
        assertEquals("-156, 215, -1534", t.pos());
        assertFalse(t.isPlayer());
    }

    @Test
    void entitySection() {
        String r = "-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:zombie (net.minecraft.world.entity.monster.Zombie)\n"
                + "\tEntity ID: 12\n\tEntity's Exact location: 10.20, 64.00, -3.70\n";
        TickingSection t = TickingSection.parse(r).orElseThrow();
        assertEquals("entity", t.kind());
        assertEquals("minecraft:zombie", t.typeId());
        assertEquals("10, 64, -4", t.pos());
    }

    @Test
    void entityPositionRoundsDown() {
        String r = "-- Entity being ticked --\nDetails:\n\tEntity Type: a:b (x)\n\tEntity's Exact location: -12.50, 64.00, 3.99\n";
        assertEquals("-13, 64, 3", TickingSection.parse(r).orElseThrow().pos());
        String half = "-- Entity being ticked --\nDetails:\n\tEntity Type: a:b (x)\n\tEntity's Exact location: -0.50, 64.00, 0.50\n";
        assertEquals("-1, 64, 0", TickingSection.parse(half).orElseThrow().pos());
    }

    @Test
    void playerSectionKeepsName() {
        String r = "-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:player (net.minecraft.server.level.ServerPlayer)\n"
                + "\tEntity Name: Hana_Sky\n\tEntity's Exact location: 1.0, 2.0, 3.0\n";
        TickingSection t = TickingSection.parse(r).orElseThrow();
        assertTrue(t.isPlayer());
        assertEquals("Hana_Sky", t.playerName());
    }

    @Test
    void namedMobKeepsNoName() {
        String r = "-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:zombie (x)\n"
                + "\tEntity Name: Bob the Zombie\n\tEntity's Exact location: 1.0, 2.0, 3.0\n";
        TickingSection t = TickingSection.parse(r).orElseThrow();
        assertEquals("", t.playerName());
        assertFalse(t.toString().contains("Bob the Zombie"));
    }

    @Test
    void noSectionIsEmpty() {
        assertTrue(TickingSection.parse("Description: Ticking block entity\njava.lang.NullPointerException\n").isEmpty());
    }

    @Test
    void firstSectionWins() {
        String r = BLOCK_REPORT
                + "\n-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:zombie (x)\n"
                + "\tEntity's Exact location: 1.0, 2.0, 3.0\n";
        assertEquals("block_entity", TickingSection.parse(r).orElseThrow().kind());
    }

    @Test
    void factsAreAbsentWithoutASection() {
        Facts f = FactsBuilder.crashFacts(context("Description: x\njava.lang.NullPointerException\n"));
        assertTrue(f.get("crash.ticking.kind").isEmpty());
        assertTrue(f.get("crash.ticking.player_name").isEmpty());
    }

    @Test
    void factsForAPlayerCarryTheName() {
        String r = "-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:player (x)\n"
                + "\tEntity Name: Hana_Sky\n\tEntity's Exact location: 1.0, 2.0, 3.0\n";
        Facts f = FactsBuilder.crashFacts(context(r));
        assertEquals("entity", f.get("crash.ticking.kind").orElseThrow());
        assertEquals(Boolean.TRUE, f.get("crash.ticking.player").orElseThrow());
        assertEquals("Hana_Sky", f.get("crash.ticking.player_name").orElseThrow());
    }

    @Test
    void factsForAMobHaveNoPlayerName() {
        String r = "-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:zombie (x)\n"
                + "\tEntity Name: Bob\n\tEntity's Exact location: 1.0, 2.0, 3.0\n";
        Facts f = FactsBuilder.crashFacts(context(r));
        assertEquals(Boolean.FALSE, f.get("crash.ticking.player").orElseThrow());
        assertTrue(f.get("crash.ticking.player_name").isEmpty());
    }

    @TempDir
    Path dir;

    @Test
    void summaryPlaceholdersFilled() {
        EvalContext ctx = context(BLOCK_REPORT);
        CrashRuleRegistry reg = CrashRuleRegistry.load(dir, true);
        CrashRuleEvaluator.EngineRun run = CrashRuleEvaluator.runEngine(reg, ctx, new ServerScope("1.21.1", "neoforge"));
        Finding f = run.findings().stream().filter(x -> "crash.world.ticking-block".equals(x.ruleId()))
                .findFirst().orElseThrow();
        String summary = f.text().summary();
        assertTrue(summary.contains("create:encased_fluid_pipe"), summary);
        assertTrue(summary.contains("-156, 215, -1534"), summary);
        assertFalse(summary.contains("{"), summary);
        assertTrue(run.findings().stream().noneMatch(x -> "crash.world.ticking-entity".equals(x.ruleId())
                || "crash.world.ticking-player".equals(x.ruleId())));
    }

    @Test
    void exactlyOneTickingRuleFires() {
        CrashRuleRegistry reg = CrashRuleRegistry.load(dir, true);
        String mob = "-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:zombie (x)\n"
                + "\tEntity's Exact location: 1.0, 2.0, 3.0\n";
        String player = "-- Entity being ticked --\nDetails:\n\tEntity Type: minecraft:player (x)\n"
                + "\tEntity Name: Hana_Sky\n\tEntity's Exact location: 1.0, 2.0, 3.0\n";
        assertEquals(List.of("crash.world.ticking-block"), tickingRules(reg, BLOCK_REPORT));
        assertEquals(List.of("crash.world.ticking-entity"), tickingRules(reg, mob));
        assertEquals(List.of("crash.world.ticking-player"), tickingRules(reg, player));
        assertEquals(List.of(), tickingRules(reg, "Description: Ticking block entity\njava.lang.NullPointerException\n"));
    }

    private static List<String> tickingRules(CrashRuleRegistry reg, String text) {
        return CrashRuleEvaluator.runEngine(reg, context(text), new ServerScope("1.21.1", "neoforge")).findings().stream()
                .map(Finding::ruleId).filter(id -> id.startsWith("crash.world.ticking-")).sorted().toList();
    }

    private static EvalContext context(String text) {
        JsonObject crash = new JsonObject();
        CrashReportParser.parse(text, List.of()).applyTo(crash);
        crash.addProperty("text", text);
        JsonObject row = new JsonObject();
        row.addProperty("summary", "row summary");
        return EvalContext.of(crash, row, new JsonArray(), FmlIssueParser.parse(text), "", "", "");
    }
}
