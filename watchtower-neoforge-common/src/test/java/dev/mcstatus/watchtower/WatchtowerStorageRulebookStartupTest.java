package dev.mcstatus.watchtower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class WatchtowerStorageRulebookStartupTest {

    private static final String FILE = "crash-2026-10-20_12.00.00-server.txt";
    private static final String OLD = "create-contraption-npe";
    private static final String NEW = "crash.create.contraption-null-axis";

    /** D31: a day before the built-in book's aliases expire (2026.11.25 + 180 days = 2027-05-24). */
    private static final java.time.Clock CLOCK =
            java.time.Clock.fixed(java.time.Instant.parse("2026-11-12T12:00:00Z"), java.time.ZoneOffset.UTC);

    @TempDir
    Path server;

    @AfterEach
    void forget() {
        RulebookRuntime.clearForTest();
    }

    private void writeState(String json) throws Exception {
        Path p = WatchtowerFiles.state(server);
        Files.createDirectories(p.getParent());
        StateFile.write(p, JsonParser.parseString(json).getAsJsonObject());
    }

    @Test
    void renamesOldIdsThenInstallsTheMergedBook() throws Exception {
        writeState("{\"acknowledged_crashes\":{\"" + FILE
                + "\":{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\",\"rule_id\":\"" + OLD + "\"}}}");
        RulebookService s = WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"), CLOCK);
        assertSame(s, RulebookRuntime.service());
        assertTrue(s.current().rules().stream().anyMatch(r -> r.id().equals(NEW)));
        JsonObject after = StateFile.load(WatchtowerFiles.state(server));
        assertEquals(NEW, after.getAsJsonObject("acknowledged_crashes").getAsJsonObject(FILE)
                .get("rule_id").getAsString());
    }

    @Test
    void savedSwitchTurnsARuleOff() throws Exception {
        writeState("{\"rulebook_switches\":{\"" + NEW + "\":false}}");
        RulebookService s = WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"), CLOCK);
        assertFalse(s.current().rules().stream().anyMatch(r -> r.id().equals(NEW)));
    }

    @Test
    void confMuteOfAnOldIdRaisesOneNoticeNamingOldAndNewId() throws Exception {
        Path conf = WatchtowerPaths.confPath(server);
        Files.createDirectories(conf.getParent());
        String line = "ISSUE_SUPPRESSIONS=" + OLD + System.lineSeparator();
        Files.writeString(conf, line);
        WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"), CLOCK);
        assertEquals(java.util.List.of("watchtower.conf names " + OLD + ", which is now " + NEW
                + ". Change the line to " + NEW + " when convenient."),
                RulebookRuntime.confOldIdNotices());
        assertEquals(line, Files.readString(conf));
    }

    @Test
    void noConfMuteMeansNoNotice() {
        WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"), CLOCK);
        assertTrue(RulebookRuntime.confOldIdNotices().isEmpty());
    }

    private static final String TEXT_ID = "text.advice.title_rate_limit";

    /** R44 final fix round: the issue key carry runs even when the merged rulebook cannot be built. */
    @Test
    void keyCarryRunsWhenTheRulebookBuildFails() throws Exception {
        writeState("{\"acknowledged_issues\":{\"issue:MOD-create-3\":{\"ackedAt\":\"2026-11-02T10:00:00Z\","
                + "\"by\":\"wtadmin\"}}}");
        RulebookService s = WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"), () -> {
            throw new java.io.IOException("bundle unreadable (test)");
        });
        assertSame(s, RulebookRuntime.service(), "the built-in rulebook is still installed");
        JsonObject after = StateFile.load(WatchtowerFiles.state(server));
        // R11 fix round 1 (named change): the key carry gives issue:MOD-create, and the id carry, which now runs on a
        // failed merge too, moves it on to the rule id. Old assertion: has("issue:MOD-create").
        assertTrue(after.getAsJsonObject("acknowledged_issues").has("issue:issue.mod.log.create"), after.toString());
        assertTrue(after.has("rulebook_migrations") && after.getAsJsonObject("rulebook_migrations").has(
                dev.mcstatus.watchtower.core.rulebook.IssueKeyMigration.MARKER), after.toString());
    }

    /** R11 fix round 1: the id carry is table-driven, so it runs when the merged book cannot be built too. */
    @Test
    void idCarryRunsWhenMergedBookFails() throws Exception {
        writeState("{\"acknowledged_issues\":{\"issue:LOG_STALE\":{\"ackedAt\":\"2026-11-02T10:00:00Z\","
                + "\"by\":\"wtadmin\"}}}");
        Path cache = WatchtowerFiles.opsCache(server);
        Files.createDirectories(cache.getParent());
        Files.writeString(cache, "{\"issues_live\":[{\"id\":\"LOG_STALE\",\"key\":\"LOG_STALE\","
                + "\"severity\":\"warning\",\"message\":\"m\",\"status\":\"reviewed\",\"window\":\"live\"}]}");
        WatchtowerStorage.startRulebook(server, LoggerFactory.getLogger("test"), () -> {
            throw new java.io.IOException("bundle unreadable (test)");
        });
        JsonObject after = StateFile.load(WatchtowerFiles.state(server));
        assertTrue(after.getAsJsonObject("acknowledged_issues").has("issue:issue.log.stale"), after.toString());
        assertFalse(after.getAsJsonObject("acknowledged_issues").has("issue:LOG_STALE"), after.toString());
        JsonObject ops = JsonParser.parseString(Files.readString(cache)).getAsJsonObject();
        java.util.List<String> keys = new java.util.ArrayList<>();
        ops.getAsJsonArray("issues_live").forEach(e -> keys.add(e.getAsJsonObject().get("key").getAsString()));
        assertEquals(java.util.List.of("issue.log.stale"), keys, "no old row beside the new one");
    }
}
