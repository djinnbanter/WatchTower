package dev.mcstatus.watchtower.core.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** LL4 task 16: a client-only mod that loads fine on a server is plain info. Only proof of a failure is a warning. */
class ClientOnlyLoadsFineTest {

    private static final String RULE = "issue.mod.client-on-server";
    private static final String ROW = RULE + ".alphamod";
    private static final String LIGHT = "\"mods_light\":{\"client_only_mods\":[{\"mod_id\":\"alphamod\","
            + "\"bucket\":\"likely_removable\",\"confidence\":\"high\",\"display_name\":\"Alpha Mod\","
            + "\"reason\":\"Draws a map on the client only\",\"removal_advice\":\"Remove it now.\"%s}]}";

    private static JsonObject cache(String more) {
        return LiveRuleSupport.cache("{" + LIGHT.formatted("") + (more.isEmpty() ? "" : "," + more) + "}");
    }

    private static List<String> ids(JsonObject cache) {
        return LiveRuleSupport.raise(cache).stream().map(IssuesLiveRecord::id).sorted().toList();
    }

    private static String silent(String mod) {
        return "\"silent_fails\":{\"entries\":[{\"kind\":\"known.client-on-server\",\"key\":\"known.client-on-server|" + mod
                + "\",\"mod_id\":\"" + mod + "\",\"severity\":\"warning\"}]}";
    }

    private static String crash(String fields) {
        return "\"crashes\":{\"entries\":[{\"file\":\"crash-1.txt\"," + fields + "}]}";
    }

    @Test
    void theRowIsInfoAndSaysNothingFailed() {
        IssuesLiveRecord row = LiveRuleSupport.one(LiveRuleSupport.raise(cache("")), ROW);
        assertEquals("info", row.severity());
        assertEquals("Alpha Mod looks like a mod for the game client. WatchTower found no failure of it on this server. "
                + "About the mod: Draws a map on the client only", row.message());
        assertEquals("No fix is needed. Mods → Overview (Client filter) shows this mod.", row.fixSteps().get(0));
        assertEquals("Optional: if no other mod needs it, you can take it off the server. Back up the server first. "
                + "Then remove its jar from the server `mods/` folder and restart. Players can keep it in their own game.",
                row.fixSteps().get(1));
        assertEquals(2, row.fixSteps().size());
    }

    @Test
    void aProvenClientClassKeepsItsWarningAndTheInfoRowDoesNotSayItIsFine() {
        List<IssuesLiveRecord> rows = LiveRuleSupport.raise(cache(silent("alphamod")));
        assertEquals(List.of("issue.known.client-on-server"), rows.stream().map(IssuesLiveRecord::ruleId).toList());
        assertEquals("warning", rows.get(0).severity());
        assertEquals(List.of(), ids(LiveRuleSupport.cache("{" + LIGHT.formatted(",\"signals\":[\"log_client_refs\"]") + "}")));
    }

    @Test
    void aCrashOrAFailedLoadOfThatModIsProof() {
        for (String fields : List.of("\"primary_mod_id\":\"alphamod\",\"failure_kind\":\"mod_client_on_server\"",
                "\"primary_mod_id\":\"AlphaMod\",\"failure_kind\":\"mod_load_dependency\"",
                "\"failure_kind\":\"mod_load_failed\",\"summary\":\"These mods failed to load: betamod, alphamod.\"",
                "\"suspect_mod_id\":\"alphamod\"")) {
            assertFalse(ids(cache(crash(fields))).contains(ROW), fields);
        }
    }

    @Test
    void aWarningOfItsOwnLogLinesIsNotCalledFine() {
        String issue = "\"mod_issues\":{\"entries\":[{\"mod_id\":\"%s\",\"severity\":\"%s\",\"message\":\"m\"}]}";
        assertFalse(ids(cache(issue.formatted("alphamod", "warning"))).contains(ROW));
        assertTrue(ids(cache(issue.formatted("alphamod", "info"))).contains(ROW));
        assertTrue(ids(cache(issue.formatted("betamod", "critical"))).contains(ROW));
    }

    @Test
    void aFailureOfAnotherModDoesNotProveIt() {
        assertTrue(ids(cache(silent("betamod"))).contains(ROW));
        assertTrue(ids(cache(crash("\"primary_mod_id\":\"betamod\",\"failure_kind\":\"mod_client_on_server\"")))
                .contains(ROW));
        assertTrue(ids(cache(crash("\"failure_kind\":\"mod_load_failed\",\"summary\":\"These mods failed to load: betamod, alphamod2.\"")))
                .contains(ROW));
        assertTrue(ids(cache(crash("\"failure_kind\":\"ticking_entity\",\"primary_mod_id\":\"betamod\","
                + "\"summary\":\"betamod failed, alphamod is installed.\""))).contains(ROW));
        assertTrue(ids(cache("\"silent_fails\":{\"entries\":[{\"kind\":\"known.client-class-skipped\",\"key\":\"k|alphamod\","
                + "\"mod_id\":\"alphamod\",\"severity\":\"info\"}]}")).contains(ROW));
        assertEquals("info", LiveRuleSupport.one(LiveRuleSupport.raise(cache(silent("betamod"))), ROW).severity());
    }

    /** A saved warning row is info after one scan, in every status, and no warning counts against the grade. */
    @Test
    void savedWarningRowsBecomeInfoOnBothStores(@TempDir Path dir) throws Exception {
        SqliteStoreFixture fixture = SqliteStoreFixture.open(dir);
        SqliteOpsStore sqlite = SqliteOpsStore.open(fixture.writer(), dir.resolve("state.json"));
        try {
            for (OpsStore store : List.of(new JsonOpsStore(dir.resolve("ops.json"), dir.resolve("s.json")), sqlite)) {
                for (String status : List.of("open", "reviewed", "suppressed")) {
                    save(store, List.of(LiveRuleSupport.one(LiveRuleSupport.raise(cache("")), ROW).toBuilder()
                            .severity("warning").status(status).build()));
                    List<IssuesLiveRecord> read = IssuesLiveStore.readAll(store.readDocument());
                    assertEquals("warning", read.get(0).severity(), "the saved row");
                    save(store, LiveRuleSupport.raise(cache(""), read));
                    IssuesLiveRecord after = IssuesLiveStore.readAll(store.readDocument()).get(0);
                    assertEquals("info", after.severity(), store.getClass() + " " + status);
                    assertEquals(status, after.status());
                }
                save(store, List.of());
                JsonObject clean = store.readDocument().getAsJsonObject("status");
                save(store, LiveRuleSupport.raise(cache("")));
                JsonObject info = store.readDocument().getAsJsonObject("status");
                assertEquals(clean.get("grade"), info.get("grade"));
                assertEquals(clean.get("word"), info.get("word"));
            }
        } finally {
            sqlite.close();
            fixture.close();
        }
    }

    private static void save(OpsStore store, List<IssuesLiveRecord> rows) throws Exception {
        JsonArray list = new JsonArray();
        rows.forEach(r -> list.add(r.toJson()));
        StatusStamp.save(store, s -> s.document().add("issues_live", list));
    }
}
