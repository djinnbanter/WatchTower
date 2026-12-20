package dev.mcstatus.watchtower;

import java.util.Locale;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ExternalKillDetector;
import dev.mcstatus.watchtower.core.collect.CgroupProbe;
import dev.mcstatus.watchtower.core.collect.host.KernelOomProbe;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.runtime.JobFailures;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import dev.mcstatus.watchtower.runtime.JobHandle;
import dev.mcstatus.watchtower.runtime.Owner;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Once per server start: after a short settle delay, run external-kill post-mortem
 * against the previous session heartbeat in state.json.
 */
public final class ExternalKillPostmortemScheduler {

    private static final int DELAY_SEC = 45;
    private static final int RECENT_MAX = 5;
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    static final String JOB = "external-kill-postmortem";

    private static volatile JobHandle job;

    private ExternalKillPostmortemScheduler() {
    }

    public static void start(ServerContext server) {
        if (server == null || !STARTED.compareAndSet(false, true)) {
            return;
        }
        ReportConfig config;
        try {
            config = ModReportConfig.forServer(server);
        } catch (Exception e) {
            STARTED.set(false);
            return;
        }
        if (!config.externalKillDetectEnabled()) {
            STARTED.set(false);
            return;
        }
        try {
            job = CurrentJobs.get().once(JOB, Owner.WORLD, Duration.ofSeconds(DELAY_SEC), () -> {
                try {
                    runOnce(server);
                } catch (Exception e) {
                    try {
                        ModRuntime.logger().debug("External-kill postmortem failed: {}", e.toString());
                    } catch (Exception ignored) {
                    }
                    throw JobFailures.unchecked(e);
                }
            });
        } catch (RuntimeException refused) {
            STARTED.set(false);
            ModRuntime.logger().debug("External-kill postmortem not scheduled: {}", refused.toString());
        }
    }

    public static void stop() {
        STARTED.set(false);
        JobHandle j = job;
        job = null;
        if (j != null) {
            j.cancel();
        }
    }

    static void runOnce(ServerContext server) throws Exception {
        runOnce(server, () -> StorageHandles.opsStoreForServer(server.serverDirectory()));
    }

    /**
     * The analysis may fail (probe, ops store, cache write). The session still rolls forward, so the heartbeat
     * and the next boot's post-mortem work from this boot's record.
     */
    static void runOnce(ServerContext server, java.util.function.Supplier<OpsStore> opsSource) throws Exception {
        Path statePath = WatchtowerPaths.statePath(server);
        String nowIso = Instant.now().toString();
        long[] cgroupNow = {-1L};
        Throwable primary = null;
        try {
            OpsStore ops = opsSource.get();
            JsonObject prevSession = StateManager.getExternalKillSession(statePath);
            String prevBootAt = Json.str(prevSession, "boot_at", null);

            String lastAlive = Json.str(prevSession, "last_alive_at", null);
            String since = lastAlive;
            if (since == null || since.isBlank()) {
                since = Instant.now().minus(1, ChronoUnit.HOURS).toString();
            } else {
                try {
                    since = Instant.parse(lastAlive).minus(10, ChronoUnit.MINUTES).toString();
                } catch (Exception ignored) {
                }
            }

            KernelOomProbe.Result kernel = KernelOomProbe.probe(since, prevBootAt);
            cgroupNow[0] = CgroupProbe.oomKillCount();
            JsonArray panelKills = extractPanelKillEvents(ops, WatchtowerPaths.reportDir(server),
                    panelKillNotBefore(since, prevBootAt));

            JsonObject verdict = ExternalKillDetector.detect(
                    prevSession,
                    server.serverDirectory(),
                    kernel,
                    cgroupNow[0],
                    panelKills,
                    nowIso);

            if (ExternalKillDetector.isVerdict(verdict)) {
                OpsCacheWriter.mutate(ops, cache -> {
                    JsonArray recent = new JsonArray();
                    if (cache.has(OpsCacheSchema.EXTERNAL_KILL)
                            && cache.get(OpsCacheSchema.EXTERNAL_KILL).isJsonObject()) {
                        JsonObject prior = cache.getAsJsonObject(OpsCacheSchema.EXTERNAL_KILL);
                        // Push prior top-level verdict onto recent (without nested recent)
                        JsonObject priorCopy = prior.deepCopy();
                        priorCopy.remove(OpsCacheSchema.EXTERNAL_KILL_RECENT);
                        recent.add(priorCopy);
                        if (prior.has(OpsCacheSchema.EXTERNAL_KILL_RECENT)
                                && prior.get(OpsCacheSchema.EXTERNAL_KILL_RECENT).isJsonArray()) {
                            for (JsonElement el : prior.getAsJsonArray(OpsCacheSchema.EXTERNAL_KILL_RECENT)) {
                                if (recent.size() >= RECENT_MAX) {
                                    break;
                                }
                                recent.add(el.deepCopy());
                            }
                        }
                    }
                    while (recent.size() > RECENT_MAX) {
                        recent.remove(recent.size() - 1);
                    }
                    verdict.add(OpsCacheSchema.EXTERNAL_KILL_RECENT, recent);
                    cache.add(OpsCacheSchema.EXTERNAL_KILL, verdict);
                });
                try {
                    OpsScanService.refreshIssuesLive(server);
                } catch (Exception ignored) {
                }
            }

        } catch (Throwable t) {
            primary = t;
            throw t;
        } finally {
            // Always roll the session forward so we don't re-analyse this boot.
            // A roll failure must not hide the analysis failure that came first.
            try {
                // When the analysis failed before the probe ran, read the counter now so the new
                // session does not start from 0 and look like an OOM kill at the next boot.
                long cgroup = cgroupNow[0];
                if (cgroup < 0) {
                    try {
                        cgroup = CgroupProbe.oomKillCount();
                    } catch (RuntimeException probeFailure) {
                        cgroup = 0L;
                    }
                }
                ExternalKillSessionWriter.rollForward(statePath, Instant.parse(nowIso), cgroup);
                RuntimeChangeBoot.record(server, statePath, Instant.parse(nowIso));
            } catch (Exception rollFailure) {
                if (primary == null) {
                    throw rollFailure;
                }
                primary.addSuppressed(rollFailure);
            }
        }
    }

    /** Later of the look-back start and the previous session's boot: a kill before either belongs to another session. */
    static Instant panelKillNotBefore(String since, String prevBootAt) {
        Instant a = parseInstant(since);
        Instant b = parseInstant(prevBootAt);
        if (a == null) {
            return b;
        }
        return b != null && b.isAfter(a) ? b : a;
    }

    private static Instant parseInstant(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso.strip());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Ops-cache events plus the panel kills in the newest report's {@code optional.crafty_commands}. Read only: the
     * report comes through {@link FactsCache}, which reads the report store of whichever engine runs. A missing or
     * damaged report adds nothing. Report rows count only when their time is known and not before {@code notBefore}
     * (the previous session's start, or the look-back start), so an old kill is never raised for a later session.
     * A kill the activity events already carry (same time and command) is not added a second time.
     */
    static JsonArray extractPanelKillEvents(OpsStore ops, Path reportDir, Instant notBefore) {
        JsonArray out = extractPanelKillEvents(ops);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JsonElement el : out) {
            JsonObject ev = el.getAsJsonObject();
            seen.add(killKey(Json.str(ev, "time", null), Json.str(ev, "detail", null)));
        }
        JsonObject facts;
        try {
            facts = reportDir == null ? null : FactsCache.latest(reportDir).orElse(null);
        } catch (Exception unreadable) {
            return out;
        }
        try {
            JsonObject optional = facts != null && facts.has("optional") && facts.get("optional").isJsonObject()
                    ? facts.getAsJsonObject("optional") : null;
            if (optional == null || !optional.has("crafty_commands") || !optional.get("crafty_commands").isJsonArray()) {
                return out;
            }
            for (JsonElement el : optional.getAsJsonArray("crafty_commands")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject cmd = el.getAsJsonObject();
                String text = Json.str(cmd, "cmd", null);
                if (text == null || !text.toLowerCase(Locale.ROOT).contains("kill_server")) {
                    continue;
                }
                String time = craftyAuditIso(Json.str(cmd, "time", null));
                if (time == null) {
                    continue; // cannot prove it is newer than the last session
                }
                if (notBefore != null && Instant.parse(time).isBefore(notBefore)) {
                    continue;
                }
                if (!seen.add(killKey(time, text))) {
                    continue;
                }
                JsonObject ev = new JsonObject();
                ev.addProperty("time", time);
                ev.addProperty("type", "panel_command");
                ev.addProperty("source", "crafty_commands");
                ev.addProperty("detail", text);
                out.add(ev);
            }
        } catch (RuntimeException damaged) {
            // A report with the wrong shape gives no Crafty data.
        }
        return out;
    }

    /** Identity of one panel command: its instant (any of the audit or ISO spellings) plus its text. */
    private static String killKey(String time, String text) {
        String when = time == null ? "" : time.strip();
        String iso = craftyAuditIso(when.replace('T', ' '));
        if (iso == null) {
            try {
                iso = Instant.parse(when).toString();
            } catch (RuntimeException e) {
                iso = when;
            }
        }
        return iso + "|" + (text == null ? "" : text.strip().toLowerCase(Locale.ROOT));
    }

    /**
     * The audit collector writes event times as {@code 2026-11-16T10:41:03,552}: a comma fraction and no zone (UTC).
     * Rewrites {@code time} as an ISO instant. A time that is neither that form nor an ISO instant is removed, so
     * the event counts as untimed.
     */
    private static void normaliseTime(JsonObject ev) {
        String t = Json.str(ev, "time", null);
        if (t == null) {
            return;
        }
        String iso = craftyAuditIso(t.strip().replace('T', ' '));
        if (iso == null) {
            try {
                iso = Instant.parse(t.strip()).toString();
            } catch (RuntimeException e) {
                iso = null;
            }
        }
        if (iso == null) {
            ev.remove("time");
        } else {
            ev.addProperty("time", iso);
        }
    }

    static JsonArray extractPanelKillEvents(OpsStore ops) {
        JsonArray out = new JsonArray();
        try {
            JsonObject cache = ops.readDocument();
            if (cache.has(OpsCacheSchema.ACTIVITY) && cache.get(OpsCacheSchema.ACTIVITY).isJsonObject()) {
                JsonObject act = cache.getAsJsonObject(OpsCacheSchema.ACTIVITY);
                if (act.has(OpsCacheSchema.ACTIVITY_EVENTS) && act.get(OpsCacheSchema.ACTIVITY_EVENTS).isJsonArray()) {
                    for (JsonElement el : act.getAsJsonArray(OpsCacheSchema.ACTIVITY_EVENTS)) {
                        if (!el.isJsonObject()) {
                            continue;
                        }
                        JsonObject ev = el.getAsJsonObject();
                        String type = Json.str(ev, "type", null);
                        String detail = Json.str(ev, "detail", null);
                        if ("panel_command".equals(type)
                                && detail != null
                                && detail.toLowerCase(Locale.ROOT).contains("kill_server")) {
                            JsonObject copy = ev.deepCopy();
                            normaliseTime(copy);
                            out.add(copy);
                        }
                    }
                }
            }
            // CraftyCollector writes optional.crafty_commands as {time, cmd}; time is the audit log's UTC stamp.
            JsonObject optional = cache.has("optional") && cache.get("optional").isJsonObject()
                    ? cache.getAsJsonObject("optional") : null;
            if (optional != null && optional.has("crafty_commands") && optional.get("crafty_commands").isJsonArray()) {
                for (JsonElement el : optional.getAsJsonArray("crafty_commands")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject cmd = el.getAsJsonObject();
                    String text = Json.str(cmd, "cmd", null);
                    if (text != null && text.toLowerCase(Locale.ROOT).contains("kill_server")) {
                        JsonObject ev = new JsonObject();
                        String time = craftyAuditIso(Json.str(cmd, "time", null));
                        if (time != null) {
                            ev.addProperty("time", time);
                        }
                        ev.addProperty("type", "panel_command");
                        ev.addProperty("source", "crafty_commands");
                        ev.addProperty("detail", text);
                        out.add(ev);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static final java.time.format.DateTimeFormatter CRAFTY_TS =
            dev.mcstatus.watchtower.core.util.Times.pattern("yyyy-MM-dd HH:mm:ss,SSS", Locale.ROOT);

    /** Crafty audit time ("2026-11-16 10:41:03,552", UTC) as an ISO instant, or null when unreadable. */
    private static String craftyAuditIso(String t) {
        if (t == null || t.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDateTime.parse(t.strip(), CRAFTY_TS).toInstant(java.time.ZoneOffset.UTC).toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

}
