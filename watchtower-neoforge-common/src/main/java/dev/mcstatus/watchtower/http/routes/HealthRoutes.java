package dev.mcstatus.watchtower.http.routes;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.DashboardHttpServer;
import dev.mcstatus.watchtower.WatchtowerRuntimeState;
import dev.mcstatus.watchtower.core.report.SupportRedactor;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.runtime.JobStatus;
import dev.mcstatus.watchtower.runtime.ModRuntime;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code GET /api/health/jobs} (R49, D-51): the state of WatchTower's own background jobs, for the one folded
 * "Background jobs" line on Settings. Owner only. "Failed" means failed since this server start, the same count
 * {@link JobStatus#failedSinceStart()} keeps. The words (summary and job labels) come from the rulebook text;
 * the raw job id stays in {@code name}. The last error is redacted before it leaves.
 */
public final class HealthRoutes {

    static final int ERROR_MAX = 200;

    private static final java.time.format.DateTimeFormatter WHEN = dev.mcstatus.watchtower.core.util.Times
            .pattern("uuuu-MM-dd 'at' HH:mm 'UTC'").withZone(java.time.ZoneOffset.UTC);

    /** A folder name of up to three words: a path may hold spaces ("John Smith") but never swallows the sentence. */
    private static final String SEG = "[^\\\\/:*?\"<>|\\s]+(?: [^\\\\/:*?\"<>|\\s]+){0,2}";
    private static final String LEAF = "[^\\\\/:*?\"<>|\\s]*";
    private static final Pattern UNC_PATH = Pattern.compile("\\\\\\\\[^\\\\/\\s]+\\\\(?:" + SEG + "\\\\)*" + LEAF);
    private static final Pattern WINDOWS_PATH = Pattern.compile("[A-Za-z]:[\\\\/](?:" + SEG + "[\\\\/])*" + LEAF);
    private static final Pattern UNIX_PATH = Pattern.compile("(?<![\\w.:/-])/[A-Za-z0-9_.-]+(?:/[^\\s\"'<>|]*)*");

    private HealthRoutes() {
    }

    public static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/health/jobs", Set.of("GET"), Access.ROLE_OWNER, null, 0, Upload.NONE,
                        false, false, false, false, HealthRoutes::handleJobs));
    }

    private static void handleJobs(Request req) throws IOException {
        long dropped = 0L;
        if (req.server() != null) {
            dropped = StorageHandles
                    .rollupSource(dev.mcstatus.watchtower.WatchtowerPaths.performanceRollupsPath(req.server()))
                    .droppedRollups();
        }
        DashboardHttpServer.sendJson(req.exchange(), 200,
                document(WatchtowerRuntimeState.jobsOf(ModRuntime.state()).status(), dropped));
    }

    /** The answer body for one {@code Jobs.status()} list. */
    static JsonObject document(List<JobStatus> status) {
        return document(status, 0L);
    }

    /** As above, with the count of rollup rows the storage writer dropped because its queue was full. */
    static JsonObject document(List<JobStatus> status, long droppedRollups) {
        JsonArray list = new JsonArray();
        int failed = 0;
        for (JobStatus s : status) {
            if (s.failedSinceStart()) {
                failed++;
            }
            list.add(line(s));
        }
        JsonObject out = new JsonObject();
        out.addProperty("all_running", failed == 0);
        out.addProperty("failed_count", failed);
        out.addProperty("summary", failed == 0
                ? RulebookText.say("text.common.jobs_all_running", RulebookText.values())
                : RulebookText.say("text.common.jobs_some_failed", RulebookText.values("count", failed)));
        out.add("jobs", list);
        out.addProperty("storage_dropped_rollups", droppedRollups);
        // Empty when nothing was dropped, so the key is always there.
        out.addProperty("dropped_line", droppedRollups > 0
                ? RulebookText.say("text.common.jobs_dropped_rollups", RulebookText.values("count", droppedRollups))
                : "");
        return out;
    }

    private static JsonObject line(JobStatus s) {
        JsonObject o = new JsonObject();
        o.addProperty("name", s.name());
        o.addProperty("label", label(s.name()));
        o.addProperty("owner", s.owner().name().toLowerCase(Locale.ROOT));
        o.addProperty("kind", s.kind().name().toLowerCase(Locale.ROOT));
        o.addProperty("state", s.state().name().toLowerCase(Locale.ROOT));
        o.addProperty("runs", s.runs());
        o.addProperty("failures", s.failures());
        if (s.lastOkAt() != null) {
            o.addProperty("last_ok_at", s.lastOkAt().toString());
        }
        if (s.lastErrorAt() != null) {
            o.addProperty("last_error_at", s.lastErrorAt().toString());
        }
        String error = s.lastError() == null ? null : redact(s.lastError());
        if (error != null) {
            o.addProperty("last_error", error);
        }
        if (s.failures() > 0 && s.lastErrorAt() != null) {
            o.addProperty("line", failedLine(label(s.name()), s.failures(), s.lastErrorAt(), error));
        }
        return o;
    }

    /** The finished failure sentence for one job, worded by the rulebook text. */
    static String failedLine(String label, long failures, java.time.Instant at, String error) {
        String when = WHEN.format(at);
        return error == null
                ? RulebookText.say("text.common.job_failed_line_no_error",
                        RulebookText.values("label", label, "count", failures, "when", when))
                : RulebookText.say("text.common.job_failed_line",
                        RulebookText.values("label", label, "count", failures, "when", when, "error", error));
    }

    /** A job's label text from the rulebook; each id is written out in full so the text tool sees it used. */
    private static String labelText(String jobName) {
        return switch (jobName) {
            case "activity-gap" -> RulebookText.template("text.common.job_label_activity_gap");
            case "activity-gap-boot" -> RulebookText.template("text.common.job_label_activity_gap_boot");
            case "activity-scan" -> RulebookText.template("text.common.job_label_activity_scan");
            case "auth-sweep" -> RulebookText.template("text.common.job_label_auth_sweep");
            case "backup-poll" -> RulebookText.template("text.common.job_label_backup_poll");
            case "backup-sources" -> RulebookText.template("text.common.job_label_backup_sources");
            case "backup-scan" -> RulebookText.template("text.common.job_label_backup_scan");
            case "backup-verify" -> RulebookText.template("text.common.job_label_backup_verify");
            case "boot-startup-profile" -> RulebookText.template("text.common.job_label_boot_startup_profile");
            case "config-health-scan" -> RulebookText.template("text.common.job_label_config_health_scan");
            case "corrupt-jar-scan" -> RulebookText.template("text.common.job_label_corrupt_jar_scan");
            case "crash-scan" -> RulebookText.template("text.common.job_label_crash_scan");
            case "external-kill-postmortem" -> RulebookText.template("text.common.job_label_external_kill_postmortem");
            case "http" -> RulebookText.template("text.common.job_label_http");
            case "http-busy" -> RulebookText.template("text.common.job_label_http_busy");
            case "initial-discovery" -> RulebookText.template("text.common.job_label_initial_discovery");
            case "live-host" -> RulebookText.template("text.common.job_label_live_host");
            case "live-storage" -> RulebookText.template("text.common.job_label_live_storage");
            case "live-system" -> RulebookText.template("text.common.job_label_live_system");
            case "live-thermal" -> RulebookText.template("text.common.job_label_live_thermal");
            case "mod-jar-meta" -> RulebookText.template("text.common.job_label_mod_jar_meta");
            case "mod-jar-meta-boot" -> RulebookText.template("text.common.job_label_mod_jar_meta_boot");
            case "mod-mutate" -> RulebookText.template("text.common.job_label_mod_mutate");
            case "mod-mutate-apply" -> RulebookText.template("text.common.job_label_mod_mutate_apply");
            case "modrinth-scan" -> RulebookText.template("text.common.job_label_modrinth_scan");
            case "mods-deep" -> RulebookText.template("text.common.job_label_mods_deep");
            case "mods-deep-boot" -> RulebookText.template("text.common.job_label_mods_deep_boot");
            case "mods-scan" -> RulebookText.template("text.common.job_label_mods_scan");
            case "ops-log" -> RulebookText.template("text.common.job_label_ops_log");
            case "ops-poll" -> RulebookText.template("text.common.job_label_ops_poll");
            case "overview-meta" -> RulebookText.template("text.common.job_label_overview_meta");
            case "player-directory" -> RulebookText.template("text.common.job_label_player_directory");
            case "rulebook" -> RulebookText.template("text.common.job_label_rulebook");
            case "soft-hang" -> RulebookText.template("text.common.job_label_soft_hang");
            case "spark-auto-capture" -> RulebookText.template("text.common.job_label_spark_auto_capture");
            case "spark-profile-scan" -> RulebookText.template("text.common.job_label_spark_profile_scan");
            case "support-compose" -> RulebookText.template("text.common.job_label_support_compose");
            case "update-check" -> RulebookText.template("text.common.job_label_update_check");
            case "weekly-digest" -> RulebookText.template("text.common.job_label_weekly_digest");
            default -> null;
        };
    }

    /** A plain name from the rulebook text; a job with no entry shows its id with spaces for hyphens. */
    static String label(String jobName) {
        String text = labelText(jobName);
        if (text != null) {
            return text;
        }
        String spaced = jobName.replace('-', ' ');
        return spaced.isEmpty() ? spaced : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    /**
     * Keeps the exception name and the gist, drops what names a machine or a person: file paths, addresses, ids and
     * secret values (the support pack's redactor), and the OS user name.
     */
    static String redact(String raw) {
        String text = SupportRedactor.redactLine(raw.replace('\n', ' ').replace('\r', ' '));
        text = UNC_PATH.matcher(text).replaceAll("[path]");
        text = WINDOWS_PATH.matcher(text).replaceAll("[path]");
        text = UNIX_PATH.matcher(text).replaceAll("[path]");
        String user = System.getProperty("user.name");
        if (user != null && user.length() >= 3) {
            text = Pattern.compile(Pattern.quote(user), Pattern.CASE_INSENSITIVE).matcher(text).replaceAll("[user]");
        }
        return text.length() > ERROR_MAX ? text.substring(0, ERROR_MAX) + "..." : text;
    }
}
