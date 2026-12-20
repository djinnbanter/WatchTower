package dev.mcstatus.watchtower.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The recovery CLI reads the same merged rulebook as the mod: saved switches count. */
class DrCliRulebookTest {

    private static final String ID = "crash.mod.carryon-potion";

    @TempDir
    Path serverDir;

    @TempDir
    Path outDir;

    private void layout() throws Exception {
        String now = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("ddMMMyyyy HH:mm:ss.SSS"));
        Path logs = serverDir.resolve("logs");
        Path crashes = serverDir.resolve("crash-reports");
        Files.createDirectories(logs);
        Files.createDirectories(crashes);
        Files.writeString(logs.resolve("latest.log"), """
                [%s] [main/INFO]: Starting minecraft server version 1.21.1
                [%s] [main/FATAL]: Exception ticking world
                """.formatted(now, now), StandardCharsets.UTF_8);
        Files.writeString(crashes.resolve("crash-2026-11-01_10.00.00-server.txt"), """
                ---- Minecraft Crash Report ----
                Time: 2026-11-01 10:00:00
                Description: Exception ticking world

                java.lang.NullPointerException: Cannot invoke "Object.x()" because "player" is null
                \tat tschipp.carryon.CarryOnCommon.potionLevel(CarryOnCommon.java:12)
                """, StandardCharsets.UTF_8);
    }

    private record Captured(int exit, String out, String err) {
    }

    private Captured dr(Path zip) {
        PrintStream oldOut = System.out;
        PrintStream oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        int exit;
        try {
            exit = DrCliMain.run(new String[] {
                    "dr", "--server", serverDir.toString(), "--out", zip.toString(), "--minutes", "30"});
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
        return new Captured(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    /** Every object in the pack's facts file that carries a failure_kind (the crash rows). */
    private static List<JsonObject> crashRows(Path zip) throws Exception {
        List<JsonObject> rows = new ArrayList<>();
        try (ZipFile z = new ZipFile(zip.toFile())) {
            var entries = z.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (name.contains("facts") && name.endsWith(".json")) {
                    collect(JsonParser.parseString(new String(z.getInputStream(e).readAllBytes(),
                            StandardCharsets.UTF_8)), rows);
                }
            }
        }
        return rows;
    }

    private static void collect(JsonElement el, List<JsonObject> rows) {
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            if (o.has("failure_kind") && o.has("file")) {
                rows.add(o);
            }
            o.entrySet().forEach(x -> collect(x.getValue(), rows));
        } else if (el.isJsonArray()) {
            for (JsonElement x : (JsonArray) el) {
                collect(x, rows);
            }
        }
    }

    @Test
    void switchedOffRuleGivesNoHit() throws Exception {
        layout();
        Path on = outDir.resolve("on.zip");
        assertEquals(0, dr(on).exit());
        assertTrue(crashRows(on).stream().anyMatch(o -> o.has("rule_id")), "the rule must hit while on");

        JsonObject state = new JsonObject();
        JsonObject section = new JsonObject();
        section.add(ID, Switches.entry(false, "2026-11-01T10:00:00Z", "wtadmin"));
        state.add("rulebook_switches", section);
        Path statePath = WatchtowerFiles.state(serverDir);
        Files.createDirectories(statePath.getParent());
        Files.writeString(statePath, state.toString(), StandardCharsets.UTF_8);
        String before = Files.readString(statePath);

        Path off = outDir.resolve("off.zip");
        Captured r = dr(off);
        assertEquals(0, r.exit(), r.err());
        assertTrue(r.out().lines().findFirst().orElse("").startsWith("Rulebook: "));
        List<JsonObject> rows = crashRows(off);
        assertFalse(rows.isEmpty());
        assertTrue(rows.stream().noneMatch(o -> o.has("rule_id")), "rows: " + rows);
        assertEquals(before, Files.readString(statePath), "the CLI must not write the state file");
    }
}
