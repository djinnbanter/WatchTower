package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.status.SeverityOrder;
import dev.mcstatus.watchtower.core.util.Json;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The one issue list the server sends ({@code issues_list} in the ops-cache answer). It joins the live ledger, the
 * boot findings, the lag and mod peek rows, the stale-log row and the crash pointer, drops the rows a ledger row
 * already covers, and puts the worst first. Every row stays in the list; {@code in_queue} says whether it belongs in
 * the open queue, so the Desk can still show an old row as reviewed. The words come from rulebook text keys.
 */
public final class IssueListBuilder {

    private static final String TEXT = "text.issue.list.";
    private static final String OPEN = "open";
    private static final String DETAIL_SEPARATOR = " · ";

    /** Ledger ids that mean the tick is slow. A peek lag row is dropped while one of these is open. */
    static final Set<String> LAG_IDS = Set.of("TICK_LAG", "MSPT_HIGH", "TPS_LOW", "issue.lag.tick",
            "issue.lag.cant-keep-up", "issue.lag.mspt-high", "issue.lag.mspt-now", "issue.lag.tps-low");
    /** Ledger ids that mean the log went quiet. The peek stale-log row is dropped while one is open. */
    static final Set<String> LOG_STALE_IDS = Set.of("LOG_STALE", "issue.log.stale");
    /** Ledger ids where the heap ran out, the ones a bigger -Xmx can answer. */
    private static final Set<String> HEAP_IDS = Set.of("issue.memory.oom", "issue.memory.oom-heap");
    private static final String MOD_LOG_PREFIX = "issue.mod.log.";
    private static final String MOD_LEGACY_PREFIX = "MOD-";

    private IssueListBuilder() {
    }

    /** True when the ledger holds a heap-out-of-memory row, the only row that offers an -Xmx flag. */
    public static boolean hasHeapRow(JsonObject opsCache) {
        if (opsCache == null) {
            return false;
        }
        for (JsonElement el : array(opsCache, "issues_live")) {
            if (el.isJsonObject() && HEAP_IDS.contains(field(el.getAsJsonObject(), "id").toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public static JsonArray build(JsonObject opsCache, JsonObject peek, List<Rule> issueRules) {
        return build(opsCache, peek, issueRules, null);
    }

    /**
     * As above, with the RAM advice (a ram_sizing block) when the caller has it. A heap-out-of-memory row then
     * offers a copyable -Xmx flag. Without it no flag is offered.
     */
    public static JsonArray build(JsonObject opsCache, JsonObject peek, List<Rule> issueRules, JsonObject ramSizing) {
        JsonObject ops = opsCache == null ? new JsonObject() : opsCache;
        JsonObject pk = peek == null ? new JsonObject() : peek;
        List<JsonObject> queue = new ArrayList<>();
        List<JsonObject> rest = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> liveBare = new HashSet<>();
        // Every ledger id whatever its state: a resolved or reviewed ledger row still decides for a peek row it covers.
        Set<String> ledgerBare = new HashSet<>();

        for (JsonElement el : array(ops, "issues_live")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject src = el.getAsJsonObject();
            JsonObject row = ledgerRow(src, ops, issueRules);
            if (HEAP_IDS.contains(field(src, "id").toLowerCase(Locale.ROOT))) {
                copyCommands(row, IssueCopyCommands.fromRamSizing(ramSizing));
            }
            String status = field(src, "status").toLowerCase(Locale.ROOT);
            boolean open = OPEN.equals(status);
            row.addProperty("ledger", true);
            row.addProperty("status", status);
            place(row, open, queue, rest, seen);
            ledgerBare.add(bare(row.get("issue_id").isJsonNull()
                    ? row.get("key").getAsString() : row.get("issue_id").getAsString()));
            if (open) {
                liveBare.add(bare(row.get("issue_id").isJsonNull()
                        ? row.get("key").getAsString() : row.get("issue_id").getAsString()));
            }
        }

        for (JsonObject b : bootRows(ops, liveBare)) {
            place(b, true, queue, rest, seen);
            liveBare.add(bare(b.get("key").getAsString()));
        }

        boolean liveHasLag = LAG_IDS.stream().anyMatch(liveBare::contains);
        boolean liveHasLogStale = LOG_STALE_IDS.stream().anyMatch(liveBare::contains);

        for (JsonElement el : array(pk, "lag_issues")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            String id = firstNonEmpty(field(e, "incident_id"), field(e, "id"));
            if (id.isEmpty()) {
                continue;
            }
            place(lagRow(e, "lag:" + id), !truthy(e, "resolved") && !liveHasLag, queue, rest, seen);
        }

        for (JsonElement el : array(pk, "mod_issues")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            String modId = firstNonEmpty(field(e, "mod_id"), field(e, "id"));
            if (modId.isEmpty()) {
                continue;
            }
            String key = "mod:" + modId;
            String segment = modSegment(modId);
            boolean covered = ledgerBare.contains(modId) || ledgerBare.contains(key)
                    || ledgerBare.contains(MOD_LEGACY_PREFIX + modId)
                    || ledgerBare.stream().anyMatch(b -> b.startsWith(MOD_LOG_PREFIX)
                            && b.substring(MOD_LOG_PREFIX.length()).equals(segment));
            // The one data-files row names every mod whose errors are about files the game could not load.
            boolean inDataFiles = liveBare.contains("issue.mod.data-files")
                    && dev.mcstatus.watchtower.core.analyze.ModLogCause.isDataCategory(field(e, "top_category"));
            place(modRow(e, key), !truthy(e, "resolved") && !covered && !inDataFiles, queue, rest, seen);
        }

        JsonObject stale = pk.has("log_stale") && pk.get("log_stale").isJsonObject()
                ? pk.getAsJsonObject("log_stale") : new JsonObject();
        boolean staleActive = (truthy(stale, "active") || truthy(stale, "stale")) && !LogStaleEvaluator.emptyServer(stale);
        place(logStaleRow(stale), staleActive && !liveHasLogStale, queue, rest, seen);

        JsonObject crash = crashRow(ops);
        if (crash != null) {
            place(crash, true, queue, rest, seen);
        }

        queue.sort((a, b) -> {
            int by = SeverityOrder.compareWorstFirst(field(a, "severity"), field(b, "severity"));
            if (by != 0) {
                return by;
            }
            // The crash pointer leads its severity: its time is the crash's own, which may be old.
            boolean aCrash = "crash:unreviewed".equals(field(a, "key"));
            boolean bCrash = "crash:unreviewed".equals(field(b, "key"));
            if (aCrash != bCrash) {
                return aCrash ? -1 : 1;
            }
            return field(b, "when").compareTo(field(a, "when"));
        });
        JsonArray out = new JsonArray();
        Set<String> listed = new HashSet<>();
        for (JsonObject q : queue) {
            listed.add(q.get("key").getAsString());
            out.add(q);
        }
        for (JsonObject r : rest) {
            if (listed.add(r.get("key").getAsString())) {
                out.add(r);
            }
        }
        return out;
    }

    private static void place(JsonObject row, boolean wanted, List<JsonObject> queue, List<JsonObject> rest,
                              Set<String> seen) {
        String key = row.get("key").getAsString();
        boolean inQueue = wanted && !seen.contains(key);
        row.addProperty("in_queue", inQueue);
        if (inQueue) {
            seen.add(key);
            queue.add(row);
        } else {
            rest.add(row);
        }
    }

    // ledger rows

    private static JsonObject ledgerRow(JsonObject src, JsonObject ops, List<Rule> rules) {
        String id = has(src, "id") ? field(src, "id") : field(src, "key");
        String key = id.startsWith("issue:") ? id : "issue:" + id;
        String severity = severity(field(src, "severity", "warning"));
        List<String> steps = strings(src.get("fix_steps"));
        String source = field(src, "source", "ops");
        if (source.isEmpty()) {
            source = "ops";
        }
        String detail = field(src, "detail");
        String title = has(src, "message") ? field(src, "message") : has(src, "title") ? field(src, "title") : id;
        JsonObject row = base(key, "issue", source, severity, title,
                has(src, "narrative") ? field(src, "narrative") : detail);
        row.add("detail", orNull(detail));
        row.add("steps", array(steps));
        row.add("hints", new JsonArray());
        row.add("when", orNull(firstNonEmpty(field(src, "last_seen"), field(src, "first_seen"))));
        row.add("issue_id", new JsonPrimitive(id));
        row.add("metrics", JsonNull());
        row.add("confidence", steps.isEmpty() ? JsonNull() : new JsonPrimitive(confidence(steps.size())));
        row.add("sample", JsonNull());
        if (!field(src, "rule_id").isEmpty()) {
            row.addProperty("rule_id", field(src, "rule_id"));
            row.addProperty("rule_source", field(src, "rule_source"));
        }
        if (src.has("occurrences") && src.get("occurrences").isJsonPrimitive()
                && src.get("occurrences").getAsJsonPrimitive().isNumber() && src.get("occurrences").getAsInt() > 0) {
            row.addProperty("occurrences", src.get("occurrences").getAsInt());
        }
        String resolvedAt = field(src, "resolved_at");
        if (!resolvedAt.isBlank()) {
            row.addProperty("resolved_at", resolvedAt);
        }
        if (!OPEN.equalsIgnoreCase(field(src, "status"))) {
            List<String> evidenceRefs = strings(src.get("evidence_refs"));
            if (!evidenceRefs.isEmpty()) {
                row.add("evidence_refs", array(evidenceRefs));
            }
        }
        IssueLinks.Link link = IssueLinks.forRow(src, rules);
        link(row, link.page(), link.modId());
        if (id.contains("SOFT_HANG") || id.contains("issue.server.soft-hang")) {
            softHang(row, ops);
        }
        return row;
    }

    /** Adds the hang phase, stall time and dump path from the soft-hang block onto its ledger row. */
    private static void softHang(JsonObject row, JsonObject ops) {
        if (!ops.has("soft_hang") || !ops.get("soft_hang").isJsonObject()) {
            return;
        }
        JsonObject soft = ops.getAsJsonObject("soft_hang");
        if (soft.size() == 0) {
            return;
        }
        String dumpPath = field(soft, "dump_path");
        String phase = has(soft, "phase") ? field(soft, "phase") : "unknown";
        double stall = number(soft, "stall_seconds");
        JsonObject m = new JsonObject();
        m.addProperty("soft_hang_phase", phase);
        if (stall == Math.rint(stall)) {
            m.addProperty("soft_hang_stall_seconds", (long) stall);
        } else {
            m.addProperty("soft_hang_stall_seconds", stall);
        }
        m.add("soft_hang_dump_path", orNull(dumpPath));
        m.addProperty("soft_hang_active", soft.has("active") && soft.get("active").isJsonPrimitive()
                && soft.get("active").getAsJsonPrimitive().isBoolean() && soft.get("active").getAsBoolean());
        for (String k : new String[] {"likely_cause", "likely_cause_summary", "likely_cause_confidence", "suspect_mod",
                "suspect_mod_note"}) {
            m.add("soft_hang_" + k, orNull(field(soft, k)));
        }
        row.add("metrics", m);
        List<String> bits = new ArrayList<>();
        if (stall > 0) {
            bits.add(say("soft_hang_stalled", "seconds", plain(stall)));
        }
        if (!phase.isEmpty()) {
            bits.add(say("soft_hang_phase", "phase", phase));
        }
        bits.add(dumpPath.isEmpty() ? say("soft_hang_no_dump") : say("soft_hang_dump", "path", dumpPath));
        row.add("detail", new JsonPrimitive(String.join(DETAIL_SEPARATOR, bits)));
    }

    // peek rows

    private static JsonObject lagRow(JsonObject e, String key) {
        List<String> hints = strings(e.get("hints"));
        JsonObject row = base(key, "lag", "live", severity(field(e, "severity", "warning")),
                has(e, "title") ? field(e, "title") : say("lag_title"), field(e, "narrative"));
        row.add("detail", JsonNull());
        row.add("steps", new JsonArray());
        row.add("hints", array(hints));
        row.add("when", orNull(firstNonEmpty(field(e, "started_at"), field(e, "at"), field(e, "time"))));
        row.add("issue_id", JsonNull());
        row.add("metrics", e.has("metrics") && e.get("metrics").isJsonObject()
                ? e.getAsJsonObject("metrics").deepCopy() : new JsonObject());
        row.addProperty("confidence", confidence(hints.size()));
        row.add("sample", JsonNull());
        link(row, "live", "");
        return row;
    }

    private static JsonObject modRow(JsonObject e, String key) {
        List<String> steps = strings(e.get("fix_steps"));
        List<String> hints = strings(e.get("hints"));
        JsonObject row = base(key, "mod", "live", severity(field(e, "severity", "warning")),
                has(e, "title") ? field(e, "title") : say("mod_title"), field(e, "narrative"));
        row.add("detail", JsonNull());
        row.add("steps", array(steps));
        row.add("hints", array(hints));
        row.add("when", orNull(firstNonEmpty(field(e, "at"), field(e, "time"))));
        row.add("issue_id", JsonNull());
        row.add("metrics", JsonNull());
        row.addProperty("confidence", confidence(steps.size() + (steps.isEmpty() ? hints.size() : 0)));
        row.add("sample", JsonNull());
        for (String explained : List.of("reason_kind", "verdict")) {
            if (has(e, explained)) {
                row.addProperty(explained, field(e, explained));
            }
        }
        link(row, "mods", field(e, "mod_id"));
        return row;
    }

    private static JsonObject logStaleRow(JsonObject e) {
        JsonObject row = base("log_stale", "log_stale", "live", "warning",
                has(e, "title") ? field(e, "title") : say("log_stale_title"),
                has(e, "narrative") ? field(e, "narrative")
                        : e.size() == 0 ? say("log_stale_reviewed") : say("log_stale_summary"));
        row.add("detail", JsonNull());
        row.add("steps", array(List.of(say("log_stale_step_1"), say("log_stale_step_2"), say("log_stale_step_3"))));
        row.add("hints", new JsonArray());
        row.add("when", orNull(firstNonEmpty(field(e, "at"), field(e, "checked_at"), field(e, "last_mtime"))));
        row.add("issue_id", JsonNull());
        row.add("metrics", JsonNull());
        row.addProperty("confidence", "high");
        row.add("sample", JsonNull());
        link(row, "logs", "");
        return row;
    }

    // boot rows

    /** Boot warning kinds that an open issue already shows: recipes and loot tables, and client-only code. */
    private static boolean bootKindCovered(String kind, Set<String> liveBare) {
        if ("loot_parse".equals(kind) || "recipe_parse".equals(kind)) {
            return liveBare.contains("issue.mod.data-files");
        }
        if ("client_on_server".equals(kind)) {
            return liveBare.stream().anyMatch(b -> b.startsWith("issue.known.client-class-skipped")
                    || b.startsWith("issue.known.client-on-server") || b.startsWith("issue.mod.client-on-server")
                    || b.startsWith("CLIENT_ON_SERVER"));
        }
        return false;
    }

    /**
     * One row per kind of startup warning (AMP beta.2: 277 loot table lines were 22 rows). The count is the whole
     * boot's (warning_totals), not just the capped samples. A kind an open issue already shows gets no row. The
     * startup scan grades these as info, so they are worth knowing, not asks. The key is the kind (and the mod when
     * every sample names the same one), so a reviewed row stays reviewed across boots.
     */
    private static List<JsonObject> bootRows(JsonObject ops, Set<String> liveBare) {
        List<JsonObject> out = new ArrayList<>();
        JsonObject startup = ops.has("startup_profile") && ops.get("startup_profile").isJsonObject()
                ? ops.getAsJsonObject("startup_profile") : new JsonObject();
        String doneAt = has(startup, "done_at") ? field(startup, "done_at") : field(ops, "updated_at");
        JsonObject totals = startup.has("warning_totals") && startup.get("warning_totals").isJsonObject()
                ? startup.getAsJsonObject("warning_totals") : new JsonObject();
        java.util.Map<String, List<JsonObject>> byKind = new java.util.LinkedHashMap<>();
        for (JsonElement el : array(startup, "warnings")) {
            JsonObject w = el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
            String kind = has(w, "id") ? field(w, "id") : "warn";
            byKind.computeIfAbsent(kind, k -> new ArrayList<>()).add(w);
        }
        for (java.util.Map.Entry<String, List<JsonObject>> e : byKind.entrySet()) {
            String kind = e.getKey();
            if (bootKindCovered(kind, liveBare)) {
                continue;
            }
            List<JsonObject> group = e.getValue();
            JsonObject w = group.get(0);
            String modId = field(w, "mod_id");
            for (JsonObject other : group) {
                if (!modId.equals(field(other, "mod_id"))) {
                    modId = "";
                    break;
                }
            }
            int count = group.size();
            if (totals.has(kind) && totals.get(kind).isJsonPrimitive()) {
                try {
                    count = Math.max(count, totals.get(kind).getAsInt());
                } catch (RuntimeException ignored) {
                    // a total that is not a number leaves the sample count
                }
            }
            String title = has(w, "title") ? field(w, "title") : kind;
            String detail = field(w, "detail");
            String sample = field(w, "sample");
            String link = field(w, "link");
            List<String> steps = new ArrayList<>();
            if (!detail.isEmpty()) {
                steps.add(detail);
            }
            if (!sample.isEmpty()) {
                steps.add(say("boot_sample", "sample", sample));
            }
            String page;
            if ("mods".equals(link)) {
                steps.add(say("boot_step_mods"));
                page = "mods";
            } else if ("configs".equals(link)) {
                steps.add(say("boot_step_configs"));
                page = "insights.configs";
            } else {
                steps.add(say("boot_step_logs"));
                page = "logs";
            }
            String named = modId.isEmpty() ? title : say("boot_warn_title", "title", title, "mod", modId);
            String shown = count > 1 ? say("boot_warn_count", "title", named, "n", count) : named;
            String key = "BOOT_WARN:" + kind + (modId.isEmpty() ? "" : ":" + modId);
            JsonObject row = base(key, "boot_warn", "boot", "info", shown, detail);
            row.add("detail", orNull(detail));
            row.add("steps", array(steps));
            row.add("hints", new JsonArray());
            row.add("when", orNull(doneAt));
            row.add("issue_id", JsonNull());
            row.add("metrics", JsonNull());
            row.addProperty("confidence", confidence(steps.size()));
            row.add("sample", orNull(sample));
            link(row, page, "mods".equals(page) ? modId : "");
            out.add(row);
        }
        int i = 0;
        for (JsonElement el : array(startup, "errors")) {
            JsonObject e = el.isJsonObject() ? el.getAsJsonObject() : new JsonObject();
            String modId = has(e, "mod_id") ? field(e, "mod_id") : "unknown";
            String kind = has(e, "kind") ? field(e, "kind") : "mod_error";
            String title = has(e, "title") ? field(e, "title") : kind;
            boolean blocking = truthy(e, "blocking");
            String detail = field(e, "detail");
            List<String> steps = new ArrayList<>();
            if (!detail.isEmpty()) {
                steps.add(detail);
            }
            steps.add(blocking ? say("boot_err_blocking") : say("boot_err_nonblocking"));
            steps.add(say("boot_err_open_mods"));
            JsonObject row = base("BOOT_ERR:" + modId + ":" + kind + ":" + i, "boot_err", "boot",
                    blocking ? "critical" : "warning", say("boot_err_title", "mod", modId, "title", title), detail);
            row.add("detail", orNull(detail));
            row.add("steps", array(steps));
            row.add("hints", new JsonArray());
            row.add("when", orNull(doneAt));
            row.add("issue_id", JsonNull());
            row.add("metrics", JsonNull());
            row.addProperty("confidence", confidence(steps.size()));
            row.add("sample", JsonNull());
            link(row, "mods", modId.isEmpty() || "unknown".equals(modId) ? "" : modId);
            out.add(row);
            i++;
        }
        return out;
    }

    // crash pointer

    private static JsonObject crashRow(JsonObject ops) {
        JsonObject crashes = ops.has("crashes") && ops.get("crashes").isJsonObject()
                ? ops.getAsJsonObject("crashes") : new JsonObject();
        boolean byGroup = crashes.has("unreviewed_groups") && crashes.get("unreviewed_groups").isJsonPrimitive()
                && crashes.get("unreviewed_groups").getAsJsonPrimitive().isNumber();
        long n = (long) number(crashes, byGroup ? "unreviewed_groups" : "unreviewed");
        if (n <= 0) {
            return null;
        }
        // Name the crash the count is about: the newest unreviewed one, not the newest overall.
        JsonObject latest = crashes.has("latest_unreviewed") && crashes.get("latest_unreviewed").isJsonObject()
                ? crashes.getAsJsonObject("latest_unreviewed")
                : crashes.has("latest") && crashes.get("latest").isJsonObject()
                ? crashes.getAsJsonObject("latest") : new JsonObject();
        String label = has(latest, "display_label") ? field(latest, "display_label")
                : byGroup ? say("crash_groups_label") : say("crash_reports_label");
        String title = byGroup ? say("crash_groups_title", "n", n)
                : n == 1 ? say("crash_report_title_one", "n", n) : say("crash_reports_title", "n", n);
        JsonObject row = base("crash:unreviewed", "crash", "crashes", "critical", title, label);
        row.addProperty("detail", say("crash_detail"));
        row.add("steps", new JsonArray());
        row.add("hints", array(List.of(say("crash_hint"))));
        row.add("when", orNull(crashTime(crashes)));
        row.add("issue_id", JsonNull());
        row.add("metrics", JsonNull());
        row.add("confidence", JsonNull());
        row.add("sample", JsonNull());
        JsonObject ticking = latest.has("ticking") && latest.get("ticking").isJsonObject()
                ? latest.getAsJsonObject("ticking") : null;
        copyCommands(row, IssueCopyCommands.fromTicking(ticking));
        link(row, "crashes", "");
        return row;
    }

    /**
     * When the crash happened, not when it was scanned: the newest unreviewed crash's own file time, so an old crash
     * does not look new after every restart. Falls back to the scan time only when no crash time is stored.
     */
    private static String crashTime(JsonObject crashes) {
        long best = 0;
        if (crashes.has("latest_unreviewed") && crashes.get("latest_unreviewed").isJsonObject()) {
            best = epochSeconds(crashes.getAsJsonObject("latest_unreviewed"), "mtime");
        }
        if (best <= 0 && crashes.has("entries") && crashes.get("entries").isJsonArray()) {
            for (JsonElement el : crashes.getAsJsonArray("entries")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject e = el.getAsJsonObject();
                boolean acked = e.has("acknowledged") && e.get("acknowledged").isJsonPrimitive()
                        && e.get("acknowledged").getAsBoolean();
                if (!acked) {
                    best = Math.max(best, epochSeconds(e, "mtime"));
                }
            }
        }
        return best > 0 ? Instant.ofEpochSecond(best).toString() : writtenAt(crashes);
    }

    private static long epochSeconds(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonPrimitive() || !o.get(key).getAsJsonPrimitive().isNumber()) {
            return 0;
        }
        return o.get(key).getAsLong();
    }

    // helpers

    private static JsonObject base(String key, String kind, String source, String severity, String title,
                                   String summary) {
        JsonObject row = new JsonObject();
        row.addProperty("key", key);
        row.addProperty("kind", kind);
        row.addProperty("source", source);
        row.addProperty("severity", severity);
        row.addProperty("title", title);
        row.addProperty("summary", summary);
        row.addProperty("ledger", false);
        row.addProperty("status", "");
        return row;
    }

    private static void copyCommands(JsonObject row, JsonArray commands) {
        if (commands != null && !commands.isEmpty()) {
            row.add("copy_commands", commands);
        }
    }

    private static void link(JsonObject row, String page, String mod) {
        row.add("link", page == null || "none".equals(page) ? JsonNull() : new JsonPrimitive(page));
        row.addProperty("link_mod", mod == null ? "" : mod);
    }

    private static String say(String name, Object... values) {
        return RulebookText.say(TEXT + name, RulebookText.values(values));
    }

    private static String severity(String raw) {
        String s = raw.toLowerCase(Locale.ROOT);
        if (s.equals("critical") || s.equals("error") || s.equals("danger")) {
            return "critical";
        }
        return s.equals("info") ? "info" : "warning";
    }

    /** High at three steps or more, medium at one or two, low at none. */
    private static String confidence(int n) {
        return n >= 3 ? "high" : n >= 1 ? "medium" : "low";
    }

    private static String bare(String keyOrId) {
        return keyOrId.startsWith("issue:") ? keyOrId.substring(6) : keyOrId;
    }

    /** The part of a mod id a rule row key ends with: lower case, a-z, 0-9 and dash only. */
    private static String modSegment(String modId) {
        return modId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-").replaceAll("-{2,}", "-")
                .replaceAll("^-+|-+$", "");
    }

    /** When a block was last written: updated_at, else scanned_at (kept so a cache saved before 1.0 still has a time until its next write). */
    private static String writtenAt(JsonObject block) {
        for (String k : new String[] {"updated_at", "scanned_at"}) {
            String s = field(block, k).trim();
            if (!s.isEmpty() && isDate(s)) {
                return s;
            }
        }
        return "";
    }

    private static boolean isDate(String s) {
        try {
            Instant.parse(s);
            return true;
        } catch (RuntimeException e) {
            try {
                OffsetDateTime.parse(s);
                return true;
            } catch (RuntimeException e2) {
                try {
                    LocalDateTime.parse(s);
                    return true;
                } catch (RuntimeException e3) {
                    return false;
                }
            }
        }
    }

    private static String plain(double d) {
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }

    private static JsonArray array(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    private static JsonArray array(List<String> l) {
        JsonArray a = new JsonArray();
        l.forEach(a::add);
        return a;
    }

    private static List<String> strings(JsonElement e) {
        List<String> out = new ArrayList<>();
        if (e != null && e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) {
                if (x.isJsonPrimitive()) {
                    out.add(x.getAsString());
                }
            }
        }
        return out;
    }

    private static boolean has(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() && o.get(k).getAsJsonPrimitive().isString();
    }

    private static boolean truthy(JsonObject o, String k) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull()) {
            return false;
        }
        if (e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                return p.getAsDouble() != 0;
            }
            return !p.getAsString().isEmpty();
        }
        return true;
    }

    private static double number(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : 0;
    }

    private static String field(JsonObject o, String k) {
        return field(o, k, "");
    }

    private static String field(JsonObject o, String k, String fallback) {
        return Json.str(o, k, fallback);
    }

    private static String firstNonEmpty(String... v) {
        for (String s : v) {
            if (s != null && !s.isEmpty()) {
                return s;
            }
        }
        return "";
    }

    private static JsonElement JsonNull() {
        return com.google.gson.JsonNull.INSTANCE;
    }

    private static JsonElement orNull(String s) {
        return s == null || s.isEmpty() ? JsonNull() : new JsonPrimitive(s);
    }
}
