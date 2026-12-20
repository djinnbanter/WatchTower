package dev.mcstatus.watchtower.core.brief;

import dev.mcstatus.watchtower.core.status.SeverityOrder;
import com.google.gson.JsonArray;
import dev.mcstatus.watchtower.core.analyze.LegacyKindMap;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.analyze.ModIssueAdvisor;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.util.TimeParse;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Brief report formatting helpers ported from mc-status-analyze.py fmt_* functions.
 */
public final class BriefFormatters {

    private static final Pattern UUID_TRUNCATE = Pattern.compile(
            "([0-9a-f]{8})-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
            Pattern.CASE_INSENSITIVE
    );

    private BriefFormatters() {
    }

    /** The words for a known load-attribution verdict, or null when the verdict is not one of the known ones. */
    private static String loadAttributionLabel(String verdict) {
        return switch (verdict) {
            case "likely_pregen" -> RulebookText.say("text.brief.fmt.attr_likely_pregen", RulebookText.values());
            case "likely_gameplay" -> RulebookText.say("text.brief.fmt.attr_likely_gameplay", RulebookText.values());
            case "mixed" -> RulebookText.say("text.brief.fmt.attr_mixed", RulebookText.values());
            case "unknown" -> "unknown";
            default -> null;
        };
    }

    private static String sizeSuffix(Double size) {
        return size != null ? RulebookText.say("text.brief.fmt.size_gb_suffix", RulebookText.values("size", String.valueOf(size))) : "";
    }

    private static String ageSuffix(Double age) {
        return age != null
                ? RulebookText.say("text.brief.fmt.age_days_suffix", RulebookText.values("age", String.format(Locale.US, "%.0f", age))) : "";
    }

    private static String pipeSuffix(String value) {
        return value != null ? RulebookText.say("text.brief.fmt.pipe_suffix", RulebookText.values("value", value)) : "";
    }

    public static String truncateServerPath(String path) {
        if (path == null || path.isEmpty() || "[not detected]".equals(path)) {
            return path;
        }
        return UUID_TRUNCATE.matcher(path).replaceAll("$1...");
    }

    public static String fmtDhEta(JsonObject entry, JsonObject dh) {
        if (entry == null) {
            return "";
        }
        String eta = Json.str(entry, "eta", null);
        if (eta != null && !eta.isBlank()) {
            return eta.strip();
        }
        Double pct = Json.numOrNull(entry, "pct");
        Double cps = Json.numOrNull(entry, "cps");
        if (pct != null && cps != null && cps > 0) {
            double remaining = Math.max(0.0, 100.0 - pct);
            double total = Json.numOrNull(entry, "total") != null ? Json.numOrNull(entry, "total") : 3126.0;
            double hours = remaining / cps * total / 3600.0;
            return RulebookText.say("text.brief.fmt.dh_eta", RulebookText.values("hours", String.format(Locale.US, "%.0f", hours)));
        }
        return "";
    }

    public static String fmtBackupLine(JsonObject backup) {
        return fmtBackupLine(backup, null);
    }

    public static String fmtBackupLine(JsonObject backup, JsonObject backupExternal) {
        String external = fmtExternalBackupLine(backupExternal);
        String local = fmtLocalBackupLine(backup);
        if (external != null && local != null) {
            return local + "\n" + external;
        }
        if (external != null) {
            return external;
        }
        return local;
    }

    private static String fmtExternalBackupLine(JsonObject external) {
        if (external == null || !Json.bool(external, "configured", false)) {
            return null;
        }
        String status = Json.str(external, "status", null);
        String source = Json.str(external, "source", null);
        String sourceS = pipeSuffix(source);
        if ("success".equals(status) && !Json.bool(external, "stale", false)) {
            Double size = Json.numOrNull(external, "size_gb");
            String sizeS = sizeSuffix(size);
            return RulebookText.say("text.brief.fmt.backup_ext_success", RulebookText.values("size", sizeS, "time", TimeParse.fmtTime(Json.str(external, "last_at", null)), "source", sourceS));
        }
        if ("running".equals(status)) {
            return RulebookText.say("text.brief.fmt.backup_ext_running", RulebookText.values("source", sourceS, "detail", pipeSuffix(Json.str(external, "detail", null))));
        }
        if ("stale".equals(status) || Json.bool(external, "stale", false)) {
            Double age = Json.numOrNull(external, "age_days");
            String ageS = ageSuffix(age);
            return RulebookText.say("text.brief.fmt.backup_ext_stale", RulebookText.values("age", ageS, "source", sourceS));
        }
        if ("missing".equals(status)) {
            return RulebookText.say("text.brief.fmt.backup_ext_missing", RulebookText.values());
        }
        if ("failed".equals(status)) {
            return RulebookText.say("text.brief.fmt.backup_ext_failed", RulebookText.values("detail", strOr(external, "detail", "?")));
        }
        return null;
    }

    private static String fmtLocalBackupLine(JsonObject backup) {
        if (backup == null) {
            return null;
        }
        String status = Json.str(backup, "status", null);
        if ("success".equals(status)) {
            Double size = Json.numOrNull(backup, "size_gb");
            String sizeS = sizeSuffix(size);
            return RulebookText.say("text.brief.fmt.backup_success", RulebookText.values("size", sizeS, "time", TimeParse.fmtTime(Json.str(backup, "time", null))));
        }
        if ("not_found".equals(status)) {
            String newest = Json.str(backup, "newest_on_disk", null);
            if (newest != null) {
                Double size = Json.numOrNull(backup, "newest_size_gb");
                String sizeS = sizeSuffix(size);
                return RulebookText.say("text.brief.fmt.backup_not_found_newest", RulebookText.values("time", TimeParse.fmtTime(newest), "size", sizeS));
            }
            String reason = Json.str(backup, "reason", null);
            String dir = strOr(backup, "dir", "?");
            String reasonText = switch (reason != null ? reason : "") {
                case "empty" -> RulebookText.say("text.brief.fmt.backup_reason_empty", RulebookText.values());
                case "no_suffix_match" -> RulebookText.say("text.brief.fmt.backup_reason_no_suffix", RulebookText.values());
                case "no_server_match" -> RulebookText.say("text.brief.fmt.backup_reason_no_server", RulebookText.values());
                default -> RulebookText.say("text.brief.fmt.backup_reason_none", RulebookText.values());
            };
            Integer seen = integer(backup, "files_seen");
            String seenS = seen != null ? RulebookText.say("text.brief.fmt.backup_files_scanned", RulebookText.values("count", seen)) : "";
            return RulebookText.say("text.brief.fmt.backup_not_found_searched", RulebookText.values("dir", dir, "reason", reasonText, "seen", seenS));
        }
        if ("unconfigured".equals(status)) {
            return RulebookText.say("text.brief.fmt.backup_unconfigured", RulebookText.values());
        }
        if ("stale".equals(status) || Json.bool(backup, "stale", false)) {
            Double age = Json.numOrNull(backup, "age_days");
            String ageS = ageSuffix(age);
            Double size = Json.numOrNull(backup, "newest_size_gb");
            if (size == null) {
                size = Json.numOrNull(backup, "size_gb");
            }
            String sizeS = sizeSuffix(size);
            return RulebookText.say("text.brief.fmt.backup_stale", RulebookText.values("age", ageS, "size", sizeS, "path", strOr(backup, "path", "?")));
        }
        return null;
    }

    public static List<String> fmtCpuLines(JsonObject system) {
        List<String> lines = new ArrayList<>();
        Double hostNow = Json.numOrNull(system, "host_cpu_pct_now");
        Double hostAvg = Json.numOrNull(system, "host_cpu_pct_avg");
        String hostSrc = strOr(system, "host_cpu_avg_source", "unavailable");
        Integer sampleCount = integer(system, "host_cpu_sample_count");

        List<String> hostParts = new ArrayList<>();
        if (hostNow != null) {
            hostParts.add(RulebookText.say("text.brief.fmt.cpu_now", RulebookText.values("pct", String.format(Locale.US, "%.0f", hostNow))));
        }
        if (hostAvg != null) {
            if ("sar".equals(hostSrc)) {
                hostParts.add(RulebookText.say("text.brief.fmt.cpu_avg_lookback", RulebookText.values("pct", String.format(Locale.US, "%.0f", hostAvg))));
            } else if ("state_samples".equals(hostSrc) && sampleCount != null) {
                hostParts.add(RulebookText.say("text.brief.fmt.cpu_avg_samples", RulebookText.values("pct", String.format(Locale.US, "%.0f", hostAvg), "count", sampleCount)));
            } else {
                hostParts.add(RulebookText.say("text.brief.fmt.cpu_avg", RulebookText.values("pct", String.format(Locale.US, "%.0f", hostAvg))));
            }
        }
        if (!hostParts.isEmpty()) {
            lines.add(RulebookText.say("text.brief.fmt.cpu_host_line", RulebookText.values("parts", String.join(" | ", hostParts))));
        } else if ("unavailable".equals(hostSrc)) {
            lines.add(RulebookText.say("text.brief.fmt.cpu_host_unavailable", RulebookText.values()));
        }

        Double javaCores = Json.numOrNull(system, "java_cpu_cores_equiv");
        Double javaPct = Json.numOrNull(system, "java_cpu_pct_avg");
        Double javaMachine = Json.numOrNull(system, "java_cpu_pct_of_machine");
        Integer cores = integer(system, "cpu_count");
        if (javaCores != null && javaPct != null) {
            String machineS = "";
            if (javaMachine != null && cores != null) {
                machineS = RulebookText.say("text.brief.fmt.cpu_java_machine", RulebookText.values("pct", String.format(Locale.US, "%.0f", javaMachine), "cores", cores));
            }
            lines.add(RulebookText.say("text.brief.fmt.cpu_java_line", RulebookText.values(
                    "cores", String.format(Locale.US, "%.1f", javaCores),
                    "pct", String.format(Locale.US, "%.0f", javaPct),
                    "machine", machineS)));
        }

        JsonArray load = array(system, "load_avg");
        if (load != null && load.size() >= 3) {
            Integer coreCount = cores;
            Double perCore = Json.numOrNull(system, "load_1m_per_core");
            String coreS = coreCount != null ? RulebookText.say("text.brief.fmt.cpu_on_cores", RulebookText.values("count", coreCount)) : "";
            String perCoreS = perCore != null
                    ? RulebookText.say("text.brief.fmt.cpu_runnable", RulebookText.values("per_core", String.format(Locale.US, "%.1f", perCore))) : "";
            lines.add(RulebookText.say("text.brief.fmt.cpu_load_line", RulebookText.values(
                    "one", String.format(Locale.US, "%.2f", load.get(0).getAsDouble()),
                    "five", String.format(Locale.US, "%.2f", load.get(1).getAsDouble()),
                    "fifteen", String.format(Locale.US, "%.2f", load.get(2).getAsDouble()),
                    "cores", coreS,
                    "per_core", perCoreS)));
            lines.add(RulebookText.say("text.brief.fmt.cpu_load_note", RulebookText.values()));
        }
        return lines;
    }

    public static String fmtTickHealth(Double mspt) {
        if (mspt == null) {
            return "unknown";
        }
        if (mspt <= 50) {
            return RulebookText.say("text.brief.fmt.tick_ok", RulebookText.values());
        }
        if (mspt <= 100) {
            return RulebookText.say("text.brief.fmt.tick_degraded", RulebookText.values());
        }
        return RulebookText.say("text.brief.fmt.tick_critical", RulebookText.values());
    }

    public static List<String> fmtIngamePerformance(JsonObject mc, JsonObject optional) {
        JsonObject tpsData = obj(mc, "tps");
        if (tpsData == null) {
            return List.of();
        }
        JsonObject ow = obj(tpsData, "overworld");
        if (ow == null) {
            ow = new JsonObject();
        }
        Double tpsVal = Json.numOrNull(ow, "tps");
        Double msptVal = Json.numOrNull(ow, "mspt");
        Double peak = Json.numOrNull(tpsData, "peak_mspt_24h");
        String peakSrc = Json.str(tpsData, "peak_mspt_24h_source", null);
        if (peakSrc == null) {
            peakSrc = Json.str(tpsData, "source", null);
        }
        String source = strOr(tpsData, "source", "unknown");

        List<String> lines = new ArrayList<>();
        List<String> parts = new ArrayList<>();
        if (tpsVal != null) {
            parts.add(RulebookText.say("text.brief.fmt.perf_tps", RulebookText.values("tps", String.format(Locale.US, "%.2f", tpsVal))));
        }
        if (msptVal != null) {
            parts.add(RulebookText.say("text.brief.fmt.perf_mspt", RulebookText.values("ms", String.format(Locale.US, "%.0f", msptVal))));
        }
        if (peak != null) {
            String srcNote = peakSrc != null && !peakSrc.isEmpty()
                    ? RulebookText.say("text.brief.fmt.perf_peak_source", RulebookText.values("source", peakSrc)) : "";
            parts.add(RulebookText.say("text.brief.fmt.perf_peak", RulebookText.values("ms", String.format(Locale.US, "%.0f", peak), "note", srcNote)));
        }
        if (!parts.isEmpty()) {
            lines.add("  " + String.join("  |  ", parts));
        }
        if (msptVal != null) {
            lines.add(RulebookText.say("text.brief.fmt.perf_tick_health", RulebookText.values("health", fmtTickHealth(msptVal))));
        }
        lines.add(RulebookText.say("text.brief.fmt.perf_source", RulebookText.values("source", source)));

        JsonObject nativeObj = obj(optional != null ? optional : new JsonObject(), "watchtower_native");
        if (nativeObj != null) {
            JsonObject session = obj(nativeObj, "session_mspt");
            if (session != null && Json.numOrNull(session, "max") != null) {
                double min = Json.numOrNull(session, "min") != null ? Json.numOrNull(session, "min") : 0.0;
                double max = Json.numOrNull(session, "max");
                double p95 = Json.numOrNull(session, "p95") != null ? Json.numOrNull(session, "p95") : max;
                lines.add(RulebookText.say("text.brief.fmt.perf_session", RulebookText.values(
                        "min", String.format(Locale.US, "%.0f", min),
                        "max", String.format(Locale.US, "%.0f", max),
                        "p95", String.format(Locale.US, "%.0f", p95))));
            }
            JsonObject heap = obj(nativeObj, "heap_mb");
            if (heap != null && Json.numOrNull(heap, "used") != null && Json.numOrNull(heap, "max") != null) {
                lines.add(RulebookText.say("text.brief.fmt.perf_heap", RulebookText.values(
                        "used", String.format(Locale.US, "%.0f", Json.numOrNull(heap, "used")),
                        "max", String.format(Locale.US, "%.0f", Json.numOrNull(heap, "max")))));
            }
            JsonArray dims = array(nativeObj, "dimensions");
            if (dims != null) {
                for (JsonElement el : dims) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject dim = el.getAsJsonObject();
                    String dimId = strOr(dim, "id", "");
                    if (dimId.isEmpty() || "minecraft:overworld".equals(dimId)) {
                        continue;
                    }
                    String shortName = dimId.contains(":") ? dimId.substring(dimId.indexOf(':') + 1) : dimId;
                    lines.add(RulebookText.say("text.brief.fmt.perf_dimension", RulebookText.values(
                            "name", shortName,
                            "ms", String.format(Locale.US, "%.0f", Json.numOrNull(dim, "mspt") != null ? Json.numOrNull(dim, "mspt") : 0.0),
                            "entities", strOr(dim, "entities", "?"),
                            "chunks", strOr(dim, "chunks", "?"))));
                }
            }
            JsonArray players = array(nativeObj, "players");
            if (players != null && !players.isEmpty()) {
                List<String> plParts = new ArrayList<>();
                int limit = Math.min(5, players.size());
                for (int i = 0; i < limit; i++) {
                    JsonObject p = players.get(i).getAsJsonObject();
                    plParts.add(RulebookText.say("text.brief.fmt.perf_player", RulebookText.values("name", strOr(p, "name", "?"), "ping", strOr(p, "ping", "?"))));
                }
                String extra = players.size() > 5
                        ? RulebookText.say("text.brief.fmt.perf_online_more", RulebookText.values("count", players.size() - 5)) : "";
                lines.add(RulebookText.say("text.brief.fmt.perf_online", RulebookText.values("players", String.join(", ", plParts), "more", extra)));
            }
        }
        return lines;
    }

    public static String fmtTrendMaturityLine(JsonObject stateMeta) {
        if (stateMeta == null) {
            return null;
        }
        int cpuN = integer(stateMeta, "cpu_sample_count", 0);
        int tpsN = integer(stateMeta, "tps_sample_count", 0);
        if (cpuN >= 3 && tpsN >= 10) {
            return null;
        }
        return RulebookText.say("text.brief.fmt.trends_warming", RulebookText.values("tps", tpsN, "cpu", cpuN));
    }

    public static String fmtLogErrorsGlance(JsonObject mc) {
        JsonObject logErrors = obj(mc, "log_errors");
        if (logErrors == null) {
            return null;
        }
        JsonArray top = array(logErrors, "top");
        if (top == null || top.isEmpty()) {
            return null;
        }
        List<String> bits = new ArrayList<>();
        int limit = Math.min(3, top.size());
        for (int i = 0; i < limit; i++) {
            JsonObject e = top.get(i).getAsJsonObject();
            String msg = strOr(e, "message", "?");
            if (msg.length() > 50) {
                msg = msg.substring(0, 50);
            }
            bits.add(RulebookText.say("text.brief.fmt.log_errors_bit", RulebookText.values("message", msg, "count", integer(e, "count", 0))));
        }
        return RulebookText.say("text.brief.fmt.log_errors_glance", RulebookText.values("bits", String.join(" | ", bits)));
    }

    public static String fmtLoadAttributionLine(JsonObject optional) {
        if (optional == null) {
            return null;
        }
        JsonObject la = obj(optional, "load_attribution");
        if (la == null) {
            return null;
        }
        String verdict = strOr(la, "verdict", "unknown");
        Boolean dhOn = boolObj(la, "dh_pregen_active");
        Integer atLag = integer(la, "concurrent_at_worst_lag");
        String known = loadAttributionLabel(verdict);
        String detail = known != null ? known : verdict;
        if ("likely_pregen".equals(verdict) && Boolean.FALSE.equals(dhOn)) {
            detail = RulebookText.say("text.brief.fmt.attr_background", RulebookText.values());
        }
        if (atLag != null && known == null) {
            detail = RulebookText.say("text.brief.fmt.attr_players_at_lag", RulebookText.values("verdict", verdict, "count", atLag));
        }
        return RulebookText.say("text.brief.fmt.load_attribution_line", RulebookText.values("detail", detail));
    }

    public static String fmtStorageLine(JsonObject optional) {
        if (optional == null) {
            return null;
        }
        JsonObject storage = obj(optional, "storage");
        if (storage == null) {
            return null;
        }
        Double worldGb = Json.numOrNull(storage, "world_gb");
        if (worldGb == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        parts.add(RulebookText.say("text.brief.fmt.storage_world", RulebookText.values("gb", String.format(Locale.US, "%.0f", worldGb))));
        Double sinceLast = Json.numOrNull(storage, "delta_mb_since_last");
        if (sinceLast != null) {
            parts.add(RulebookText.say("text.brief.fmt.storage_since_last", RulebookText.values(
                    "change", (sinceLast >= 0 ? "+" : "") + String.format(Locale.US, "%.0f", sinceLast))));
        }
        Double delta24h = Json.numOrNull(storage, "delta_mb_24h");
        if (delta24h != null) {
            parts.add(RulebookText.say("text.brief.fmt.storage_delta_24h", RulebookText.values(
                    "change", (delta24h >= 0 ? "+" : "") + String.format(Locale.US, "%.0f", delta24h))));
        }
        Double logsMb = Json.numOrNull(storage, "logs_mb");
        if (logsMb != null) {
            parts.add(RulebookText.say("text.brief.fmt.storage_logs", RulebookText.values("mb", String.format(Locale.US, "%.0f", logsMb))));
        }
        return "  " + String.join(" / ", parts);
    }

    public static String fmtDiskIoLine(JsonObject optional) {
        if (optional == null) {
            return null;
        }
        JsonObject dio = obj(optional, "disk_io");
        if (dio == null) {
            return null;
        }
        String device = strOr(dio, "device", "?");
        Double util = Json.numOrNull(dio, "util_pct");
        Double awaitMs = Json.numOrNull(dio, "await_ms");
        if (util != null && awaitMs != null) {
            return RulebookText.say("text.brief.fmt.disk_io_util", RulebookText.values(
                    "util", String.format(Locale.US, "%.0f", util),
                    "await", String.format(Locale.US, "%.0f", awaitMs),
                    "device", device));
        }
        Double tps = Json.numOrNull(dio, "tps");
        if (tps != null) {
            return RulebookText.say("text.brief.fmt.disk_io_tps", RulebookText.values(
                    "tps", String.format(Locale.US, "%.0f", tps), "device", device));
        }
        return null;
    }

    public static String fmtLogErrorsLine(JsonObject mc) {
        JsonObject le = obj(mc, "log_errors");
        if (le == null) {
            return null;
        }
        int err = integer(le, "error", 0);
        int fatal = integer(le, "fatal", 0);
        if (err == 0 && fatal == 0) {
            return null;
        }
        JsonArray top = array(le, "top");
        String topS = "";
        if (top != null && !top.isEmpty()) {
            JsonObject t0 = top.get(0).getAsJsonObject();
            String msg = strOr(t0, "message", "");
            if (msg.length() > 60) {
                msg = msg.substring(0, 60);
            }
            topS = RulebookText.say("text.brief.fmt.log_errors_top", RulebookText.values("message", msg, "count", integer(t0, "count", 0)));
        }
        return RulebookText.say("text.brief.fmt.log_errors_counts", RulebookText.values("error", err, "fatal", fatal, "top", topS));
    }

    public static String fmtSecurityLine(JsonObject optional) {
        if (optional == null) {
            return null;
        }
        JsonObject sec = obj(optional, "security");
        if (sec == null) {
            return null;
        }
        return RulebookText.say("text.brief.fmt.security_line", RulebookText.values(
                "ssh", integer(sec, "failed_ssh", 0),
                "crafty", integer(sec, "failed_crafty", 0),
                "mc", integer(sec, "failed_mc", 0),
                "unique", integer(sec, "unique_ip_count", 0),
                "private", integer(sec, "private_ip_count", 0),
                "public", integer(sec, "public_ip_count", 0)));
    }

    public static String fmtBandwidthLine(JsonObject optional) {
        if (optional == null) {
            return null;
        }
        JsonObject bw = obj(optional, "bandwidth");
        if (bw == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        parts.add(RulebookText.say("text.brief.fmt.bandwidth_interface", RulebookText.values("name", strOr(bw, "interface", "?"))));
        Double rx = Json.numOrNull(bw, "rx_mb_since_last");
        Double tx = Json.numOrNull(bw, "tx_mb_since_last");
        if (rx != null && tx != null) {
            parts.add(RulebookText.say("text.brief.fmt.bandwidth_rate", RulebookText.values(
                    "rx", String.format(Locale.US, "%.0f", rx), "tx", String.format(Locale.US, "%.0f", tx))));
        }
        return "  " + String.join("  |  ", parts);
    }

    public static String fmtDhPct(JsonObject entry) {
        if (entry == null) {
            return "";
        }
        Double pct = Json.numOrNull(entry, "pct");
        if (pct == null) {
            return "";
        }
        return RulebookText.say("text.brief.fmt.dh_pct", RulebookText.values("pct", String.format(Locale.US, "%.3f", pct)));
    }

    public static String fmtDhRadius(JsonObject entry) {
        if (entry == null) {
            return RulebookText.say("text.brief.fmt.dh_radius_unknown", RulebookText.values());
        }
        return RulebookText.say("text.brief.fmt.dh_radius", RulebookText.values("chunks", strOr(entry, "chunks", "?"), "total", strOr(entry, "total", "?")));
    }

    public static String fmtDhProgressSuffix(JsonObject entry) {
        String pctS = fmtDhPct(entry);
        return pctS.isEmpty() ? "" : RulebookText.say("text.brief.fmt.dh_progress", RulebookText.values("pct", pctS));
    }

    public static List<String> fmtEvidenceLine(JsonObject ev) {
        List<String> out = new ArrayList<>();
        String f = strOr(ev, "file", "?");
        JsonElement lineEl = ev.get("line");
        String loc = lineEl != null && !lineEl.isJsonNull() ? f + ":" + lineEl.getAsString() : f;
        out.add(RulebookText.say("text.brief.fmt.evidence_source", RulebookText.values("location", loc)));
        String quote = Json.str(ev, "quote", null);
        if (quote != null) {
            quote = quote.strip();
            if (!quote.isEmpty()) {
                if (quote.length() > 240) {
                    quote = quote.substring(0, 240);
                }
                out.add("    > " + quote);
            }
        }
        return out;
    }

    public static String fmtWindowLine(JsonObject meta) {
        int lookback = integer(meta, "lookback_hours", 24);
        String windowStart = Json.str(meta, "window_start", null);
        boolean incremental = Json.bool(meta, "incremental", false);
        if (incremental && windowStart != null) {
            return RulebookText.say("text.brief.fmt.window_incremental", RulebookText.values("time", TimeParse.fmtTime(windowStart), "hours", lookback));
        }
        if (windowStart != null) {
            return RulebookText.say("text.brief.fmt.window_full", RulebookText.values("hours", lookback, "time", TimeParse.fmtTime(windowStart)));
        }
        return RulebookText.say("text.brief.fmt.window_last", RulebookText.values("hours", lookback));
    }

    public static int severityRank(String sev) {
        return SeverityOrder.rank(sev);
    }

    public static String computeCurrentStatus(JsonArray issues, boolean javaRunning) {
        return computeCurrentStatus(issues, javaRunning, false);
    }

    /**
     * An unknown running state is not evidence of a stop: with nothing raised it stays "ok",
     * never "warning".
     */
    public static String computeCurrentStatus(JsonArray issues, boolean javaRunning, boolean javaUnknown) {
        List<JsonObject> active = new ArrayList<>();
        if (issues != null) {
            for (JsonElement el : issues) {
                JsonObject i = el.getAsJsonObject();
                if (!Json.bool(i, "historical", false)) {
                    active.add(i);
                }
            }
        }
        if (active.isEmpty()) {
            return javaRunning || javaUnknown ? "ok" : "warning";
        }
        int worst = 0;
        for (JsonObject i : active) {
            worst = Math.max(worst, severityRank(strOr(i, "severity", "warning")));
        }
        if (worst >= 3) {
            return "critical";
        }
        if (worst >= 2) {
            return "warning";
        }
        return "ok";
    }

    public static String buildStatusNote(String overall, String current, JsonArray issues) {
        if (overall.equals(current)) {
            return "";
        }
        List<JsonObject> hist = new ArrayList<>();
        if (issues != null) {
            for (JsonElement el : issues) {
                JsonObject i = el.getAsJsonObject();
                if (Json.bool(i, "historical", false)) {
                    hist.add(i);
                }
            }
        }
        if (!hist.isEmpty() && "ok".equals(current)) {
            List<String> kinds = new ArrayList<>();
            for (JsonObject i : hist) {
                String id = strOr(i, "id", "");
                if (!kinds.contains(id)) {
                    kinds.add(id);
                }
            }
            kinds.sort(String::compareTo);
            return RulebookText.say("text.brief.fmt.status_note_historical", RulebookText.values("overall", overall.toUpperCase(Locale.ROOT), "kinds", String.join(", ", kinds)));
        }
        return RulebookText.say("text.brief.fmt.status_note_overall", RulebookText.values("overall", overall, "current", current));
    }

    public static String fmtPlayersLine(JsonObject mc) {
        if (mc == null) {
            return RulebookText.say("text.brief.fmt.players_none", RulebookText.values());
        }
        int online = integer(mc, "players_online_now", 0);
        JsonArray names = array(mc, "players_online_names");
        if (online <= 0 || names == null || names.isEmpty()) {
            return RulebookText.say("text.brief.fmt.players_none", RulebookText.values());
        }
        List<String> nameList = new ArrayList<>();
        for (JsonElement el : names) {
            nameList.add(el.getAsString());
        }
        return RulebookText.say("text.brief.fmt.players_online", RulebookText.values("count", online, "names", String.join(", ", nameList)));
    }

    public static String fmtStartupNoiseLine(JsonObject optional) {
        if (optional == null || !optional.has("startup_warnings")) {
            return null;
        }
        JsonArray warnings = optional.getAsJsonArray("startup_warnings");
        if (warnings.isEmpty()) {
            return null;
        }
        List<String> labels = new ArrayList<>();
        for (JsonElement el : warnings) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject w = el.getAsJsonObject();
            int count = integer(w, "count", 0);
            if (count <= 0) {
                continue;
            }
            String id = strOr(w, "id", "");
            labels.add(count + " " + startupLabel(id));
            if (labels.size() >= 3) {
                break;
            }
        }
        if (labels.isEmpty()) {
            return null;
        }
        return RulebookText.say("text.brief.fmt.startup_noise_line", RulebookText.values("labels", String.join(", ", labels)));
    }

    /**
     * One-liner for {@code optional.startup_profile} (boot duration + slowest phase).
     */
    public static String fmtStartupProfileLine(JsonObject optional) {
        if (optional == null || !optional.has("startup_profile")
                || !optional.get("startup_profile").isJsonObject()) {
            return null;
        }
        JsonObject profile = optional.getAsJsonObject("startup_profile");
        if (!profile.has("total_sec") || profile.get("total_sec").isJsonNull()) {
            return null;
        }
        double total = profile.get("total_sec").getAsDouble();
        String slowPhase = null;
        double slowSec = 0;
        if (profile.has("slowest") && profile.get("slowest").isJsonArray()
                && profile.getAsJsonArray("slowest").size() > 0) {
            JsonObject top = profile.getAsJsonArray("slowest").get(0).getAsJsonObject();
            slowPhase = strOr(top, "phase", null);
            if (top.has("sec") && !top.get("sec").isJsonNull()) {
                slowSec = top.get("sec").getAsDouble();
            }
            if (profile.has("phases") && profile.get("phases").isJsonArray() && slowPhase != null) {
                for (JsonElement el : profile.getAsJsonArray("phases")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject p = el.getAsJsonObject();
                    if (slowPhase.equals(strOr(p, "id", ""))) {
                        String label = strOr(p, "label", slowPhase);
                        slowPhase = label.toLowerCase(Locale.ROOT);
                        break;
                    }
                }
            }
        }
        int warnN = 0;
        if (profile.has("warnings") && profile.get("warnings").isJsonArray()) {
            warnN = profile.getAsJsonArray("warnings").size();
        }
        int nonBlocking = 0;
        if (profile.has("errors") && profile.get("errors").isJsonArray()) {
            for (JsonElement el : profile.getAsJsonArray("errors")) {
                if (el.isJsonObject()) {
                    JsonObject e = el.getAsJsonObject();
                    if (e.has("blocking") && !e.get("blocking").getAsBoolean()) {
                        nonBlocking++;
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(RulebookText.say("text.brief.fmt.boot_time", RulebookText.values("sec", String.format(Locale.US, "%.0f", total))));
        if (slowPhase != null && slowSec > 0) {
            sb.append(RulebookText.say("text.brief.fmt.boot_slowest", RulebookText.values(
                    "phase", slowPhase, "sec", String.format(Locale.US, "%.0f", slowSec))));
        }
        int noise = Math.max(warnN, nonBlocking);
        if (noise > 0) {
            sb.append(RulebookText.say("text.brief.fmt.boot_warnings", RulebookText.values("count", noise)));
        } else {
            sb.append('.');
        }
        return sb.toString();
    }

    /**
     * One-liner for the newest CA-parity crash kind (mixin / ecosystem / lock / etc.).
     */
    public static String fmtCaCrashOneLiner(JsonObject optional) {
        if (optional == null || !optional.has("crash_summaries")
                || !optional.get("crash_summaries").isJsonArray()) {
            return null;
        }
        JsonArray summaries = optional.getAsJsonArray("crash_summaries");
        for (JsonElement el : summaries) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject c = LegacyKindMap.mapRow(el.getAsJsonObject());
            if (Json.bool(c, "historical", false) || Json.bool(c, "acknowledged", false)) {
                continue;
            }
            String kind = strOr(c, "failure_kind", null);
            if (kind == null || kind.isBlank()) {
                continue;
            }
            String primary = strOr(c, "primary_mod_id", strOr(c, "suspect_mod_id", null));
            String line = switch (kind) {
                case "mod_load_mixin" -> primary != null
                        ? RulebookText.say("text.brief.fmt.ca_mixin_load", RulebookText.values("mod", primary))
                        : RulebookText.say("text.brief.fmt.ca_mixin_load_nomod", RulebookText.values());
                case "mod_load_mixin_conflict" -> primary != null
                        ? RulebookText.say("text.brief.fmt.ca_mixin_conflict", RulebookText.values("mod", primary))
                        : RulebookText.say("text.brief.fmt.ca_mixin_conflict_nomod", RulebookText.values());
                case "mod_load_duplicate" -> RulebookText.say("text.brief.fmt.ca_duplicate", RulebookText.values());
                case "mod_load_config" -> primary != null
                        ? RulebookText.say("text.brief.fmt.ca_config", RulebookText.values("mod", primary))
                        : RulebookText.say("text.brief.fmt.ca_config_nomod", RulebookText.values());
                case "mod_load_asset" -> RulebookText.say("text.brief.fmt.ca_asset", RulebookText.values());
                case "mod_load_dependency" -> primary != null
                        ? RulebookText.say("text.brief.fmt.ca_dependency", RulebookText.values("mod", primary))
                        : RulebookText.say("text.brief.fmt.ca_dependency_nomod", RulebookText.values());
                case "mod_load_worldgen" -> RulebookText.say("text.brief.fmt.ca_worldgen", RulebookText.values());
                case "mod_load_compat" -> primary != null
                        ? RulebookText.say("text.brief.fmt.ca_compat", RulebookText.values("mod", primary))
                        : RulebookText.say("text.brief.fmt.ca_compat_nomod", RulebookText.values());
                case "mod_load_ecosystem" -> RulebookText.say("text.brief.fmt.ca_ecosystem", RulebookText.values());
                case "mod_load_script" -> RulebookText.say("text.brief.fmt.ca_script", RulebookText.values());
                case "platform_mismatch" -> RulebookText.say("text.brief.fmt.ca_platform", RulebookText.values());
                case "env_lock" -> RulebookText.say("text.brief.fmt.ca_env_lock", RulebookText.values());
                default -> null;
            };
            if (line != null) {
                return line;
            }
        }
        if (optional.has("security_flags") && optional.get("security_flags").isJsonArray()
                && optional.getAsJsonArray("security_flags").size() > 0) {
            return RulebookText.say("text.brief.fmt.ca_security", RulebookText.values());
        }
        if (optional.has("mod_forensics") && optional.get("mod_forensics").isJsonObject()) {
            JsonObject mf = optional.getAsJsonObject("mod_forensics");
            if (mf.has("corrupt_jars") && mf.get("corrupt_jars").isJsonArray()
                    && mf.getAsJsonArray("corrupt_jars").size() > 0) {
                return RulebookText.say("text.brief.fmt.ca_corrupt_jar", RulebookText.values());
            }
        }
        if (optional.has("config_health") && optional.get("config_health").isJsonArray()
                && optional.getAsJsonArray("config_health").size() > 0) {
            return RulebookText.say("text.brief.fmt.ca_config_health", RulebookText.values());
        }
        if (hasMcreatorMods(optional)) {
            return RulebookText.say("text.brief.fmt.ca_mcreator", RulebookText.values());
        }
        return null;
    }

    private static boolean hasMcreatorMods(JsonObject optional) {
        if (optional == null || !optional.has("mods") || !optional.get("mods").isJsonArray()) {
            return false;
        }
        for (JsonElement el : optional.getAsJsonArray("mods")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject m = el.getAsJsonObject();
            if (m.has("is_mcreator") && !m.get("is_mcreator").isJsonNull()
                    && m.get("is_mcreator").getAsBoolean()) {
                return true;
            }
        }
        return false;
    }

    public static String fmtModChangesLine(JsonObject optional, int modCount) {
        if (optional == null || !optional.has("mod_changes")) {
            return null;
        }
        JsonObject changes = optional.getAsJsonObject("mod_changes");
        if (Json.bool(changes, "baseline_refresh", false)) {
            int added = integer(changes, "added_count", 0);
            return RulebookText.say("text.brief.fmt.mods_baseline", RulebookText.values("count", modCount, "added", added));
        }
        JsonArray added = array(changes, "added");
        JsonArray removed = array(changes, "removed");
        if ((added == null || added.isEmpty()) && (removed == null || removed.isEmpty())) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        int cap = 8;
        if (added != null) {
            for (int i = 0; i < added.size(); i++) {
                if (i >= cap) {
                    parts.add(RulebookText.say("text.brief.fmt.mods_more_added", RulebookText.values("count", added.size() - cap)));
                    break;
                }
                parts.add("+" + added.get(i).getAsString());
            }
        }
        if (removed != null) {
            for (int i = 0; i < removed.size(); i++) {
                if (parts.size() >= cap) {
                    parts.add(RulebookText.say("text.brief.fmt.mods_more_removed", RulebookText.values("count", removed.size() - i)));
                    break;
                }
                parts.add("-" + removed.get(i).getAsString());
            }
        }
        return RulebookText.say("text.brief.fmt.mods_changes", RulebookText.values("count", modCount, "changes", String.join(", ", parts)));
    }

    public static String fmtCollectionWarningsNote(JsonObject meta) {
        if (meta == null || !meta.has("collection_warnings")) {
            return null;
        }
        JsonArray warnings = meta.getAsJsonArray("collection_warnings");
        List<String> kept = new ArrayList<>();
        for (JsonElement w : warnings) {
            if (w != null && w.isJsonPrimitive() && w.getAsJsonPrimitive().isString()) {
                String text = w.getAsString().replaceAll("\\s+", " ").trim();
                if (!text.isEmpty()) {
                    kept.add(text);
                }
            }
        }
        if (kept.isEmpty()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        out.add(RulebookText.say("text.brief.fmt.collection_warnings", RulebookText.values("count", kept.size())));
        int shown = Math.min(kept.size(), COLLECTION_WARNINGS_LISTED);
        for (int i = 0; i < shown; i++) {
            out.add("  " + kept.get(i));
        }
        if (kept.size() > shown) {
            out.add(RulebookText.say("text.brief.fmt.collection_warnings_more",
                    RulebookText.values("count", kept.size() - shown)));
        }
        return String.join("\n", out);
    }

    private static final int COLLECTION_WARNINGS_LISTED = 5;

    private static String startupLabel(String id) {
        return switch (id) {
            case "recipe_parse" -> RulebookText.say("text.brief.fmt.startup_label_recipe_parse", RulebookText.values());
            case "registry_missing" -> RulebookText.say("text.brief.fmt.startup_label_registry_missing", RulebookText.values());
            case "loot_parse" -> RulebookText.say("text.brief.fmt.startup_label_loot_parse", RulebookText.values());
            case "postprocessing_spam" -> RulebookText.say("text.brief.fmt.startup_label_postprocessing_spam", RulebookText.values());
            case "client_on_server" -> RulebookText.say("text.brief.fmt.startup_label_client_on_server", RulebookText.values());
            default -> id.replace('_', ' ');
        };
    }

    public static String fmtModLogErrorsGlance(JsonObject optional) {
        if (optional == null || !optional.has("mod_log_errors")) {
            return null;
        }
        JsonArray errors = optional.getAsJsonArray("mod_log_errors");
        if (errors.isEmpty()) {
            return null;
        }
        List<String> bits = new ArrayList<>();
        int limit = Math.min(3, errors.size());
        for (int i = 0; i < limit; i++) {
            JsonObject e = errors.get(i).getAsJsonObject();
            String modId = strOr(e, "mod_id", "?");
            int total = integer(e, "total", 0);
            if (ModErrorCategory.isClientOnlyRow(e)) {
                bits.add(RulebookText.say("text.brief.fmt.mod_client_noise", RulebookText.values("total", total)));
            } else {
                bits.add(RulebookText.say("text.brief.fmt.mod_error_bit", RulebookText.values("name", modDisplayName(e), "total", total)));
            }
        }
        return RulebookText.say("text.brief.fmt.mod_errors_glance", RulebookText.values("bits", String.join(" | ", bits)));
    }

    public static List<String> fmtModsSection(JsonObject optional, Integer jarCount) {
        List<String> lines = new ArrayList<>();
        if (optional == null || !optional.has("mods")) {
            return lines;
        }
        JsonArray mods = optional.getAsJsonArray("mods");
        if (mods.isEmpty()) {
            return lines;
        }
        lines.add(RulebookText.say("text.brief.fmt.section_mods", RulebookText.values()));
        lines.add("-".repeat(40));
        if (jarCount != null) {
            lines.add(RulebookText.say("text.brief.fmt.mods_header_jars", RulebookText.values("count", mods.size(), "jars", jarCount)));
        } else {
            lines.add(RulebookText.say("text.brief.fmt.mods_header_installed", RulebookText.values("count", mods.size())));
        }
        for (JsonElement el : mods) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject m = el.getAsJsonObject();
            lines.add("  " + strOr(m, "id", "?") + "  " + strOr(m, "version", "?"));
        }
        lines.add("");
        return lines;
    }

    public static List<String> fmtModLogHealthSection(JsonObject optional) {
        List<String> lines = new ArrayList<>();
        if (optional == null || !optional.has("mod_log_errors")) {
            return lines;
        }
        JsonArray errors = optional.getAsJsonArray("mod_log_errors");
        if (errors.isEmpty()) {
            return lines;
        }
        lines.add(RulebookText.say("text.brief.fmt.section_mod_log_health", RulebookText.values()));
        lines.add("-".repeat(40));
        int limit = Math.min(5, errors.size());
        // The five noisiest mods come first. A mod with a severe problem (version mismatch, corrupt jar, failed
        // load) is listed even when it logged fewer lines than the top five, so a small real problem is not cut.
        List<JsonObject> shown = new ArrayList<>();
        for (int i = 0; i < errors.size(); i++) {
            JsonObject e = errors.get(i).getAsJsonObject();
            if (i < limit || hasSevereCategory(e)) {
                shown.add(e);
            }
        }
        for (JsonObject e : shown) {
            String modId = modDisplayName(e);
            int total = integer(e, "total", 0);
            List<String> catBits = new ArrayList<>();
            JsonObject cats = obj(e, "by_category");
            if (cats != null) {
                for (String key : cats.keySet()) {
                    ModErrorCategory cat = categoryFromId(key);
                    String label = cat != null ? cat.briefLabel() : key.replace('_', ' ');
                    catBits.add(cats.get(key).getAsInt() + " " + label);
                }
            }
            String catPart = catBits.isEmpty() ? "" : " (" + String.join(", ", catBits) + ")";
            lines.add("  " + modId + ": " + total + catPart);
            if (ModErrorCategory.isClientOnlyRow(e)) {
                lines.add(RulebookText.say("text.brief.fmt.mod_log_what", RulebookText.values("text", ModErrorCategory.CLIENT_ON_SERVER_WHAT)));
                lines.add(RulebookText.say("text.brief.fmt.mod_log_worry", RulebookText.values("text", ModErrorCategory.CLIENT_ON_SERVER_WORRY)));
                String sample = Json.str(e, "sample_line", null);
                if (sample != null && !sample.isBlank()) {
                    lines.add("    > " + sample);
                }
                lines.add(RulebookText.say("text.brief.fmt.mod_log_see_client_only", RulebookText.values()));
            } else {
                String sample = Json.str(e, "sample_line", null);
                if (sample != null && !sample.isBlank()) {
                    lines.add("    > " + sample);
                }
            }
        }
        lines.add(RulebookText.say("text.brief.fmt.mod_log_see_actions", RulebookText.values()));
        lines.add("");
        return lines;
    }

    private static boolean hasSevereCategory(JsonObject row) {
        if (ModErrorCategory.isClientOnlyRow(row)) {
            return false;
        }
        if (obj(row, "by_category") == null) {
            return false;
        }
        // A chat line or a quote that has the words of a failed load is no failed load.
        JsonObject cats = dev.mcstatus.watchtower.core.analyze.ModLogCause.provenCounts(row);
        for (String key : cats.keySet()) {
            ModErrorCategory cat = categoryFromId(key);
            if (cat != null && Json.num(cats, key, 0) > 0
                    && ModIssueAdvisor.isSevere(cat, cats, (int) Json.num(row, "total", 0))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasWarningModRecommendations(JsonObject optional) {
        if (optional == null || !optional.has("mod_recommendations")) {
            return false;
        }
        for (JsonElement el : optional.getAsJsonArray("mod_recommendations")) {
            if (!el.isJsonObject()) {
                continue;
            }
            String sev = strOr(el.getAsJsonObject(), "severity", "info");
            if ("warning".equals(sev) || "critical".equals(sev)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> fmtModRecommendationActions(JsonObject optional, int max) {
        List<String> lines = new ArrayList<>();
        if (optional == null || !optional.has("mod_recommendations")) {
            return lines;
        }
        JsonArray recs = optional.getAsJsonArray("mod_recommendations");
        List<JsonObject> sorted = new ArrayList<>();
        for (JsonElement el : recs) {
            if (el.isJsonObject()) {
                sorted.add(el.getAsJsonObject());
            }
        }
        sorted.sort((a, b) -> Integer.compare(modRecSeverityRank(strOr(b, "severity", "info")),
                modRecSeverityRank(strOr(a, "severity", "info"))));
        int count = 0;
        for (JsonObject rec : sorted) {
            if (count >= max) {
                break;
            }
            String severity = strOr(rec, "severity", "info");
            if ("low".equals(severity) || "info".equals(severity)) {
                continue;
            }
            String fix = Json.str(rec, "fix", null);
            if (fix == null || fix.isBlank()) {
                fix = Json.str(rec, "why", null);
            }
            if (fix == null || fix.isBlank()) {
                continue;
            }
            String modId = modDisplayName(rec);
            int total = integer(rec, "count", 0);
            String header = formatModActionHeader(rec, modId, total);
            lines.add("  - " + header);
            lines.add(RulebookText.say("text.brief.fmt.rec_fix", RulebookText.values("fix", fix)));
            String sample = Json.str(rec, "sample_line", null);
            if (sample != null && !sample.isBlank()) {
                lines.add("    > " + sample);
            }
            String hint = Json.str(rec, "install_hint", null);
            if (hint != null && !hint.isBlank() && !hint.equals(fix)) {
                lines.add(RulebookText.say("text.brief.fmt.rec_hint", RulebookText.values("hint", hint)));
            }
            count++;
        }
        return lines;
    }

    public static String fmtClientClassInfoAction(JsonObject optional) {
        if (optional == null || !optional.has("mod_log_errors")) {
            return null;
        }
        // Every client-only row counts: the unnamed one and any mod named from a frame.
        int total = clientNoiseTotal(optional);
        return total > 0
                ? RulebookText.say("text.brief.fmt.client_class_info", RulebookText.values("total", total))
                : null;
    }

    private static int clientNoiseTotal(JsonObject optional) {
        if (!optional.has("mod_log_errors") || !optional.get("mod_log_errors").isJsonArray()) {
            return 0;
        }
        int sum = 0;
        for (JsonElement el : optional.getAsJsonArray("mod_log_errors")) {
            if (el.isJsonObject() && ModErrorCategory.isClientOnlyRow(el.getAsJsonObject())) {
                sum += integer(el.getAsJsonObject(), "total", 0);
            }
        }
        return sum;
    }

    /**
     * Every crash report that is not yet reviewed, with its title, the mod suspected and the fix. Reports with the
     * same title, suspect and summary are listed once with a count.
     */
    public static List<String> fmtCrashSection(JsonObject optional) {
        List<String> lines = new ArrayList<>();
        if (optional == null || !optional.has("crash_summaries") || !optional.get("crash_summaries").isJsonArray()) {
            return lines;
        }
        java.util.Map<String, JsonObject> unique = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject c = el.getAsJsonObject();
            if (Json.bool(c, "historical", false) || Json.bool(c, "acknowledged", false) || Json.bool(c, "reviewed", false)) {
                continue;
            }
            String key = strOr(c, "title", "") + "|" + strOr(c, "suspect", "") + "|" + strOr(c, "summary", "");
            unique.putIfAbsent(key, c);
            counts.merge(key, 1, Integer::sum);
        }
        if (unique.isEmpty()) {
            return lines;
        }
        lines.add(RulebookText.say("text.brief.fmt.section_crashes", RulebookText.values()));
        lines.add("-".repeat(40));
        for (var e : unique.entrySet()) {
            JsonObject c = e.getValue();
            String title = strOr(c, "title", strOr(c, "summary", "Crash report"));
            lines.add(RulebookText.say("text.brief.fmt.crash_title", RulebookText.values("title", title)));
            String file = strOr(c, "file", null);
            int n = counts.get(e.getKey());
            if (file != null) {
                lines.add(n > 1
                        ? RulebookText.say("text.brief.fmt.crash_file_many", RulebookText.values("file", file, "count", n))
                        : RulebookText.say("text.brief.fmt.crash_file", RulebookText.values("file", file)));
            }
            String suspect = strOr(c, "suspect", null);
            if (suspect != null && !suspect.isBlank()) {
                lines.add(RulebookText.say("text.brief.fmt.crash_suspect", RulebookText.values("suspect", suspect)));
            }
            String what = strOr(c, "summary", null);
            if (what != null && !what.isBlank() && !what.equals(title)) {
                lines.add(RulebookText.say("text.brief.fmt.crash_what", RulebookText.values("text", what)));
            }
            if (c.has("fixes") && c.get("fixes").isJsonArray()) {
                for (JsonElement f : c.getAsJsonArray("fixes")) {
                    if (f.isJsonPrimitive() && !f.getAsString().isBlank()) {
                        lines.add(RulebookText.say("text.brief.fmt.crash_fix", RulebookText.values("fix", f.getAsString())));
                    }
                }
            }
        }
        lines.add("");
        return lines;
    }

    public static List<String> fmtClientOnlyModsSection(JsonObject optional) {
        List<String> lines = new ArrayList<>();
        if (optional == null) {
            return lines;
        }
        JsonArray mods = optional.has("client_only_mods")
                ? optional.getAsJsonArray("client_only_mods") : null;
        int clientWarnings = 0;
        if (optional.has("client_only_mods_summary")) {
            clientWarnings = integer(optional.getAsJsonObject("client_only_mods_summary"),
                    "client_warning_count", 0);
        }
        if (clientWarnings <= 0) {
            clientWarnings = clientNoiseTotal(optional);
        }
        if ((mods == null || mods.isEmpty()) && clientWarnings <= 0) {
            return lines;
        }
        lines.add(RulebookText.say("text.brief.fmt.section_client_only", RulebookText.values()));
        lines.add("-".repeat(40));
        if (clientWarnings > 0) {
            lines.add(RulebookText.say("text.brief.fmt.client_only_warnings", RulebookText.values("count", clientWarnings)));
        }
        if (mods == null || mods.isEmpty()) {
            // The mod log counted client-class errors but no mod list was scored: say so, so the pointers to this section hold.
            lines.add(RulebookText.say("text.brief.fmt.client_only_no_list", RulebookText.values()));
            lines.add("");
            return lines;
        }
        lines.add(RulebookText.say("text.brief.fmt.client_only_intro", RulebookText.values()));
        lines.add("");
        List<JsonObject> removable = new ArrayList<>();
        List<JsonObject> keep = new ArrayList<>();
        if (mods != null) {
            for (JsonElement el : mods) {
                JsonObject m = el.getAsJsonObject();
                if ("likely_removable".equals(strOr(m, "bucket", ""))) {
                    removable.add(m);
                } else {
                    keep.add(m);
                }
            }
        }
        if (!removable.isEmpty()) {
            lines.add(RulebookText.say("text.brief.fmt.client_only_removable", RulebookText.values()));
            for (JsonObject m : removable) {
                lines.add("    " + strOr(m, "mod_id", "?") + "  " + strOr(m, "version", "?")
                        + "  — " + strOr(m, "reason", ""));
            }
            lines.add("");
        }
        if (!keep.isEmpty()) {
            lines.add(RulebookText.say("text.brief.fmt.client_only_keep", RulebookText.values()));
            for (JsonObject m : keep) {
                lines.add("    " + strOr(m, "mod_id", "?") + "  — " + strOr(m, "reason", ""));
            }
            lines.add("");
        }
        lines.add(RulebookText.say("text.brief.fmt.client_only_heuristic", RulebookText.values()));
        lines.add(RulebookText.say("text.brief.fmt.client_only_belong", RulebookText.values()));
        int mcreatorCount = 0;
        if (optional.has("mods") && optional.get("mods").isJsonArray()) {
            for (JsonElement el : optional.getAsJsonArray("mods")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("is_mcreator")
                        && el.getAsJsonObject().get("is_mcreator").getAsBoolean()) {
                    mcreatorCount++;
                }
            }
        }
        if (mcreatorCount > 0) {
            lines.add(RulebookText.say("text.brief.fmt.client_only_mcreator", RulebookText.values("count", mcreatorCount)));
        }
        lines.add("");
        return lines;
    }

    private static String formatModActionHeader(JsonObject rec, String modId, int total) {
        StringBuilder sb = new StringBuilder("[").append(strOr(rec, "mod_id", modId)).append("] ");
        if (total > 0) {
            sb.append(RulebookText.say("text.brief.fmt.rec_error_count", RulebookText.values("count", total)));
        }
        JsonObject cats = obj(rec, "by_category");
        if (cats != null && !cats.entrySet().isEmpty()) {
            List<String> catBits = new ArrayList<>();
            for (String key : cats.keySet()) {
                ModErrorCategory cat = categoryFromId(key);
                String label = cat != null ? cat.briefLabel() : key.replace('_', ' ');
                catBits.add(cats.get(key).getAsInt() + " " + label);
            }
            sb.append(" (").append(String.join(", ", catBits)).append(")");
        }
        return sb.toString();
    }

    private static String modDisplayName(JsonObject row) {
        String display = Json.str(row, "display_name", null);
        if (display != null && !display.isBlank()) {
            return display;
        }
        return strOr(row, "mod_id", "?");
    }

    private static ModErrorCategory categoryFromId(String id) {
        for (ModErrorCategory c : ModErrorCategory.values()) {
            if (c.id().equals(id)) {
                return c;
            }
        }
        return null;
    }

    /** 4/3/2/1: critical, warning and info rank on the shared order; any other word keeps the unknown rank 1, as before. */
    static int modRecSeverityRank(String severity) {
        String word = severity.toLowerCase(Locale.ROOT);
        return switch (word) {
            case "critical", "warning", "info" -> SeverityOrder.rank(word) + 1;
            default -> 1;
        };
    }

    public static String formatSourcePathsFooter(JsonObject meta) {
        if (meta != null && meta.has("source_paths") && meta.get("source_paths").isJsonObject()) {
            JsonObject sp = meta.getAsJsonObject("source_paths");
            List<String> parts = new ArrayList<>();
            for (String key : List.of(
                    "logs", "crash_reports", "snapshot", "state", "reports_dir",
                    "journal", "backup", "audit")) {
                String val = Json.str(sp, key, null);
                if (val != null && !val.isBlank()) {
                    parts.add(val);
                }
            }
            if (!parts.isEmpty()) {
                return RulebookText.say("text.brief.fmt.source_paths", RulebookText.values("paths", String.join(" | ", parts)));
            }
        }
        // No source list in the facts: name only what every server has, plus the Crafty audit log on Crafty.
        String crafty = meta != null && "crafty".equals(Json.str(meta, "panel", null))
                ? RulebookText.say("text.brief.fmt.source_crafty_audit", RulebookText.values()) : "";
        String serverDir = meta != null ? Json.str(meta, "server_dir", null) : null;
        if (serverDir != null && !serverDir.isBlank() && !"[not detected]".equals(serverDir)) {
            return RulebookText.say("text.brief.fmt.source_paths_server", RulebookText.values("dir", serverDir)) + crafty;
        }
        return RulebookText.say("text.brief.fmt.source_paths_default", RulebookText.values()) + crafty;
    }

    private static String strOr(JsonObject o, String key, String def) {
        String s = Json.text(o, key, null);
        return s != null ? s : def;
    }

    private static Integer integer(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = o.get(key);
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            return el.getAsInt();
        }
        return null;
    }

    /**
     * Multi-line Spark profiler section for brief.txt (fresh profiles only).
     */
    public static List<String> formatSparkSection(JsonObject facts, int freshHours) {
        JsonObject optional = obj(facts, "optional");
        JsonObject profile = optional != null ? obj(optional, "spark_profile") : null;
        if (profile == null || !dev.mcstatus.watchtower.core.collect.SparkProfileFacts.isFresh(profile, freshHours)) {
            return null;
        }
        List<String> lines = new ArrayList<>();
        lines.add("");
        lines.add(RulebookText.say("text.brief.fmt.section_spark", RulebookText.values()));
        lines.add("-".repeat(40));
        JsonObject verdict = obj(profile, "verdict");
        if (verdict != null && Json.str(verdict, "headline", null) != null) {
            lines.add("  " + Json.str(verdict, "headline", null));
            if (Json.str(verdict, "summary", null) != null) {
                lines.add("  " + Json.str(verdict, "summary", null));
            }
        }
        String oneLiner = formatSparkOneLiner(profile);
        if (oneLiner != null) {
            lines.add("  " + oneLiner);
        }
        JsonArray recs = array(profile, "recommendations");
        if (recs != null) {
            for (int i = 0; i < recs.size() && i < 2; i++) {
                JsonObject rec = recs.get(i).getAsJsonObject();
                if ("workflow".equals(Json.str(rec, "category", null))) {
                    continue;
                }
                if (Json.str(rec, "title", null) != null) {
                    lines.add("  → " + Json.str(rec, "title", null) + ": " + strOr(rec, "detail", ""));
                    break;
                }
            }
        }
        lines.add(RulebookText.say("text.brief.fmt.spark_full_report", RulebookText.values()));
        lines.add(RulebookText.say("text.brief.fmt.spark_tip", RulebookText.values()));
        return lines;
    }

    public static String formatSparkOneLiner(JsonObject profile) {
        if (profile == null) {
            return null;
        }
        JsonArray hints = array(profile, "mod_hints");
        JsonObject ctx = obj(profile, "context");
        if (hints == null || hints.isEmpty()) {
            return null;
        }
        JsonObject top = hints.get(0).getAsJsonObject();
        String mod = Json.str(top, "mod_id", null);
        Double pct = Json.numOrNull(top, "pct");
        if (mod == null || pct == null) {
            return null;
        }
        double tps = ctx != null && Json.numOrNull(ctx, "tps_1m") != null ? Json.numOrNull(ctx, "tps_1m") : 20;
        double mspt = ctx != null && Json.numOrNull(ctx, "mspt_p95_1m") != null ? Json.numOrNull(ctx, "mspt_p95_1m") : 0;
        if (dev.mcstatus.watchtower.core.collect.SparkProfileFacts.isAllocation(profile)) {
            return RulebookText.say("text.brief.fmt.spark_allocations", RulebookText.values(
                    "mod", mod,
                    "pct", String.format(Locale.US, "%.0f", pct),
                    "tps", String.format(Locale.US, "%.1f", tps),
                    "mspt", String.format(Locale.US, "%.0f", mspt)));
        }
        return RulebookText.say("text.brief.fmt.spark_server_thread", RulebookText.values(
                "mod", mod,
                "pct", String.format(Locale.US, "%.0f", pct),
                "tps", String.format(Locale.US, "%.1f", tps),
                "mspt", String.format(Locale.US, "%.0f", mspt)));
    }

    private static int integer(JsonObject o, String key, int def) {
        Integer v = integer(o, key);
        return v != null ? v : def;
    }

    private static Boolean boolObj(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        return o.get(key).getAsBoolean();
    }

    private static JsonObject obj(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonObject()) {
            return null;
        }
        return o.getAsJsonObject(key);
    }

    private static JsonArray array(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull() || !o.get(key).isJsonArray()) {
            return null;
        }
        return o.getAsJsonArray(key);
    }
}
