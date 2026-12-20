package dev.mcstatus.watchtower.core.analyze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.ModIssuePeekBuilder;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * LL4 patch #2: a missing access transformer line is quiet. NeoForge skips the entry and keeps loading, so the
 * recommendation carries no action and no blocking, opens no update-conflict row and stays info in the peek. It
 * stays severe when the same mod also failed to load.
 */
class AccessTransformerQuietTest {

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static JsonObject row(String mod, int total, String top, String cats, boolean bootOnly) {
        return json("{\"mod_id\":\"" + mod + "\",\"total\":" + total + ",\"top_category\":\"" + top
                + "\",\"by_category\":" + cats + (bootOnly ? ",\"boot_only\":true" : "")
                + ",\"sample_line\":\"x\"}");
    }

    private static JsonObject rec(JsonObject row) {
        JsonObject optional = new JsonObject();
        JsonArray rows = new JsonArray();
        rows.add(row);
        optional.add("mod_log_errors", rows);
        return ModIssueAdvisor.analyze(optional, limits()).recommendations().get(0).getAsJsonObject();
    }

    private static JsonObject alone(boolean bootOnly) {
        return row("examplemod", 1, "mod_version_mismatch", "{\"mod_version_mismatch\":1}", bootOnly);
    }

    @Test
    void lineAloneHasNoActionAndNoBlocking() {
        for (boolean bootOnly : new boolean[] {false, true}) {
            JsonObject rec = rec(alone(bootOnly));
            assertFalse(rec.has("action"), "no action: " + rec);
            assertFalse(rec.has("action_detail"), "no action detail: " + rec);
            assertEquals("[\"If the server runs and nothing is missing in play, you do not have to do anything.\","
                    + "\"Do not remove examplemod because of this line.\",\"If examplemod fails later, tell its author.\"]",
                    rec.get("fix_steps").toString(), "no remove-the-mod steps");
            assertFalse(rec.has("blocking") && rec.get("blocking").getAsBoolean(), "never blocking: " + rec);
            assertEquals("info", rec.get("severity").getAsString());
        }
    }

    @Test
    void quietRowIsNotActionNeededAndSevereRowIs() {
        assertFalse(rec(alone(false)).get("action_needed").getAsBoolean());
        JsonObject severe = rec(row("examplemod", 13, "mod_version_mismatch", "{\"mod_version_mismatch\":12,\"logger_error\":1}", true));
        assertTrue(severe.get("action_needed").getAsBoolean(), severe.toString());
        JsonObject loadFail = rec(row("examplemod", 4, "mod_load_failed",
                "{\"mod_version_mismatch\":1,\"mod_load_failed\":3}", false));
        assertTrue(loadFail.get("action_needed").getAsBoolean(), loadFail.toString());
    }

    @Test
    void peekTitleForTheLineAloneSaysAccessTransformer() {
        JsonObject entry = peek(alone(false));
        assertTrue(entry.get("title").getAsString().contains("access transformer"), entry.toString());
        assertFalse(entry.get("title").getAsString().contains("version mismatch"), entry.toString());
        assertFalse(entry.has("doc_url"), entry.toString());
        JsonObject withOthers = peek(row("examplemod", 13, "mod_version_mismatch", "{\"mod_version_mismatch\":12,\"logger_error\":1}", false));
        assertTrue(withOthers.get("title").getAsString().contains("version mismatch"), withOthers.toString());
    }

    @Test
    void lineAloneSaysItKeepsLoading() {
        JsonObject rec = rec(alone(false));
        String text = rec.get("why").getAsString() + " " + rec.get("fix").getAsString();
        assertTrue(text.contains("access transformer"), text);
        assertTrue(text.contains("keeps loading"), text);
        assertTrue(text.contains("tell its author"), text);
        assertFalse(text.contains("—"), "no em dash: " + text);
    }

    @Test
    void lineWithOtherErrorsFromTheSameModStaysSevere() {
        JsonObject rec = rec(row("examplemod", 13, "mod_version_mismatch", "{\"mod_version_mismatch\":12,\"logger_error\":1}", true));
        // LL4 task 14 N1: the lines do not say that an update is the fix, and the row says no remove.
        assertFalse(rec.has("action"), rec.toString());
        assertFalse(rec.toString().contains("emove"), rec.toString());
        assertTrue(rec.get("action_needed").getAsBoolean());
        assertTrue(rec.get("blocking").getAsBoolean());
    }

    @Test
    void lineWithALoadFailureStaysSevere() {
        JsonObject rec = rec(row("examplemod", 4, "mod_load_failed",
                "{\"mod_version_mismatch\":1,\"mod_load_failed\":3}", false));
        assertEquals("mod_load_failed", rec.get("category").getAsString());
        assertTrue(rec.get("action_needed").getAsBoolean());
        // LL4 task 14: the line does not say that an update is the fix.
        assertFalse(rec.has("action"), rec.toString());
    }

    @Test
    void aLineThatCallsAJarDamagedProvesNoRemoval() {
        JsonObject rec = rec(row("examplemod", 1, "mod_corrupt", "{\"mod_corrupt\":1}", false));
        assertFalse(rec.has("action"), rec.toString());
        assertTrue(rec.get("action_needed").getAsBoolean());
    }

    // ---- the peek row (issue.mod.log)

    private static JsonObject peek(JsonObject row) {
        JsonArray rows = new JsonArray();
        rows.add(row);
        return ModIssuePeekBuilder.buildPeekEntries(rows, limits()).get(0).getAsJsonObject();
    }

    @Test
    void peekStaysInfoForTheLineAlone() {
        assertEquals("info", peek(alone(false)).get("severity").getAsString());
    }

    @Test
    void peekHintForTheLineAloneDoesNotSendYouToAnotherBuild() {
        JsonObject entry = peek(alone(false));
        String hints = entry.get("hints").toString();
        assertTrue(hints.contains("tell its author"), hints);
        assertFalse(hints.contains("matches this server"), hints);
        assertFalse(entry.has("fix_steps"), entry.toString());
    }

    @Test
    void peekIsCriticalWhenTheSameModAlsoLogsOtherErrors() {
        JsonObject withOthers = row("examplemod", 13, "mod_version_mismatch", "{\"mod_version_mismatch\":12,\"logger_error\":1}", false);
        assertEquals("critical", peek(withOthers).get("severity").getAsString());
        JsonObject loadFail = row("examplemod", 4, "mod_load_failed",
                "{\"mod_version_mismatch\":1,\"mod_load_failed\":3}", false);
        assertEquals("critical", peek(loadFail).get("severity").getAsString());
    }

    @Test
    void peekForAnotherRankFourCategoryIsStillCritical() {
        assertEquals("critical",
                peek(row("examplemod", 1, "mod_corrupt", "{\"mod_corrupt\":1}", false)).get("severity").getAsString());
    }

    // ---- the update-conflict row

    private static JsonObject facts(String modRows) {
        JsonObject staging = json("{\"flags\":{\"java_running\":true},\"minecraft\":{},\"optional\":{\"mod_log_errors\":["
                + modRows + "]}}");
        return FactsBuilder.buildFacts(staging, Instant.parse("2026-07-28T15:00:00Z"), limits());
    }

    private static JsonObject issue(JsonObject facts, String id) {
        for (JsonElement el : facts.getAsJsonArray("issues")) {
            if (id.equals(el.getAsJsonObject().get("id").getAsString())) {
                return el.getAsJsonObject();
            }
        }
        return null;
    }

    @Test
    void lineAloneOpensNoUpdateConflictAndNoLoadFailure() {
        JsonObject f = facts("{\"mod_id\":\"examplemod\",\"total\":1,\"boot_only\":true,"
                + "\"by_category\":{\"mod_version_mismatch\":1}}");
        assertNull(issue(f, "issue.mod.update-conflict"));
        assertNull(issue(f, "issue.mod.load-failed"));
    }

    @Test
    void lineWithALoadFailureStillOpensUpdateConflict() {
        JsonObject f = facts("{\"mod_id\":\"examplemod\",\"total\":4,"
                + "\"by_category\":{\"mod_version_mismatch\":1,\"mod_load_failed\":3}}");
        assertNotNull(issue(f, "issue.mod.update-conflict"));
    }

    @Test
    void anotherLoadFailureStillOpensUpdateConflict() {
        JsonObject f = facts("{\"mod_id\":\"badmod\",\"total\":5,\"by_category\":{\"mod_load_failed\":5}}");
        assertNotNull(issue(f, "issue.mod.update-conflict"));
    }

    @Test
    void lineAlongsideAnotherModsFailureDoesNotAddToTheConflictCount() {
        JsonObject f = facts("{\"mod_id\":\"examplemod\",\"total\":1,\"by_category\":{\"mod_version_mismatch\":1}},"
                + "{\"mod_id\":\"badmod\",\"total\":5,\"by_category\":{\"mod_load_failed\":5}}");
        JsonObject conflict = issue(f, "issue.mod.update-conflict");
        assertNotNull(conflict);
        assertFalse(conflict.get("message").getAsString().contains("2 mod"), conflict.toString());
    }
}
