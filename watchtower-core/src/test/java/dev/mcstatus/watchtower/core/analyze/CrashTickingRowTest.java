package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.CrashReportScanner;
import dev.mcstatus.watchtower.core.report.ReportProgress;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rules.CrashRuleEvaluator.EvalContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R66 Task 1 (maintainer ruling 24 Nov): the scan keeps a small {@code ticking} object on each crash, the facts read
 * it before the report text, and the crash row carries the matched rule's filled sentence as {@code rule_summary}.
 */
class CrashTickingRowTest {

    private static final String BLOCK = "---- Minecraft Crash Report ----\n"
            + "Time: 2026-11-20 10:00:00\n"
            + "Description: Ticking block entity\n\n"
            + "java.lang.NullPointerException: Cannot invoke \"x\"\n"
            + "\tat com.simibubi.create.Pipe.tick(Pipe.java:10)\n\n"
            + "-- Block entity being ticked --\nDetails:\n"
            + "\tName: create:encased_fluid_pipe // com.simibubi.create.X\n"
            + "\tBlock location: World: (-156,215,-1534), Section: (at 4,7,2 in -10,13,-96; chunk ...)\n\n"
            + "-- Affected level --\nDetails:\n\tAll players: 0 total; []\n";

    private static final String PLAYER = "---- Minecraft Crash Report ----\n"
            + "Time: 2026-11-20 10:00:00\n"
            + "Description: Ticking entity\n\n"
            + "java.lang.IllegalStateException: boom\n\n"
            + "-- Entity being ticked --\nDetails:\n"
            + "\tEntity Type: minecraft:player (net.minecraft.server.level.ServerPlayer)\n"
            + "\tEntity Name: Hana_Sky\n\tEntity's Exact location: 1.50, 64.00, -3.20\n";

    @TempDir
    Path tmp;

    private JsonObject scan(String reportText) throws Exception {
        Path server = tmp.resolve("server");
        JsonObject staging = FactsAssemblyCases.serverStaging(server, false);
        Path crashes = server.resolve("crash-reports");
        Files.delete(crashes.resolve("crash-2026-11-07_10.00.00-server.txt"));
        Path file = crashes.resolve("crash-2026-11-07_11.00.00-server.txt");
        Files.writeString(file, reportText, StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.from(FactsAssemblyCases.NOW.minusSeconds(3600)));
        double cutoff = FactsAssemblyCases.NOW.minusSeconds(24L * 3600).getEpochSecond();
        CrashReportScanner.scanCrashReports(server.toString(), staging, cutoff, ReportProgress.NOOP);
        return staging;
    }

    private static JsonObject firstReport(JsonObject staging) {
        return staging.getAsJsonObject("minecraft").getAsJsonArray("new_crash_reports").get(0).getAsJsonObject();
    }

    @Test
    void scanSavesATickingObjectAndNoReportText() throws Exception {
        JsonObject row = firstReport(scan(BLOCK));
        JsonObject t = row.getAsJsonObject("ticking");
        assertEquals("block_entity", t.get("kind").getAsString());
        assertEquals("create:encased_fluid_pipe", t.get("type").getAsString());
        assertEquals("-156, 215, -1534", t.get("pos").getAsString());
        assertEquals(false, t.get("player").getAsBoolean());
        assertFalse(t.has("player_name"));
        assertFalse(row.has("text"));
        assertFalse(row.has("raw"));
        assertFalse(row.toString().contains("Block location"), "the report text is not stored");
    }

    @Test
    void scanKeepsAPlayerName() throws Exception {
        JsonObject t = firstReport(scan(PLAYER)).getAsJsonObject("ticking");
        assertEquals("entity", t.get("kind").getAsString());
        assertEquals(true, t.get("player").getAsBoolean());
        assertEquals("Hana_Sky", t.get("player_name").getAsString());
        assertEquals("1, 64, -4", t.get("pos").getAsString());
    }

    @Test
    void scanWithoutASectionWritesNoTickingKey() throws Exception {
        JsonObject row = firstReport(scan("---- Minecraft Crash Report ----\nDescription: Watching Server\n"));
        assertFalse(row.has("ticking"));
    }

    @Test
    void factsReadTheObjectBeforeTheText() {
        JsonObject crash = new JsonObject();
        crash.addProperty("summary", "s");
        JsonObject ticking = new JsonObject();
        ticking.addProperty("kind", "entity");
        ticking.addProperty("type", "minecraft:player");
        ticking.addProperty("pos", "1, 2, 3");
        ticking.addProperty("player", true);
        ticking.addProperty("player_name", "Hana_Sky");
        crash.add("ticking", ticking);
        // The text says something else; the object wins.
        crash.addProperty("text", "-- Block entity being ticked --\nDetails:\n\tName: a:b // x\n");
        JsonObject row = new JsonObject();
        row.addProperty("summary", "row");
        Facts f = FactsBuilder.crashFacts(
                EvalContext.of(crash, row, new JsonArray(), new JsonArray(), "", "", ""),
                new ServerScope("1.21.1", "neoforge"));
        assertEquals("entity", f.get("crash.ticking.kind").orElseThrow());
        assertEquals("minecraft:player", f.get("crash.ticking.type").orElseThrow());
        assertEquals("1, 2, 3", f.get("crash.ticking.pos").orElseThrow());
        assertEquals(Boolean.TRUE, f.get("crash.ticking.player").orElseThrow());
        assertEquals("Hana_Sky", f.get("crash.ticking.player_name").orElseThrow());
    }

    @Test
    void factsNeedNoReportTextWhenTheObjectIsThere() {
        JsonObject crash = new JsonObject();
        JsonObject ticking = new JsonObject();
        ticking.addProperty("kind", "block_entity");
        ticking.addProperty("type", "create:encased_fluid_pipe");
        ticking.addProperty("pos", "-156, 215, -1534");
        ticking.addProperty("player", false);
        crash.add("ticking", ticking);
        Facts f = FactsBuilder.crashFacts(
                EvalContext.of(crash, new JsonObject(), new JsonArray(), new JsonArray(), "", "", ""),
                new ServerScope("1.21.1", "neoforge"));
        assertEquals("block_entity", f.get("crash.ticking.kind").orElseThrow());
        assertEquals(Boolean.FALSE, f.get("crash.ticking.player").orElseThrow());
        assertTrue(f.get("crash.ticking.player_name").isEmpty());
    }

    @Test
    void crashRowCarriesTheTickingObjectAndTheRuleSentence() throws Exception {
        JsonObject out = FactsBuilder.buildFacts(scan(BLOCK),
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        JsonObject row = out.getAsJsonObject("optional").getAsJsonArray("crash_summaries").get(0).getAsJsonObject();
        assertEquals("create:encased_fluid_pipe", row.getAsJsonObject("ticking").get("type").getAsString());
        String sentence = row.get("rule_summary").getAsString();
        assertTrue(sentence.contains("create:encased_fluid_pipe"), sentence);
        assertTrue(sentence.contains("-156, 215, -1534"), sentence);
        assertFalse(sentence.contains("{"), sentence);
    }

    @Test
    void aPlayerRowKeepsTheNameInTheSentence() throws Exception {
        JsonObject out = FactsBuilder.buildFacts(scan(PLAYER),
                LimitResolver.bookOnly(RulebookService.builtin().current()));
        JsonObject row = out.getAsJsonObject("optional").getAsJsonArray("crash_summaries").get(0).getAsJsonObject();
        assertEquals("Hana_Sky", row.getAsJsonObject("ticking").get("player_name").getAsString());
        assertTrue(row.get("rule_summary").getAsString().contains("Hana_Sky"));
    }
}
