package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * R13 T4: the restart English is pinned byte for byte, so moving it into text ids cannot change a sentence.
 * These are pins: green on the inline Java, and they stay green on text ids.
 */
class RestartSentencePinTest {

    private static final String NOW = "\"now\":\"2026-07-20T12:00:00Z\"";
    private static final String FRESH = "\"backups_live\":{\"last_backup\":{\"age_hours\":30}}";

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }

    private static String safe(String body) {
        JsonObject in = JsonParser.parseString("{" + NOW + "," + body + "}").getAsJsonObject();
        JsonObject r = SafeRestartAdvisor.evaluate(in, limits());
        StringBuilder sb = new StringBuilder();
        sb.append(r.get("headline").getAsString()).append(" || ").append(r.get("summary").getAsString());
        for (var el : r.getAsJsonArray("reasons")) {
            JsonObject o = el.getAsJsonObject();
            sb.append(" ## ").append(o.get("id").getAsString()).append('|').append(o.get("severity").getAsString())
                    .append('|').append(o.get("label").getAsString()).append('|').append(o.get("detail").getAsString());
        }
        return sb.toString();
    }

    @Test
    void pinSafeRestartSentences() {
        assertEquals("Restart with caution || No usable backup — Backup tracking is on but no backup folder is configured."
                        + " ## backup_missing|caution|No usable backup|Backup tracking is on but no backup folder is configured.",
                safe("\"last_backup\":{\"status\":\"unconfigured\"}"));
        assertEquals("Wait before restarting || No usable backup — Backup is missing or failed."
                        + " ## backup_missing|blocker|No usable backup|Backup is missing or failed.",
                safe("\"last_backup\":{\"status\":\"failed\"}"));
        assertEquals("Wait before restarting || No usable backup — No backup archive found in the configured search paths."
                        + " ## backup_missing|blocker|No usable backup|No backup archive found in the configured search paths.",
                safe("\"last_backup\":{\"status\":\"not_found\"}"));
        assertEquals("Wait before restarting || Backup too old — Newest archive is 12.5 days old (warn at 7d)."
                        + " ## backup_stale|blocker|Backup too old|Newest archive is 12.5 days old (warn at 7d).",
                safe("\"backups_live\":{\"last_backup\":{\"age_hours\":300}}"));
        assertEquals("Restart with caution || Backup getting old — Newest archive is 8.3 days old (warn at 7d)."
                        + " ## backup_aging|caution|Backup getting old|Newest archive is 8.3 days old (warn at 7d).",
                safe("\"backups_live\":{\"last_backup\":{\"age_hours\":200}}"));
        assertEquals("Safe to restart || Nothing WatchTower watches is blocking a restart."
                        + " ## backup_ok|pass|Fresh backup|Newest archive is 30h old (warn at 7d)."
                        + " ## pregen_clear|pass|No active pregen|Chunky / Distant Horizons are not mid-run.",
                safe(FRESH));
        assertEquals("Wait before restarting || Pregen running — Chunky or Distant Horizons is mid-run. For Chunky, run /chunky pause before you restart, then /chunky continue after. Distant Horizons has no pause command, so wait for its run to finish."
                        + " ## pregen_active|blocker|Pregen running|Chunky or Distant Horizons is mid-run. For Chunky, run /chunky pause before you restart, then /chunky continue after. Distant Horizons has no pause command, so wait for its run to finish."
                        + " ## disk_critical|blocker|Disk too full|Disk is 90% full (warn at 85%)."
                        + " ## players_online|info|3 players online|3 players will be disconnected on restart.",
                safe(FRESH + ",\"chunky_pregen\":{\"pregen_active\":true},\"players_online\":3,\"disk_use_pct\":90"));
        assertEquals("Restart with caution || Pregen paused — A pregen job is paused. It is saved, and /chunky continue resumes it after a restart."
                        + " ## pregen_paused|caution|Pregen paused|A pregen job is paused. It is saved, and /chunky continue resumes it after a restart."
                        + " ## disk_warn|caution|Disk getting full|Disk is 80% full."
                        + " ## recent_crash|caution|Recent unreviewed crash|Unreviewed crash about 2h ago — review before restarting if unsure."
                        + " ## health_critical|caution|Server health critical|Overview health is critical — check Issues before you restart."
                        + " ## players_online|info|1 player online|1 player will be disconnected on restart.",
                safe(FRESH + ",\"dh_pregen\":{\"pregen_paused\":true},\"players_online\":1,\"disk_use_pct\":80,"
                        + "\"crashes\":{\"unreviewed\":1,\"latest_unreviewed_at\":\"2026-07-20T10:30:00Z\"},"
                        + "\"scorecard_grade\":\"F\""));
        assertEquals("Restart with caution || Unreviewed crashes — There are unreviewed crashes older than the lookback window — review before restarting if unsure."
                        + " ## unreviewed_crashes|caution|Unreviewed crashes|There are unreviewed crashes older than the lookback window — review before restarting if unsure.",
                safe(FRESH + ",\"crashes\":{\"unreviewed\":2,\"latest_unreviewed_at\":\"2026-07-18T10:00:00Z\"}"));
        assertEquals("Restart with caution || Unreviewed crashes — There are unreviewed crashes — review them on Crashes before restarting if unsure."
                        + " ## unreviewed_crashes|caution|Unreviewed crashes|There are unreviewed crashes — review them on Crashes before restarting if unsure.",
                safe(FRESH + ",\"crashes\":{\"unreviewed\":1}"));
        assertEquals("Restart with caution || Server health critical — Overview health is critical — check Issues before you restart."
                        + " ## health_critical|caution|Server health critical|Overview health is critical — check Issues before you restart.",
                safe(FRESH + ",\"health_status\":\"critical\""));
    }

    /** The two lead-less fallback summaries cannot be reached by any input (a wait or caution verdict always has a lead), so the words are pinned directly. */
    @Test
    void pinSafeRestartFallbackSentences() {
        assertEquals("Something WatchTower watches says wait.", RulebookText.template("text.common.restart_wait_fallback"));
        assertEquals("You can restart, but check the notes first.", RulebookText.template("text.advice.restart.caution_fallback"));
    }

    @Test
    void pinRestartHygieneSentences() {
        JsonObject in = JsonParser.parseString("{" + NOW + ",\"uptime_sec\":200000,"
                + "\"current_stats\":{\"sample_minutes\":300,\"gc_pause_pct_avg\":2.0,\"heap_pressure_pct_p95\":50},"
                + "\"prior_stats\":{\"sample_minutes\":300,\"gc_pause_pct_avg\":1.0,\"heap_pressure_pct_p95\":50}}").getAsJsonObject();
        JsonObject r = RestartHygieneAdvisor.evaluate(in, limits());
        assertEquals("info | Consider a maintenance restart",
                r.get("severity").getAsString() + " | " + r.get("headline").getAsString());
    }
}
