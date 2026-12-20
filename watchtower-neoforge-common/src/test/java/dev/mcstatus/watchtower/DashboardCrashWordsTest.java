package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.Source;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class DashboardCrashWordsTest {

    @Test
    void externalKillAndOpsOnlyRowsGetWords() {
        JsonObject ops = JsonParser.parseString(
                "{\"external_kill\":{\"killed_at\":\"2026-11-01T10:00:00Z\",\"subtype\":\"oom\"}}").getAsJsonObject();
        JsonArray rows = new JsonArray();
        dev.mcstatus.watchtower.http.routes.CrashRoutes.appendExternalKillRows(ops, rows);
        rows.add(JsonParser.parseString("{\"file\":\"crash-2.txt\",\"failure_kind\":\"watchdog\"}"));
        assertEquals(2, rows.size());

        dev.mcstatus.watchtower.http.routes.CrashRoutes.fillMissingCrashWords(rows);

        JsonObject kill = rows.get(0).getAsJsonObject();
        assertEquals("Killed by the OS out-of-memory killer", kill.get("title").getAsString());
        assertTrue(kill.has("fix_headline"));
        assertTrue(kill.getAsJsonArray("fix_steps").size() > 0);
        JsonObject opsOnly = rows.get(1).getAsJsonObject();
        assertEquals("Server tick hang", opsOnly.get("title").getAsString());
        assertTrue(opsOnly.has("fix_headline"));
        assertTrue(opsOnly.getAsJsonArray("fix_steps").size() > 0);
    }

    @Test
    void factsRowWithTitleIsNotFilledAgain() {
        JsonArray rows = new JsonArray();
        rows.add(JsonParser.parseString(
                "{\"file\":\"crash-1.txt\",\"failure_kind\":\"watchdog\",\"title\":\"From facts\","
                        + "\"fix_headline\":\"Facts headline\",\"fix_steps\":[\"Only step\"]}"));
        dev.mcstatus.watchtower.http.routes.CrashRoutes.fillMissingCrashWords(rows);
        JsonObject row = rows.get(0).getAsJsonObject();
        assertEquals("From facts", row.get("title").getAsString());
        assertEquals("Facts headline", row.get("fix_headline").getAsString());
        assertEquals(1, row.getAsJsonArray("fix_steps").size());
        assertEquals(false, row.has("fix_headline_first"));
    }

    @Test
    void overlayThatChangesTheKindRefillsTheWords() {
        JsonArray summaries = new JsonArray();
        summaries.add(JsonParser.parseString(
                "{\"file\":\"crash-3.txt\",\"failure_kind\":\"unknown\",\"title\":\"unknown\","
                        + "\"fix_headline\":\"unknown\",\"fix_steps\":[\"Old step\"]}"));
        JsonArray entries = new JsonArray();
        entries.add(JsonParser.parseString(
                "{\"file\":\"crash-3.txt\",\"failure_kind\":\"watchdog\",\"confidence\":\"high\"}"));

        JsonObject row = dev.mcstatus.watchtower.http.routes.CrashRoutes.mergeCrashRows(summaries, entries).get(0).getAsJsonObject();

        assertEquals("watchdog", row.get("failure_kind").getAsString());
        assertEquals("Server tick hang", row.get("title").getAsString());
        assertNotEquals("unknown", row.get("fix_headline").getAsString());
        assertNotEquals("Old step", row.getAsJsonArray("fix_steps").get(0).getAsString());
        assertEquals("high", row.get("confidence").getAsString());
        assertTrue(row.has("confidence_label"));
    }


    @Test
    void overlayThatChangesTheKindDropsTheOldPlan() {
        JsonArray summaries = new JsonArray();
        summaries.add(JsonParser.parseString(
                "{\"file\":\"crash-3.txt\",\"failure_kind\":\"unknown\",\"title\":\"unknown\","
                        + "\"fix_plan\":{\"headline\":\"Old\",\"steps\":[],\"family\":\"other\",\"chip_label\":\"Other\","
                        + "\"chip_tone\":\"neutral\",\"filters\":[\"other\"]}}"));
        JsonArray entries = new JsonArray();
        entries.add(JsonParser.parseString(
                "{\"file\":\"crash-3.txt\",\"failure_kind\":\"watchdog\",\"confidence\":\"high\"}"));
        JsonArray rows = dev.mcstatus.watchtower.http.routes.CrashRoutes.mergeCrashRows(summaries, entries);
        dev.mcstatus.watchtower.http.routes.CrashRoutes.fillMissingCrashWords(rows);
        assertEquals("Hang", rows.get(0).getAsJsonObject().getAsJsonObject("fix_plan").get("chip_label").getAsString());
    }
    @Test
    void titleThatIsNotATextDoesNotThrow() {
        JsonArray rows = new JsonArray();
        rows.add(JsonParser.parseString("{\"file\":\"crash-4.txt\",\"failure_kind\":\"watchdog\",\"title\":{\"a\":1}}"));
        rows.add(JsonParser.parseString("{\"file\":\"crash-5.txt\",\"failure_kind\":\"watchdog\",\"title\":[\"x\"]}"));
        dev.mcstatus.watchtower.http.routes.CrashRoutes.fillMissingCrashWords(rows);
        assertEquals("Server tick hang", rows.get(0).getAsJsonObject().get("title").getAsString());
        assertEquals("Server tick hang", rows.get(1).getAsJsonObject().get("title").getAsString());
    }

    /** The preview lookup says what the jar says for the preview's external kill (skipped when the Desk data is absent, as in the public export). */
    @Test
    void previewExternalKillWordsEqualTheJarsWords() throws IOException {
        Path data = null;
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && p != null; i++, p = p.getParent()) {
            Path d = p.resolve("web").resolve("dashboard-archive-2026-12").resolve("data");
            if (Files.isRegularFile(d.resolve("ops-cache.json")) && Files.isRegularFile(d.resolve("preview-knowledge.json"))) {
                data = d;
                break;
            }
        }
        assumeTrue(data != null, "web/dashboard-archive-2026-12/data is not in this tree");
        JsonObject ops = JsonParser.parseString(Files.readString(data.resolve("ops-cache.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject lookup = JsonParser.parseString(Files.readString(data.resolve("preview-knowledge.json"), StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("external_kill");
        JsonArray rows = new JsonArray();
        dev.mcstatus.watchtower.http.routes.CrashRoutes.appendExternalKillRows(ops, rows);
        assertTrue(rows.size() > 0, "the preview ops cache has no external kill");
        dev.mcstatus.watchtower.http.routes.CrashRoutes.fillMissingCrashWords(rows);
        for (int i = 0; i < rows.size(); i++) {
            JsonObject row = rows.get(i).getAsJsonObject();
            String subtype = row.has("subtype") ? row.get("subtype").getAsString() : "";
            JsonObject words = lookup.getAsJsonObject(subtype);
            assertTrue(words != null, "lookup misses external kill subtype '" + subtype + "'");
            for (String f : java.util.List.of("title", "fix_headline", "fix_headline_first", "fix_steps", "confidence_label")) {
                assertEquals(row.get(f), words.get(f), f);
            }
        }
        assertEquals("Killed by the OS out-of-memory killer", rows.get(0).getAsJsonObject().get("title").getAsString());
    }

    @Test
    void groupedCrashesResponseCarriesWordsOnEveryMember() {
        JsonObject ops = JsonParser.parseString(
                "{\"external_kill\":{\"killed_at\":\"2026-11-01T10:00:00Z\",\"subtype\":\"oom\"}}").getAsJsonObject();
        JsonArray entries = new JsonArray();
        dev.mcstatus.watchtower.http.routes.CrashRoutes.appendExternalKillRows(ops, entries);
        entries.add(JsonParser.parseString(
                "{\"file\":\"crash-2026-07-11_02-15-33-server.txt\",\"failure_kind\":\"watchdog\"}"));
        JsonArray summaries = new JsonArray();
        summaries.add(JsonParser.parseString(
                "{\"file\":\"crash-2026-07-10_19-04-12-server.txt\",\"failure_kind\":\"mod_runtime\"}"));

        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(summaries, entries, "2026-11-01T10:05:00Z",
                new JsonObject());

        int members = 0;
        for (var gel : out.getAsJsonArray("groups")) {
            for (var mel : gel.getAsJsonObject().getAsJsonArray("members")) {
                JsonObject m = mel.getAsJsonObject();
                members++;
                String file = m.get("file").getAsString();
                assertTrue(m.has("title") && !m.get("title").getAsString().isBlank(), "title: " + file);
                assertTrue(m.has("fix_headline") && !m.get("fix_headline").getAsString().isBlank(),
                        "fix_headline: " + file);
                assertTrue(m.has("fix_steps") && m.getAsJsonArray("fix_steps").size() > 0, "fix_steps: " + file);
            }
        }
        assertEquals(3, members);
    }

    @Test
    void createContraptionTitleAgreesWithHeadlineFromFactsOrOpsRow() {
        String plain = "Create hit a contraption collision while ticking.";
        // Facts row (has create_issue) and ops row (no create_issue) for the same file: facts words win.
        JsonArray summaries = new JsonArray();
        summaries.add(JsonParser.parseString(
                "{\"file\":\"crash-a.txt\",\"failure_kind\":\"mod_runtime\",\"primary_mod_id\":\"create\","
                        + "\"create_issue\":\"contraption_collision\",\"plain_english\":\"" + plain + "\"}"));
        dev.mcstatus.watchtower.core.analyze.CrashFixWords.fill(summaries.get(0).getAsJsonObject());
        String factsTitle = summaries.get(0).getAsJsonObject().get("title").getAsString();
        JsonArray entries = new JsonArray();
        entries.add(JsonParser.parseString(
                "{\"file\":\"crash-a.txt\",\"failure_kind\":\"mod_runtime\",\"primary_mod_id\":\"create\","
                        + "\"plain_english\":\"" + plain + "\"}"));
        // A second file known only to the ops cache.
        entries.add(JsonParser.parseString(
                "{\"file\":\"crash-b.txt\",\"failure_kind\":\"mod_runtime\",\"primary_mod_id\":\"create\","
                        + "\"plain_english\":\"" + plain + "\"}"));

        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(summaries, entries, null, new JsonObject());

        assertEquals("Create contraption collision", factsTitle);
        int seen = 0;
        for (var gel : out.getAsJsonArray("groups")) {
            for (var mel : gel.getAsJsonObject().getAsJsonArray("members")) {
                JsonObject m = mel.getAsJsonObject();
                seen++;
                assertEquals(factsTitle, m.get("title").getAsString(), m.get("file").getAsString());
                assertTrue(m.get("fix_headline").getAsString().toLowerCase().contains("contraption"),
                        m.get("fix_headline").getAsString());
            }
        }
        assertEquals(2, seen);
    }

    @AfterEach
    void forgetBook() {
        RulebookRuntime.clearForTest();
    }

    /** A row from facts written before the plan moved to the server: it has words and a title but no fix_plan. */
    @Test
    void titledRowWithoutPlanGetsOne() {
        JsonArray rows = new JsonArray();
        rows.add(JsonParser.parseString(
                "{\"file\":\"crash-1.txt\",\"failure_kind\":\"watchdog\",\"title\":\"From facts\","
                        + "\"fix_headline\":\"Facts headline\",\"fix_steps\":[\"Only step\"]}"));
        dev.mcstatus.watchtower.http.routes.CrashRoutes.fillMissingCrashWords(rows);
        JsonObject row = rows.get(0).getAsJsonObject();
        assertEquals("From facts", row.get("title").getAsString());
        assertEquals("Facts headline", row.get("fix_headline").getAsString());
        assertEquals("Hang", row.getAsJsonObject("fix_plan").get("chip_label").getAsString());
    }

    @Test
    void titledRowKeepsThePlanItAlreadyHas() {
        JsonArray rows = new JsonArray();
        rows.add(JsonParser.parseString(
                "{\"file\":\"crash-1.txt\",\"failure_kind\":\"watchdog\",\"title\":\"From facts\","
                        + "\"fix_plan\":{\"headline\":\"Kept\",\"steps\":[],\"family\":\"hang\",\"chip_label\":\"Hang\","
                        + "\"chip_tone\":\"danger\",\"filters\":[\"hang\"]}}"));
        dev.mcstatus.watchtower.http.routes.CrashRoutes.fillMissingCrashWords(rows);
        assertEquals("Kept", rows.get(0).getAsJsonObject().getAsJsonObject("fix_plan").get("headline").getAsString());
    }

    @Test
    void rowsFilledLateGetAPlan() {
        JsonArray rows = new JsonArray();
        rows.add(JsonParser.parseString("{\"file\":\"crash-2.txt\",\"failure_kind\":\"watchdog\"}"));
        dev.mcstatus.watchtower.http.routes.CrashRoutes.fillMissingCrashWords(rows);
        assertEquals("Hang", rows.get(0).getAsJsonObject().getAsJsonObject("fix_plan").get("chip_label").getAsString());
    }

    @Test
    void servedGroupsCarryFixPlanOnEveryMember() {
        JsonArray summaries = new JsonArray();
        summaries.add(JsonParser.parseString(
                "{\"file\":\"crash-2026-07-10_19-04-12-server.txt\",\"failure_kind\":\"mod_runtime\",\"title\":\"Old pack\"}"));
        JsonArray entries = new JsonArray();
        entries.add(JsonParser.parseString(
                "{\"file\":\"crash-2026-07-11_02-15-33-server.txt\",\"failure_kind\":\"watchdog\"}"));
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(summaries, entries, null, new JsonObject());
        int members = 0;
        for (var gel : out.getAsJsonArray("groups")) {
            for (var mel : gel.getAsJsonObject().getAsJsonArray("members")) {
                members++;
                assertTrue(mel.getAsJsonObject().has("fix_plan"), mel.getAsJsonObject().get("file").getAsString());
            }
        }
        assertEquals(2, members);
    }

    /** A book installed after boot decides the family of a kind the built-in book does not know. */
    @Test
    void installedBookFamilyReachesTheServedPlan(@TempDir Path temp) throws IOException {
        String row = "{\"file\":\"crash-9.txt\",\"failure_kind\":\"brand_new_kind\",\"title\":\"New kind\"}";
        RulebookRuntime.install(RulebookService.builtin());
        assertEquals("other", servedFamily(row));

        Path root = Files.createTempDirectory(temp, "family");
        Path p = root.resolve("rules/crash/test/brand-new.yaml");
        Files.createDirectories(p.getParent());
        Files.writeString(p, "id: crash.test.brand-new\n"
                + "shows_on: crashes\n"
                + "priority: 100\n"
                + "applies_to:\n  minecraft: [all versions]\n  loader: [all loaders]\n"
                + "when:\n  fact: crash.text.combined\n  regex: 'brandnewkind'\n"
                + "result:\n  type: brand_new_kind\n  confidence: high\n"
                + "meta:\n  family: mod\n"
                + "text:\n  summary: A new kind.\n", StandardCharsets.UTF_8);
        var loaded = RulebookLoader.loadFolder(root, Source.LOCAL);
        assertEquals(java.util.List.of(), loaded.diagnostics());
        RulebookRuntime.install(new RulebookService(new Rulebook("l", "1", loaded.book().rules(), Map.of(), Map.of(),
                Map.of(), loaded.book().factsRead())));
        assertEquals("mod", servedFamily(row));
        assertSame(DashboardHttpServer.crashFamilies(), DashboardHttpServer.crashFamilies(), "cached by book identity");
    }

    private static String servedFamily(String row) {
        JsonArray summaries = new JsonArray();
        summaries.add(JsonParser.parseString(row));
        JsonObject out = DashboardHttpServer.assembleGroupedCrashes(summaries, new JsonArray(), null, new JsonObject());
        return out.getAsJsonArray("groups").get(0).getAsJsonObject().getAsJsonArray("members").get(0)
                .getAsJsonObject().getAsJsonObject("fix_plan").get("family").getAsString();
    }
}
