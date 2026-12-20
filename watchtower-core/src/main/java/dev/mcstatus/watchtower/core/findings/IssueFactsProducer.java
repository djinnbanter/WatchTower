package dev.mcstatus.watchtower.core.findings;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.BackupStatusResolver;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Facts for issue rules, read from the ops cache. {@code issues.open_count} counts the open rows of
 * {@code issues_live}. The table facts are one JSON value each; the backup and lag facts need a small read of
 * their block and are put here, with the same reading the Java evaluators use.
 */
public final class IssueFactsProducer implements FactProducer {

    /** Fact name to JSON path in the ops cache (dots walk into objects). */
    public static final Map<String, String> TABLE = Map.ofEntries(
            Map.entry("system.disk_use_pct", "disk_jump.disk_use_pct"),
            Map.entry("scorecard.performance.low_tps_minutes_24h", "scorecard.low_tps_minutes_24h"),
            Map.entry("scorecard.performance.mspt_p95_24h", "scorecard.mspt_p95_24h"),
            Map.entry("external_kill.subtype", "external_kill.subtype"),
            Map.entry("issues.open_count", "issues_live"),
            // log_stale.gap_minutes comes from the log file's own time, never from a line inside it
            Map.entry("log.gap_minutes", "log_stale.gap_minutes"),
            Map.entry("live.players", "log_stale.players_online"),
            Map.entry("disk.jump_active", "disk_jump.active"),
            Map.entry("disk_projection.verdict", "disk_projection.verdict"),
            Map.entry("disk_projection.days_until_full", "disk_projection.days_until_full"),
            Map.entry("disk_projection.fill_rate_gb_per_day", "disk_projection.fill_rate_gb_per_day"),
            Map.entry("disk_projection.confidence", "disk_projection.confidence"),
            Map.entry("disk_projection.sample_minutes", "disk_projection.sample_minutes"),
            // the live host sample; system.disk_use_pct above stays the disk-jump reading
            Map.entry("live.disk_use_pct", "disk_projection.disk_use_pct"),
            Map.entry("soft_hang.active", "soft_hang.active"));

    /**
     * A key the live pass adds to the fact root beside the ops-cache blocks: the report's
     * BACKUP_SUPPRESS_LOCAL_MISSING switch. Absent reads as its shipped value, on.
     */
    public static final String SUPPRESS_LOCAL_MISSING_KEY = "backup_suppress_local_missing";

    /** Fact root key: a cloud backup source reported ok, so it counts as a recent backup (board data 9.5). */
    public static final String CLOUD_OK_KEY = "backup_cloud_ok";

    static final String BACKUP_STATUS = "backup.status";
    static final String BACKUP_AGE_HOURS = "backup.age_hours";
    static final String BACKUP_STALE = "backup.stale";
    static final String BACKUP_VERIFY_STATUS = "backup.verify_status";
    static final String LOG_STALE = "log.stale";
    static final String DISK_FILL_SEVERITY = "disk_projection.severity";
    // The words of a row that quotes the cache message when there is one, else the default text. A rule's
    // text can only name facts, so the fallback is applied here and the rule says {the fact}.
    static final String LOG_STALE_SUMMARY = "log.stale_summary";
    static final String DISK_JUMP_SUMMARY = "disk.jump_summary";
    static final String DISK_FILL_SUMMARY = "disk_projection.summary";
    static final String BACKUP_NOT_FOUND = "backup.not_found";
    static final String BACKUP_NOT_FOUND_SUMMARY = "backup.not_found_summary";
    static final String BACKUP_STALE_SUMMARY = "backup.stale_summary";
    static final String BACKUP_VERIFY_SUMMARY = "backup.verify_summary";
    static final String LAG_OPEN = "lag.open";
    static final String LAG_CRITICAL = "lag.critical";
    static final String LAG_LAST_MESSAGE = "lag.incident.last_message";
    static final String LAG_SUMMARY = "lag.summary";
    static final String LAG_STREAK_SECONDS = "lag.streak_seconds";
    static final String ABNORMAL_STOP_ACTIVE = "abnormal_stop.active";
    static final String ABNORMAL_STOP_SUMMARY = "abnormal_stop.summary";
    /** The cache block the report check fills. The live scan never writes it, so the rule cannot double the report row. */
    static final String ABNORMAL_STOP_BLOCK = "abnormal_stop";
    static final String HANG_STARTED_AT = "soft_hang.started_at";
    static final String HANG_SUMMARY = "soft_hang.summary";
    static final String HANG_FIRST_STEP = "soft_hang.first_step";
    static final String HANG_SUSPECT_STEP = "soft_hang.suspect_step";
    static final String HANG_DUMP_STEP = "soft_hang.dump_step";

    private static final Set<String> PRODUCES = produced();

    private static Set<String> produced() {
        Set<String> s = new LinkedHashSet<>(TABLE.keySet());
        s.addAll(Set.of(BACKUP_STATUS, BACKUP_AGE_HOURS, BACKUP_STALE, LAG_OPEN, LAG_CRITICAL, LAG_LAST_MESSAGE,
                BACKUP_VERIFY_STATUS, BACKUP_NOT_FOUND, LOG_STALE, DISK_FILL_SEVERITY, LOG_STALE_SUMMARY,
                DISK_JUMP_SUMMARY,
                DISK_FILL_SUMMARY, BACKUP_NOT_FOUND_SUMMARY, BACKUP_STALE_SUMMARY, BACKUP_VERIFY_SUMMARY,
                LAG_SUMMARY, LAG_STREAK_SECONDS, HANG_STARTED_AT, HANG_SUMMARY, HANG_FIRST_STEP, HANG_SUSPECT_STEP, HANG_DUMP_STEP,
                ABNORMAL_STOP_ACTIVE, ABNORMAL_STOP_SUMMARY));
        return Set.copyOf(s);
    }

    @Override
    public Set<String> produces() {
        return PRODUCES;
    }

    @Override
    public void produce(FactInputs in, Facts.Builder out) {
        TableFacts.fill(TABLE, in.opsCache(), out);
        JsonObject root = in.opsCache();
        if (root == null) {
            return;
        }
        LimitResolver limits = in.limits() != null ? in.limits() : LimitResolver.bookOnly(RulebookService.builtinBook());
        log(root, out);
        disk(root, out, limits);
        backup(root, out, limits);
        lagStreak(root, out);
        lag(root, out);
        softHang(root, out);
        abnormalStop(root, out);
    }

    // ---- log and disk: the live check's own verdict, and the words the old check put on the row

    /** Stale is the live check's unrounded verdict ({@code active}, or the old {@code stale} flag), not the rounded gap. */
    private static void log(JsonObject root, Facts.Builder out) {
        JsonObject block = object(root, OpsCacheSchema.LOG_STALE);
        if (block == null) {
            return;
        }
        boolean stale = Boolean.TRUE.equals(flag(block, "active")) || Boolean.TRUE.equals(flag(block, "stale"));
        out.put(LOG_STALE, stale);
        String message = text(block, "message");
        out.put(LOG_STALE_SUMMARY, message.isBlank()
                ? RulebookText.say("text.issue.log_stale_default", RulebookText.values()) : message);
    }

    private static void disk(JsonObject root, Facts.Builder out, LimitResolver limits) {
        JsonObject jump = object(root, OpsCacheSchema.DISK_JUMP);
        if (jump != null) {
            String jumpMessage = text(jump, "message");
            out.put(DISK_JUMP_SUMMARY, jumpMessage.isBlank()
                    ? RulebookText.say("text.issue.disk_jump_default", RulebookText.values()) : jumpMessage);
        }
        JsonObject projection = object(root, OpsCacheSchema.DISK_PROJECTION);
        if (projection == null) {
            return;
        }
        String fillMessage = text(projection, "message");
        out.put(DISK_FILL_SUMMARY, fillMessage.isBlank()
                ? RulebookText.say("text.issue.disk_fill_default", RulebookText.values()) : fillMessage);
        Double days = number(projection, "days_until_full");
        if (days != null) {
            // Warning when the disk fills within the edge, info while it is further off. Kept for local rules:
            // the built-in fill-projected rule takes its severity from the same limit itself (R15b spec 5.5).
            out.put(DISK_FILL_SEVERITY, days <= limits.value("limit.disk.fill_warning_days") ? "warning" : "info");
        }
    }

    // ---- backup: the newest check's status, age and stale flag

    private static void backup(JsonObject root, Facts.Builder out, LimitResolver limits) {
        JsonObject backups = object(root, OpsCacheSchema.BACKUPS_LIVE);
        JsonObject external = object(root, OpsCacheSchema.BACKUP_EXTERNAL);
        if (backups == null && external == null) {
            return;
        }
        if (backups == null) {
            backupNotFound(root, null, "", null, external, out);
            return;
        }
        JsonObject last = object(backups, "last_backup");
        JsonObject src = last != null ? last : backups;
        String status = text(src, "status");
        if (status.isBlank() && last == null) {
            status = text(backups, "overall");
        }
        if (!status.isBlank()) {
            out.put(BACKUP_STATUS, status);
        }
        Double hours = number(src, "age_hours");
        if (hours == null) {
            Double days = number(src, "age_days");
            if (days != null) {
                hours = days * 24.0;
            }
        }
        if (hours != null) {
            out.put(BACKUP_AGE_HOURS, hours);
        }
        Boolean stale = flag(src, "stale");
        boolean cloudOk = root.has(CLOUD_OK_KEY) && root.get(CLOUD_OK_KEY).isJsonPrimitive()
                && root.get(CLOUD_OK_KEY).getAsBoolean();
        if (stale != null) {
            out.put(BACKUP_STALE, cloudOk ? Boolean.FALSE : stale);
        }
        String message = text(src, "message");
        if (message.isBlank() && last == null) {
            message = text(backups, "message");
        }
        backupNotFound(root, backups, status, stale, external, out);
        out.put(BACKUP_STALE_SUMMARY, message.isBlank()
                ? backupStaleSaying(limits.value("limit.backup.stale_hours")) : message);
        verify(backups, out);
    }

    /**
     * The not-found verdict, read from the local check and the external heartbeat the way the report reads them
     * (the report's backup bag, {@link BackupStatusResolver}). A local archive that is not found counts unless a
     * fresh external backup hides it (the report's BACKUP_SUPPRESS_LOCAL_MISSING switch, carried in the fact root
     * under {@link #SUPPRESS_LOCAL_MISSING_KEY}). A missing heartbeat counts when only an external backup is tracked.
     * A failed external backup counts when there is no fresh local one. The words follow the first branch that
     * holds, as the report row does. Only the status "not_found" counts as a local not-found, as in the report. The
     * ops cache has no staging meta, so the report's meta flag backup_external_configured is read as the presence of
     * the backup_external block, which the live scan writes only when an external backup is configured.
     */
    private static void backupNotFound(JsonObject root, JsonObject backups, String localStatus, Boolean localStale,
            JsonObject external, Facts.Builder out) {
        boolean externalTracked = external != null && Boolean.TRUE.equals(flag(external, "configured"));
        JsonObject local = new JsonObject();
        if (!localStatus.isBlank()) {
            local.addProperty("status", localStatus);
        }
        if (localStale != null) {
            local.addProperty("stale", localStale);
        }
        boolean suppress = !root.has(SUPPRESS_LOCAL_MISSING_KEY)
                || !root.get(SUPPRESS_LOCAL_MISSING_KEY).isJsonPrimitive()
                || root.get(SUPPRESS_LOCAL_MISSING_KEY).getAsBoolean();
        BackupStatusResolver.Resolved resolved = BackupStatusResolver.resolve(
                backups != null ? local : null, externalTracked ? external : null,
                backups != null, externalTracked || external != null, suppress);
        String externalStatus = externalTracked ? text(external, "status") : "";
        boolean localNotFound = "not_found".equals(localStatus)
                && !resolved.suppressLocalNotFound();
        boolean localFresh = "success".equals(localStatus) && !Boolean.TRUE.equals(localStale);
        boolean externalMissing = "missing".equals(externalStatus)
                && resolved.mode() == BackupStatusResolver.Mode.EXTERNAL_ONLY;
        boolean externalFailed = "failed".equals(externalStatus) && !localFresh;
        boolean cloudOk = root.has(CLOUD_OK_KEY) && root.get(CLOUD_OK_KEY).isJsonPrimitive()
                && root.get(CLOUD_OK_KEY).getAsBoolean();
        String summary = null;
        if (cloudOk) {
            summary = null;
        } else if (localNotFound) {
            summary = RulebookText.say("text.common.backup_not_found", RulebookText.values());
        } else if (externalMissing) {
            summary = RulebookText.say("text.brief.facts.issue_backup_ext_missing", RulebookText.values());
        } else if (externalFailed) {
            String detail = text(external, "detail");
            summary = detail.isBlank()
                    ? RulebookText.say("text.brief.facts.issue_backup_ext_failed", RulebookText.values()) : detail;
        }
        out.put(BACKUP_NOT_FOUND, summary != null);
        if (summary != null) {
            out.put(BACKUP_NOT_FOUND_SUMMARY, summary);
        } else if (backups != null) {
            out.put(BACKUP_NOT_FOUND_SUMMARY, RulebookText.say("text.common.backup_not_found", RulebookText.values()));
        }
    }

    /** The newest inventory row (the list is newest first) when its light check says broken or suspicious. */
    private static void verify(JsonObject backups, Facts.Builder out) {
        if (!backups.has("inventory") || !backups.get("inventory").isJsonArray()) {
            return;
        }
        JsonObject newest = null;
        for (JsonElement el : backups.getAsJsonArray("inventory")) {
            if (el.isJsonObject()) {
                newest = el.getAsJsonObject();
                break;
            }
        }
        JsonObject check = newest == null ? null : object(newest, "verify");
        if (check == null) {
            return;
        }
        String status = text(check, "status");
        if (!"broken".equalsIgnoreCase(status) && !"suspicious".equalsIgnoreCase(status)) {
            return;
        }
        out.put(BACKUP_VERIFY_STATUS, status.toLowerCase(Locale.ROOT));
        String file = text(newest, "filename");
        if (file.isBlank()) {
            file = text(newest, "path");
        }
        out.put(BACKUP_VERIFY_SUMMARY, file.isBlank()
                ? RulebookText.say("text.issue.backup_verify_failed", RulebookText.values("status", status))
                : RulebookText.say("text.issue.backup_verify_failed_file",
                        RulebookText.values("status", status, "file", file)));
    }

    /** "No backup in the last 2 days", "... 24 hours" or "... 1.5 hours", from the stale-hours limit. */
    public static String backupStaleSaying(double staleHours) {
        if (staleHours >= 48 && Math.abs(staleHours % 24.0) < 0.01) {
            int days = (int) Math.round(staleHours / 24.0);
            return RulebookText.say("text.issue.backup_stale_days", RulebookText.values("days", days));
        }
        if (Math.abs(staleHours - Math.rint(staleHours)) < 0.01) {
            int hours = (int) Math.rint(staleHours);
            return RulebookText.say("text.issue.backup_stale_hours", RulebookText.values("hours", hours));
        }
        return RulebookText.say("text.issue.backup_stale_hours_part",
                RulebookText.values("hours", String.format(Locale.US, "%.1f", staleHours)));
    }

    // ---- lag: open incidents, whether one is critical, and the newest one's title

    /** Seconds the live lag check has been in breach. Read before {@code lag()}, which returns early on no entries. */
    private static void lagStreak(JsonObject root, Facts.Builder out) {
        JsonObject block = object(root, OpsCacheSchema.LAG_ISSUES);
        if (block == null) {
            return;
        }
        Double seconds = number(block, OpsCacheSchema.LAG_ISSUES_STREAK_SECONDS);
        if (seconds != null) {
            out.put(LAG_STREAK_SECONDS, seconds.longValue());
        }
    }

    private static void lag(JsonObject root, Facts.Builder out) {
        JsonObject block = object(root, OpsCacheSchema.LAG_ISSUES);
        if (block == null || !block.has("entries") || !block.get("entries").isJsonArray()) {
            return;
        }
        JsonArray entries = block.getAsJsonArray("entries");
        long open = 0;
        boolean critical = false;
        JsonObject newest = null;
        Instant newestAt = null;
        for (JsonElement el : entries) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            if (Boolean.TRUE.equals(flag(e, "resolved"))) {
                continue;
            }
            open++;
            String sev = text(e, "severity");
            if ("critical".equalsIgnoreCase(sev) || "error".equalsIgnoreCase(sev)) {
                critical = true;
            }
            Instant at = time(e);
            // The later time wins. An entry with no readable time ranks below any timed one, and among
            // equals the later one in the list wins.
            if (newest == null || (at == null ? newestAt == null : newestAt == null || !at.isBefore(newestAt))) {
                newest = e;
                newestAt = at;
            }
        }
        out.put(LAG_OPEN, open);
        out.put(LAG_CRITICAL, critical);
        String title = newest == null ? "" : text(newest, "title");
        if (!title.isBlank()) {
            out.put(LAG_LAST_MESSAGE, title);
        }
        // The row says the newest open incident's title; an incident with no title gets the default.
        out.put(LAG_SUMMARY, title.isBlank()
                ? RulebookText.say("text.issue.lag_default", RulebookText.values()) : title);
    }

    // ---- abnormal stop: a report-side row; the block is absent in the live cache

    private static void abnormalStop(JsonObject root, Facts.Builder out) {
        JsonObject block = object(root, ABNORMAL_STOP_BLOCK);
        if (block == null || !Boolean.TRUE.equals(flag(block, "active"))) {
            return;
        }
        out.put(ABNORMAL_STOP_ACTIVE, true);
        String message = text(block, "message");
        out.put(ABNORMAL_STOP_SUMMARY, message.isBlank()
                ? RulebookText.say("text.crash.issue_abnormal_stop", RulebookText.values()) : message);
    }

    // ---- soft hang: the freeze's start, and the words and steps the old check put on the row

    private static void softHang(JsonObject root, Facts.Builder out) {
        JsonObject hang = object(root, OpsCacheSchema.SOFT_HANG);
        if (hang == null || !Boolean.TRUE.equals(flag(hang, OpsCacheSchema.SOFT_HANG_ACTIVE))) {
            return;
        }
        String startedAt = text(hang, OpsCacheSchema.SOFT_HANG_STARTED_AT);
        if (!startedAt.isBlank()) {
            // No start time leaves the fact out, so the fingerprint ends in the absent mark rather than an empty value.
            out.put(HANG_STARTED_AT, startedAt);
        }
        String phase = text(hang, OpsCacheSchema.SOFT_HANG_PHASE);
        if (phase.isBlank()) {
            phase = "unknown";
        }
        Double stall = number(hang, OpsCacheSchema.SOFT_HANG_STALL_SECONDS);
        long seconds = stall == null ? 0L : stall.longValue();
        String message = seconds > 0
                ? RulebookText.say("text.issue.soft_hang_stall", RulebookText.values("seconds", seconds, "phase", phase))
                : RulebookText.say("text.issue.soft_hang_nostall", RulebookText.values("phase", phase));
        String cause = text(hang, OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE_SUMMARY);
        boolean hasDump = !text(hang, OpsCacheSchema.SOFT_HANG_DUMP_PATH).isBlank();
        if (!cause.isBlank()) {
            message = RulebookText.say("text.issue.soft_hang_with_cause",
                    RulebookText.values("message", message, "cause", cause));
        } else if (hasDump) {
            message = RulebookText.say("text.issue.soft_hang_with_dump", RulebookText.values("message", message));
        }
        out.put(HANG_SUMMARY, message);
        out.put(HANG_FIRST_STEP, switch (text(hang, OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE)) {
            case "saving" -> RulebookText.say("text.issue.soft_hang_step_saving", RulebookText.values());
            case "world_gen" -> RulebookText.say("text.issue.soft_hang_step_world_gen", RulebookText.values());
            case "entity_tick" -> RulebookText.say("text.issue.soft_hang_step_entity_tick", RulebookText.values());
            case "network" -> RulebookText.say("text.issue.soft_hang_step_network", RulebookText.values());
            case "deadlock" -> RulebookText.say("text.issue.soft_hang_step_deadlock", RulebookText.values());
            default -> RulebookText.say("text.issue.soft_hang_step_default", RulebookText.values());
        });
        String suspect = text(hang, OpsCacheSchema.SOFT_HANG_SUSPECT_MOD);
        // An empty step is dropped by the sink, so a freeze with no suspect has no suspect line.
        out.put(HANG_SUSPECT_STEP, suspect.isBlank() ? ""
                : RulebookText.say("text.issue.soft_hang_step_suspect", RulebookText.values("mod", suspect)));
        out.put(HANG_DUMP_STEP, hasDump
                ? RulebookText.say("text.issue.soft_hang_step_dump", RulebookText.values())
                : RulebookText.say("text.issue.soft_hang_step_dump_maybe", RulebookText.values()));
    }

    // ---- small readers; a value of the wrong type reads as absent

    private static JsonObject object(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : null;
    }

    private static String text(JsonObject o, String key) {
        if (o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsJsonPrimitive().isString()) {
            return o.get(key).getAsString();
        }
        return "";
    }

    private static Double number(JsonObject o, String key) {
        if (o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsJsonPrimitive().isNumber()) {
            double d = o.get(key).getAsDouble();
            return Double.isFinite(d) ? d : null;
        }
        return null;
    }

    private static Boolean flag(JsonObject o, String key) {
        if (o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsJsonPrimitive().isBoolean()) {
            return o.get(key).getAsBoolean();
        }
        return null;
    }

    private static Instant time(JsonObject o) {
        String t = text(o, "time");
        if (t.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(t).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }
}
