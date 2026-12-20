package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R13 T2 guard: pins today's verdict fold (blocker, then caution, then safe) before the reasons
 * move into rules. These stay green through the sprint.
 */
class SafeRestartFoldTest {

    private static final String NOW = "2026-07-20T12:00:00Z";

    @Test
    void safeCautionWait() {
        // safe: fresh backup, nothing else
        JsonObject safe = SafeRestartAdvisor.evaluate(fresh(), limits());
        assertEquals("safe", verdict(safe));
        assertTrue(hasReason(safe, "backup_ok"), "safe adds the backup_ok pass row");
        assertTrue(hasReason(safe, "pregen_clear"), "safe adds the pregen_clear pass row");

        // an info reason alone does not leave safe
        JsonObject players = fresh();
        players.addProperty("players_online", 4);
        assertEquals("safe", verdict(SafeRestartAdvisor.evaluate(players, limits())));

        // caution: a backup older than the warn window but under the soft multiple
        JsonObject aging = base();
        aging.add("backups_live", backupAge(200));
        JsonObject caution = SafeRestartAdvisor.evaluate(aging, limits());
        assertEquals("caution", verdict(caution));
        assertEquals("caution", severityOf(caution, "backup_aging"));
        assertFalse(hasReason(caution, "backup_ok"), "pass rows are only added when the verdict is safe");

        // wait: one blocker wins, even when a caution reason was emitted before it
        JsonObject blocked = base();
        blocked.add("backups_live", backupAge(200));
        JsonObject chunky = new JsonObject();
        chunky.addProperty("pregen_active", true);
        blocked.add("chunky_pregen", chunky);
        JsonObject wait = SafeRestartAdvisor.evaluate(blocked, limits());
        assertEquals("wait", verdict(wait));
        assertEquals("caution", severityOf(wait, "backup_aging"));
        assertEquals("blocker", severityOf(wait, "pregen_active"));
        assertEquals("pregen_active", wait.getAsJsonArray("reasons").get(0).getAsJsonObject().get("id").getAsString(),
                "blockers sort ahead of cautions");
    }

    private static JsonObject base() {
        JsonObject in = new JsonObject();
        in.addProperty("now", NOW);
        in.addProperty("backup_warn_days", 7);
        in.addProperty("disk_warn_pct", 85);
        in.addProperty("lookback_hours", 24);
        in.addProperty("backup_tracking_enabled", true);
        return in;
    }

    private static JsonObject fresh() {
        JsonObject in = base();
        in.add("backups_live", backupAge(3));
        in.addProperty("players_online", 0);
        in.addProperty("disk_use_pct", 40);
        return in;
    }

    private static JsonObject backupAge(int hours) {
        JsonObject live = new JsonObject();
        JsonObject lb = new JsonObject();
        lb.addProperty("age_hours", hours);
        live.add("last_backup", lb);
        return live;
    }

    private static String verdict(JsonObject r) {
        return r.get("verdict").getAsString();
    }

    private static boolean hasReason(JsonObject r, String id) {
        return severityOf(r, id) != null;
    }

    private static String severityOf(JsonObject r, String id) {
        JsonArray reasons = r.getAsJsonArray("reasons");
        for (int i = 0; i < reasons.size(); i++) {
            JsonObject row = reasons.get(i).getAsJsonObject();
            if (id.equals(row.get("id").getAsString())) {
                return row.get("severity").getAsString();
            }
        }
        return null;
    }

    private static LimitResolver limits() {
        return LimitResolver.bookOnly(RulebookService.builtin().current());
    }
}
