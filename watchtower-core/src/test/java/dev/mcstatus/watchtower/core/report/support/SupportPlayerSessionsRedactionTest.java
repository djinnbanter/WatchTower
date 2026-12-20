package dev.mcstatus.watchtower.core.report.support;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.world.PlayerSessionStore;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shareable state file carries the session history with codes for names; the local ledger keeps them plain. */
class SupportPlayerSessionsRedactionTest {

    private static final long NOW = Instant.parse("2026-12-08T12:00:00Z").getEpochSecond();

    private static JsonObject doc() {
        return doc(NOW);
    }

    /** The rows dated from {@code now}: statePackText trims the ledger by the real clock. */
    private static JsonObject doc(long now) {
        JsonObject section = new JsonObject();
        JsonArray rows = new JsonArray();
        rows.add(row("Alex", now - 3_600, now - 1_800, "left"));
        rows.add(row("alex", now - 90_000, now - 88_000, "timed_out"));
        rows.add(row("Steve", now - 600, null, null));
        rows.add(row("OldTimer", now - 20 * 86_400L, now - 20 * 86_400L + 900, "kicked"));
        section.addProperty("v", 1);
        section.add("rows", rows);
        JsonObject doc = new JsonObject();
        doc.add(PlayerSessionStore.SECTION, section);
        return doc;
    }

    private static JsonObject row(String p, long j, Long l, String r) {
        JsonObject o = new JsonObject();
        o.addProperty("p", p);
        o.addProperty("j", j);
        if (l != null) {
            o.addProperty("l", l);
        }
        if (r != null) {
            o.addProperty("r", r);
        }
        return o;
    }

    @Test
    void sharedSectionHasCodesNotNamesAndOnlyTheLastSevenDays() {
        JsonObject shared = PlayerSessionStore.forSharing(doc().getAsJsonObject(PlayerSessionStore.SECTION), NOW);
        String text = shared.toString();
        assertFalse(text.contains("Alex") || text.contains("alex"), text);
        assertFalse(text.contains("Steve"), text);
        assertFalse(text.contains("OldTimer"), text);
        JsonArray rows = shared.getAsJsonArray("rows");
        assertEquals(3, rows.size(), "OldTimer is past 7 days");
        String first = rows.get(0).getAsJsonObject().get("p").getAsString();
        assertTrue(first.matches("player-\\d+"), first);
        assertEquals(first, rows.get(1).getAsJsonObject().get("p").getAsString(),
                "the same player in another letter case is the same code");
        assertTrue(!first.equals(rows.get(2).getAsJsonObject().get("p").getAsString()));
    }

    @Test
    void theSupportStateTextHidesNamesAndTheSourceDocIsLeftAlone() {
        JsonObject doc = doc();
        String before = doc.toString();
        String pack = SupportComposer.statePackText(doc);
        assertFalse(pack.contains("Alex"), pack);
        assertFalse(pack.contains("Steve"), pack);
        assertEquals(before, doc.toString(), "the local ledger stays plain");
        assertTrue(doc.toString().contains("Alex"));
        assertTrue(JsonParser.parseString(pack).getAsJsonObject().has(PlayerSessionStore.SECTION)
                || pack.contains("player_sessions"));
    }

    @Test
    void aPlayerHasTheSameTokenInThePackLogsAndInTheStateSection() {
        PlayerTokens tokens = PlayerTokens.hiding();
        tokens.addPlayer("Alex", null);
        String log = tokens.replaceNames("[12:00:01] [Server thread/INFO]: Alex joined the game",
                dev.mcstatus.watchtower.core.report.RedactionReport.Counter.NONE);
        String logToken = java.util.regex.Pattern.compile("player-\\d+").matcher(log).results()
                .map(java.util.regex.MatchResult::group).findFirst().orElseThrow();
        String pack = SupportComposer.statePackText(doc(Instant.now().getEpochSecond()), tokens);
        assertFalse(pack.contains("Alex") || pack.contains("alex"), pack);
        assertFalse(log.contains("Alex"), log);
        assertTrue(pack.contains("\"" + logToken + "\""), "state uses " + logToken + ": " + pack);
    }

    @Test
    void aPackThatKeepsNamesStillCodesTheSessionLedger() {
        JsonObject shared = PlayerSessionStore.forSharing(doc().getAsJsonObject(PlayerSessionStore.SECTION), NOW,
                PlayerTokens.keepNames());
        assertFalse(shared.toString().contains("Alex") || shared.toString().contains("alex"), shared.toString());
        assertTrue(shared.toString().contains("\"player-"), shared.toString());
    }

    @Test
    void eachCallWithoutAPackStartsItsOwnTable() {
        JsonObject a = PlayerSessionStore.forSharing(doc().getAsJsonObject(PlayerSessionStore.SECTION), NOW);
        JsonObject b = PlayerSessionStore.forSharing(doc().getAsJsonObject(PlayerSessionStore.SECTION), NOW);
        assertEquals(a, b, "deterministic inside one call, no fixed hash of the name");
        assertFalse(a.toString().matches(".*p-[0-9a-f]{8}.*"));
    }
}
