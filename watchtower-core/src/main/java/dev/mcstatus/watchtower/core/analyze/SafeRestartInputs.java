package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;

import java.time.Instant;

/**
 * The one place the safe-restart advisor's input is put together. The facts step and Overview each gather their
 * parts and call {@link #from}, so the two cards read the same keys the same way. The health word comes from the
 * status block, never from a second count. The status block may be older than the scorecard Overview builds just
 * now; both read the same source ({@code crashes.unreviewed} in the ops cache), so they only differ by age.
 */
public final class SafeRestartInputs {

    private SafeRestartInputs() {
    }

    /** The four settings the advisor reads from config or thresholds. */
    public record Settings(int backupWarnDays, double diskWarnPct, double lookbackHours,
                           boolean backupTrackingEnabled) {
    }

    /**
     * What a caller has gathered. Any part may be null.
     *
     * @param optional  the report's {@code optional} block (last backup, external backup, pregen)
     * @param opsCache  the stored ops cache; its live backup blocks win over the report's
     * @param live      the latest live sample; its pregen blocks win over the report's
     * @param status    the status block; gives {@code health_status}, {@code scorecard_grade} and the unreviewed count
     * @param scorecard Overview's scorecard; used for the grade and crashes only when there is no status block
     * @param crashes   crash times for the card; the unreviewed count is replaced by the status block's
     */
    public record Parts(Settings settings, JsonObject optional, JsonObject opsCache, JsonObject live,
                        Integer playersOnline, Double diskUsePct, JsonObject diskNudge, JsonObject status,
                        JsonObject scorecard, JsonObject crashes, JsonObject previous, Instant now) {
    }

    public static JsonObject from(Parts p) {
        JsonObject in = new JsonObject();
        Settings s = p.settings();
        in.addProperty("backup_warn_days", s.backupWarnDays());
        in.addProperty("disk_warn_pct", s.diskWarnPct());
        in.addProperty("lookback_hours", s.lookbackHours());
        in.addProperty("backup_tracking_enabled", s.backupTrackingEnabled());

        copy(in, p.optional(), "last_backup");
        copy(in, p.optional(), "backup_external");
        copy(in, p.optional(), "chunky_pregen");
        copy(in, p.optional(), "dh_pregen");
        if (p.opsCache() != null) {
            copyAs(in, p.opsCache(), "backups_live", "backups_live");
            copy(in, p.opsCache(), "backup_external");
        }
        copy(in, p.live(), "chunky_pregen");
        copy(in, p.live(), "dh_pregen");

        if (p.playersOnline() != null) {
            in.addProperty("players_online", p.playersOnline());
        }
        if (p.diskUsePct() != null) {
            in.addProperty("disk_use_pct", p.diskUsePct());
        }
        if (p.diskNudge() != null) {
            in.add("disk_nudge", p.diskNudge().deepCopy());
        }

        JsonObject crashes = p.crashes() != null ? p.crashes().deepCopy() : null;
        if (crashes == null && p.scorecard() != null
                && p.scorecard().has("crashes") && p.scorecard().get("crashes").isJsonObject()) {
            crashes = p.scorecard().getAsJsonObject("crashes").deepCopy();
        }
        JsonObject status = p.status();
        if (status != null) {
            copyText(in, status, "status", "health_status");
            copyText(in, status, "grade", "scorecard_grade");
            if (status.has("unreviewed_crashes") && status.get("unreviewed_crashes").isJsonPrimitive()) {
                if (crashes == null) {
                    crashes = new JsonObject();
                }
                crashes.addProperty("unreviewed", status.get("unreviewed_crashes").getAsInt());
            }
        } else if (p.scorecard() != null) {
            copyText(in, p.scorecard(), "grade", "scorecard_grade");
        }
        if (crashes != null) {
            in.add("crashes", crashes);
        }
        if (p.previous() != null) {
            in.add("previous", p.previous().deepCopy());
        }
        if (p.now() != null) {
            in.addProperty("now", p.now().toString());
        }
        return in;
    }

    private static void copy(JsonObject to, JsonObject from, String key) {
        copyAs(to, from, key, key);
    }

    private static void copyAs(JsonObject to, JsonObject from, String key, String as) {
        if (from != null && from.has(key) && from.get(key).isJsonObject()) {
            to.add(as, from.getAsJsonObject(key).deepCopy());
        }
    }

    private static void copyText(JsonObject to, JsonObject from, String key, String as) {
        if (from.has(key) && from.get(key).isJsonPrimitive()) {
            to.addProperty(as, from.get(key).getAsString());
        }
    }
}
