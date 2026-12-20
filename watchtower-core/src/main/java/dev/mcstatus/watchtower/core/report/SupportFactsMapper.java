package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Maps continuous ops-cache blocks into a facts-shaped JSON for support compose only.
 * BAU dashboard must never treat this as the master facts file.
 */
public final class SupportFactsMapper {

    private SupportFactsMapper() {
    }

    public record Context(
            String serverDir,
            String hostname,
            String loader,
            String panel,
            boolean javaRunning,
            int logStaleMinutes,
            String modVersion,
            String minecraftVersion,
            Boolean panelRunning,
            String loaderVersion
    ) {
        public Context(
                String serverDir,
                String hostname,
                String loader,
                String panel,
                boolean javaRunning,
                int logStaleMinutes,
                String modVersion,
                String minecraftVersion,
                Boolean panelRunning
        ) {
            this(serverDir, hostname, loader, panel, javaRunning, logStaleMinutes,
                    modVersion, minecraftVersion, panelRunning, null);
        }

        public Context(
                String serverDir,
                String hostname,
                String loader,
                String panel,
                boolean javaRunning,
                int logStaleMinutes
        ) {
            this(serverDir, hostname, loader, panel, javaRunning, logStaleMinutes, null, null, null);
        }

        public Context(
                String serverDir,
                String hostname,
                String loader,
                String panel,
                boolean javaRunning,
                int logStaleMinutes,
                String modVersion,
                String minecraftVersion
        ) {
            this(serverDir, hostname, loader, panel, javaRunning, logStaleMinutes,
                    modVersion, minecraftVersion, null, null);
        }
    }

    public static JsonObject fromOpsCache(JsonObject ops, Context ctx) {
        return fromOpsCache(ops, ctx, null);
    }

    public static JsonObject fromOpsCache(JsonObject ops, Context ctx, JsonObject hostSystem) {
        JsonObject facts = new JsonObject();
        facts.add("meta", buildMeta(ctx));
        facts.add("health", buildHealth(ops, ctx));
        facts.add("status", StatusStamp.readOrCompute(ops, null, StatusLimits.live(), java.time.Instant.now()));
        facts.add("minecraft", buildMinecraft(ops));
        facts.add("issues", buildIssues(ops));
        facts.add("issue_counts", buildIssueCounts(ops));
        facts.add("events", buildEvents(ops));
        facts.add("optional", buildOptional(ops));
        facts.add("system", buildSystem(ops, hostSystem));
        JsonObject thresholds = new JsonObject();
        thresholds.addProperty("log_stale_minutes", ctx.logStaleMinutes());
        facts.add("thresholds", thresholds);
        return facts;
    }

    private static JsonObject buildMeta(Context ctx) {
        JsonObject meta = new JsonObject();
        meta.addProperty("generated", ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        meta.addProperty("hostname", ctx.hostname() != null ? ctx.hostname() : "unknown");
        meta.addProperty("server_dir", ctx.serverDir() != null ? ctx.serverDir() : "");
        meta.addProperty("loader", ctx.loader() != null ? ctx.loader() : "unknown");
        meta.addProperty("panel", ctx.panel() != null ? ctx.panel() : "unknown");
        meta.addProperty("report_mode", "support_compose");
        meta.addProperty("source", "continuous_ops");
        if (ctx.modVersion() != null && !ctx.modVersion().isBlank()) {
            meta.addProperty("mod_version", ctx.modVersion());
            meta.addProperty("watchtower_version", ctx.modVersion());
        }
        if (ctx.loaderVersion() != null && !ctx.loaderVersion().isBlank()) {
            meta.addProperty("loader_version", ctx.loaderVersion());
        }
        if (ctx.minecraftVersion() != null && !ctx.minecraftVersion().isBlank()) {
            meta.addProperty("minecraft_version", ctx.minecraftVersion());
        }
        return meta;
    }

    private static JsonObject buildHealth(JsonObject ops, Context ctx) {
        JsonObject health = new JsonObject();
        health.addProperty("java_running", ctx.javaRunning());
        if (ctx.panelRunning() != null) {
            health.addProperty("panel_running", ctx.panelRunning());
        }
        // F-status: support pack. The word comes from the one status block (Overview's rule), stored or worked out
        // from this ops cache; open issues feed its counts, not the word.
        String status = StatusStamp.readOrCompute(ops, null, StatusLimits.live(), java.time.Instant.now())
                .get("status").getAsString();
        health.addProperty("status", status);
        health.addProperty("current_status", status);
        if (ops.has(OpsCacheSchema.LOG_STALE) && ops.get(OpsCacheSchema.LOG_STALE).isJsonObject()) {
            JsonObject ls = ops.getAsJsonObject(OpsCacheSchema.LOG_STALE);
            if (ls.has("gap_minutes")) {
                health.addProperty("log_gap_minutes", ls.get("gap_minutes").getAsDouble());
            }
            if (ls.has("active") && ls.get("active").getAsBoolean()) {
                health.addProperty("status_note", "Log output may be stale while Java is running.");
            }
        }
        if (ops.has("jvm_health") && ops.get("jvm_health").isJsonObject()) {
            health.add("jvm_health", ops.get("jvm_health").deepCopy());
        }
        if (ops.has("disk") && ops.get("disk").isJsonObject()) {
            health.add("disk", ops.get("disk").deepCopy());
        } else if (ops.has("disk_projection") && ops.get("disk_projection").isJsonObject()) {
            health.add("disk_projection", ops.get("disk_projection").deepCopy());
        }
        if (ops.has("backup") && ops.get("backup").isJsonObject()) {
            health.add("backup", ops.get("backup").deepCopy());
        } else if (ops.has("backups") && ops.get("backups").isJsonObject()) {
            health.add("backups", ops.get("backups").deepCopy());
        }
        return health;
    }

    /**
     * BriefWriter reads system.disk_use_pct / mem_available_gb / uptime_seconds. Support facts
     * previously omitted the whole block, so the brief printed "?" and "0.0 hours" while
     * ops-cache already held real disk numbers.
     */
    private static JsonObject buildSystem(JsonObject ops, JsonObject hostSystem) {
        JsonObject system = hostSystem != null ? hostSystem.deepCopy() : new JsonObject();
        JsonObject diskFallback = null;
        if (ops.has("disk_jump") && ops.get("disk_jump").isJsonObject()) {
            diskFallback = ops.getAsJsonObject("disk_jump");
        } else if (ops.has("disk_projection") && ops.get("disk_projection").isJsonObject()) {
            diskFallback = ops.getAsJsonObject("disk_projection");
        }
        if (diskFallback != null) {
            copyIfMissing(system, diskFallback, "disk_use_pct");
            copyIfMissing(system, diskFallback, "disk_free_gb");
        }
        system.addProperty("source", hostSystem != null ? "host_metrics" : "ops_cache");
        return system;
    }

    private static void copyIfMissing(JsonObject target, JsonObject source, String key) {
        boolean alreadySet = target.has(key) && !target.get(key).isJsonNull();
        if (!alreadySet && source.has(key) && !source.get(key).isJsonNull()) {
            target.add(key, source.get(key).deepCopy());
        }
    }

    private static JsonObject buildMinecraft(JsonObject ops) {
        JsonObject mc = new JsonObject();
        if (ops.has("player_directory") && ops.get("player_directory").isJsonObject()) {
            JsonObject dir = ops.getAsJsonObject("player_directory");
            if (dir.has("online_count")) {
                mc.addProperty("players_online", dir.get("online_count").getAsInt());
            }
            if (dir.has("known_count")) {
                mc.addProperty("unique_players", dir.get("known_count").getAsInt());
            }
        }
        if (ops.has(OpsCacheSchema.RUNNING_MODS) && ops.get(OpsCacheSchema.RUNNING_MODS).isJsonObject()) {
            JsonObject rm = ops.getAsJsonObject(OpsCacheSchema.RUNNING_MODS);
            if (rm.has(OpsCacheSchema.RUNNING_MODS_COUNT)) {
                mc.addProperty("mod_count", rm.get(OpsCacheSchema.RUNNING_MODS_COUNT).getAsInt());
            }
        }
        if (ops.has(OpsCacheSchema.CRASHES) && ops.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            JsonObject crashes = ops.getAsJsonObject(OpsCacheSchema.CRASHES);
            Integer n = intOrNull(crashes.get(OpsCacheSchema.CRASHES_UNREVIEWED));
            if (n != null) {
                mc.addProperty("unreviewed_crashes", n);
            }
        }
        return mc;
    }

    private static Integer intOrNull(JsonElement e) {
        if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
            return e.getAsInt();
        }
        return null;
    }

    private static JsonArray buildIssues(JsonObject ops) {
        JsonArray out = new JsonArray();
        for (IssuesLiveRecord r : IssuesLiveStore.activeOnly(IssuesLiveStore.readAll(ops))) {
            JsonObject issue = new JsonObject();
            issue.addProperty("id", r.id());
            issue.addProperty("severity", r.severity());
            issue.addProperty("message", r.message());
            if (!r.fixSteps().isEmpty()) {
                JsonArray steps = new JsonArray();
                r.fixSteps().forEach(steps::add);
                issue.add("fix_steps", steps);
            }
            out.add(issue);
        }
        return out;
    }

    /** Open vs reviewed severity tallies for brief AT A GLANCE. Overall still uses open-only. */
    private static JsonObject buildIssueCounts(JsonObject ops) {
        JsonObject counts = new JsonObject();
        int openCrit = 0, openWarn = 0, revCrit = 0, revWarn = 0;
        for (IssuesLiveRecord r : IssuesLiveStore.readAll(ops)) {
            if (!IssueLifecycle.isActive(r)) {
                continue;
            }
            String sev = r.severity() == null ? "" : r.severity().toLowerCase(Locale.ROOT);
            boolean crit = "critical".equals(sev);
            boolean warn = "warning".equals(sev);
            if (IssueLifecycle.isOpen(r)) {
                if (crit) openCrit++;
                if (warn) openWarn++;
            } else {
                if (crit) revCrit++;
                if (warn) revWarn++;
            }
        }
        counts.addProperty("open_critical", openCrit);
        counts.addProperty("open_warning", openWarn);
        counts.addProperty("reviewed_critical", revCrit);
        counts.addProperty("reviewed_warning", revWarn);
        return counts;
    }

    private static JsonArray buildEvents(JsonObject ops) {
        JsonArray out = new JsonArray();
        int limit = 120;
        List<JsonObject> kept = new ArrayList<>();
        if (ops.has(OpsCacheSchema.ACTIVITY) && ops.get(OpsCacheSchema.ACTIVITY).isJsonObject()) {
            JsonObject activity = ops.getAsJsonObject(OpsCacheSchema.ACTIVITY);
            if (activity.has(OpsCacheSchema.ACTIVITY_EVENTS) && activity.get(OpsCacheSchema.ACTIVITY_EVENTS).isJsonArray()) {
                JsonArray events = activity.getAsJsonArray(OpsCacheSchema.ACTIVITY_EVENTS);
                for (int i = 0; i < events.size() && kept.size() < limit; i++) {
                    JsonElement el = events.get(i);
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject row = el.getAsJsonObject().deepCopy();
                    if (!absorbDuplicate(kept, row)) {
                        kept.add(row);
                    }
                }
            }
        }
        addRowsFromCacheSections(ops, kept);
        kept.forEach(out::add);
        return out;
    }

    /**
     * A rebuilt ops cache has no activity events until a full report runs, but it still holds the crash list and
     * the last boot. Add those as timeline rows so the brief does not say nothing happened. Rows already in the
     * activity list are not repeated.
     */
    private static void addRowsFromCacheSections(JsonObject ops, List<JsonObject> kept) {
        boolean haveStart = false;
        java.util.Set<String> crashFiles = new java.util.HashSet<>();
        for (JsonObject row : kept) {
            if ("server_start".equals(optString(row, "type"))) {
                haveStart = true;
            }
            if ("crash_report".equals(optString(row, "type"))) {
                JsonElement ev = row.get("evidence");
                if (ev != null && ev.isJsonArray() && !ev.getAsJsonArray().isEmpty()
                        && ev.getAsJsonArray().get(0).isJsonObject()) {
                    String file = optString(ev.getAsJsonArray().get(0).getAsJsonObject(), "file");
                    crashFiles.add(file.substring(file.lastIndexOf('/') + 1));
                }
            }
        }
        if (ops.has(OpsCacheSchema.CRASHES) && ops.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            JsonObject crashes = ops.getAsJsonObject(OpsCacheSchema.CRASHES);
            if (crashes.has(OpsCacheSchema.CRASHES_ENTRIES) && crashes.get(OpsCacheSchema.CRASHES_ENTRIES).isJsonArray()) {
                for (JsonElement el : crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject entry = el.getAsJsonObject();
                    String file = optString(entry, OpsCacheSchema.ENTRY_FILE);
                    if (file.isEmpty() || crashFiles.contains(file) || !entry.has("mtime")
                            || !entry.get("mtime").isJsonPrimitive()) {
                        continue;
                    }
                    JsonObject row = new JsonObject();
                    row.addProperty("time", java.time.Instant.ofEpochSecond(entry.get("mtime").getAsLong()).toString());
                    row.addProperty("type", "crash_report");
                    row.addProperty("source", "ops_cache");
                    String exception = optString(entry, "exception");
                    row.addProperty("detail", exception.isEmpty() ? optString(entry, "display_label") : exception);
                    row.addProperty("importance", 10);
                    JsonArray evidence = new JsonArray();
                    JsonObject quote = new JsonObject();
                    quote.addProperty("file", "crash-reports/" + file);
                    quote.addProperty("quote", "---- Minecraft Crash Report ----");
                    evidence.add(quote);
                    row.add("evidence", evidence);
                    kept.add(row);
                }
            }
        }
        JsonElement profile = ops.get("startup_profile");
        if (!haveStart && profile != null && profile.isJsonObject()) {
            String done = optString(profile.getAsJsonObject(), "done_at");
            if (!done.isEmpty()) {
                JsonObject row = new JsonObject();
                row.addProperty("time", done);
                row.addProperty("type", "server_start");
                row.addProperty("source", "ops_cache");
                row.addProperty("detail", "Server started");
                row.addProperty("importance", 8);
                kept.add(row);
            }
        }
        // Newest first by the instant, not the text: rows mix Z times and offset times.
        kept.sort((a, b) -> Long.compare(epochMillis(optString(b, "time")), epochMillis(optString(a, "time"))));
    }

    /** Epoch millis of an ISO time with Z or an offset; unreadable or blank sorts last. */
    private static long epochMillis(String time) {
        if (time == null || time.isBlank()) {
            return Long.MIN_VALUE;
        }
        try {
            return java.time.OffsetDateTime.parse(time).toInstant().toEpochMilli();
        } catch (java.time.format.DateTimeParseException e) {
            return Long.MIN_VALUE;
        }
    }

    /**
     * Scanners emit the same join twice: once bare, once with the connection detail. Same time and
     * type where one detail is a prefix of the other keeps only the longer, more specific row.
     */
    private static boolean absorbDuplicate(List<JsonObject> kept, JsonObject row) {
        String time = optString(row, "time");
        String type = optString(row, "type");
        String detail = optString(row, "detail");
        if (time.isEmpty() || type.isEmpty()) {
            return false;
        }
        for (int i = 0; i < kept.size(); i++) {
            JsonObject prev = kept.get(i);
            if (!time.equals(optString(prev, "time")) || !type.equals(optString(prev, "type"))) {
                continue;
            }
            String prevDetail = optString(prev, "detail");
            if (prevDetail.equals(detail)) {
                return true;
            }
            if (!prevDetail.isEmpty() && detail.startsWith(prevDetail)) {
                kept.set(i, row);
                return true;
            }
            if (!detail.isEmpty() && prevDetail.startsWith(detail)) {
                return true;
            }
        }
        return false;
    }

    private static String optString(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }

    private static JsonObject buildOptional(JsonObject ops) {
        JsonObject optional = new JsonObject();
        optional.add("crash_summaries", crashSummaries(ops));
        if (ops.has(OpsCacheSchema.MOD_LOG_ERRORS) && ops.get(OpsCacheSchema.MOD_LOG_ERRORS).isJsonObject()) {
            JsonObject modLog = ops.getAsJsonObject(OpsCacheSchema.MOD_LOG_ERRORS);
            if (modLog.has(OpsCacheSchema.MOD_LOG_ENTRIES)) {
                JsonArray entries = modLog.getAsJsonArray(OpsCacheSchema.MOD_LOG_ENTRIES);
                JsonArray top = new JsonArray();
                int n = Math.min(25, entries.size());
                for (int i = 0; i < n; i++) {
                    top.add(entries.get(i).deepCopy());
                }
                optional.add("mod_log_errors", top);
            }
        }
        if (ops.has("startup_profile")) {
            optional.add("startup_profile", ops.get("startup_profile").deepCopy());
        }
        if (ops.has(OpsCacheSchema.MODS_DEEP)) {
            optional.add("mods_deep", ops.get(OpsCacheSchema.MODS_DEEP).deepCopy());
        }
        if (ops.has("player_directory")) {
            optional.add("player_directory", redactPlayerDirectory(ops.get("player_directory").deepCopy()));
        }
        if (ops.has(OpsCacheSchema.ISSUES_LIVE)) {
            optional.add(OpsCacheSchema.ISSUES_LIVE, ops.get(OpsCacheSchema.ISSUES_LIVE).deepCopy());
        }
        if (ops.has("sources") && ops.get("sources").isJsonObject()) {
            optional.add("sources", ops.get("sources").deepCopy());
        }
        if (ops.has("last_support_compose_at")) {
            optional.addProperty("last_support_compose_at", ops.get("last_support_compose_at").getAsString());
        }
        return optional;
    }

    private static JsonElement redactPlayerDirectory(JsonElement el) {
        if (!el.isJsonObject()) {
            return el;
        }
        JsonObject dir = el.getAsJsonObject();
        if (dir.has("players") && dir.get("players").isJsonArray()) {
            for (JsonElement p : dir.getAsJsonArray("players")) {
                if (p.isJsonObject()) {
                    JsonObject row = p.getAsJsonObject();
                    for (String key : new String[] {"uuid", "last_uuid", "ip", "last_ip"}) {
                        redactIfStillRaw(row, key);
                    }
                    if (row.has("name") && row.get("name").isJsonPrimitive()
                            && row.get("name").getAsJsonPrimitive().isString()
                            && row.get("name").getAsString().replace("-", "").matches("[0-9a-fA-F]{32}")) {
                        row.addProperty("name", "[UUID_REDACTED]");
                    }
                }
            }
        }
        return dir;
    }

    /**
     * The ops document was redacted once before facts were built, so these values normally carry the
     * pack tokens already and are copied as they stand. If one is still raw (a document that skipped
     * that pass), the same redactor cleans that one string.
     */
    private static void redactIfStillRaw(JsonObject row, String key) {
        if (!row.has(key) || !row.get(key).isJsonPrimitive() || !row.get(key).getAsJsonPrimitive().isString()) {
            return;
        }
        String value = row.get(key).getAsString();
        if ("[UUID_REDACTED]".equals(value) || "[IP_REDACTED]".equals(value)) {
            return;
        }
        String redacted = SupportRedactor.redactText(value);
        if (!redacted.equals(value)) {
            row.addProperty(key, redacted);
            value = redacted;
        }
        if (value.isBlank()) {
            return;
        }
        if (("ip".equals(key) || "last_ip".equals(key)) && !"[IP_REDACTED]".equals(value)) {
            row.addProperty(key, "[IP_REDACTED]");
        } else if (("uuid".equals(key) || "last_uuid".equals(key)) && !"[UUID_REDACTED]".equals(value)) {
            row.addProperty(key, "[UUID_REDACTED]");
        }
    }

    private static JsonArray crashSummaries(JsonObject ops) {
        JsonArray out = new JsonArray();
        if (!ops.has(OpsCacheSchema.CRASHES) || !ops.get(OpsCacheSchema.CRASHES).isJsonObject()) {
            return out;
        }
        JsonObject crashes = ops.getAsJsonObject(OpsCacheSchema.CRASHES);
        if (!crashes.has(OpsCacheSchema.CRASHES_ENTRIES)) {
            return out;
        }
        int limit = 20;
        for (JsonElement el : crashes.getAsJsonArray(OpsCacheSchema.CRASHES_ENTRIES)) {
            if (!el.isJsonObject() || out.size() >= limit) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            JsonObject summary = new JsonObject();
            if (row.has(OpsCacheSchema.ENTRY_FILE)) {
                summary.addProperty("file", row.get(OpsCacheSchema.ENTRY_FILE).getAsString());
            }
            if (row.has("plain_english")) {
                summary.addProperty("summary", row.get("plain_english").getAsString());
            } else if (row.has(OpsCacheSchema.ENTRY_DISPLAY_LABEL)) {
                summary.addProperty("summary", row.get(OpsCacheSchema.ENTRY_DISPLAY_LABEL).getAsString());
            }
            if (row.has("exception")) {
                summary.addProperty("exception", row.get("exception").getAsString());
            }
            // An error of the machine is no mod's, whatever an older row still holds.
            boolean host = "host_resource".equals(dev.mcstatus.watchtower.core.util.Json.str(row, "failure_kind", ""));
            if (!host && row.has("primary_mod_id")) {
                summary.addProperty("mod_file", row.get("primary_mod_id").getAsString());
            }
            // Read by the brief's crash section: the title, the mod suspected and the fix steps.
            if (row.has(OpsCacheSchema.ENTRY_DISPLAY_LABEL)) {
                summary.addProperty("title", row.get(OpsCacheSchema.ENTRY_DISPLAY_LABEL).getAsString());
            }
            String suspectId = host ? null : row.has("suspect_mod_id") ? row.get("suspect_mod_id").getAsString()
                    : row.has("primary_mod_id") ? row.get("primary_mod_id").getAsString() : null;
            if (suspectId != null && !suspectId.isBlank()) {
                summary.addProperty("suspect", suspectId);
            }
            if (row.has("fix_hints") && row.get("fix_hints").isJsonArray()) {
                summary.add("fixes", row.get("fix_hints").deepCopy());
            }
            out.add(summary);
        }
        return out;
    }
}
