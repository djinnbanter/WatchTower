package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportBackupFrozen;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportHostFrozen;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportModFrozen;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportPregenFrozen;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportServerFrozen;
import dev.mcstatus.watchtower.core.brief.BriefFormatters;
import dev.mcstatus.watchtower.core.collect.CrashDetails;
import dev.mcstatus.watchtower.core.collect.FmlIssueParser;
import dev.mcstatus.watchtower.core.collect.host.KernelOomProbe;
import dev.mcstatus.watchtower.core.collect.mods.JarClassIndex;
import dev.mcstatus.watchtower.core.collect.JvmHealthCollector;
import dev.mcstatus.watchtower.core.collect.world.ServerPropertiesReader;
import dev.mcstatus.watchtower.core.collect.mods.MixinConfigIndex;
import dev.mcstatus.watchtower.core.collect.ModForensicsCollector;
import dev.mcstatus.watchtower.core.collect.mods.ModrinthLookupService;
import dev.mcstatus.watchtower.core.collect.spark.SparkRecommendationBuilder;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackWords;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.rules.CrashRuleEvaluator;
import dev.mcstatus.watchtower.core.rules.CrashRuleRegistry;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.status.CrashReviewProjection;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Rule-based facts builder ported from mc-status-analyze.py build_facts.
 */
public final class FactsBuilder {

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(FactsBuilder.class.getName());

    /** The one {@link #actions} key that is not a rule id: the DH pregen pause hint has no rule (R11 D14). */
    public static final String DH_PREGEN_INFO = "DH_PREGEN_INFO";

    public static final Set<String> HISTORICAL_ISSUE_IDS = Set.of(
            "issue.crash.report-waiting", "issue.host.manual-reboot", "issue.session.attach-historical"
    );

    /**
     * The recommended actions for a report rule id (or {@link #DH_PREGEN_INFO}), in display order, or null when the
     * id has none. An old upper-case id gets null: map it through the move table first. Built at call
     * time from the rulebook text, so a reloaded rulebook reaches the next report.
     */
    public static List<String> actions(String issueId) {
        return actions(issueId, null);
    }

    /**
     * Same, and the heap, generic and native out-of-memory rows (issue.memory.oom, -heap, -native; never -metaspace) end with
     * the host lines for the owner's setup (up to three, repeats left out). {@code hostMemorySteps} is the lines joined with a newline, as the report carries them; null
     * or blank adds nothing. A line the row already has is not added twice.
     */
    public static List<String> actions(String issueId, String hostMemorySteps) {
        List<String> base = baseActions(issueId);
        boolean oomRow = "issue.memory.oom".equals(issueId) || "issue.memory.oom-heap".equals(issueId)
                || "issue.memory.oom-native".equals(issueId);
        if (base == null || !oomRow || hostMemorySteps == null || hostMemorySteps.isBlank()) {
            return base;
        }
        return dev.mcstatus.watchtower.core.panel.HostMemorySteps.appendTo(base, java.util.Arrays.asList(hostMemorySteps.split("\\R")));
    }

    private static List<String> baseActions(String issueId) {
        return switch (issueId) {
            case "issue.server.down" -> List.of(
                    RulebookText.say("text.crash.action.server_down_1", RulebookText.values()),
                    RulebookText.say("text.crash.action.server_down_2", RulebookText.values())
            );
            case "issue.server.abnormal-stop" -> List.of(
                    RulebookText.say("text.crash.action.abnormal_stop_1", RulebookText.values()),
                    RulebookText.say("text.crash.action.abnormal_stop_2", RulebookText.values()),
                    RulebookText.say("text.crash.action.abnormal_stop_3", RulebookText.values())
            );
            case "issue.session.attach" -> List.of(
                    RulebookText.say("text.crash.action.session_attach_1", RulebookText.values()),
                    RulebookText.say("text.crash.action.session_attach_2", RulebookText.values())
            );
            case "issue.session.attach-historical" -> List.of(
                    RulebookText.say("text.crash.action.session_attach_historical_1", RulebookText.values())
            );
            case "issue.memory.oom" -> List.of(
                    RulebookText.say("text.crash.action.oom_1", RulebookText.values()),
                    RulebookText.say("text.crash.action.oom_2", RulebookText.values())
            );
            case "issue.memory.oom-heap" -> List.of(
                    RulebookText.say("text.crash.action.oom_heap_1", RulebookText.values()),
                    RulebookText.say("text.crash.action.oom_heap_2", RulebookText.values())
            );
            case "issue.memory.oom-native" -> List.of(
                    RulebookText.say("text.crash.action.oom_native_1", RulebookText.values()),
                    RulebookText.say("text.crash.action.oom_native_2", RulebookText.values())
            );
            case "issue.memory.oom-metaspace" -> List.of(
                    RulebookText.say("text.crash.action.oom_metaspace_1", RulebookText.values()),
                    RulebookText.say("text.crash.action.oom_metaspace_2", RulebookText.values())
            );
            case "issue.security.backdoor-mod" -> List.of(
                    RulebookText.say("text.brief.facts.action.security_backdoor_mod_1", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.security_backdoor_mod_2", RulebookText.values())
            );
            case "issue.mod.load-failed" -> List.of(
                    RulebookText.say("text.brief.facts.action.mod_load_failed_1", RulebookText.values())
            );
            case "issue.mod.update-conflict" -> List.of(
                    RulebookText.say("text.brief.facts.action.mod_update_conflict_1", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.mod_update_conflict_2", RulebookText.values())
            );
            case "issue.crash.report-waiting" -> List.of(
                    RulebookText.say("text.crash.action.crash_report_1", RulebookText.values()),
                    RulebookText.say("text.crash.action.crash_report_2", RulebookText.values())
            );
            case "issue.backup.not-found" -> List.of(
                    RulebookText.say("text.brief.facts.action.backup_not_found_1", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.backup_not_found_2", RulebookText.values())
            );
            case "issue.backup.not-configured" -> List.of(
                    RulebookText.say("text.brief.facts.action.backup_not_configured_1", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.backup_not_configured_2", RulebookText.values())
            );
            case "issue.disk.high" -> List.of(
                    RulebookText.say("text.brief.facts.action.disk_high_1", RulebookText.values())
            );
            case "issue.disk.fill-projected" -> List.of(
                    RulebookText.say("text.brief.facts.action.disk_fill_projected_1", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.disk_fill_projected_2", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.disk_fill_projected_3", RulebookText.values())
            );
            case "issue.memory.low" -> List.of(
                    RulebookText.say("text.brief.facts.action.mem_low_1", RulebookText.values())
            );
            case "issue.gc.pressure" -> List.of(
                    RulebookText.say("text.brief.facts.action.gc_pressure_1", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.gc_pressure_2", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.gc_pressure_3", RulebookText.values())
            );
            case "issue.lag.cant-keep-up" -> List.of(
                    RulebookText.say("text.brief.facts.action.tick_lag_1", RulebookText.values())
            );
            case "issue.lag.mspt-now" -> List.of(
                    RulebookText.say("text.brief.facts.action.mspt_now_1", RulebookText.values())
            );
            case "issue.lag.tps-low" -> List.of(
                    RulebookText.say("text.brief.facts.action.tps_low_1", RulebookText.values())
            );
            case "issue.pregen.dh-throttle" -> List.of(
                    RulebookText.say("text.brief.facts.action.dh_pregen_throttle_1", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.dh_pregen_throttle_2", RulebookText.values())
            );
            case "issue.log.stale" -> List.of(
                    RulebookText.say("text.brief.facts.action.log_stale_1", RulebookText.values())
            );
            case "issue.panel.down" -> List.of(
                    RulebookText.say("text.brief.facts.action.panel_down_1", RulebookText.values())
            );
            case "issue.host.manual-reboot" -> List.of(
                    RulebookText.say("text.brief.facts.action.manual_reboot_1", RulebookText.values())
            );
            case "issue.pregen.dh-stall" -> List.of(
                    RulebookText.say("text.brief.facts.action.dh_pregen_stall_1", RulebookText.values())
            );
            case DH_PREGEN_INFO -> List.of(
                    RulebookText.say("text.brief.facts.action.dh_pregen_info_1", RulebookText.values())
            );
            case "issue.pregen.chunky-stall" -> List.of(
                    RulebookText.say("text.brief.facts.action.chunky_pregen_stall_1", RulebookText.values())
            );
            case "issue.pregen.chunky-degraded" -> List.of(
                    RulebookText.say("text.brief.facts.action.chunky_pregen_degraded_1", RulebookText.values())
            );
            case "issue.pregen.chunky-throttle" -> List.of(
                    RulebookText.say("text.brief.facts.action.chunky_pregen_throttle_1", RulebookText.values())
            );
            case "issue.pregen.chunk-errors" -> List.of(
                    RulebookText.say("text.brief.facts.action.chunk_gen_during_pregen_1", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.chunk_gen_during_pregen_2", RulebookText.values()),
                    RulebookText.say("text.brief.facts.action.chunk_gen_during_pregen_3", RulebookText.values())
            );
            default -> null;
        };
    }

    private FactsBuilder() {
    }

    public static JsonObject buildFacts(JsonObject staging, LimitResolver limits) {
        return buildFacts(staging, java.time.Instant.now(), limits);
    }

    /** Same as {@link #buildFacts(JsonObject, LimitResolver)} with an explicit clock, so tests get repeatable answers. */
    public static JsonObject buildFacts(JsonObject staging, java.time.Instant now, LimitResolver limits) {
        // A report that holds no ops cache: the one status step runs over the facts alone.
        return new FactsAssembly(java.util.List.of(FactsStatusStep.standalone(limits, now)))
                .assemble(FactsGather.gather(staging, now, limits)).json();
    }

    /**
     * Builds the facts document from inputs that were already read. Reads no file: everything that comes from disk
     * or from the running JVM is in {@code in}. The staging document is copied first, so {@code in} is not changed.
     */
    public static JsonObject build(GatheredInputs in) {
        JsonObject staging = in.staging().deepCopy();
        java.time.Instant now = in.now();
        LimitResolver limits = in.limits();
        JsonObject meta = copyOrEmpty(staging, "meta");
        JsonObject flags = copyOrEmpty(staging, "flags");
        JsonObject mc = copyOrEmpty(staging, "minecraft");
        JsonObject system = copyOrEmpty(staging, "system");
        JsonObject thresholds = copyOrEmpty(staging, "thresholds");
        JsonArray events = array(staging, "events");
        if (events == null) {
            events = new JsonArray();
        }

        JsonArray issues = new JsonArray();
        Set<String> seenIds = new HashSet<>();

        boolean javaRunning = Json.bool(flags, "java_running", false);
        // Down-state issues need a known "not running"; an unknown state raises none of them.
        boolean javaUnknown = Json.bool(flags, "java_running_unknown", false);
        boolean javaDown = !javaRunning && !javaUnknown;
        boolean panelRunning = Json.bool(flags, "panel_running", false);
        boolean panelUnknown = Json.bool(flags, "panel_running_unknown", false);
        boolean logHadActivity = Json.bool(mc, "log_had_activity_in_window", false);
        boolean cleanStop = Json.bool(mc, "clean_shutdown_seen", false);
        Double logGap = Json.numOrNull(staging, "health_log_gap_minutes");
        if (logGap != null && logGap < 0) {
            logGap = 0.0;
        }
        String lastLogTime = Json.str(mc, "last_log_time", null);
        JsonArray crashReports = array(mc, "new_crash_reports");
        boolean oomLog = Json.bool(mc, "oom_in_logs", false);
        List<JsonObject> kernelOom = filterEvents(events, "kernel_oom", true);
        int cantKeepUp = integer(mc, "cant_keep_up_count", 0);
        int cantKeepUpSession = integer(mc, "cant_keep_up_session_count", cantKeepUp);
        int cantKeepUpHistorical = integer(mc, "cant_keep_up_historical_count", cantKeepUp);
        JsonArray tickLagSessionEv = array(mc, "tick_lag_session_evidence");
        if (tickLagSessionEv == null) {
            tickLagSessionEv = array(mc, "tick_lag_evidence");
        }
        JsonArray tickLagHistoricalEv = array(mc, "tick_lag_historical_evidence");
        if (tickLagHistoricalEv == null) {
            tickLagHistoricalEv = array(mc, "tick_lag_evidence");
        }
        double diskPct = Json.numOrNull(system, "disk_use_pct") != null ? Json.numOrNull(system, "disk_use_pct") : 0.0;
        Double memAvail = Json.numOrNull(system, "mem_available_gb");
        double logStaleMin = Json.numOrNull(thresholds, "log_stale_minutes") != null
                ? Json.numOrNull(thresholds, "log_stale_minutes") : 15.0;
        int cantWarn = integer(thresholds, "cant_keep_up_warn", 5);
        Instant serverStarted = TimeParse.parseTime(Json.str(mc, "server_started", null));

        IssueContext ctx = new IssueContext(issues, seenIds);

        // The rules decide whether each of these rows is raised and at what severity (R15b task 6). Java still
        // builds each row's sentence and evidence, and keeps the branch only to pick the sentence.
        Map<String, AdviceDecision> server = ReportIssueRules.decideAll(in.rulebook(), serverReportBag(staging),
                ReportServerFrozen.IDS, (id, bag) -> ReportServerFrozen.answer(id, bag, logStaleMin), limits);
        String downSeverity = rowSeverity(server, ReportServerFrozen.SERVER_DOWN);
        String stopSeverity = rowSeverity(server, ReportServerFrozen.ABNORMAL_STOP);
        String staleSeverity = rowSeverity(server, ReportServerFrozen.LOG_STALE);

        // One row for one stop: the abnormal-stop row goes first, and the down row is raised only for a clean stop.
        if (!stopSeverity.isEmpty() && logHadActivity && javaDown && !cleanStop) {
            ctx.addIssue("issue.server.abnormal-stop", RulebookText.say(serverStarted == null ? "text.crash.issue_abnormal_stop_startup" : "text.crash.issue_abnormal_stop", RulebookText.values()), stopSeverity,
                    null, false);
        }

        // The second abnormal-stop raiser, with the gap sentence. A row the first raiser added wins (first wins).
        if (!stopSeverity.isEmpty()) {
            boolean gapBranch = javaDown && logGap != null && logGap > 30 && !cleanStop;
            ctx.addIssue("issue.server.abnormal-stop", gapBranch
                    ? RulebookText.say("text.crash.issue_abnormal_stop_gap", RulebookText.values("minutes", String.format(Locale.US, "%.0f", logGap)))
                    : RulebookText.say("text.crash.issue_abnormal_stop", RulebookText.values()),
                    stopSeverity, null, false);
        }

        if (!downSeverity.isEmpty()) {
            JsonArray ev = new JsonArray();
            if (Json.str(mc, "last_log_line", null) != null) {
                JsonObject evEntry = new JsonObject();
                evEntry.addProperty("file", strOr(mc, "last_log_file", "logs/latest.log"));
                if (mc.has("last_log_line_no") && !mc.get("last_log_line_no").isJsonNull()) {
                    evEntry.add("line", mc.get("last_log_line_no"));
                }
                evEntry.addProperty("quote", Json.str(mc, "last_log_line", null));
                if (lastLogTime != null) {
                    evEntry.addProperty("time", lastLogTime);
                }
                ev.add(evEntry);
            }
            ctx.addIssue("issue.server.down",
                    RulebookText.say("text.crash.issue_server_down", RulebookText.values()),
                    downSeverity, ev.isEmpty() ? null : ev, false);
        }

        if (!staleSeverity.isEmpty()) {
            JsonArray ev = new JsonArray();
            JsonObject evEntry = new JsonObject();
            evEntry.addProperty("file", strOr(mc, "last_log_file", "logs/latest.log"));
            if (mc.has("last_log_line_no") && !mc.get("last_log_line_no").isJsonNull()) {
                evEntry.add("line", mc.get("last_log_line_no"));
            }
            evEntry.addProperty("quote", strOr(mc, "last_log_line", ""));
            if (lastLogTime != null) {
                evEntry.addProperty("time", lastLogTime);
            }
            ev.add(evEntry);
            ctx.addIssue("issue.log.stale",
                    RulebookText.say("text.brief.facts.issue_log_stale", RulebookText.values("minutes", String.format(Locale.US, "%.0f", logGap != null ? logGap : 0.0))),
                    staleSeverity, ev, false);
        }

        List<JsonObject> sessionCloses = filterEvents(events, "session_close", false);
        String attachSeverity = rowSeverity(server, ReportServerFrozen.SESSION_ATTACH);
        if (!attachSeverity.isEmpty()) {
            JsonArray ev = new JsonArray();
            int limit = Math.min(3, sessionCloses.size());
            for (int i = 0; i < limit; i++) {
                JsonObject e = sessionCloses.get(i);
                JsonArray evidence = array(e, "evidence");
                if (evidence != null && !evidence.isEmpty()) {
                    for (JsonElement el : evidence) {
                        ev.add(el.deepCopy());
                    }
                } else {
                    JsonObject fallback = new JsonObject();
                    fallback.addProperty("file", "journalctl");
                    fallback.add("line", null);
                    fallback.addProperty("quote", strOr(e, "detail", ""));
                    ev.add(fallback);
                }
            }
            ctx.addIssue("issue.session.attach",
                    RulebookText.say("text.crash.issue_session_attach", RulebookText.values()),
                    attachSeverity, ev, false);
        }

        List<JsonObject> suCrafty = new ArrayList<>();
        for (JsonObject e : sessionCloses) {
            if ("su_crafty".equals(Json.str(e, "subtype", null))) {
                suCrafty.add(e);
            }
        }
        String historicalAttachSeverity = rowSeverity(server, ReportServerFrozen.SESSION_ATTACH_HISTORICAL);
        if (!historicalAttachSeverity.isEmpty()) {
            int n = suCrafty.size();
            List<String> times = new ArrayList<>();
            for (int i = 0; i < Math.min(5, suCrafty.size()); i++) {
                times.add(TimeParse.fmtTime(Json.str(suCrafty.get(i), "time", null)));
            }
            String msg = RulebookText.say("text.crash.issue_session_attach_historical", RulebookText.values("count", n, "suffix", n != 1 ? "s" : ""));
            JsonArray ev = new JsonArray();
            JsonObject evEntry = new JsonObject();
            evEntry.addProperty("file", "journalctl");
            evEntry.add("line", null);
            evEntry.addProperty("quote", RulebookText.say("text.crash.evidence_su_crafty", RulebookText.values("count", n, "times", String.join(", ", times))));
            ev.add(evEntry);
            ctx.addIssue("issue.session.attach-historical", msg, historicalAttachSeverity, ev, true);
        }

        // The host scanner records each kernel line twice: in staging.kernel_oom_evidence and again as the
        // evidence of its kernel_oom event. Quote every line once.
        JsonArray oomEvidence = new JsonArray();
        appendAll(oomEvidence, array(mc, "oom_evidence"));
        appendAll(oomEvidence, array(staging, "kernel_oom_evidence"));
        for (JsonObject e : kernelOom) {
            appendAll(oomEvidence, array(e, "evidence"));
        }
        oomEvidence = withoutRepeats(oomEvidence);
        String oomSeverity = rowSeverity(server, ReportServerFrozen.OOM);
        if (!oomSeverity.isEmpty()) {
            // Same row and severity. When every kernel kill is before this boot the row is flagged historical and
            // reads in the past tense, as the older "can't keep up" count does.
            boolean oomBeforeBoot = kernelOomAllBeforeBoot(kernelOom, oomLog, serverStarted);
            // Each text id stays a literal so the text-report check can find it.
            String oomText = oomBeforeBoot
                    ? RulebookText.say("text.crash.issue_oom_historical", RulebookText.values())
                    : RulebookText.say("text.crash.issue_oom", RulebookText.values());
            ctx.addIssue("issue.memory.oom", oomText,
                    oomSeverity, oomEvidence.isEmpty() ? null : oomEvidence, oomBeforeBoot);
        }

        JsonArray unacked = unreviewedCrashes(staging, crashReports);
        String crashSeverity = rowSeverity(server, ReportServerFrozen.CRASH_REPORT);
        if (!crashSeverity.isEmpty()) {
            List<String> names = new ArrayList<>();
            JsonArray ev = new JsonArray();
            String latestLabel = "";
            for (int i = 0; i < unacked.size(); i++) {
                JsonObject c = unacked.get(i).getAsJsonObject();
                if (i < 4) {
                    names.add(strOr(c, "file", "?"));
                }
                if (i == 0) {
                    latestLabel = crashDisplayLabel(c);
                }
                if (i < 5) {
                    JsonObject evEntry = new JsonObject();
                    evEntry.addProperty("file", "latest_log".equals(strOr(c, "source", ""))
                            ? "logs/latest.log" : "crash-reports/" + strOr(c, "file", "?"));
                    evEntry.add("line", null);
                    String quote = crashDisplayLabel(c);
                    if (quote == null || quote.isBlank()) {
                        quote = Json.str(c, "summary", null);
                    }
                    if (quote == null || quote.isBlank()) {
                        quote = strOr(c, "quote", strOr(c, "file", "?"));
                    }
                    evEntry.addProperty("quote", quote);
                    if (Json.str(c, "time", null) != null) {
                        evEntry.addProperty("time", Json.str(c, "time", null));
                    }
                    ev.add(evEntry);
                }
            }
            boolean allHistorical = false;
            if (serverStarted != null) {
                allHistorical = true;
                for (JsonElement el : unacked) {
                    Instant ct = TimeParse.parseTime(Json.str(el.getAsJsonObject(), "time", null));
                    if (ct == null || !ct.isBefore(serverStarted)) {
                        allHistorical = false;
                        break;
                    }
                }
            }
            String msg = RulebookText.say("text.crash.issue_crash_report", RulebookText.values("names", String.join(", ", names)));
            if (!latestLabel.isBlank()) {
                msg += RulebookText.say("text.crash.issue_crash_report_latest", RulebookText.values("label", latestLabel));
            }
            ctx.addIssue("issue.crash.report-waiting", msg, crashSeverity, ev, allHistorical);
        }

        addLocalRows(ctx, server);

        // The rules decide whether each host-number row is raised and at what severity (R15b task 7). Java still
        // builds each row's sentence and evidence, and keeps the branch only to pick the sentence.
        ReportHostFrozen.Limits hostLimits = hostLimits(thresholds, limits);
        Map<String, AdviceDecision> host = ReportIssueRules.decideAll(in.rulebook(), hostReportBag(staging),
                ReportHostFrozen.HOST_IDS, (id, bag) -> ReportHostFrozen.answer(id, bag, hostLimits), limits);

        String diskSeverity = rowSeverity(host, ReportHostFrozen.DISK_HIGH);
        if (!diskSeverity.isEmpty()) {
            ctx.addIssue("issue.disk.high",
                    RulebookText.say("text.brief.facts.issue_disk_high", RulebookText.values("pct", String.format(Locale.US, "%.0f", diskPct))),
                    diskSeverity, null, false);
        }

        String memSeverity = rowSeverity(host, ReportHostFrozen.MEM_LOW);
        if (!memSeverity.isEmpty()) {
            ctx.addIssue("issue.memory.low",
                    RulebookText.say("text.brief.facts.issue_mem_low", RulebookText.values("gb", String.format(Locale.US, "%.0f", memAvail != null ? memAvail : 0.0))),
                    memSeverity, null, false);
        }

        // One row: the current session's count when it is over the limit, else the older logs' count.
        String lagSeverity = rowSeverity(host, ReportHostFrozen.CANT_KEEP_UP);
        if (!lagSeverity.isEmpty()) {
            if (cantKeepUpSession >= cantWarn) {
                ctx.addIssue("issue.lag.cant-keep-up",
                        RulebookText.say("text.brief.facts.issue_tick_lag_session", RulebookText.values("count", cantKeepUpSession)),
                        lagSeverity, tickLagSessionEv, false);
            } else {
                ctx.addIssue("issue.lag.cant-keep-up",
                        RulebookText.say("text.brief.facts.issue_tick_lag_historical", RulebookText.values("count", cantKeepUpHistorical)),
                        lagSeverity, tickLagHistoricalEv, true);
            }
        }

        JsonObject tpsData = obj(mc, "tps");
        JsonObject ow = tpsData != null ? obj(tpsData, "overworld") : null;
        Double msptNow = ow != null ? Json.numOrNull(ow, "mspt") : null;
        Double tpsNow = ow != null ? Json.numOrNull(ow, "tps") : null;
        double msptWarn = Json.numOrNull(thresholds, "mspt_warn") != null ? Json.numOrNull(thresholds, "mspt_warn") : 50.0;
        double tpsWarn = Json.numOrNull(thresholds, "tps_warn") != null ? Json.numOrNull(thresholds, "tps_warn") : limits.value("limit.band.tps.warn");
        String msptSeverity = rowSeverity(host, ReportHostFrozen.MSPT_NOW);
        if (!msptSeverity.isEmpty()) {
            ctx.addIssue("issue.lag.mspt-now",
                    RulebookText.say("text.brief.facts.issue_mspt_now", RulebookText.values("mspt", String.format(Locale.US, "%.1f", msptNow != null ? msptNow : 0.0), "warn", String.format(Locale.US, "%.0f", msptWarn))),
                    msptSeverity, null, false);
        }
        String tpsSeverity = rowSeverity(host, ReportHostFrozen.TPS_LOW);
        if (!tpsSeverity.isEmpty()) {
            ctx.addIssue("issue.lag.tps-low",
                    RulebookText.say("text.brief.facts.issue_tps_low", RulebookText.values("tps", String.format(Locale.US, "%.2f", tpsNow != null ? tpsNow : 0.0), "warn", String.format(Locale.US, "%.1f", tpsWarn))),
                    tpsSeverity, null, false);
        }

        // The panel's own sentence (ruling D26); the rule decides only whether the row shows and how loud it is.
        String panelSeverity = rowSeverity(host, ReportHostFrozen.PANEL_DOWN);
        if (!panelSeverity.isEmpty()) {
            ctx.addIssue("issue.panel.down", PanelLabels.panelDownMessage(Json.str(meta, "panel", null)), panelSeverity, null,
                    false);
        }

        String rebootSeverity = rowSeverity(host, ReportHostFrozen.MANUAL_REBOOT);
        if (!rebootSeverity.isEmpty()) {
            List<JsonObject> dedupedReboot = dedupedReboots(events);
            ctx.addRebootIssue(dedupedReboot.isEmpty() ? new JsonObject() : dedupedReboot.get(0), rebootSeverity);
        }

        JsonObject optional = obj(staging, "optional");
        if (optional == null) {
            optional = new JsonObject();
        }

        JsonObject diskProjection = optional.has("disk_projection") && optional.get("disk_projection").isJsonObject()
                ? optional.getAsJsonObject("disk_projection") : null;
        String fillSeverity = rowSeverity(host, ReportHostFrozen.DISK_FILL);
        if (!fillSeverity.isEmpty()) {
            String msg = diskProjection != null && diskProjection.has("message")
                    ? diskProjection.get("message").getAsString()
                    : RulebookText.say("text.brief.facts.issue_disk_fill", RulebookText.values("days", String.format(Locale.US, "%.0f", hostLimits.fillWarnDays())));
            ctx.addIssue("issue.disk.fill-projected", msg, fillSeverity, null, false);
        }
        addLocalRows(ctx, host, ReportHostFrozen.HOST_IDS);

        JsonObject crashAcks = optional != null && optional.has("acknowledged_crashes")
                && optional.get("acknowledged_crashes").isJsonObject()
                ? optional.getAsJsonObject("acknowledged_crashes") : new JsonObject();
        addCrashSummaries(optional, crashReports, serverStarted, crashAcks, meta, events, in);
        mergeFmlIssues(optional, crashReports);
        applyCaParityScanners(optional, ctx, crashReports, limits, in, meta, hostLimits);
        applyModForensics(optional, ctx, meta, crashReports, in);
        enrichModrinthCrashSuspects(optional, meta, in);
        ModIssueAdvisor.AdvisorResult modAdvice = ModIssueAdvisor.analyze(optional, meta, limits);
        JsonArray modRecs = modAdvice.recommendations();
        if (optional.has("client_only_mods_summary")) {
            int removable = integer(optional.getAsJsonObject("client_only_mods_summary"),
                    "likely_removable_count", 0);
            if (removable > 0) {
                JsonObject rec = new JsonObject();
                rec.addProperty("mod_id", "client_only_mods");
                rec.addProperty("category", "client_on_server");
                rec.addProperty("severity", "info");
                rec.addProperty("count", removable);
                rec.addProperty("why", RulebookText.say("text.brief.facts.client_only_why", RulebookText.values()));
                rec.addProperty("fix", RulebookText.say("text.brief.facts.client_only_fix", RulebookText.values()));
                rec.addProperty("install_hint", RulebookText.say("text.brief.facts.client_only_install_hint", RulebookText.values()));
                rec.addProperty("worry_level", "informational");
                rec.addProperty("action_needed", false);
                modRecs.add(rec);
            }
            int testRemove = integer(optional.getAsJsonObject("client_only_mods_summary"),
                    "test_remove_count", 0);
            if (testRemove > 0) {
                JsonObject rec = new JsonObject();
                rec.addProperty("mod_id", "client_only_mods_test");
                rec.addProperty("category", "client_on_server");
                rec.addProperty("severity", "info");
                rec.addProperty("count", testRemove);
                rec.addProperty("why", RulebookText.say("text.brief.facts.client_only_test_why", RulebookText.values()));
                rec.addProperty("fix", RulebookText.say("text.brief.facts.client_only_test_fix", RulebookText.values()));
                rec.addProperty("worry_level", "informational");
                rec.addProperty("action_needed", false);
                modRecs.add(rec);
            }
        }
        if (!modRecs.isEmpty()) {
            optional.add("mod_recommendations", modRecs);
            enrichCrashModLinks(optional, modRecs);
            addModUpdateConflictIssue(ctx, modRecs, optional, crashReports, in, meta, limits);
            if (optional.has("spark_profile")) {
                SparkRecommendationBuilder.mergeModRecommendations(
                        optional.getAsJsonObject("spark_profile"), modRecs, limits);
            }
        }
        factCrashWords(optional);
        dev.mcstatus.watchtower.core.collect.mods.ModDependencyRange.annotate(
                optional.has("mods") && optional.get("mods").isJsonArray() ? optional.getAsJsonArray("mods") : null);
        factCrashPlans(optional, in.rulebook() == null
                ? java.util.Map.of() : CrashFixPlan.familyByKind(in.rulebook().current()), meta);
        // The rule decides whether the severe mod row is raised and how loud it is (R15b task 10): critical when
        // the first severe problem's rank is 5. Java still builds the sentence from every severe problem.
        Map<String, AdviceDecision> severeMods = ReportIssueRules.decideAll(in.rulebook(),
                severeModReportBag(modAdvice.severeIssues(), meta), ReportModFrozen.LOAD_IDS, ReportModFrozen::answer,
                limits);
        String loadFailedSeverity = rowSeverity(severeMods, ReportModFrozen.LOAD_FAILED);
        if (!loadFailedSeverity.isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (ModIssueAdvisor.SevereModIssue severe : modAdvice.severeIssues()) {
                parts.add(severe.modId() + ": " + severe.message());
            }
            ctx.addIssue("issue.mod.load-failed",
                    RulebookText.say("text.brief.facts.issue_mod_load_failed", RulebookText.values("issues", String.join(" | ", parts))),
                    loadFailedSeverity, null, false);
        }
        addLocalRows(ctx, severeMods, ReportModFrozen.LOAD_IDS);
        if (staging.has("collection_warnings") && staging.get("collection_warnings").isJsonArray()) {
            meta.add("collection_warnings", staging.get("collection_warnings").deepCopy());
        }
        // The rules decide whether each backup row is raised and at what severity (R15b task 8). Java still builds
        // each row's sentence, and keeps the branch only to pick it. As before, a row keeps the first branch's
        // sentence (first wins, D27): no local archive, then no heartbeat, then a failed external backup; an old
        // external backup, then a stale local backup, then no backup in the last 24 hours.
        JsonObject backup = obj(optional, "last_backup");
        JsonObject backupExternal = obj(optional, "backup_external");
        Facts backupBag = backupReportBag(optional, meta);
        Map<String, AdviceDecision> backups = ReportIssueRules.decideAll(in.rulebook(), backupBag,
                ReportBackupFrozen.IDS,
                (id, bag) -> ReportBackupFrozen.answer(id, bag,
                        limits == null ? 24.0 : limits.value("limit.backup.stale_hours")), limits);

        String notConfiguredSeverity = rowSeverity(backups, ReportBackupFrozen.NOT_CONFIGURED);
        if (!notConfiguredSeverity.isEmpty()) {
            ctx.addIssue("issue.backup.not-configured",
                    RulebookText.say("text.brief.facts.issue_backup_not_configured", RulebookText.values()),
                    notConfiguredSeverity, null, false);
        }
        String notFoundSeverity = rowSeverity(backups, ReportBackupFrozen.NOT_FOUND);
        if (!notFoundSeverity.isEmpty()) {
            if (!ReportBackupFrozen.localNotFound(backupBag) && ReportBackupFrozen.externalMissing(backupBag)) {
                ctx.addIssue("issue.backup.not-found",
                        RulebookText.say("text.brief.facts.issue_backup_ext_missing", RulebookText.values()),
                        notFoundSeverity, null, false);
            } else if (!ReportBackupFrozen.localNotFound(backupBag) && ReportBackupFrozen.externalFailed(backupBag)) {
                ctx.addIssue("issue.backup.not-found",
                        strOr(backupExternal, "detail", RulebookText.say("text.brief.facts.issue_backup_ext_failed", RulebookText.values())),
                        notFoundSeverity, null, false);
            } else {
                ctx.addIssue("issue.backup.not-found",
                        RulebookText.say("text.common.backup_not_found", RulebookText.values()),
                        notFoundSeverity, null, false);
            }
        }
        String backupStaleSeverity = rowSeverity(backups, ReportBackupFrozen.STALE);
        if (!backupStaleSeverity.isEmpty()) {
            if (ReportBackupFrozen.externalStale(backupBag)) {
                Double age = Json.numOrNull(backupExternal, "age_days");
                String ageStr = age != null ? String.format(Locale.US, "%.1f", age) : "?";
                int warnDays = integer(backup, "warn_days", 7);
                ctx.addIssue("issue.backup.stale",
                        RulebookText.say("text.brief.facts.issue_backup_ext_stale", RulebookText.values("age", ageStr, "warn", warnDays, "source", Json.str(backupExternal, "source", null) != null
                                        ? RulebookText.say("text.brief.facts.backup_source_suffix", RulebookText.values("source", Json.str(backupExternal, "source", null)))
                                        : "")),
                        backupStaleSeverity, null, false);
            } else if (backup != null && Json.bool(backup, "stale", false)) {
                String age = Json.text(backup, "age_days", null);
                if (age == null) {
                    age = "?";
                }
                int warnDays = integer(backup, "warn_days", 7);
                ctx.addIssue("issue.backup.stale",
                        RulebookText.say("text.brief.facts.issue_backup_stale", RulebookText.values("age", age, "warn", warnDays, "path", strOr(backup, "path", "?"))),
                        backupStaleSeverity, null, false);
            } else {
                ctx.addIssue("issue.backup.stale",
                        RulebookText.say("text.brief.facts.issue_backup_24h", RulebookText.values()),
                        backupStaleSeverity, null, false);
            }
        }
        addLocalRows(ctx, backups, ReportBackupFrozen.IDS);

        // The rules decide whether each pregen row is raised and at what severity (R15b task 9). Java still builds
        // each row's sentence and evidence, and keeps the branch only to pick it. As before, a row keeps the first
        // branch's sentence (first wins, D27): Chunky running but quiet, then stopped and quiet or paused; a rate
        // under the floor, then under half the recent average.
        JsonObject dh = optional != null ? obj(optional, "dh_pregen") : null;
        Double hostCpuNow = Json.numOrNull(system, "host_cpu_pct_now");
        double worstLag = Json.numOrNull(mc, "worst_tick_lag_ms") != null ? Json.numOrNull(mc, "worst_tick_lag_ms") : 0.0;
        double cpuThrottle = Json.numOrNull(thresholds, "cpu_throttle_pct") != null
                ? Json.numOrNull(thresholds, "cpu_throttle_pct") : 95.0;
        double lagThrottle = Json.numOrNull(thresholds, "tick_lag_throttle_ms") != null
                ? Json.numOrNull(thresholds, "tick_lag_throttle_ms") : 5000.0;
        JsonObject chunky = optional != null ? obj(optional, "chunky_pregen") : null;
        double stallMinutes = Json.numOrNull(thresholds, "chunky_stall_minutes") != null
                ? Json.numOrNull(thresholds, "chunky_stall_minutes") : 10.0;
        double degradedCps = Json.numOrNull(thresholds, "chunky_degraded_cps") != null
                ? Json.numOrNull(thresholds, "chunky_degraded_cps") : 5.0;
        int failThreshold = integer(thresholds, "chunk_gen_fail_threshold", 3);
        ReportPregenFrozen.Limits pregenLimits = new ReportPregenFrozen.Limits(stallMinutes, degradedCps,
                failThreshold, cpuThrottle, lagThrottle);
        Map<String, AdviceDecision> pregen = ReportIssueRules.decideAll(in.rulebook(), pregenReportBag(staging),
                ReportPregenFrozen.IDS, (id, bag) -> ReportPregenFrozen.answer(id, bag, pregenLimits), limits);

        String dhStallSeverity = rowSeverity(pregen, ReportPregenFrozen.DH_STALL);
        if (!dhStallSeverity.isEmpty()) {
            double hoursSince = dh != null && Json.numOrNull(dh, "hours_since_last") != null ? Json.numOrNull(dh, "hours_since_last") : 0.0;
            JsonObject last = dh != null ? obj(dh, "last") : null;
            JsonArray ev = null;
            if (last != null && Json.str(last, "quote", null) != null) {
                ev = new JsonArray();
                JsonObject evEntry = new JsonObject();
                evEntry.addProperty("file", strOr(last, "file", "logs/latest.log"));
                if (last.has("line") && !last.get("line").isJsonNull()) {
                    evEntry.add("line", last.get("line"));
                }
                evEntry.addProperty("quote", Json.str(last, "quote", null));
                if (Json.str(last, "time", null) != null) {
                    evEntry.addProperty("time", Json.str(last, "time", null));
                }
                ev.add(evEntry);
            }
            ctx.addIssue("issue.pregen.dh-stall",
                    RulebookText.say("text.brief.facts.issue_dh_stall", RulebookText.values("hours", String.format(Locale.US, "%.1f", hoursSince))),
                    dhStallSeverity, ev, false);
        }

        String dhThrottleSeverity = rowSeverity(pregen, ReportPregenFrozen.DH_THROTTLE);
        if (!dhThrottleSeverity.isEmpty()) {
            List<String> reason = new ArrayList<>();
            if (cpuHigh(hostCpuNow, cpuThrottle)) {
                reason.add(RulebookText.say("text.brief.facts.reason_cpu", RulebookText.values("pct", String.format(Locale.US, "%.0f", hostCpuNow))));
            }
            if (lagHigh(worstLag, lagThrottle)) {
                reason.add(RulebookText.say("text.brief.facts.reason_tick_lag", RulebookText.values("ms", String.format(Locale.US, "%.0f", worstLag))));
            }
            ctx.addIssue("issue.pregen.dh-throttle",
                    RulebookText.say("text.brief.facts.issue_dh_throttle", RulebookText.values("reasons", String.join(", ", reason))),
                    dhThrottleSeverity, null, false);
        }

        double hoursSinceChunky = chunky != null && Json.numOrNull(chunky, "hours_since_last") != null
                ? Json.numOrNull(chunky, "hours_since_last") : 0.0;
        boolean chunkyActive = chunky != null && Json.bool(chunky, "pregen_active", false);
        JsonObject lastChunky = chunky != null ? obj(chunky, "last") : null;
        double minutesSince = hoursSinceChunky * 60.0;
        String chunkyStallSeverity = rowSeverity(pregen, ReportPregenFrozen.CHUNKY_STALL);
        if (!chunkyStallSeverity.isEmpty()) {
            if (chunkyActive && minutesSince > stallMinutes) {
                ctx.addIssue("issue.pregen.chunky-stall",
                        RulebookText.say("text.brief.facts.issue_chunky_stall_active", RulebookText.values("minutes", String.format(Locale.US, "%.0f", minutesSince))),
                        chunkyStallSeverity, chunkyEvidence(lastChunky), false);
            } else {
                ctx.addIssue("issue.pregen.chunky-stall",
                        RulebookText.say("text.brief.facts.issue_chunky_stall_paused", RulebookText.values("hours", String.format(Locale.US, "%.1f", hoursSinceChunky))),
                        chunkyStallSeverity, chunkyEvidence(lastChunky), false);
            }
        }
        String chunkyDegradedSeverity = rowSeverity(pregen, ReportPregenFrozen.CHUNKY_DEGRADED);
        if (!chunkyDegradedSeverity.isEmpty()) {
            Double rate = lastChunky != null ? Json.numOrNull(lastChunky, "rate") : null;
            if (rate == null && lastChunky != null) {
                rate = Json.numOrNull(lastChunky, "cps");
            }
            Double avg = chunky != null ? Json.numOrNull(chunky, "cps_avg") : null;
            if (rate != null && rate >= degradedCps && avg != null) {
                ctx.addIssue("issue.pregen.chunky-degraded",
                        RulebookText.say("text.brief.facts.issue_chunky_degraded_avg", RulebookText.values("rate", String.format(Locale.US, "%.1f", rate), "avg", String.format(Locale.US, "%.1f", avg))),
                        chunkyDegradedSeverity, chunkyEvidence(lastChunky), false);
            } else {
                ctx.addIssue("issue.pregen.chunky-degraded",
                        RulebookText.say("text.brief.facts.issue_chunky_degraded_floor", RulebookText.values("rate", String.format(Locale.US, "%.1f", rate), "floor", String.format(Locale.US, "%.1f", degradedCps))),
                        chunkyDegradedSeverity, chunkyEvidence(lastChunky), false);
            }
        }
        String chunkyThrottleSeverity = rowSeverity(pregen, ReportPregenFrozen.CHUNKY_THROTTLE);
        if (!chunkyThrottleSeverity.isEmpty()) {
            List<String> reason = new ArrayList<>();
            if (cpuHigh(hostCpuNow, cpuThrottle)) {
                reason.add(RulebookText.say("text.brief.facts.reason_cpu", RulebookText.values("pct", String.format(Locale.US, "%.0f", hostCpuNow))));
            }
            if (lagHigh(worstLag, lagThrottle)) {
                reason.add(RulebookText.say("text.brief.facts.reason_tick_lag", RulebookText.values("ms", String.format(Locale.US, "%.0f", worstLag))));
            }
            ctx.addIssue("issue.pregen.chunky-throttle",
                    RulebookText.say("text.brief.facts.issue_chunky_throttle", RulebookText.values("reasons", String.join(", ", reason))),
                    chunkyThrottleSeverity, null, false);
        }
        String chunkErrorsSeverity = rowSeverity(pregen, ReportPregenFrozen.CHUNK_ERRORS);
        if (!chunkErrorsSeverity.isEmpty()) {
            int fails = chunky != null ? integer(chunky, "chunk_gen_failures", 0) : 0;
            ctx.addIssue("issue.pregen.chunk-errors",
                    RulebookText.say("text.brief.facts.issue_chunk_gen", RulebookText.values("count", fails)),
                    chunkErrorsSeverity, null, false);
        }
        addLocalRows(ctx, pregen, ReportPregenFrozen.IDS);

        applyJvmHealth(optional, ctx, system, mc, meta, limits, in, hostLimits);
        applyConfigLaunchAudit(optional, meta, in, limits);

        // CA-27: filter suppressed Issues (queue only — crash groups untouched)
        IssueSuppressionStore suppressions = in.suppressions();
        JsonArray suppressedIssues = suppressions.filterSuppressedOnly(issues);
        JsonArray activeIssues = suppressions.filterActive(issues);
        if (optional != null) {
            optional.add("active_suppressions", suppressions.snapshot());
            if (!suppressedIssues.isEmpty()) {
                optional.add("suppressed_issues", suppressedIssues);
            }
        }
        issues = activeIssues;
        // The status and the safe-restart card come from FactsStatusStep, after the build.
        String currentStatus = BriefFormatters.computeCurrentStatus(issues, javaRunning, javaUnknown);

        JsonObject health = new JsonObject();
        health.addProperty("current_status", currentStatus);
        health.addProperty("java_running", javaRunning);
        if (javaUnknown) {
            health.addProperty("java_running_unknown", true);
            health.addProperty("java_running_note", RulebookText.say("text.brief.java_unknown", RulebookText.values()));
        }
        if (!panelUnknown) {
            health.addProperty("panel_running", panelRunning);
        }
        if (lastLogTime != null) {
            health.addProperty("last_log_time", lastLogTime);
        }
        if (logGap != null) {
            health.addProperty("log_gap_minutes", logGap);
        }

        JsonObject facts = new JsonObject();
        facts.add("meta", meta);
        facts.add("health", health);
        facts.add("system", system);
        facts.add("events", events);
        facts.add("minecraft", mc);
        if (optional != null) {
            facts.add("optional", optional);
        } else {
            facts.add("optional", new JsonObject());
        }
        facts.add("issues", issues);
        facts.add("thresholds", thresholds);
        return facts;
    }

    static Path statePathFromMeta(JsonObject meta) {
        String serverDir = Json.str(meta, "server_dir", null);
        if (serverDir == null || serverDir.isBlank()) {
            return null;
        }
        String stateFile = Json.str(meta, "state_file", null);
        if (stateFile != null && !stateFile.isBlank()) {
            return Path.of(stateFile);
        }
        return WatchtowerFiles.state(Path.of(serverDir));
    }

    /**
     * Prefer existing forensics cache for UCVE owning-jar attribution. Full rebuild only when
     * {@code forensics_index_on_report} is set — never jar-walk solely for classify.
     */
    static JarClassIndex resolveClassIndexForClassify(JsonObject meta, JsonArray mods) {
        if (!Json.bool(meta, "mod_forensics_scan", true)) {
            return null;
        }
        String serverDir = Json.str(meta, "server_dir", null);
        if (serverDir == null || serverDir.isBlank()) {
            return null;
        }
        Path modsDir = Path.of(serverDir, "mods");
        Path cache = JarClassIndex.defaultCachePath(serverDir);
        try {
            if (Json.bool(meta, "forensics_index_on_report", false)) {
                return JarClassIndex.build(modsDir, mods != null ? mods : new JsonArray(), cache);
            }
            return JarClassIndex.loadCached(modsDir, cache);
        } catch (Exception e) {
            return null;
        }
    }

    private static void addCrashSummaries(JsonObject optional, JsonArray crashReports, Instant serverStarted,
                                          JsonObject crashAcks, JsonObject meta, JsonArray events,
                                          GatheredInputs in) {
        if (crashReports == null || crashReports.isEmpty()) {
            return;
        }
        String serverDir = Json.str(meta, "server_dir", null);
        JsonArray mods = optional.has("mods") && optional.get("mods").isJsonArray()
                ? optional.getAsJsonArray("mods") : new JsonArray();
        MixinConfigIndex mixinIndex = MixinConfigIndex.fromMods(mods);
        boolean bootFailed = isBootFailed(optional);
        JarClassIndex classIndex = in.classifyIndex();
        CrashClassifier.ClassifyContext classifyCtx =
                new CrashClassifier.ClassifyContext(mods, mixinIndex, bootFailed, classIndex);
        CrashRuleRegistry ruleRegistry = in.crashRules();
        if (!ruleRegistry.warnings().isEmpty()) {
            JsonArray warns = optional.has("crash_rule_warnings")
                    ? optional.getAsJsonArray("crash_rule_warnings") : new JsonArray();
            for (String w : ruleRegistry.warnings()) {
                warns.add(w);
            }
            optional.add("crash_rule_warnings", warns);
        }
        String logLatest = in.logLatest();
        String logStderr = in.logStderr();
        JsonArray fmlIssues = optional.has("fml_issues") && optional.get("fml_issues").isJsonArray()
                ? optional.getAsJsonArray("fml_issues") : new JsonArray();
        JsonArray allRuleHits = new JsonArray();
        JsonArray summaries = new JsonArray();
        for (JsonElement el : crashReports) {
            JsonObject c = el.getAsJsonObject();
            JsonObject row = new JsonObject();
            row.addProperty("file", strOr(c, "file", "?"));
            if (Json.str(c, "time", null) != null) {
                row.addProperty("time", Json.str(c, "time", null));
            }
            row.addProperty("summary", strOr(c, "summary", ""));
            String displayLabel = crashDisplayLabel(c);
            if (!displayLabel.isBlank()) {
                row.addProperty("display_label", displayLabel);
            }
            if (Json.str(c, "mod_file", null) != null) {
                row.addProperty("mod_file", Json.str(c, "mod_file", null));
            }
            if (Json.str(c, "exception", null) != null) {
                row.addProperty("exception", Json.str(c, "exception", null));
            }
            if (Json.str(c, "description", null) != null) {
                row.addProperty("description", Json.str(c, "description", null));
            }
            if (c.has("watchdog_tick_ms") && !c.get("watchdog_tick_ms").isJsonNull()) {
                row.addProperty("watchdog_tick_ms", c.get("watchdog_tick_ms").getAsInt());
            }
            if (Json.str(c, "primary_mod_id", null) != null) {
                row.addProperty("primary_mod_id", Json.str(c, "primary_mod_id", null));
            }
            if (c.has("ticking") && c.get("ticking").isJsonObject()) {
                row.add("ticking", c.getAsJsonObject("ticking").deepCopy());
            }
            if (c.has("stack_frames") && c.get("stack_frames").isJsonArray()) {
                row.add("stack_frames", c.getAsJsonArray("stack_frames").deepCopy());
            }
            boolean historical = false;
            if (serverStarted != null) {
                Instant ct = TimeParse.parseTime(Json.str(c, "time", null));
                historical = ct != null && ct.isBefore(serverStarted);
            }
            row.addProperty("historical", historical);
            if (CrashReviewProjection.reviewed(crashAcks, strOr(c, "file", ""))) {
                row.addProperty("acknowledged", true);
            }
            String preCrashText = "";
            JsonObject preCrash = null;
            long crashEpoch = crashEpochSec(c, in.crashFileEpochs());
            if (crashEpoch > 0 && serverDir != null) {
                preCrash = PreCrashContextBuilder.buildFromLines(
                        crashEpoch, 10, null, in.preCrashLogLines(), optional, events);
                row.add("pre_crash", preCrash);
                preCrashText = preCrashExcerpt(preCrash);
            }
            // The kind and the rule hits come from one run of the live rulebook, so the row's kind and its
            // rule_id always agree with what the operator's rulebook holds.
            dev.mcstatus.watchtower.core.rulebook.ServerScope scope =
                    dev.mcstatus.watchtower.core.rulebook.ServerScope.fromMeta(meta);
            CrashClassifier.Sensed sensed = CrashClassifier.sense(c, classifyCtx);
            CrashRuleEvaluator.EvalContext evalCtx = CrashRuleEvaluator.EvalContext.of(
                    c, row, mods, fmlIssues, logLatest, logStderr, preCrashText, sensed);
            CrashRuleEvaluator.EngineRun run = CrashRuleEvaluator.runEngine(ruleRegistry, evalCtx, scope);
            CrashClassifier.Classification classification = liveKind(ruleRegistry, run, c, sensed, classifyCtx);
            // The narrator words the crash from this first answer, as it always read the crash without the
            // pre-crash window.
            CrashClassifier.Classification narrateKind = classification;
            if (preCrash != null
                    && (!row.has("stall_mod_id") || row.get("stall_mod_id").isJsonNull())
                    && CrashClassifier.FK_WATCHDOG.equals(classification.failureKind())
                    && stallModFromPreCrash(preCrash) != null) {
                // A chunk-generating mod was busy in the window before the stall. Hand the window to the
                // rules: the pre-generation rule wins, and it sets the kind and the rule id.
                JsonObject withPre = c.deepCopy();
                withPre.add("pre_crash", preCrash);
                CrashClassifier.Sensed sensedPre = CrashClassifier.sense(withPre, classifyCtx);
                CrashRuleEvaluator.EvalContext preCtx = CrashRuleEvaluator.EvalContext.of(
                        withPre, row, mods, fmlIssues, logLatest, logStderr, preCrashText, sensedPre);
                CrashRuleEvaluator.EngineRun preRun = CrashRuleEvaluator.runEngine(ruleRegistry, preCtx, scope);
                run = preRun;
                classification = liveKind(ruleRegistry, preRun, withPre, sensedPre, classifyCtx);
            }
            CrashRuleEvaluator.EvalResult eval = CrashRuleEvaluator.evaluate(ruleRegistry, classification, run);
            classification = eval.merged() != null ? eval.merged() : classification;
            CrashClassifier.Classification packed = IntelligencePackWords.replaceCrashHints(
                    classification, IntelligencePackCatalog.activeRules());
            boolean packReplacedHints = packed != null;
            if (packReplacedHints) {
                classification = packed;
            }
            for (CrashRuleEvaluator.Hit hit : eval.hits()) {
                JsonObject hj = hit.toJson();
                // The build time, not the wall clock, so the same inputs give the same document.
                hj.addProperty("matched_at", in.now().toString());
                hj.addProperty("crash_file", strOr(c, "file", "?"));
                allRuleHits.add(hj);
            }
            writeRuleId(row, eval.hits(), classification.failureKind());
            // Label the row with where the matching rule came from. The kind was already set by the evaluator.
            Set<String> legacyRuleIds = new HashSet<>();
            for (CrashRuleEvaluator.Hit hit : eval.hits()) {
                if (!dev.mcstatus.watchtower.core.rulebook.RulebookSchema.isValidRuleId(hit.ruleId())) {
                    legacyRuleIds.add(hit.ruleId());
                }
            }
            new dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink().toCrashes(eval.findings(),
                    new dev.mcstatus.watchtower.core.rulebook.CrashRows(row, legacyRuleIds));

            row.addProperty("category", classification.category());
            if (classification.failureKind() != null) {
                row.addProperty("failure_kind", classification.failureKind());
            }
            if (classification.suspectModId() != null) {
                row.addProperty("suspect_mod_id", classification.suspectModId());
            }
            if (classification.primaryModId() != null) {
                row.addProperty("primary_mod_id", classification.primaryModId());
            }
            if (classification.stallModId() != null) {
                row.addProperty("stall_mod_id", classification.stallModId());
            }
            if (classification.details() != null) {
                for (String key : classification.details().keySet()) {
                    // These only tell the narrator what to say; they are no wire fields.
                    if (!row.has(key) && !Set.of("narrator_rule", "range", "requirement_lines").contains(key)) {
                        row.add(key, classification.details().get(key).deepCopy());
                    }
                }
            }
            // Reuse the kind only when the narrator would have read the crash with this same context.
            CrashNarrator.Narrative narrative = CrashNarrator.narrate(c, mods, classifyCtx,
                    classifyCtx != null && classifyCtx.mixinIndex() != null ? narrateKind : null);
            CrashNarrator.enrichSummary(row, narrative);
            if (packReplacedHints) {
                JsonArray packHints = classification.fixHints() != null
                        ? classification.fixHints().deepCopy() : new JsonArray();
                row.add("fix_hints", packHints);
            } else if (classification.fixHints() != null && classification.fixHints().size() > 0) {
                JsonArray mergedHints = classification.fixHints().deepCopy();
                if (row.has("fix_hints") && row.get("fix_hints").isJsonArray() && !eval.kindChanged()) {
                    Set<String> seen = new HashSet<>();
                    for (JsonElement h : mergedHints) {
                        if (h.isJsonPrimitive()) {
                            seen.add(h.getAsString());
                        }
                    }
                    for (JsonElement h : row.getAsJsonArray("fix_hints")) {
                        if (h.isJsonPrimitive() && seen.add(h.getAsString())) {
                            mergedHints.add(h.getAsString());
                        }
                    }
                }
                row.add("fix_hints", mergedHints);
            }
            summaries.add(row);
        }
        IncidentChainBuilder.link(summaries);
        refreshFollowupNarratives(summaries, mods, classifyCtx);
        optional.add("crash_summaries", summaries);
        if (!allRuleHits.isEmpty()) {
            optional.add("crash_rule_hits", allRuleHits);
        }
    }

    /** Package-visible for tests: re-narrate watchdog_followup rows after pairing. */
    static void refreshFollowupNarratives(JsonArray summaries, JsonArray mods,
                                          CrashClassifier.ClassifyContext ctx) {
        for (JsonElement el : summaries) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (!CrashClassifier.FK_WATCHDOG_FOLLOWUP.equals(Json.str(row, "failure_kind", null))) {
                continue;
            }
            CrashNarrator.Narrative followNarrative = CrashNarrator.narrate(row, mods, ctx);
            CrashNarrator.enrichSummary(row, followNarrative);
            applyPackCrashHints(row);
        }
    }

    /** Package-visible for tests: re-apply intelligence-pack crash hints from {@code failure_kind}. */
    static void applyPackCrashHints(JsonObject row) {
        String failureKind = LegacyKindMap.mappedKind(row);
        if (failureKind == null || failureKind.isBlank()) {
            return;
        }
        JsonArray rowHints = row.has("fix_hints") && row.get("fix_hints").isJsonArray()
                ? row.getAsJsonArray("fix_hints") : new JsonArray();
        CrashClassifier.Classification current = new CrashClassifier.Classification(
                Json.str(row, "category", null),
                failureKind,
                Json.str(row, "suspect_mod_id", null),
                Json.str(row, "primary_mod_id", null),
                Json.str(row, "stall_mod_id", null),
                rowHints,
                null);
        CrashClassifier.Classification packed = IntelligencePackWords.replaceCrashHints(
                current, IntelligencePackCatalog.activeRules());
        if (packed != null) {
            row.add("fix_hints", packed.fixHints().deepCopy());
        }
    }

    private static String preCrashExcerpt(JsonObject preCrash) {
        if (preCrash == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (preCrash.has("lines") && preCrash.get("lines").isJsonArray()) {
            for (JsonElement el : preCrash.getAsJsonArray("lines")) {
                sb.append(el.isJsonPrimitive() ? el.getAsString() : el.toString()).append('\n');
            }
        }
        if (preCrash.has("excerpt") && !preCrash.get("excerpt").isJsonNull()) {
            try {
                sb.append(preCrash.get("excerpt").getAsString());
            } catch (Exception ignored) {
                // ignore
            }
        }
        return sb.toString();
    }

    static String readLogTail(Path path, int maxBytes) {
        if (path == null || !Files.isRegularFile(path)) {
            return "";
        }
        try {
            byte[] all = Files.readAllBytes(path);
            if (all.length <= maxBytes) {
                return new String(all, StandardCharsets.UTF_8);
            }
            return new String(all, all.length - maxBytes, maxBytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    static String readStderrTail(String serverDir, JsonObject meta, int maxBytes) {
        if (serverDir == null) {
            return "";
        }
        String paths = Json.str(meta, "forensics_stderr_paths", null);
        if (paths == null || paths.isBlank()) {
            paths = "logs/stderr.log,logs/stderr_stream.log";
        }
        StringBuilder sb = new StringBuilder();
        for (String rel : paths.split(",")) {
            String t = rel.trim();
            if (t.isEmpty()) {
                continue;
            }
            sb.append(readLogTail(Path.of(serverDir, t), maxBytes)).append('\n');
        }
        return sb.toString();
    }

    /**
     * The first crash report that counts as out-of-memory decides heap or native. Null when none does.
     * One gate: {@link CrashClassifier#isOom}.
     */
    static String oomKindFromCrashes(JsonArray crashReports) {
        if (crashReports == null) {
            return null;
        }
        for (JsonElement el : crashReports) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject c = el.getAsJsonObject();
            String blob = (strOr(c, "exception", "") + " " + strOr(c, "summary", "")
                    + " " + strOr(c, "description", "")).toLowerCase(Locale.ROOT);
            if (CrashClassifier.isOom(blob)) {
                return CrashClassifier.resolveOomKind(blob, blob);
            }
        }
        return null;
    }

    static void mergeFmlIssues(JsonObject optional, JsonArray crashReports) {
        JsonArray merged = new JsonArray();
        Set<String> seen = new HashSet<>();
        JsonArray patternHits = new JsonArray();
        Set<String> hitKeys = new HashSet<>();
        if (optional.has("fml_issues") && optional.get("fml_issues").isJsonArray()) {
            for (JsonElement el : optional.getAsJsonArray("fml_issues")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                String key = fmlIssueKey(row);
                if (seen.add(key)) {
                    merged.add(row.deepCopy());
                }
            }
        }
        if (optional.has("fml_log_text") && !optional.get("fml_log_text").isJsonNull()) {
            String text = optional.get("fml_log_text").getAsString();
            appendParsedFml(merged, seen, text);
            appendKnownPatternHits(patternHits, hitKeys, text);
        }
        if (crashReports != null) {
            for (JsonElement el : crashReports) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject c = el.getAsJsonObject();
                StringBuilder blob = new StringBuilder();
                appendField(blob, Json.str(c, "quote", null));
                appendField(blob, Json.str(c, "exception", null));
                appendField(blob, Json.str(c, "failure_message", null));
                appendField(blob, Json.str(c, "description", null));
                appendField(blob, Json.str(c, "summary", null));
                String blobText = blob.toString();
                appendParsedFml(merged, seen, blobText);
                appendKnownPatternHits(patternHits, hitKeys, blobText);
            }
        }
        if (!merged.isEmpty()) {
            optional.add("fml_issues", merged);
        }
        if (!patternHits.isEmpty()) {
            optional.add("known_pattern_hits", patternHits);
        }
    }

    private static void appendParsedFml(JsonArray merged, Set<String> seen, String text) {
        JsonArray parsed = FmlIssueParser.parse(text);
        for (JsonElement el : parsed) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String key = fmlIssueKey(row);
            if (seen.add(key)) {
                merged.add(row.deepCopy());
            }
        }
    }

    private static void appendKnownPatternHits(JsonArray hits, Set<String> seen, String text) {
        JsonArray parsed = FmlIssueParser.parseKnownPatternHits(text);
        for (JsonElement el : parsed) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            String key = strOr(row, "id", "") + "|" + strOr(row, "message_key", "");
            if (seen.add(key)) {
                hits.add(row.deepCopy());
            }
        }
    }

    private static String fmlIssueKey(JsonObject row) {
        return strOr(row, "mod_id", "") + "|" + strOr(row, "kind", "") + "|" + strOr(row, "message", "");
    }

    private static void appendField(StringBuilder sb, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append(value);
    }

    private static String stallModFromPreCrash(JsonObject preCrash) {
        if (preCrash == null || !preCrash.has("chunk_gen") || !preCrash.get("chunk_gen").isJsonObject()) {
            return null;
        }
        JsonObject cg = preCrash.getAsJsonObject("chunk_gen");
        if (!cg.has("active") || !cg.get("active").getAsBoolean()) {
            return null;
        }
        String source = Json.str(cg, "source", null);
        if (source == null) {
            return null;
        }
        String s = source.toLowerCase(Locale.ROOT);
        if (s.contains("squaremap")) {
            return "squaremap";
        }
        if (s.contains("bluemap")) {
            return "bluemap";
        }
        if (s.contains("chunky")) {
            return "chunky";
        }
        return null;
    }

    /** The crash time from the report row; when it has none, the report file's time that the gather step looked up. */
    private static long crashEpochSec(JsonObject c, Map<String, Long> fileEpochs) {
        Instant ct = TimeParse.parseTime(Json.str(c, "time", null));
        if (ct != null) {
            return ct.getEpochSecond();
        }
        String file = Json.str(c, "file", null);
        if (file == null || file.isBlank()) {
            return 0;
        }
        Long fromFile = fileEpochs.get(file);
        return fromFile != null ? fromFile : 0;
    }

    /** The file-time fallback in {@link #crashEpochSec}, read from disk. Used by the gather step only. */
    static long crashFileEpochSec(JsonObject c, String serverDir) {
        String file = Json.str(c, "file", null);
        if (file == null || file.isBlank() || serverDir == null) {
            return 0;
        }
        try {
            return Files.getLastModifiedTime(Path.of(serverDir, "crash-reports", file)).toInstant().getEpochSecond();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Gives every crash row its title, fix headline, fix steps and confidence label, from the row's final hints and mod fix. */
    static void factCrashWords(JsonObject optional) {
        if (optional == null || !optional.has("crash_summaries") || !optional.get("crash_summaries").isJsonArray()) {
            return;
        }
        for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
            if (el.isJsonObject()) {
                CrashFixWords.fill(el.getAsJsonObject());
            }
        }
    }

    /** Puts the fix plan (chip, filters, mod-aware headline and steps) on each crash summary, after the mod list is final. */
    static void factCrashPlans(JsonObject optional, java.util.Map<String, String> families) {
        factCrashPlans(optional, families, null);
    }

    /** Same; a report meta (null for none) names the setup whose memory steps end a memory crash plan. */
    static void factCrashPlans(JsonObject optional, java.util.Map<String, String> families, JsonObject meta) {
        if (optional == null || !optional.has("crash_summaries") || !optional.get("crash_summaries").isJsonArray()) {
            return;
        }
        JsonArray mods = optional.has("mods") && optional.get("mods").isJsonArray() ? optional.getAsJsonArray("mods") : null;
        // The memory steps for the setup the report meta names; a memory crash plan ends with them.
        // A report that names no setup leaves the plans as they were; the crash route words them for the current choice.
        List<String> hostSteps = meta == null || Json.str(meta, "host_id", "").isBlank() ? null : dev.mcstatus.watchtower.core.panel.HostMemorySteps.forHost(
                dev.mcstatus.watchtower.core.panel.HostMemorySteps.resolvedOf(
                        Json.str(meta, "host_id", ""), Json.str(meta, "host_kind", ""), Json.str(meta, "host_name", "")));
        for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
            if (el.isJsonObject()) {
                CrashFixPlan.fill(el.getAsJsonObject(), mods, families, hostSteps);
            }
        }
    }

    private static void enrichModrinthCrashSuspects(JsonObject optional, JsonObject meta, GatheredInputs in) {
        if (optional == null || meta == null) {
            return;
        }
        ModrinthLookupService.applyCrashSuspects(optional, in.modrinthInfo());
    }

    static void enrichCrashModLinks(JsonObject optional, JsonArray modRecs) {
        if (!optional.has("crash_summaries")) {
            return;
        }
        JsonArray summaries = optional.getAsJsonArray("crash_summaries");
        JsonArray mods = optional.has("mods") && optional.get("mods").isJsonArray()
                ? optional.getAsJsonArray("mods") : new JsonArray();
        for (JsonElement el : summaries) {
            JsonObject row = el.getAsJsonObject();
            String suspect = Json.str(row, "suspect_mod_id", null);
            if (suspect == null) {
                suspect = Json.str(row, "primary_mod_id", null);
            }
            if (suspect == null) {
                suspect = Json.str(row, "stall_mod_id", null);
            }
            // With no mod on the row the crash proves none. The name of a jar in the report is not a second guess.
            if (suspect == null && Json.str(row, "mod_file", null) != null) {
                continue;
            }
            JsonObject rec = findModRec(modRecs, suspect, row);
            if (rec == null) {
                continue;
            }
            row.addProperty("linked_mod_id", Json.str(rec, "mod_id", null));
            JsonObject fix = new JsonObject();
            copyIfPresent(rec, fix, "action");
            copyIfPresent(rec, fix, "action_detail");
            copyIfPresent(rec, fix, "fix");
            copyIfPresent(rec, fix, "install_hint");
            copyIfPresent(rec, fix, "why");
            String linkedId = Json.str(rec, "mod_id", null);
            attachModrinthToFix(fix, linkedId, mods);
            if (shouldPairCreateFlywheel(fix, mods, linkedId, row)) {
                ensurePairRelated(fix, mods, linkedId);
            }
            row.add("mod_fix", fix);
        }
    }

    /**
     * Pair Create↔Flywheel only with evidence: advisor already said pair_update, flywheel on
     * the crash, ecosystem mismatch, or both marked Modrinth-outdated.
     */
    private static boolean shouldPairCreateFlywheel(
            JsonObject fix, JsonArray mods, String linkedId, JsonObject crashRow) {
        if (!"create".equalsIgnoreCase(linkedId) && !"flywheel".equalsIgnoreCase(linkedId)) {
            return false;
        }
        if ("pair_update".equals(Json.str(fix, "action", null))) {
            return findModById(mods, "create".equalsIgnoreCase(linkedId) ? "flywheel" : "create") != null;
        }
        String partner = "create".equalsIgnoreCase(linkedId) ? "flywheel" : "create";
        if (findModById(mods, partner) == null) {
            return false;
        }
        String kind = Json.str(crashRow, "failure_kind", null);
        if ("mod_load_ecosystem".equals(kind)) {
            return true;
        }
        String blob = ((crashRow.has("fix_hints") ? crashRow.get("fix_hints").toString() : "")
                + " "
                + (Json.str(crashRow, "plain_english", null) != null ? Json.str(crashRow, "plain_english", null) : "")
                + " "
                + (crashRow.has("stack_frames") ? crashRow.get("stack_frames").toString() : ""))
                .toLowerCase(Locale.ROOT);
        if (blob.contains("flywheel")) {
            return true;
        }
        JsonObject create = findModById(mods, "create");
        JsonObject fly = findModById(mods, "flywheel");
        return isModrinthOutdated(create) && isModrinthOutdated(fly);
    }

    private static boolean isModrinthOutdated(JsonObject modRow) {
        return modRow != null
                && modRow.has("modrinth_outdated")
                && !modRow.get("modrinth_outdated").isJsonNull()
                && modRow.get("modrinth_outdated").getAsBoolean();
    }

    private static void attachModrinthToFix(JsonObject fix, String modId, JsonArray mods) {
        JsonObject modRow = findModById(mods, modId);
        if (modRow == null) {
            return;
        }
        attachModrinthFields(fix, modRow);
    }

    private static void attachModrinthFields(JsonObject target, JsonObject modRow) {
        copyIfPresent(modRow, target, "modrinth_url");
        copyIfPresent(modRow, target, "modrinth_slug");
        copyIfPresent(modRow, target, "modrinth_version_url");
        copyIfPresent(modRow, target, "modrinth_compatible_url");
        copyIfPresent(modRow, target, "modrinth_compatible_version_number");
        copyIfPresent(modRow, target, "modrinth_compatible_changelog");
        copyIfPresent(modRow, target, "modrinth_cta_url");
        if (modRow.has("modrinth_outdated") && !modRow.get("modrinth_outdated").isJsonNull()) {
            target.addProperty("modrinth_outdated", modRow.get("modrinth_outdated").getAsBoolean());
        }
        copyIfPresent(modRow, target, "modrinth_update_label");
    }

    private static void ensurePairRelated(JsonObject fix, JsonArray mods, String linkedId) {
        String partner = "create".equalsIgnoreCase(linkedId) ? "flywheel"
                : "flywheel".equalsIgnoreCase(linkedId) ? "create" : null;
        if (partner == null || findModById(mods, partner) == null) {
            return;
        }
        if (!"pair_update".equals(Json.str(fix, "action", null))) {
            fix.addProperty("action", "pair_update");
            if (!fix.has("action_detail")) {
                fix.addProperty("action_detail",
                        RulebookText.say("text.brief.facts.pair_update_detail", RulebookText.values()));
            }
        }
        JsonArray related = fix.has("related_mods") && fix.get("related_mods").isJsonArray()
                ? fix.getAsJsonArray("related_mods") : new JsonArray();
        boolean found = false;
        for (JsonElement el : related) {
            String rid = el.isJsonPrimitive() ? el.getAsString()
                    : (el.isJsonObject() ? Json.str(el.getAsJsonObject(), "id", null) : null);
            if (partner.equalsIgnoreCase(rid)) {
                found = true;
                break;
            }
        }
        if (!found) {
            JsonObject rel = new JsonObject();
            rel.addProperty("id", partner);
            JsonObject modRow = findModById(mods, partner);
            if (modRow != null) {
                attachModrinthFields(rel, modRow);
            }
            related.add(rel);
            fix.add("related_mods", related);
        }
    }

    private static JsonObject findModById(JsonArray mods, String id) {
        if (mods == null || id == null) {
            return null;
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject mod = el.getAsJsonObject();
            if (id.equalsIgnoreCase(Json.str(mod, "id", null))) {
                return mod;
            }
        }
        return null;
    }

    private static JsonObject findModRec(JsonArray modRecs, String suspect, JsonObject crash) {
        if (suspect != null) {
            for (JsonElement el : modRecs) {
                JsonObject rec = el.getAsJsonObject();
                if (suspect.equalsIgnoreCase(Json.str(rec, "mod_id", null)) && !isQuietRow(rec)) {
                    return rec;
                }
            }
            // LL4 #3: a crash with a suspect gets only that mod's own row.
            return null;
        }
        String category = Json.str(crash, "category", null);
        if (!"mod".equals(category) && !"loader".equals(category)) {
            return null;
        }
        for (JsonElement el : modRecs) {
            JsonObject rec = el.getAsJsonObject();
            String cat = Json.str(rec, "category", null);
            if (("mod_load_failed".equals(cat) || "recipe_compat".equals(cat) || "registry_missing".equals(cat))
                    && !isQuietRow(rec) && sameBlock(rec, crash)) {
                return rec;
            }
        }
        return null;
    }

    /** The quiet access transformer row (LL4 #2) says the server keeps loading, so it never answers a crash. */
    private static boolean isQuietRow(JsonObject rec) {
        return "mod_version_mismatch".equals(Json.str(rec, "category", null)) && !rec.has("action");
    }

    /** The recommendation names a mod this crash block itself mentions as a whole word in its frames or exception. */
    private static boolean sameBlock(JsonObject rec, JsonObject crash) {
        String id = Json.str(rec, "mod_id", null);
        if (id == null || id.isBlank()) {
            return false;
        }
        java.util.regex.Pattern word = java.util.regex.Pattern.compile(
                "(?<![a-z0-9_])" + java.util.regex.Pattern.quote(id.toLowerCase(Locale.ROOT)) + "(?![a-z0-9_])");
        // Read the real strings: JsonElement.toString() would turn a newline into the two characters \n.
        java.util.List<String> texts = new java.util.ArrayList<>();
        com.google.gson.JsonElement frames = crash.get("stack_frames");
        if (frames != null && frames.isJsonArray()) {
            for (com.google.gson.JsonElement frame : frames.getAsJsonArray()) {
                if (frame.isJsonPrimitive()) {
                    texts.add(frame.getAsString());
                }
            }
        }
        String exception = Json.str(crash, "exception", null);
        if (exception != null) {
            texts.add(exception);
        }
        for (String text : texts) {
            if (word.matcher(text.toLowerCase(Locale.ROOT)).find()) {
                return true;
            }
        }
        return false;
    }

    private static void copyIfPresent(JsonObject from, JsonObject to, String key) {
        if (from.has(key) && !from.get(key).isJsonNull()) {
            to.add(key, from.get(key));
        }
    }

    /** Raises the update-conflict row when its rule answers; Java picks the sentence from the conflict list. */
    private static void addModUpdateConflictIssue(IssueContext ctx, JsonArray modRecs, JsonObject optional,
                                                  JsonArray crashReports, GatheredInputs in, JsonObject meta, LimitResolver limits) {
        List<JsonObject> conflicts = new ArrayList<>();
        int confirmed = 0;
        for (JsonElement el : modRecs) {
            JsonObject rec = el.getAsJsonObject();
            String cat = Json.str(rec, "category", null);
            if ("recipe_compat".equals(cat) || "mod_load_failed".equals(cat) || "registry_missing".equals(cat)
                    || rec.has("action")) {
                // A script error is KubeJS doing its work, and the game is no mod: neither asks for another build.
                String id = Json.str(rec, "mod_id", "");
                if (id.equals("kubejs") || ModErrorCategory.isVanillaNamespace(id)) {
                    continue;
                }
                conflicts.add(rec);
                // A line that proves nothing confirms nothing.
                if ("mod_load_failed".equals(cat) && provenLoadFailure(optional, id) || namedByCrash(optional, crashReports, id)) {
                    confirmed++;
                }
            }
        }
        // The rule decides whether the conflict row is raised (R15b task 10). Java still picks the sentence: the
        // one conflict's own advice, or the count for several.
        Map<String, AdviceDecision> decided = ReportIssueRules.decideAll(in == null ? null : in.rulebook(),
                conflictReportBag(conflicts.size(), confirmed, meta), ReportModFrozen.CONFLICT_IDS, ReportModFrozen::answer,
                limits);
        String severity = rowSeverity(decided, ReportModFrozen.UPDATE_CONFLICT);
        if (!severity.isEmpty()) {
            String message;
            if (conflicts.size() == 1) {
                JsonObject rec = conflicts.get(0);
                message = rec.has("action_detail")
                        ? Json.str(rec, "action_detail", null)
                        : strOr(rec, "fix", RulebookText.say("text.brief.facts.conflict_default", RulebookText.values()));
            } else if (conflicts.size() > 1) {
                message = RulebookText.say("text.brief.facts.conflict_many", RulebookText.values("count", conflicts.size()));
            } else {
                // Only an admin's rule fires with no conflict: it gets the default sentence.
                message = RulebookText.say("text.brief.facts.conflict_default", RulebookText.values());
            }
            ctx.addIssue("issue.mod.update-conflict", message, severity, null, false);
        }
        addLocalRows(ctx, decided, ReportModFrozen.CONFLICT_IDS);
    }

    /** True unless the log rows of the mod hold load failures that are all unproven. */
    private static boolean provenLoadFailure(JsonObject optional, String modId) {
        for (JsonObject row : ModLogCause.oneRowPerMod(orEmpty(array(optional, "mod_log_errors")))) {
            if (modId.equals(Json.str(row, "mod_id", ""))) {
                return !ModLogCause.unproven(row, "mod_load_failed");
            }
        }
        return true;
    }

    private static JsonArray orEmpty(JsonArray a) {
        return a == null ? new JsonArray() : a;
    }

    /** A crash row of this report names the mod as the one that failed. */
    private static boolean namedByCrash(JsonObject optional, JsonArray crashReports, String modId) {
        for (JsonElement el : orEmpty(array(optional, "crash_summaries"))) {
            if (el.isJsonObject() && modId.equalsIgnoreCase(Json.str(el.getAsJsonObject(), "primary_mod_id", null))) {
                return true;
            }
        }
        // Two or more failed mods name no primary mod, but the loader says that each of them failed.
        for (JsonElement el : orEmpty(crashReports)) {
            for (JsonElement id : orEmpty(el.isJsonObject() ? array(el.getAsJsonObject(), "failed_mods") : null)) {
                if (id.isJsonPrimitive() && modId.equalsIgnoreCase(id.getAsString())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String crashDisplayLabel(JsonObject c) {
        return CrashDetails.formatLabel(Json.str(c, "exception", null), Json.str(c, "mod_file", null), Json.str(c, "summary", null));
    }

    private static void applyCaParityScanners(
            JsonObject optional, IssueContext ctx, JsonArray crashReports, LimitResolver limits, GatheredInputs in,
            JsonObject meta, ReportHostFrozen.Limits hostLimits) {
        if (optional == null) {
            return;
        }
        JsonArray mods = optional.has("mods") && optional.get("mods").isJsonArray()
                ? optional.getAsJsonArray("mods") : new JsonArray();
        JsonArray connectorWarnings = ConnectorHygieneScanner.scan(mods, limits);
        if (!connectorWarnings.isEmpty()) {
            optional.add("connector_warnings", connectorWarnings);
        }
        JsonArray securityFlags = SecurityModScanner.scan(mods, limits);
        if (!securityFlags.isEmpty()) {
            optional.add("security_flags", securityFlags);
        }
        // The rule decides whether the backdoor row is raised (R15b task 10). As before, one row for all flagged
        // mods, with the first flag's sentence (first wins, ruling D27).
        Map<String, AdviceDecision> security = ReportIssueRules.decideAll(in.rulebook(),
                securityReportBag(securityFlags, meta), ReportModFrozen.SECURITY_IDS, ReportModFrozen::answer, limits);
        String backdoorSeverity = rowSeverity(security, ReportModFrozen.BACKDOOR);
        if (!backdoorSeverity.isEmpty()) {
            JsonObject flag = null;
            for (JsonElement el : securityFlags) {
                if (el.isJsonObject()) {
                    flag = el.getAsJsonObject();
                    break;
                }
            }
            ctx.addIssue("issue.security.backdoor-mod",
                    strOr(flag, "message", RulebookText.say("text.brief.facts.security_default", RulebookText.values())),
                    backdoorSeverity, null, false);
        }
        addLocalRows(ctx, security, ReportModFrozen.SECURITY_IDS);
        // CA-16: OOM_HEAP / OOM_NATIVE + memory_diagnostics (kind stays host_resource on crash rows)
        String oomKind = oomKindFromCrashes(crashReports);
        if (optional.has("crash_summaries") && optional.get("crash_summaries").isJsonArray()) {
            for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                if (row.has("oom_kind") && !row.get("oom_kind").isJsonNull()) {
                    oomKind = row.get("oom_kind").getAsString();
                }
                if (row.has("java_mismatch") && row.get("java_mismatch").isJsonObject()) {
                    optional.add("java_mismatch", row.get("java_mismatch").deepCopy());
                }
            }
        }
        if (oomKind != null) {
            JsonObject mem = new JsonObject();
            mem.addProperty("oom_kind", oomKind);
            mem.addProperty("source", "crash_classifier");
            enrichMemoryDiagnosticsFromCrashes(mem, crashReports, optional);
            optional.add("memory_diagnostics", mem);
        }
        // The rules decide the out-of-memory rows from the kind the crash summaries give (R15b task 7).
        Map<String, AdviceDecision> oom = ReportIssueRules.decideAll(in.rulebook(), oomReportBag(oomKind, meta),
                ReportHostFrozen.OOM_IDS, (id, bag) -> ReportHostFrozen.answer(id, bag, hostLimits), limits);
        String nativeSeverity = rowSeverity(oom, ReportHostFrozen.OOM_NATIVE);
        if (!nativeSeverity.isEmpty()) {
            ctx.addIssue("issue.memory.oom-native",
                    RulebookText.say("text.crash.issue_oom_native", RulebookText.values()),
                    nativeSeverity, null, false);
        }
        String heapSeverity = rowSeverity(oom, ReportHostFrozen.OOM_HEAP);
        if (!heapSeverity.isEmpty()) {
            ctx.addIssue("issue.memory.oom-heap",
                    RulebookText.say("text.crash.issue_oom_heap", RulebookText.values()),
                    heapSeverity, null, false);
        }
        String metaspaceSeverity = rowSeverity(oom, ReportHostFrozen.OOM_METASPACE);
        if (!metaspaceSeverity.isEmpty()) {
            ctx.addIssue("issue.memory.oom-metaspace",
                    RulebookText.say("text.crash.issue_oom_metaspace", RulebookText.values()),
                    metaspaceSeverity, null, false);
        }
        addLocalRows(ctx, oom, ReportHostFrozen.OOM_IDS);
    }

    private static void applyJvmHealth(
            JsonObject optional, IssueContext ctx, JsonObject system, JsonObject mc, JsonObject meta,
            LimitResolver limits, GatheredInputs in, ReportHostFrozen.Limits hostLimits) {
        if (optional == null) {
            return;
        }
        JsonObject sample = optional.has("jvm_health_sample") && optional.get("jvm_health_sample").isJsonObject()
                ? optional.getAsJsonObject("jvm_health_sample")
                : in.jvmSample();
        if (sample == null) {
            return;
        }
        JsonObject advisorIn = new JsonObject();
        JsonObject tpsData = obj(mc, "tps");
        JsonObject ow = tpsData != null ? obj(tpsData, "overworld") : null;
        Double msptNow = ow != null ? Json.numOrNull(ow, "mspt") : null;
        if (msptNow != null) {
            advisorIn.addProperty("mspt", msptNow);
        }
        if (integer(mc, "cant_keep_up_session_count", 0) > 0
                || integer(mc, "cant_keep_up_count", 0) > 0) {
            advisorIn.addProperty("tick_lag", true);
        }
        String mcVer = Json.str(mc, "version", null);
        if (mcVer == null) {
            mcVer = Json.str(meta, "minecraft_version", null);
        }
        if (mcVer != null) {
            advisorIn.addProperty("mc_version", mcVer);
        }
        String loader = Json.str(meta, "loader", null);
        if (loader == null) {
            loader = Json.str(mc, "loader", null);
        }
        if (loader != null) {
            advisorIn.addProperty("loader", loader);
        }
        if (system.has("cpu_count") && !system.get("cpu_count").isJsonNull()) {
            advisorIn.add("cpu_count", system.get("cpu_count"));
        }
        // Prefer L1 sustained averages when report optional carries them.
        if (optional.has("jvm_health_l1") && optional.get("jvm_health_l1").isJsonObject()) {
            JsonObject l1 = optional.getAsJsonObject("jvm_health_l1");
            // After-GC average only; with none, the heap stays missing (spec 9.2, Q2).
            if (l1.has("heap_after_gc_pct_avg")) {
                advisorIn.add("heap_pressure_pct", l1.get("heap_after_gc_pct_avg"));
                advisorIn.addProperty("sustained_heap_pressure", true);
            }
            if (l1.has("gc_pause_pct_avg")) {
                advisorIn.add("gc_pause_pct_of_wall", l1.get("gc_pause_pct_avg"));
                advisorIn.addProperty("sustained_gc_pause", true);
                advisorIn.addProperty("pause_source", "l1");
            }
        } else if (sample.has("jvm_gc") && sample.getAsJsonObject("jvm_gc").has("pause_source")) {
            advisorIn.add("pause_source", sample.getAsJsonObject("jvm_gc").get("pause_source"));
        }
        JsonObject health = GcAdvisor.buildJvmHealth(sample, advisorIn, limits);
        optional.add("jvm_health", health);
        optional.remove("jvm_health_sample");
        // Keep jvm_health_l1 for debugging / Insights handoff visibility in facts JSON.
        // The rule decides the GC pressure row from the health check's own flag (R15b task 7).
        Map<String, AdviceDecision> gc = ReportIssueRules.decideAll(in.rulebook(), gcReportBag(health, meta),
                ReportHostFrozen.GC_IDS, (id, bag) -> ReportHostFrozen.answer(id, bag, hostLimits), limits);
        String gcSeverity = rowSeverity(gc, ReportHostFrozen.GC_PRESSURE);
        if (!gcSeverity.isEmpty()) {
            String verdict = Json.str(health, "verdict", null);
            String advice = Json.str(health, "advice", null);
            String msg = "heap_bound".equals(verdict)
                    ? RulebookText.say("text.brief.facts.gc_heap_pressure", RulebookText.values())
                    : RulebookText.say("text.brief.facts.gc_pause_share", RulebookText.values());
            if (advice != null && !advice.isBlank()) {
                msg = advice;
            }
            ctx.addIssue("issue.gc.pressure", msg, gcSeverity, null, false);
        }
        addLocalRows(ctx, gc, ReportHostFrozen.GC_IDS);
    }

    private static void applyConfigLaunchAudit(JsonObject optional, JsonObject meta, GatheredInputs in,
                                               LimitResolver limits) {
        if (optional == null) {
            return;
        }
        if (!Json.bool(meta, "config_audit_enabled", true)) {
            optional.remove("config_launch_audit");
            return;
        }
        try {
            ServerPropertiesReader.Result props = in.serverProps();
            if (props == null) {
                return;
            }
            JsonObject jvmHealth = optional.has("jvm_health") && optional.get("jvm_health").isJsonObject()
                    ? optional.getAsJsonObject("jvm_health")
                    : null;
            optional.add("config_launch_audit", ConfigLaunchAdvisor.build(props, jvmHealth, in.now(), limits));
        } catch (Exception e) {
            // Non-fatal for the report, but say so: the card is missing and the reader should know why.
            LOG.log(java.util.logging.Level.WARNING, "config launch audit failed", e);
            CollectionWarnings.add(meta, RulebookText.say("text.brief.facts.config_audit_failed", RulebookText.values()));
        }
    }

    /** The forensics settings the report runs with, read from the staging meta. */
    static ReportConfig forensicsConfig(JsonObject meta) {
        String serverDir = Json.str(meta, "server_dir", null);
        ReportConfig.Builder b = ReportConfig.builder()
                .serverDir(serverDir != null ? serverDir : "")
                .modForensicsScan(Json.bool(meta, "mod_forensics_scan", true))
                .forensicsCorruptJarWalk(Json.bool(meta, "forensics_corrupt_jar_walk", false))
                .forensicsIndexOnReport(Json.bool(meta, "forensics_index_on_report", false));
        if (meta != null && meta.has("forensics_stderr_paths")
                && !meta.get("forensics_stderr_paths").isJsonNull()) {
            b.forensicsStderrPaths(meta.get("forensics_stderr_paths").getAsString());
        }
        return b.build();
    }

    private static void applyModForensics(
            JsonObject optional, IssueContext ctx, JsonObject meta, JsonArray crashReports, GatheredInputs in) {
        ReportConfig cfg = forensicsConfig(meta);
        StringBuilder logBlob = new StringBuilder();
        if (crashReports != null) {
            for (JsonElement el : crashReports) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject c = el.getAsJsonObject();
                appendField(logBlob, Json.str(c, "exception", null));
                appendField(logBlob, Json.str(c, "description", null));
                appendField(logBlob, Json.str(c, "summary", null));
            }
        }
        boolean activeRuntime = false;
        if (optional.has("crash_summaries") && optional.get("crash_summaries").isJsonArray()) {
            for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject row = el.getAsJsonObject();
                if (Json.bool(row, "historical", false) || Json.bool(row, "acknowledged", false)) {
                    continue;
                }
                String kind = Json.str(row, "failure_kind", null);
                if (kind != null && (kind.startsWith("watchdog") || "mod_runtime".equals(kind))) {
                    activeRuntime = true;
                    break;
                }
            }
        }
        List<JsonObject> extra = ModForensicsCollector.apply(
                optional, cfg, in.forensics(), logBlob.toString(), activeRuntime, in.rulebook(), in.limits(),
                ServerScope.fromMeta(meta));
        for (JsonObject issue : extra) {
            ctx.addIssue(Json.str(issue, "id", null), Json.str(issue, "message", null),
                    strOr(issue, "severity", "warning"), null, false);
        }
    }

    private static void enrichMemoryDiagnosticsFromCrashes(
            JsonObject mem, JsonArray crashReports, JsonObject optional) {
        StringBuilder blob = new StringBuilder();
        if (crashReports != null) {
            for (JsonElement el : crashReports) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject c = el.getAsJsonObject();
                appendField(blob, Json.str(c, "exception", null));
                appendField(blob, Json.str(c, "description", null));
                appendField(blob, Json.str(c, "summary", null));
                appendField(blob, Json.str(c, "quote", null));
            }
        }
        if (optional != null && optional.has("crash_summaries") && optional.get("crash_summaries").isJsonArray()) {
            for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject c = el.getAsJsonObject();
                appendField(blob, Json.str(c, "exception", null));
                appendField(blob, Json.str(c, "description", null));
                appendField(blob, Json.str(c, "summary", null));
            }
        }
        String text = blob.toString();
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("page file is disabled") || lower.contains("pagefile is disabled")) {
            mem.addProperty("page_file_disabled", true);
        }
        java.util.regex.Matcher phys = java.util.regex.Pattern.compile(
                "Physical Memory:\\s*(\\d+)M\\s+total", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(text);
        if (phys.find()) {
            mem.addProperty("physical_mb", Integer.parseInt(phys.group(1)));
        }
        java.util.regex.Matcher args = java.util.regex.Pattern.compile(
                "JVM args:\\s*(.+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(text);
        if (args.find()) {
            mem.addProperty("jvm_args", args.group(1).strip());
        }
    }

    private static boolean isBootFailed(JsonObject optional) {
        if (optional == null || !optional.has("startup_profile") || !optional.get("startup_profile").isJsonObject()) {
            // No profile: treat as unknown (not boot-failed) unless callers set bootFailed explicitly
            return false;
        }
        JsonObject profile = optional.getAsJsonObject("startup_profile");
        String status = Json.str(profile, "status", null);
        if ("ok".equals(status) || "warnings".equals(status) || "unknown".equals(status)) {
            return false;
        }
        if ("failed".equals(status)) {
            return true;
        }
        if (profile.has("done_at") && !profile.get("done_at").isJsonNull()
                && !Json.str(profile, "done_at", null).isBlank()) {
            return false;
        }
        if (profile.has("reached_done") && profile.get("reached_done").isJsonPrimitive()
                && profile.get("reached_done").getAsBoolean()) {
            return false;
        }
        return true;
    }

    /** Time of the first summary (array order) whose file is not in the review map, or null. */
    static String firstUnreviewedCrashTime(JsonObject optional) {
        if (optional == null) {
            return null;
        }
        JsonArray summaries = array(optional, "crash_summaries");
        if (summaries == null) {
            return null;
        }
        JsonObject acks = optional.has("acknowledged_crashes")
                && optional.get("acknowledged_crashes").isJsonObject()
                ? optional.getAsJsonObject("acknowledged_crashes") : new JsonObject();
        for (JsonElement el : summaries) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject c = el.getAsJsonObject();
            if (!CrashReviewProjection.reviewed(acks, strOr(c, "file", "")) && Json.str(c, "time", null) != null) {
                return Json.str(c, "time", null);
            }
        }
        return null;
    }

    /** The issues that count toward the grade: every row except the ones flagged historical. */
    static JsonArray withoutHistorical(JsonArray issues) {
        JsonArray live = new JsonArray();
        if (issues != null) {
            for (JsonElement el : issues) {
                if (!el.isJsonObject() || !Json.bool(el.getAsJsonObject(), "historical", false)) {
                    live.add(el);
                }
            }
        }
        return live;
    }

    static int countUnreviewedCrashSummaries(JsonObject optional) {
        if (optional == null) {
            return 0;
        }
        JsonArray summaries = array(optional, "crash_summaries");
        if (summaries == null) {
            return 0;
        }
        List<String> files = new ArrayList<>();
        for (JsonElement el : summaries) {
            if (!el.isJsonObject()) {
                continue;
            }
            files.add(strOr(el.getAsJsonObject(), "file", ""));
        }
        JsonObject acks = optional.has("acknowledged_crashes")
                && optional.get("acknowledged_crashes").isJsonObject()
                ? optional.getAsJsonObject("acknowledged_crashes") : new JsonObject();
        return CrashReviewProjection.unreviewedFiles(files, acks);
    }

    private static final class IssueContext {
        private final JsonArray issues;
        private final Set<String> seenIds;

        private IssueContext(JsonArray issues, Set<String> seenIds) {
            this.issues = issues;
            this.seenIds = seenIds;
        }

        /** The reboot row, with the severity its rule decided. One row per rule id, first wins (ruling D27). */
        private void addRebootIssue(JsonObject rebootEvent, String severity) {
            if (seenIds.contains("issue.host.manual-reboot")) {
                return;
            }
            seenIds.add("issue.host.manual-reboot");
            String bootTime = strOr(rebootEvent, "time", "");
            String detail = strOr(rebootEvent, "detail", "");
            String source = strOr(rebootEvent, "source", "");
            String message = buildRebootIssueMessage(bootTime, detail);
            JsonArray ev = new JsonArray();
            JsonObject evEntry = new JsonObject();
            evEntry.addProperty("file", "journalctl");
            evEntry.add("line", null);
            evEntry.addProperty("quote", detail);
            if (!bootTime.isEmpty()) {
                evEntry.addProperty("time", bootTime);
            }
            ev.add(evEntry);
            JsonObject entry = new JsonObject();
            entry.addProperty("id", "issue.host.manual-reboot");
            entry.addProperty("message", message);
            entry.addProperty("severity", severity);
            entry.addProperty("historical", true);
            entry.add("evidence", ev);
            if (!bootTime.isEmpty()) {
                entry.addProperty("event_time", bootTime);
            }
            if (!source.isEmpty()) {
                entry.addProperty("event_source", source);
            }
            issues.add(entry);
        }

        private void addIssue(String id, String message, String severity, JsonArray evidence, boolean historical) {
            // Every raiser passes a rule id (R15b task 11). One row per rule id is kept, first wins (R15b D27).
            if (seenIds.contains(id)) {
                return;
            }
            seenIds.add(id);
            JsonObject entry = new JsonObject();
            entry.addProperty("id", id);
            entry.addProperty("message", message);
            entry.addProperty("severity", severity);
            entry.addProperty("historical", historical);
            if (evidence != null && !evidence.isEmpty()) {
                entry.add("evidence", evidence);
            }
            issues.add(entry);
        }
    }

    private static String buildRebootIssueMessage(String bootTime, String detail) {
        if (bootTime != null && !bootTime.isEmpty()) {
            StringBuilder sb = new StringBuilder(RulebookText.say("text.brief.facts.reboot_at", RulebookText.values("time", bootTime)));
            if (detail != null && !detail.isEmpty()) {
                sb.append(RulebookText.say("text.brief.facts.reboot_detail_suffix", RulebookText.values("detail", detail)));
            }
            return sb.toString();
        }
        if (detail != null && !detail.isEmpty()) {
            return RulebookText.say("text.brief.facts.reboot_with_detail", RulebookText.values("detail", detail));
        }
        return RulebookText.say("text.brief.facts.reboot_plain", RulebookText.values());
    }

    /**
     * True when the only OOM proof is kernel journal lines, every one dated before this boot. The log scan
     * (an OOM in the current log) or any line at or after boot, or one with no readable time, keeps it live.
     * The cut is the probe's own ({@link KernelOomProbe#isBeforeBoot}).
     */
    private static boolean kernelOomAllBeforeBoot(List<JsonObject> kernelOom, boolean oomInLog, Instant boot) {
        if (oomInLog || boot == null || kernelOom.isEmpty()) {
            return false;
        }
        for (JsonObject e : kernelOom) {
            // The evidence quote is the whole line; the event time is cut to 25 chars and can lose a UTC offset.
            String line = null;
            JsonArray ev = array(e, "evidence");
            if (ev != null && !ev.isEmpty() && ev.get(0).isJsonObject()) {
                line = Json.str(ev.get(0).getAsJsonObject(), "quote", null);
            }
            if (line == null) {
                line = Json.str(e, "time", null);
            }
            if (!KernelOomProbe.isBeforeBoot(line, boot)) {
                return false;
            }
        }
        return true;
    }

    private static List<JsonObject> filterEvents(JsonArray events, String type, boolean requireVerified) {
        List<JsonObject> out = new ArrayList<>();
        if (events == null) {
            return out;
        }
        for (JsonElement el : events) {
            JsonObject e = el.getAsJsonObject();
            if (type.equals(Json.str(e, "type", null))) {
                if (!requireVerified || Json.bool(e, "verified", false)) {
                    out.add(e);
                }
            }
        }
        return out;
    }

    /** The same entries in the same order, each distinct entry kept once. */
    private static final long MEMORY_BEFORE_SECONDS = 120;
    private static final long MEMORY_AFTER_SECONDS = 60;

    /** True when every out of memory line of the log is close to a crash that says the same error: then the crash row tells it. */
    static boolean crashTellsMemory(JsonArray times, JsonArray crashes) {
        List<Instant> at = new ArrayList<>();
        for (JsonElement el : orEmpty(crashes)) {
            JsonObject c = el.getAsJsonObject();
            boolean memory = false;
            for (String key : List.of("exception", "root_exception", "failure_message")) {
                memory |= strOr(c, key, "").contains("OutOfMemoryError");
            }
            Instant time = memory ? TimeParse.parseTime(Json.str(c, "time", null)) : null;
            if (time != null) {
                at.add(time);
            }
        }
        if (at.isEmpty() || orEmpty(times).isEmpty()) {
            return false;
        }
        for (JsonElement el : times) {
            Instant t = TimeParse.parseTime(el.getAsString());
            if (t == null || at.stream().noneMatch(c -> !t.isBefore(c.minusSeconds(MEMORY_BEFORE_SECONDS))
                    && !t.isAfter(c.plusSeconds(MEMORY_AFTER_SECONDS)))) {
                return false;
            }
        }
        return true;
    }

    private static JsonArray withoutRepeats(JsonArray in) {
        JsonArray out = new JsonArray();
        java.util.Set<JsonElement> seen = new java.util.HashSet<>();
        for (JsonElement el : in) {
            if (seen.add(el)) {
                out.add(el);
            }
        }
        return out;
    }

    private static void appendAll(JsonArray target, JsonArray source) {
        if (source == null) {
            return;
        }
        for (JsonElement el : source) {
            target.add(el.deepCopy());
        }
    }

    static JsonObject copyOrEmpty(JsonObject parent, String key) {
        JsonObject o = obj(parent, key);
        return o != null ? o : new JsonObject();
    }

    static JsonObject obj(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonObject()) {
            return null;
        }
        return o.getAsJsonObject(key);
    }

    static JsonArray array(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonArray()) {
            return null;
        }
        return o.getAsJsonArray(key);
    }

    /**
     * The kind the live rulebook's kind rules give for one engine run. A run that could not happen at all falls
     * back to the built-in kind rules, so a broken run never turns a known crash into an unknown one.
     */
    private static CrashClassifier.Classification liveKind(CrashRuleRegistry registry,
                                                           CrashRuleEvaluator.EngineRun run, JsonObject crash,
                                                           CrashClassifier.Sensed sensed,
                                                           CrashClassifier.ClassifyContext classifyCtx) {
        if (registry == null || run.failed()) {
            return CrashClassifier.classifyFull(crash, classifyCtx).classification();
        }
        dev.mcstatus.watchtower.core.rules.CrashKindRules.Ruled ruled =
                dev.mcstatus.watchtower.core.rules.CrashKindRules.decide(registry, run, sensed);
        return ruled != null ? ruled.classification() : sensed.candidates().get("crash.other.unknown");
    }

    /**
     * Writes {@code rule_id} (and {@code matched_pack_id}) once, from the highest-priority hit; the first hit
     * keeps a tie. A crash with no hit gets neither field. {@code matched_rule_id} is not written any more.
     */
    static void writeRuleId(JsonObject row, List<CrashRuleEvaluator.Hit> hits) {
        writeRuleId(row, hits, null);
    }

    /**
     * Same, but the rule that set the row's kind owns {@code rule_id} even when another rule has a higher
     * priority. With no such rule the highest-priority hit stands.
     */
    static void writeRuleId(JsonObject row, List<CrashRuleEvaluator.Hit> hits, String finalKind) {
        CrashRuleEvaluator.Hit best = finalKind == null ? null
                : dev.mcstatus.watchtower.core.rules.CrashKindRules.owner(hits, finalKind);
        if (best != null) {
            row.addProperty("rule_id", best.ruleId());
            row.addProperty("matched_pack_id", best.packId());
            return;
        }
        for (CrashRuleEvaluator.Hit hit : hits) {
            if (best == null || hit.priority() > best.priority()) {
                best = hit;
            }
        }
        if (best != null) {
            row.addProperty("rule_id", best.ruleId());
            row.addProperty("matched_pack_id", best.packId());
        }
    }

    private static String strOr(JsonObject o, String key, String def) {
        String s = Json.str(o, key, null);
        return s != null ? s : def;
    }

    private static int integer(JsonObject o, String key, int def) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return def;
        }
        return o.get(key).getAsInt();
    }

    private static boolean cpuHigh(Double hostCpuNow, double cpuThrottle) {
        return hostCpuNow != null && hostCpuNow > cpuThrottle;
    }

    private static boolean lagHigh(double worstLag, double lagThrottle) {
        return worstLag > lagThrottle;
    }

    private static JsonArray chunkyEvidence(JsonObject lastChunky) {
        if (lastChunky == null) {
            return null;
        }
        JsonArray ev = new JsonArray();
        JsonObject evEntry = new JsonObject();
        evEntry.addProperty("file", strOr(lastChunky, "file", "logs/latest.log"));
        if (lastChunky.has("line") && !lastChunky.get("line").isJsonNull()) {
            evEntry.add("line", lastChunky.get("line"));
        }
        if (Json.str(lastChunky, "quote", null) != null) {
            evEntry.addProperty("quote", Json.str(lastChunky, "quote", null));
        }
        if (Json.str(lastChunky, "time", null) != null) {
            evEntry.addProperty("time", Json.str(lastChunky, "time", null));
        }
        ev.add(evEntry);
        return ev;
    }

    // ------------------------------------------------------------------ crash facts for the rulebook

    /**
     * Every catalogue fact {@link #crashFacts} can set. A fact with no producer anywhere must be marked
     * {@code planned} in facts.json, and the fact-supply test reads this list to check that.
     */
    public static final java.util.Set<String> CRASH_FACT_NAMES = java.util.Set.of(
            "server.minecraft_version", "server.loader", "server.loader_version", "server.watchtower_version",
            "crash.text.report", "crash.text.stack", "crash.text.description", "crash.text.combined",
            "crash.exception", "crash.mod_file", "crash.summary", "crash.failure_message", "crash.root_exception",
            "crash.signals", "crash.oom", "crash.stall_mod_id",
            "crash.text.scan", "crash.text.failure", "crash.boot_failed", "crash.mod_load_signal", "crash.has_mod_frame",
            "crash.mod_file_id",
            "crash.primary_mod_id", "crash.is_watchdog", "crash.failure_kind", "crash.group.incident_id",
            "crash.ticking.kind", "crash.ticking.type", "crash.ticking.pos", "crash.ticking.player",
            "crash.ticking.player_name",
            "log.latest_excerpt", "log.stderr_excerpt", "log.pre_crash_excerpt",
            "mods.installed_ids", "mods.installed_versions",
            "fml.issue_mod_ids", "fml.issue_messages", "fml.issue_files");

    /**
     * Every {@code report.*} fact the report's issue raisers put in their bags (R15b spec 5.3). A test checks that
     * each name is really put and that every {@code report.*} name a bag holds is listed.
     */
    public static final Set<String> REPORT_FACT_NAMES = Set.copyOf(java.util.stream.Stream.of(
            ReportServerFrozen.FACTS, ReportHostFrozen.FACTS, ReportBackupFrozen.FACTS,
            ReportPregenFrozen.FACTS, ReportModFrozen.FACTS).flatMap(Set::stream).toList());

    /**
     * The server, log, session and crash family's report bag: plain flags and counts read from the staging
     * document, the way the raisers read them. The scope comes from the staging meta (ruling D19).
     */
    static Facts serverReportBag(JsonObject staging) {
        JsonObject flags = copyOrEmpty(staging, "flags");
        JsonObject mc = copyOrEmpty(staging, "minecraft");
        JsonArray events = array(staging, "events");
        if (events == null) {
            events = new JsonArray();
        }
        boolean javaRunning = Json.bool(flags, "java_running", false);
        boolean javaUnknown = Json.bool(flags, "java_running_unknown", false);
        Double logGap = Json.numOrNull(staging, "health_log_gap_minutes");
        if (logGap != null && logGap < 0) {
            logGap = 0.0;
        }
        List<JsonObject> sessionCloses = filterEvents(events, "session_close", false);
        int suCrafty = 0;
        for (JsonObject e : sessionCloses) {
            if ("su_crafty".equals(Json.str(e, "subtype", null))) {
                suCrafty++;
            }
        }
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        b.put(ReportServerFrozen.JAVA_RUNNING, javaRunning);
        b.put(ReportServerFrozen.JAVA_DOWN, !javaRunning && !javaUnknown);
        b.put(ReportServerFrozen.LOG_ACTIVITY, Json.bool(mc, "log_had_activity_in_window", false));
        b.put(ReportServerFrozen.CLEAN_STOP, Json.bool(mc, "clean_shutdown_seen", false));
        if (logGap != null) {
            b.put(ReportServerFrozen.LOG_GAP, logGap);
        }
        b.put(ReportServerFrozen.PLAYERS, mc.has("players_online_now") && mc.get("players_online_now").isJsonPrimitive()
                ? mc.get("players_online_now").getAsInt() : -1);
        b.put(ReportServerFrozen.LAST_LOG_TIME, Json.str(mc, "last_log_time", null) != null);
        b.put(ReportServerFrozen.SESSION_CLOSES, sessionCloses.size());
        b.put(ReportServerFrozen.SU_CRAFTY_CLOSES, suCrafty);
        b.put(ReportServerFrozen.OOM_IN_LOG, Json.bool(mc, "oom_in_logs", false)
                && !crashTellsMemory(array(staging, "oom_times"), array(mc, "new_crash_reports")));
        b.put(ReportServerFrozen.KERNEL_OOM, filterEvents(events, "kernel_oom", true).size());
        b.put(ReportServerFrozen.UNREVIEWED_CRASHES,
                unreviewedCrashes(staging, array(mc, "new_crash_reports")).size());
        putHostSteps(b, ReportServerFrozen.HOST_MEMORY_STEPS, copyOrEmpty(staging, "meta"));
        return b.scope(ServerScope.fromMeta(copyOrEmpty(staging, "meta"))).build();
    }

    /**
     * The host-number family's first report bag (R15b task 7): the disk, memory, lag, panel, reboot and disk-fill
     * numbers read from the staging document, the way the raisers read them. A number the staging lacks is left
     * out. The scope comes from the staging meta (ruling D19).
     */
    static Facts hostReportBag(JsonObject staging) {
        JsonObject meta = copyOrEmpty(staging, "meta");
        JsonObject flags = copyOrEmpty(staging, "flags");
        JsonObject mc = copyOrEmpty(staging, "minecraft");
        JsonObject system = copyOrEmpty(staging, "system");
        JsonArray events = array(staging, "events");
        if (events == null) {
            events = new JsonArray();
        }
        int cantKeepUp = integer(mc, "cant_keep_up_count", 0);
        JsonObject tpsData = obj(mc, "tps");
        // A log-estimate (older builds made one from a past "Can't keep up" spike) is not tick time now (LL2 #2).
        JsonObject ow = tpsData != null && !"log-estimate".equals(Json.str(tpsData, "source", ""))
                ? obj(tpsData, "overworld") : null;
        String panelId = Json.str(meta, "panel", null);
        JsonObject optional = obj(staging, "optional");
        JsonObject projection = optional != null && optional.has("disk_projection")
                && optional.get("disk_projection").isJsonObject() ? optional.getAsJsonObject("disk_projection") : null;
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        putNumber(b, ReportHostFrozen.DISK_PCT, Json.numOrNull(system, "disk_use_pct"));
        putNumber(b, ReportHostFrozen.MEM_AVAILABLE, Json.numOrNull(system, "mem_available_gb"));
        // The percent is written only when free and total come from the same source (D11, C-9): on a container
        // the free number is the host's MemAvailable while the total is the container limit, so no percent there.
        Double memFree = Json.numOrNull(system, "mem_available_gb");
        Double memTotal = Json.numOrNull(system, "mem_total_gb");
        if (memFree != null && memTotal != null && memTotal > 0
                && !Json.str(system, "ram_source", "").startsWith("cgroup")) {
            putNumber(b, ReportHostFrozen.MEM_AVAILABLE_PCT, memFree / memTotal * 100.0);
        }
        b.put(ReportHostFrozen.CANT_KEEP_UP_SESSION, integer(mc, "cant_keep_up_session_count", cantKeepUp));
        b.put(ReportHostFrozen.CANT_KEEP_UP_HISTORICAL, integer(mc, "cant_keep_up_historical_count", cantKeepUp));
        putNumber(b, ReportHostFrozen.MSPT, ow != null ? Json.numOrNull(ow, "mspt") : null);
        putNumber(b, ReportHostFrozen.TPS, ow != null ? Json.numOrNull(ow, "tps") : null);
        b.put(ReportHostFrozen.PANEL_HAS_DAEMON, PanelLabels.hasDaemon(panelId));
        b.put(ReportHostFrozen.PANEL_RUNNING, Json.bool(flags, "panel_running", false));
        b.put(ReportHostFrozen.PANEL_SUPPRESSED, Json.bool(flags, "hosted_container", false)
                || Json.bool(flags, "panel_running_unknown", false)
                || PanelLabels.shouldSuppressPanelDown(panelId));
        b.put(ReportHostFrozen.REBOOTS, dedupedReboots(events).size());
        if (projection != null) {
            if (Json.str(projection, "verdict", null) != null) {
                b.put(ReportHostFrozen.FILL_VERDICT, Json.str(projection, "verdict", null));
            }
            if (Json.str(projection, "confidence", null) != null) {
                b.put(ReportHostFrozen.FILL_CONFIDENCE, Json.str(projection, "confidence", null));
            }
            putNumber(b, ReportHostFrozen.FILL_DAYS, Json.numOrNull(projection, "days_until_full"));
        }
        return b.scope(ServerScope.fromMeta(meta)).build();
    }

    /**
     * The memory steps for the setup the report meta names (host_id, host_name), joined with newlines. A report with no
     * setup in its meta gets the unknown steps, so a rule step never reads blank or unknown.
     */
    private static void putHostSteps(Facts.Builder b, String name, JsonObject meta) {
        b.put(name, dev.mcstatus.watchtower.core.panel.HostMemorySteps.joined(
                Json.str(meta, "host_id", ""), Json.str(meta, "host_kind", ""), Json.str(meta, "host_name", "")));
    }

    /** The host family's out-of-memory bag: the kind the crash summaries give, absent when there is none. */
    static Facts oomReportBag(String oomKind, JsonObject meta) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        putHostSteps(b, ReportHostFrozen.HOST_MEMORY_STEPS, meta);
        if (oomKind != null) {
            b.put(ReportHostFrozen.OOM_KIND, oomKind);
        }
        return b.scope(ServerScope.fromMeta(meta)).build();
    }

    /** The backdoor bag (R15b task 10): how many flags the backdoor scan gave, counting only real flag rows. */
    static Facts securityReportBag(JsonArray securityFlags, JsonObject meta) {
        int flagged = 0;
        if (securityFlags != null) {
            for (JsonElement el : securityFlags) {
                if (el.isJsonObject()) {
                    flagged++;
                }
            }
        }
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        b.put(ReportModFrozen.BACKDOOR_COUNT, flagged);
        return b.scope(ServerScope.fromMeta(meta)).build();
    }

    /** The conflict bag: how many mod recommendations are a version or compat conflict or ask for an action. */
    static Facts conflictReportBag(int conflictCount, int confirmedCount, JsonObject meta) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        b.put(ReportModFrozen.UPDATE_CONFLICT_COUNT, conflictCount);
        b.put(ReportModFrozen.UPDATE_CONFLICT_CONFIRMED, confirmedCount);
        return b.scope(ServerScope.fromMeta(meta)).build();
    }

    /** The severe mod bag: how many severe problems the mod log advice found, and the first one's rank. */
    static Facts severeModReportBag(List<ModIssueAdvisor.SevereModIssue> severe, JsonObject meta) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        b.put(ReportModFrozen.SEVERE_COUNT, severe.size());
        if (!severe.isEmpty()) {
            b.put(ReportModFrozen.FIRST_SEVERE_RANK, severe.get(0).category().severityRank());
        }
        return b.scope(ServerScope.fromMeta(meta)).build();
    }

    /** The host family's GC bag: whether the JVM health check asks for the GC pressure row. */
    static Facts gcReportBag(JsonObject health, JsonObject meta) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        b.put(ReportHostFrozen.GC_FLAGGED, health != null && health.has("raise_gc_pressure_issue")
                && health.get("raise_gc_pressure_issue").getAsBoolean());
        return b.scope(ServerScope.fromMeta(meta)).build();
    }

    /**
     * The backup family's report bag (R15b task 8): the local check and the external heartbeat, merged into the
     * flags the raisers test, the way they read them. The scope comes from the staging meta (ruling D19).
     */
    static Facts backupReportBag(JsonObject optional, JsonObject meta) {
        JsonObject backup = obj(optional, "last_backup");
        JsonObject backupExternal = obj(optional, "backup_external");
        boolean localConfigured = Json.bool(meta, "backup_local_configured", false);
        boolean externalTracked = backupExternal != null && Json.bool(backupExternal, "configured", false);
        boolean externalConfigured = externalTracked || Json.bool(meta, "backup_external_configured", false);
        BackupStatusResolver.Resolved resolved = BackupStatusResolver.resolve(backup, backupExternal,
                localConfigured, externalConfigured, Json.bool(meta, "backup_suppress_local_missing", true));
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        b.put(ReportBackupFrozen.TRACKING, Json.bool(meta, "backup_tracking_enabled", true));
        b.put(ReportBackupFrozen.CONFIGURED,
                meta.has("backup_local_configured") || meta.has("backup_external_configured"));
        b.put(ReportBackupFrozen.MODE, resolved.mode().name().toLowerCase(Locale.ROOT));
        boolean cloudOk = Json.bool(meta, "backup_cloud_ok", false);
        b.put(ReportBackupFrozen.SUPPRESS_LOCAL_NOT_FOUND, resolved.suppressLocalNotFound() || cloudOk);
        if (backup != null && Json.str(backup, "status", null) != null) {
            b.put(ReportBackupFrozen.LOCAL_STATUS, Json.str(backup, "status", null));
        }
        b.put(ReportBackupFrozen.LOCAL_FRESH, backup != null && "success".equals(Json.str(backup, "status", null))
                && !Json.bool(backup, "stale", false));
        b.put(ReportBackupFrozen.LOCAL_STALE, !cloudOk && backup != null && Json.bool(backup, "stale", false));
        if (backup != null) {
            Double ageHours = Json.numOrNull(backup, "age_hours");
            if (ageHours == null) {
                Double ageDays = Json.numOrNull(backup, "age_days");
                if (ageDays != null) {
                    ageHours = ageDays * 24.0;
                }
            }
            putNumber(b, ReportBackupFrozen.LOCAL_AGE_HOURS, ageHours);
        }
        b.put(ReportBackupFrozen.EXTERNAL_FRESH, externalTracked
                && ("success".equals(Json.str(backupExternal, "status", null)) || "running".equals(Json.str(backupExternal, "status", null)))
                && !Json.bool(backupExternal, "stale", false));
        if (externalTracked) {
            if (Json.str(backupExternal, "status", null) != null) {
                b.put(ReportBackupFrozen.EXTERNAL_STATUS, Json.str(backupExternal, "status", null));
            }
            // A running job past its limit has stale=true for its row; it is not an out-of-date backup (R17).
            b.put(ReportBackupFrozen.EXTERNAL_STALE, (Json.bool(backupExternal, "stale", false)
                    && !"running".equals(Json.str(backupExternal, "status", null)))
                    || "stale".equals(Json.str(backupExternal, "status", null)));
        }
        return b.scope(ServerScope.fromMeta(meta)).build();
    }

    /**
     * The pregen family's report bag (R15b task 9): the Distant Horizons and Chunky blocks, read the way the raisers
     * read them, plus the CPU now and the worst tick lag. The pregen facts are put only while the game runs and the
     * block is there. The Chunky rate is the last line's rate, else its cps, and its share of the recent average is
     * put only when the average is above 0. The scope comes from the staging meta (ruling D19).
     */
    static Facts pregenReportBag(JsonObject staging) {
        JsonObject meta = copyOrEmpty(staging, "meta");
        JsonObject flags = copyOrEmpty(staging, "flags");
        JsonObject mc = copyOrEmpty(staging, "minecraft");
        JsonObject system = copyOrEmpty(staging, "system");
        JsonObject optional = obj(staging, "optional");
        boolean javaRunning = Json.bool(flags, "java_running", false);
        Instant serverStarted = TimeParse.parseTime(Json.str(mc, "server_started", null));
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        b.put(ReportPregenFrozen.PLAYERS_ONLINE, mc.has("players_online_now") && mc.get("players_online_now").isJsonPrimitive()
                ? mc.get("players_online_now").getAsInt() : -1);
        putNumber(b, ReportPregenFrozen.CPU_PCT, Json.numOrNull(system, "host_cpu_pct_now"));
        putNumber(b, ReportPregenFrozen.WORST_LAG,
                Json.numOrNull(mc, "worst_tick_lag_ms") != null ? Json.numOrNull(mc, "worst_tick_lag_ms") : 0.0);
        JsonObject dh = optional != null ? obj(optional, "dh_pregen") : null;
        if (dh != null && javaRunning) {
            double hoursSince = Json.numOrNull(dh, "hours_since_last") != null ? Json.numOrNull(dh, "hours_since_last") : 0.0;
            boolean paused = Json.bool(dh, "pregen_paused", false);
            JsonObject lastDh = obj(dh, "last");
            Instant lastPregen = lastDh != null ? TimeParse.parseTime(Json.str(lastDh, "time", null)) : null;
            boolean postRestartPause = false;
            if (paused && serverStarted != null && lastPregen != null) {
                postRestartPause = !lastPregen.isAfter(serverStarted)
                        || Duration.between(lastPregen, serverStarted).getSeconds() < 600;
            }
            putNumber(b, ReportPregenFrozen.DH_HOURS_SINCE, hoursSince);
            b.put(ReportPregenFrozen.DH_PAUSED, paused);
            b.put(ReportPregenFrozen.DH_ACTIVE, Json.bool(dh, "pregen_active", false));
            b.put(ReportPregenFrozen.POST_RESTART_PAUSE, postRestartPause);
        }
        JsonObject chunky = optional != null ? obj(optional, "chunky_pregen") : null;
        if (chunky != null && javaRunning) {
            double hoursSinceChunky = Json.numOrNull(chunky, "hours_since_last") != null ? Json.numOrNull(chunky, "hours_since_last") : 0.0;
            JsonObject lastChunky = obj(chunky, "last");
            b.put(ReportPregenFrozen.CHUNKY_ACTIVE, Json.bool(chunky, "pregen_active", false));
            b.put(ReportPregenFrozen.CHUNKY_PAUSED, Json.bool(chunky, "pregen_paused", false));
            putNumber(b, ReportPregenFrozen.CHUNKY_MINUTES_SINCE, hoursSinceChunky * 60.0);
            b.put(ReportPregenFrozen.CHUNKY_HAS_LAST, lastChunky != null);
            Double rate = null;
            if (lastChunky != null) {
                rate = Json.numOrNull(lastChunky, "rate");
                if (rate == null) {
                    rate = Json.numOrNull(lastChunky, "cps");
                }
            }
            Double avg = Json.numOrNull(chunky, "cps_avg");
            putNumber(b, ReportPregenFrozen.CHUNKY_RATE, rate);
            putNumber(b, ReportPregenFrozen.CHUNKY_AVG_RATE, avg);
            if (rate != null && avg != null && avg > 0) {
                putNumber(b, ReportPregenFrozen.CHUNKY_RATE_TO_AVG, rate / avg);
            }
            b.put(ReportPregenFrozen.CHUNK_FAIL_COUNT, integer(chunky, "chunk_gen_failures", 0));
        }
        return b.scope(ServerScope.fromMeta(meta)).build();
    }

    /** The thresholds the host family's frozen answer reads, as the raisers read them. */
    static ReportHostFrozen.Limits hostLimits(JsonObject thresholds, LimitResolver limits) {
        return new ReportHostFrozen.Limits(
                Json.numOrNull(thresholds, "disk_warn_pct") != null ? Json.numOrNull(thresholds, "disk_warn_pct") : 85.0,
                Json.numOrNull(thresholds, "mem_warn_avail_gb") != null ? Json.numOrNull(thresholds, "mem_warn_avail_gb") : 2.0,
                limits.value("limit.memory.warn_available_pct"),
                integer(thresholds, "cant_keep_up_warn", 5),
                Json.numOrNull(thresholds, "mspt_warn") != null ? Json.numOrNull(thresholds, "mspt_warn") : 50.0,
                Json.numOrNull(thresholds, "tps_warn") != null ? Json.numOrNull(thresholds, "tps_warn") : limits.value("limit.band.tps.warn"),
                Json.numOrNull(thresholds, "disk_fill_warn_days") != null ? Json.numOrNull(thresholds, "disk_fill_warn_days") : 14.0,
                limits.value("limit.disk.fill_warning_days"));
    }

    /** Puts a finite number; leaves the fact out when the number is missing or not finite. */
    private static void putNumber(Facts.Builder b, String name, Double value) {
        if (value != null) {
            AdviceBags.putFinite(b, name, value);
        }
    }

    /** The reboot events, one per second at most, in event order. */
    private static List<JsonObject> dedupedReboots(JsonArray events) {
        Set<Integer> seenSec = new HashSet<>();
        List<JsonObject> deduped = new ArrayList<>();
        for (JsonObject e : filterEvents(events, "reboot", false)) {
            int sig = (int) TimeParse.timeSortKey(Json.str(e, "time", null));
            if (seenSec.contains(sig)) {
                continue;
            }
            seenSec.add(sig);
            deduped.add(e);
        }
        return deduped;
    }

    /** The crash reports in the window the admin has not reviewed, in report order. Empty when there are none. */
    private static JsonArray unreviewedCrashes(JsonObject staging, JsonArray crashReports) {
        JsonArray unacked = new JsonArray();
        if (crashReports == null || crashReports.isEmpty()) {
            return unacked;
        }
        JsonObject optionalEarly = obj(staging, "optional");
        JsonObject crashAcks = optionalEarly != null && optionalEarly.has("acknowledged_crashes")
                && optionalEarly.get("acknowledged_crashes").isJsonObject()
                ? optionalEarly.getAsJsonObject("acknowledged_crashes") : new JsonObject();
        for (JsonElement el : crashReports) {
            JsonObject c = el.getAsJsonObject();
            if (!CrashReviewProjection.reviewed(crashAcks, strOr(c, "file", ""))) {
                unacked.add(c);
            }
        }
        return unacked;
    }

    /** The decided severity of {@code ruleId}'s row, or an empty string for no row. */
    private static String rowSeverity(Map<String, AdviceDecision> decided, String ruleId) {
        AdviceDecision d = decided.get(ruleId);
        return d == null ? "" : d.severity();
    }

    /**
     * The rows a local or official report rule adds with an id the built-in book does not have (spec 5.2, call 2):
     * the rule's own summary is the message, and a row without one is dropped. The per-id de-duplication keeps
     * the first.
     */
    private static void addLocalRows(IssueContext ctx, Map<String, AdviceDecision> decided) {
        addLocalRows(ctx, decided, ReportServerFrozen.IDS);
    }

    /** Same, for the family that asked {@code familyIds}: its own ids are its raisers' rows, not local rows. */
    private static void addLocalRows(IssueContext ctx, Map<String, AdviceDecision> decided, Set<String> familyIds) {
        for (Map.Entry<String, List<String>> row : localRows(decided, familyIds).entrySet()) {
            ctx.addIssue(row.getKey(), row.getValue().get(0), row.getValue().get(1), null, false);
        }
    }

    /** The rows {@link #addLocalRows} adds: rule id to message and severity, in decision order. */
    static Map<String, List<String>> localRows(Map<String, AdviceDecision> decided) {
        return localRows(decided, ReportServerFrozen.IDS);
    }

    /** Same, for the family that asked {@code familyIds}. */
    static Map<String, List<String>> localRows(Map<String, AdviceDecision> decided, Set<String> familyIds) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, AdviceDecision> e : decided.entrySet()) {
            if (familyIds.contains(e.getKey()) || e.getValue().severity().isEmpty()) {
                continue;
            }
            // No summary, no sentence: the row is dropped, as ModForensicsCollector drops it.
            if (e.getValue().data().get("summary") instanceof String summary && !summary.isBlank()) {
                out.put(e.getKey(), List.of(summary, e.getValue().severity()));
            }
        }
        return out;
    }

    /** The longest part of the scan text one regex search reads. It is under the 256 KB regex guard. */
    public static final int SCAN_PART_CHARS = 200_000;
    /** Neighbouring parts share at least this many characters, so a match this long sits whole in one part. */
    public static final int SCAN_PART_OVERLAP = 8_192;

    /**
     * The scan text as the {@code crash.text.scan} list: one part when it fits in {@link #SCAN_PART_CHARS}, else
     * overlapping parts cut after a line end where there is one. A regex search is capped at 256 KB and reads only
     * the head and tail of a longer text, so without the parts a rule would miss the middle of a long log that the
     * old Java checks read. The DR twin is {@code scanParts} in {@code web/dr-viewer/analyze/drFactsBuilder.js}.
     */
    public static List<String> scanParts(String text) {
        String t = text != null ? text : "";
        List<String> out = new ArrayList<>();
        for (int[] b : scanPartBounds(t)) {
            out.add(t.substring(b[0], b[1]));
        }
        return out;
    }

    /** Start (inclusive) and end (exclusive) of each part {@link #scanParts} cuts, in UTF-16 units. */
    public static List<int[]> scanPartBounds(String text) {
        String t = text != null ? text : "";
        List<int[]> out = new ArrayList<>();
        int len = t.length();
        if (len <= SCAN_PART_CHARS) {
            out.add(new int[] {0, len});
            return out;
        }
        int start = 0;
        while (true) {
            if (len - start <= SCAN_PART_CHARS) {
                out.add(new int[] {start, len});
                return out;
            }
            int end = start + SCAN_PART_CHARS;
            int nl = t.lastIndexOf('\n', end - 1);
            if (nl >= start + 2 * SCAN_PART_OVERLAP) {
                end = nl + 1;
            } else if (Character.isHighSurrogate(t.charAt(end - 1))) {
                end--;
            }
            out.add(new int[] {start, end});
            int next = end - SCAN_PART_OVERLAP;
            int lineStart = t.lastIndexOf('\n', next - 1);
            start = lineStart >= start ? lineStart + 1 : next;
            if (Character.isLowSurrogate(t.charAt(start))) {
                start--;
            }
        }
    }

    /**
     * Facts for the crash rules, filled from the same {@link CrashRuleEvaluator.EvalContext} the legacy
     * crash path reads. The server facts are left out because the context does not carry them; the scope overload fills them.
     */
    public static dev.mcstatus.watchtower.core.rulebook.Facts crashFacts(CrashRuleEvaluator.EvalContext ctx) {
        return crashFacts(ctx, new dev.mcstatus.watchtower.core.rulebook.ServerScope("", ""));
    }

    /** Same as {@link #crashFacts(CrashRuleEvaluator.EvalContext)}; a non-empty scope also fills the server facts. */
    public static dev.mcstatus.watchtower.core.rulebook.Facts crashFacts(
            CrashRuleEvaluator.EvalContext ctx, dev.mcstatus.watchtower.core.rulebook.ServerScope scope) {
        dev.mcstatus.watchtower.core.rulebook.Facts.Builder b = dev.mcstatus.watchtower.core.rulebook.Facts.builder(
                dev.mcstatus.watchtower.core.rulebook.FactCatalogue.builtin());
        if (scope != null) {
            b.scope(scope);
            if (!scope.minecraftVersion().isBlank()) {
                b.put("server.minecraft_version", scope.minecraftVersion());
            }
            if (!scope.loader().isBlank()) {
                b.put("server.loader", scope.loader());
            }
            if (!scope.loaderVersion().isBlank()) {
                b.put("server.loader_version", scope.loaderVersion());
            }
            if (!scope.watchtowerVersion().isBlank()) {
                b.put("server.watchtower_version", scope.watchtowerVersion());
            }
        }
        String reportText = CrashRuleEvaluator.crashReportText(ctx);
        b.put("crash.text.report", reportText);
        // The scan saves a small ticking object on the crash; the report text is only the fallback.
        com.google.gson.JsonElement saved = ctx.crash() != null ? ctx.crash().get("ticking") : null;
        java.util.Optional<dev.mcstatus.watchtower.core.collect.TickingSection> ticking =
                saved != null && saved.isJsonObject()
                        ? dev.mcstatus.watchtower.core.collect.TickingSection.fromJson(saved.getAsJsonObject())
                        : java.util.Optional.empty();
        if (ticking.isEmpty()) {
            ticking = dev.mcstatus.watchtower.core.collect.TickingSection.parse(reportText);
        }
        ticking.ifPresent(t -> {
            b.put("crash.ticking.kind", t.kind());
            b.put("crash.ticking.type", t.typeId());
            if (!t.pos().isEmpty()) {
                b.put("crash.ticking.pos", t.pos());
            }
            b.put("crash.ticking.player", t.isPlayer());
            if (t.isPlayer() && !t.playerName().isBlank()) {
                b.put("crash.ticking.player_name", t.playerName());
            }
        });
        b.put("crash.text.stack", CrashRuleEvaluator.stackText(ctx));
        b.put("crash.text.description", crashStr(ctx.crash(), "description"));
        b.put("crash.text.combined", CrashClassifier.combinedText(ctx.crash()));
        b.put("crash.exception", crashStr(ctx.crash(), "exception"));
        b.put("crash.mod_file", crashStr(ctx.crash(), "mod_file"));
        b.put("crash.summary", crashStr(ctx.crash(), "summary"));
        b.put("crash.failure_message", crashStr(ctx.crash(), "failure_message"));
        b.put("crash.root_exception", crashStr(ctx.crash(), "root_exception"));
        CrashClassifier.Sensed sensed = ctx.sensedOrCompute();
        b.put("crash.signals", sensed.signals());
        b.put("crash.oom", sensed.oom());
        b.put("crash.stall_mod_id", sensed.stall() != null ? sensed.stall() : "");
        b.put("crash.text.scan", scanParts(sensed.scan()));
        b.put("crash.text.failure", scanParts(sensed.failure()));
        b.put("crash.boot_failed", sensed.bootFailed());
        b.put("crash.mod_load_signal", sensed.modLoad());
        b.put("crash.has_mod_frame", sensed.modFrame());
        b.put("crash.mod_file_id", sensed.modFileId());
        b.put("crash.primary_mod_id", sensed.primary() != null ? sensed.primary() : "");
        b.put("crash.is_watchdog", CrashClassifier.isWatchdog(ctx.crash() == null ? new JsonObject() : ctx.crash()));
        // The kind a stored row already carries (old kinds read mapped), and its incident once crashes are paired.
        // A fresh crash report has neither, so both are empty then.
        String storedKind = ctx.crash() == null ? null : LegacyKindMap.mappedKind(ctx.crash());
        b.put("crash.failure_kind", storedKind != null ? storedKind : "");
        String incident = crashStr(ctx.summaryRow(), "incident_id");
        b.put("crash.group.incident_id", incident.isEmpty() ? crashStr(ctx.crash(), "incident_id") : incident);
        b.put("log.latest_excerpt", ctx.logLatest());
        b.put("log.stderr_excerpt", ctx.logStderr());
        b.put("log.pre_crash_excerpt", ctx.logPreCrash());

        List<String> ids = new ArrayList<>(ctx.gate().modIds());
        java.util.Collections.sort(ids);
        b.put("mods.installed_ids", ids);
        b.put("mods.installed_versions", installedVersions(ctx.mods()));

        List<String> fmlIds = new ArrayList<>();
        List<String> fmlMessages = new ArrayList<>();
        List<String> fmlFiles = new ArrayList<>();
        for (JsonElement el : ctx.fmlIssues()) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject issue = el.getAsJsonObject();
            String modId = crashStr(issue, "mod_id");
            if (!modId.isEmpty()) {
                fmlIds.add(modId);
            }
            String message = crashStr(issue, "message");
            if (message.isEmpty()) {
                message = crashStr(issue, "raw");
            }
            if (!message.isEmpty()) {
                fmlMessages.add(message);
            }
            String file = crashStr(issue, "file");
            if (!file.isEmpty()) {
                fmlFiles.add(file);
            }
        }
        b.put("fml.issue_mod_ids", fmlIds);
        b.put("fml.issue_messages", fmlMessages);
        b.put("fml.issue_files", fmlFiles);
        return b.build();
    }

    /** One {@code id=version} entry per top-level mod that has both, lower-case id, in id order. */
    private static List<String> installedVersions(JsonArray mods) {
        java.util.TreeMap<String, String> byId = new java.util.TreeMap<>();
        if (mods != null) {
            for (JsonElement el : mods) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject mod = el.getAsJsonObject();
                String id = crashStr(mod, "id");
                if (id.isBlank()) {
                    id = crashStr(mod, "mod_id");
                }
                String version = crashStr(mod, "version");
                if (!id.isBlank() && !version.isBlank()) {
                    byId.putIfAbsent(id.toLowerCase(Locale.ROOT), version);
                }
            }
        }
        List<String> out = new ArrayList<>(byId.size());
        byId.forEach((k, v) -> out.add(k + "=" + v));
        return out;
    }

    /** Lenient read for crash facts: missing or null gives "", an object or array gives its JSON text. Never throws. */
    private static String crashStr(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return "";
        }
        try {
            return o.get(key).getAsString();
        } catch (RuntimeException e) {
            return o.get(key).toString();
        }
    }
}
