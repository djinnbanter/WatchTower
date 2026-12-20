package dev.mcstatus.watchtower.core.brief;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

/** Pins the wording of the brief's TL;DR line, byte for byte, so the words can move out of Java. */
class TldrBuilderTest {

    private static final String UP = "Server is up and logging normally.";
    private static final String NONE = "No immediate action required.";
    private static final String HEALTH = "\"health\":{\"java_running\":true,\"log_gap_minutes\":1}";

    private static String tldr(String json) {
        JsonObject facts = JsonParser.parseString(json).getAsJsonObject();
        return TldrBuilder.buildTldr(facts);
    }

    private static String issue(String id) {
        return "{\"id\":\"" + id + "\"}";
    }

    private static String up(String issuesJson) {
        return "{" + HEALTH + ",\"issues\":[" + issuesJson + "]}";
    }

    @Test
    void couldNotTell() {
        assertEquals("Could not tell whether the server is running. " + NONE,
                tldr("{\"health\":{\"java_running\":false,\"java_running_unknown\":true}}"));
    }

    @Test
    void serverDown() {
        assertEquals("Server is down. " + NONE, tldr("{\"health\":{\"java_running\":false}}"));
    }

    @Test
    void serverHungDefaultAndCustomThreshold() {
        assertEquals("Server may be hung. Logs are stale while Java is still running. " + NONE,
                tldr("{\"health\":{\"java_running\":true,\"log_gap_minutes\":20}}"));
        assertEquals(UP + " " + NONE,
                tldr("{\"health\":{\"java_running\":true,\"log_gap_minutes\":20},"
                        + "\"thresholds\":{\"log_stale_minutes\":30}}"));
    }

    @Test
    void anIdleServerWithOldLogsIsNotCalledHung() {
        // players_online_now is known and 0: quiet logs are expected, same gate as issue.log.stale
        assertEquals(UP + " " + NONE,
                tldr("{\"health\":{\"java_running\":true,\"log_gap_minutes\":20},\"minecraft\":{\"players_online_now\":0}}"));
        // a busy server with old logs is still called hung
        assertEquals("Server may be hung. Logs are stale while Java is still running. " + NONE,
                tldr("{\"health\":{\"java_running\":true,\"log_gap_minutes\":20},\"minecraft\":{\"players_online_now\":3}}"));
        // an unknown count (-1) keeps the line
        assertEquals("Server may be hung. Logs are stale while Java is still running. " + NONE,
                tldr("{\"health\":{\"java_running\":true,\"log_gap_minutes\":20},\"minecraft\":{\"players_online_now\":-1}}"));
    }

    @Test
    void upAndNormal() {
        assertEquals(UP + " " + NONE, tldr(up("")));
    }

    @Test
    void activeIssueSentences() {
        assertEquals(UP + " Out-of-memory detected. Review heap and loaders."
                        + " Address active critical issues above.",
                tldr(up("{\"id\":\"issue.memory.oom\",\"severity\":\"critical\"}")));
        assertEquals(UP + " Log output has stalled. Check if the process is hung.",
                tldr(up(issue("issue.log.stale"))));
        assertEquals(UP + " DH pregen appears paused or stalled.", tldr(up(issue("issue.pregen.dh-stall"))));
        assertEquals(UP + " Chunky pregen appears paused or stalled.", tldr(up(issue("issue.pregen.chunky-stall"))));
        assertEquals(UP + " Chunk generation is failing during pregen. Pause and inspect logs.",
                tldr(up(issue("issue.pregen.chunk-errors"))));
    }

    @Test
    void panelDownWithAndWithoutMessage() {
        assertEquals(UP + " Management panel is not running.", tldr(up(issue("issue.panel.down"))));
        assertEquals(UP + " Panel says no.", tldr(up("{\"id\":\"issue.panel.down\",\"message\":\"Panel says no.\"}")));
        assertEquals(UP + " Management panel is not running.",
                tldr(up("{\"id\":\"issue.panel.down\",\"message\":\"\"}")));
    }

    @Test
    void hostedContainerOnlyWhenNothingElseSaid() {
        String host = ",\"optional\":{\"host_environment\":{\"deployment\":\"container\"}}";
        assertEquals(UP + " This is a hosted container, so trust the Java heap over host RAM metrics. " + NONE,
                tldr("{" + HEALTH + ",\"issues\":[]" + host + "}"));
        assertEquals(UP + " Log output has stalled. Check if the process is hung.",
                tldr("{" + HEALTH + ",\"issues\":[" + issue("issue.log.stale") + "]" + host + "}"));
    }

    @Test
    void historicalCrashesCountOnlyTheWindowRows() {
        String hist = "{\"id\":\"issue.crash.report-waiting\",\"historical\":true}";
        String rows = "[{\"before_window\":true},{\"file\":\"a\"},{\"before_window\":true}]";
        String out = tldr("{" + HEALTH + ",\"issues\":[" + hist + "],\"minecraft\":{\"new_crash_reports\":" + rows + "}}");
        assertTrue(out.contains(" 1 crash report(s) from earlier in the 24h window"), out);
    }

    @Test
    void historicalCrashes() {
        String hist = "{\"id\":\"issue.crash.report-waiting\",\"historical\":true}";
        String tail = " Review crash reports when convenient; no urgent action for the current session.";
        assertEquals(UP + " 2 crash report(s) from earlier in the 24h window remain on disk;"
                        + " the server has since restarted cleanly. Latest: Boom (mod.jar)." + tail,
                tldr("{" + HEALTH + ",\"issues\":[" + hist + "],"
                        + "\"minecraft\":{\"new_crash_reports\":[1,2],\"crash_summary\":\"Boom (mod.jar)\"}}"));
        assertEquals(UP + " 0 crash report(s) from earlier in the 24h window remain on disk;"
                        + " the server has since restarted cleanly." + tail,
                tldr(up(hist)));
        assertEquals(UP + " 0 crash report(s) from earlier in the 24h window remain on disk;"
                        + " the server has since restarted cleanly. Latest: " + "x".repeat(120) + "." + tail,
                tldr("{" + HEALTH + ",\"issues\":[" + hist + "],"
                        + "\"minecraft\":{\"crash_summary\":\"" + "x".repeat(130) + "\"}}"));
    }

    @Test
    void newCrashNeedsReview() {
        assertEquals(UP + " New crash report(s) need review.", tldr(up(issue("issue.crash.report-waiting"))));
    }

    @Test
    void rebootLine() {
        assertEquals(UP + " Machine rebooted during this window (not-a-time).",
                tldr("{" + HEALTH + ",\"issues\":[" + issue("issue.host.manual-reboot") + "],"
                        + "\"events\":[{\"type\":\"reboot\",\"time\":\"not-a-time\"}]}"));
        assertEquals(UP + " Machine rebooted during this window (unknown).",
                tldr("{" + HEALTH + ",\"issues\":[" + issue("issue.host.manual-reboot") + "],"
                        + "\"events\":[{\"type\":\"reboot\"}]}"));
    }

    @Test
    void dhPregen() {
        assertEquals(UP + " DH pregen reached 10/100 chunks (12.500% complete)"
                        + " but has not resumed since the last restart. " + NONE,
                tldr("{" + HEALTH + ",\"issues\":[],\"optional\":{\"dh_pregen\":{\"pregen_paused\":true,"
                        + "\"last\":{\"chunks\":\"10\",\"total\":\"100\",\"pct\":12.5}}}}"));
        assertEquals(UP + " DH pregen active at 10/100 chunks. " + NONE,
                tldr("{" + HEALTH + ",\"issues\":[],\"optional\":{\"dh_pregen\":{\"pregen_active\":true,"
                        + "\"last\":{\"chunks\":\"10\",\"total\":\"100\"}}}}"));
        assertEquals(UP + " DH pregen active at ?/? chunks. " + NONE,
                tldr("{" + HEALTH + ",\"issues\":[],\"optional\":{\"dh_pregen\":{\"pregen_active\":true}}}"));
    }

    @Test
    void sparkLine() {
        assertEquals(UP + " Spark profile: Server thread: foo ~42% (TPS 19.5, MSPT p95 48ms). "
                        + "See Spark tab for full report. " + NONE,
                tldr("{" + HEALTH + ",\"issues\":[],\"optional\":{\"spark_profile\":{\"fresh\":true,"
                        + "\"mod_hints\":[{\"mod_id\":\"foo\",\"pct\":42.0}],"
                        + "\"context\":{\"tps_1m\":19.5,\"mspt_p95_1m\":48}}}}"));
    }

    @Test
    void craftySessionKill() {
        String run = ". Run Crafty as a systemd service. " + NONE;
        assertEquals(UP + " A Crafty su session kill was recorded earlier" + run,
                tldr(up("{\"id\":\"issue.session.attach-historical\",\"historical\":true}")));
        assertEquals(UP + " Crafty did a thing" + run,
                tldr(up("{\"id\":\"issue.session.attach-historical\",\"historical\":true,"
                        + "\"message\":\"Crafty did a thing. Extra words\"}")));
        assertEquals(UP + " Plain message" + run,
                tldr(up("{\"id\":\"issue.session.attach-historical\",\"historical\":true,"
                        + "\"message\":\"Plain message\"}")));
    }

    @Test
    void craftyMessageCutsAtTheFirstSentenceOnly() {
        String run = ". Run Crafty as a systemd service. " + NONE;
        String id = "{\"id\":\"issue.session.attach-historical\",\"historical\":true,\"message\":\"";
        assertEquals(UP + " Crafty su session closed (1 instance in window)" + run,
                tldr(up(id + "Crafty su session closed (1 instance in window). Server has since recovered.\"}")));
        assertEquals(UP + " Crafty stopped" + run, tldr(up(id + "Crafty stopped.\"}")));
        assertEquals(UP + " Crafty closed e.g. Su sessions" + run,
                tldr(up(id + "Crafty closed e.g. Su sessions. It came back.\"}")));
        assertEquals(UP + " Crafty on 1.21.1 closed a session" + run,
                tldr(up(id + "Crafty on 1.21.1 closed a session. It came back.\"}")));
    }

    @Test
    void playerLag() {
        String base = "{" + HEALTH + ",\"issues\":[],\"minecraft\":{\"cant_keep_up_count\":3,"
                + "\"player_stats\":{\"concurrent_at_worst_lag\":";
        assertEquals(UP + " Worst tick lag occurred with up to 4 player(s) online. " + NONE,
                tldr(base + "4}}}"));
        assertEquals(UP + " Worst tick lag occurred with no players online (likely background load). " + NONE,
                tldr(base + "0}}}"));
    }
}
