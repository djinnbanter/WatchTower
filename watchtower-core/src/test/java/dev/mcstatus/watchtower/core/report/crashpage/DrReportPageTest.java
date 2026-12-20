package dev.mcstatus.watchtower.core.report.crashpage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.dr.DrModListDiffAnalyzer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrReportPageTest {

    private static final String UUID = "123e4567-e89b-12d3-a456-426614174000";

    @TempDir
    Path dir;

    private static JsonObject facts(JsonObject... rows) {
        JsonArray a = new JsonArray();
        for (JsonObject r : rows) {
            a.add(r);
        }
        JsonObject opt = new JsonObject();
        opt.add("crash_summaries", a);
        JsonObject f = new JsonObject();
        f.add("optional", opt);
        return f;
    }

    private static JsonObject row(String file, String time, String cause) {
        JsonObject r = new JsonObject();
        r.addProperty("file", file);
        r.addProperty("time", time);
        r.addProperty("plain_english", cause);
        return r;
    }

    private String read(Path p) throws Exception {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    @Test
    void writesBesideZip() throws Exception {
        Path out = Files.createDirectories(dir.resolve("out"));
        Path server = Files.createDirectories(dir.resolve("server"));
        Path crashes = Files.createDirectories(server.resolve("crash-reports"));
        Files.writeString(crashes.resolve("crash-new.txt"), "Description: boom\nTHE-CRASH-TEXT\n");
        JsonObject f = facts(row("crash-old.txt", "2026-12-01T10:00:00", "Old one."),
                row("crash-new.txt", "2026-12-05T10:00:00", "New one."));
        Path page = DrReportPage.write(out.resolve("b.zip"), f, server, null, null, "Attempt #1 ok\n");
        assertEquals(out.resolve(DrReportPage.FILE_NAME).toAbsolutePath(), page.toAbsolutePath());
        String html = read(page);
        assertTrue(html.contains("New one."));
        assertFalse(html.contains("Old one."));
        assertTrue(html.contains("THE-CRASH-TEXT"));
        assertTrue(html.contains("Attempt #1 ok"));
        assertTrue(CrashPageHtml.embeddedRow(html).isPresent());
        assertEquals(CrashPage.Source.CLI, CrashPageHtml.mark(html).orElseThrow().source());
    }

    @Test
    void redactsIpAndUuid() throws Exception {
        Path server = Files.createDirectories(dir.resolve("server"));
        Files.createDirectories(server.resolve("crash-reports"));
        Files.writeString(server.resolve("crash-reports").resolve("crash-a.txt"),
                "player " + UUID + " from 10.0.0.5\n");
        JsonObject r = row("crash-a.txt", "2026-12-05T10:00:00", "Joined from 10.0.0.5 as " + UUID);
        Path page = DrReportPage.write(dir.resolve("b.zip"), facts(r), server, null, null, "");
        String html = read(page);
        assertFalse(html.contains("10.0.0.5"), html);
        assertFalse(html.contains(UUID), html);
        assertTrue(CrashPageHtml.embeddedRow(html).isPresent());
        assertTrue(CrashPageHtml.mark(html).isPresent());
    }

    @Test
    void noCrashRowUsesBriefHeadline() throws Exception {
        Path brief = dir.resolve("brief.md");
        Files.writeString(brief, "\n  \nThe server was killed from outside.\nMore.\n");
        Path page = DrReportPage.write(dir.resolve("b.zip"), new JsonObject(), dir, brief, null,
                "Bundle (since last start, 30m cap): 1 regular\n");
        String html = read(page);
        assertTrue(html.contains("The server was killed from outside."));
        assertFalse(html.contains("More."));
        assertTrue(html.contains("Bundle (since last start, 30m cap)"));
    }

    @Test
    void modDiffReachesThePage() throws Exception {
        var added = new DrModListDiffAnalyzer.ModChange("newmod", "added", null, "1.2", "latest.log", 3);
        var updated = new DrModListDiffAnalyzer.ModChange("oldmod", "updated", "1.0", "2.0", "latest.log", 4);
        var diff = new DrModListDiffAnalyzer.ModDiffResult(null, null, List.of(added), List.of(), List.of(updated), true);
        Path page = DrReportPage.write(dir.resolve("b.zip"), new JsonObject(), dir, null, diff, "");
        String html = read(page);
        assertTrue(html.contains("<td class=\"m\">newmod</td><td class=\"m\">-</td><td class=\"m\">1.2</td>"), html);
        assertTrue(html.contains("<td class=\"m\">oldmod</td><td class=\"m\">1.0</td><td class=\"m\">2.0</td>"), html);
    }

    @Test
    void redactsInputsAndKeepsClosingTags() throws Exception {
        Path server = Files.createDirectories(dir.resolve("server"));
        Files.createDirectories(server.resolve("crash-reports"));
        Files.writeString(server.resolve("crash-reports").resolve("crash-p.txt"), "Description: boom\npassword=abc");
        JsonObject r = row("crash-p.txt", "2026-12-05T10:00:00", "Plain.");
        r.addProperty("summary", "host 10.0.0.5 failed");
        Path page = DrReportPage.write(dir.resolve("b.zip"), facts(r), server, null, null, "");
        String html = read(page);
        assertFalse(html.contains("password=abc"), html);
        assertFalse(html.contains("10.0.0.5"), html);
        assertTrue(html.contains("</pre>"), html);
        assertTrue(CrashPageHtml.embeddedRow(html).isPresent());
    }

    @Test
    void createContraptionRowGetsTheTabWords() throws Exception {
        JsonObject r = row("crash-c.txt", "2026-12-05T10:00:00", "A Create contraption hit a null axis.");
        r.addProperty("failure_kind", "mod_runtime");
        r.addProperty("primary_mod_id", "create");
        // Words made without create_issue, as an old facts row has them.
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(r);
        JsonObject expect = r.deepCopy();
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.carryCreateIssue(expect);
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(expect);
        String old = r.get("title").getAsString();
        String want = expect.get("title").getAsString();
        assertFalse(old.equals(want), "test needs create_issue to change the title");
        Path page = DrReportPage.write(dir.resolve("b.zip"), facts(r), dir, null, null, "");
        String html = read(page);
        assertTrue(html.contains(CrashPageHtml.escape(want)), html);
        assertEquals("contraption_collision",
                CrashPageHtml.embeddedRow(html).orElseThrow().get("create_issue").getAsString());
    }

    @Test
    void historicalRowGivesWayToTheBriefHeadline() throws Exception {
        JsonObject r = row("crash-old.txt", "2026-12-01T10:00:00", "An old crash from last week.");
        r.addProperty("historical", true);
        Path brief = dir.resolve("brief.txt");
        Files.writeString(brief, "The server was killed by the host, not by a crash.\nMore.\n", StandardCharsets.UTF_8);
        Path page = DrReportPage.write(dir.resolve("b.zip"), facts(r), dir, brief, null, "");
        String html = read(page);
        assertTrue(html.contains("The server was killed by the host, not by a crash."), html);
        // The cause line comes from the brief. The old row's text may still show as its own fix headline.
        int cut = html.indexOf("class=\"do\"");
        String before = html.substring(0, cut < 0 ? html.indexOf("<details>") : cut);
        assertFalse(before.contains("An old crash from last week."), before);
    }

    @Test
    void historicalRowWithoutABriefKeepsToday() throws Exception {
        JsonObject r = row("crash-old.txt", "2026-12-01T10:00:00", "An old crash from last week.");
        r.addProperty("acknowledged", true);
        Path page = DrReportPage.write(dir.resolve("b.zip"), facts(r), dir, null, null, "");
        assertTrue(read(page).contains("An old crash from last week."));
    }

    @Test
    void liveRowKeepsItsOwnCauseEvenWithABrief() throws Exception {
        JsonObject r = row("crash-new.txt", "2026-12-05T10:00:00", "Fresh crash cause.");
        Path brief = dir.resolve("brief.txt");
        Files.writeString(brief, "Brief headline here.\n", StandardCharsets.UTF_8);
        Path page = DrReportPage.write(dir.resolve("b.zip"), facts(r), dir, brief, null, "");
        String html = read(page);
        assertTrue(html.contains("Fresh crash cause."), html);
        assertFalse(html.contains("Brief headline here."), html);
    }
}
