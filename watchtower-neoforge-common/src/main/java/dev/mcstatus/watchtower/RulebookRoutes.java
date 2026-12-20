package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpExchange;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.intel.IntelligencePackFields;
import dev.mcstatus.watchtower.core.ops.DetectorCheckCatalog;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.LimitDef;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.LoadedSources;
import dev.mcstatus.watchtower.core.rulebook.RebuildInputs;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RuleListing;
import dev.mcstatus.watchtower.core.rulebook.RulePauses;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookSources;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.rulebook.Switches;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.rulebook.RulebookKeys;
import dev.mcstatus.watchtower.core.update.RulebookBodies;
import dev.mcstatus.watchtower.core.update.RulebookBodySource;
import dev.mcstatus.watchtower.core.update.RulebookUpdate;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.http.Access;
import dev.mcstatus.watchtower.http.Request;
import dev.mcstatus.watchtower.http.Route;
import dev.mcstatus.watchtower.http.Upload;
import dev.mcstatus.watchtower.http.routes.Deps;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * The three rulebook routes: the source summary, the rule list and the on/off switch. The logic works on a
 * {@link Context} and returns a {@link Result}, so tests run it without a server; {@code DashboardHttpServer}
 * only does the login check, the same-site check and the HTTP plumbing.
 *
 * <p>The switch route writes the {@code rulebook_switches} section of the bound state store. A built-in rule that
 * belongs to a check group is switched by the group's own {@code watchtower.conf} key instead: that one line is
 * written, and audited as {@code conf_line_written}. The update routes write their own conf keys the same way.
 */
public final class RulebookRoutes {

    static final String PATH_SUMMARY = "/api/rulebook";
    static final String PATH_RULES = "/api/rulebook/rules";
    static final String PATH_SWITCH = "/api/rulebook/rules/switch";
    static final String PATH_UPDATE = "/api/rulebook/update";
    static final String PATH_LIMITS = "/api/rulebook/limits";

    static final String BAD_REQUEST = "WatchTower could not read that request.";
    static final String NO_SUCH_RULE = "No rule with that id.";
    static final String NEEDS_NEWER = "This rule needs a newer WatchTower.";
    static final String SAVE_FAILED = "WatchTower could not save the switch. Nothing was changed.";

    /** Most messages one source shows; the rest are counted in {@code diagnostics} only. */
    static final int MAX_MESSAGES = 20;

    private static final String SECTION = "rulebook_switches";

    private RulebookRoutes() {
    }

    /**
     * Everything a request needs, built per request.
     *
     * @param serverDir  the server folder, where the rule sources live
     * @param confPath   {@code watchtower.conf}; read for the pack switches, never written
     * @param service    the live rulebook, swapped after a switch
     * @param state      the bound state store, one engine at a time
     * @param ops        the bound ops store, read for the last time a rule matched
     * @param modVersion this WatchTower's version
     */
    public record Context(Path serverDir, Path confPath, RulebookService service, StateStore state, OpsStore ops,
                   String modVersion) {
    }

    /** A status code and a JSON body; an error body is {@code {"error": "..."}}. */
    record Result(int status, JsonObject body) {
        static Result ok(JsonObject body) {
            return new Result(200, body);
        }

        static Result error(int status, String copy) {
            JsonObject o = new JsonObject();
            o.add("error", new JsonPrimitive(copy));
            return new Result(status, o);
        }
    }

    static boolean handles(String path) {
        return PATH_SUMMARY.equals(path) || PATH_RULES.equals(path) || PATH_SWITCH.equals(path)
                || PATH_UPDATE.equals(path) || PATH_LIMITS.equals(path);
    }

    static Result handle(String method, String path, JsonObject body, SessionManager.SessionState session,
                         Context ctx) {
        return handle(method, path, body, session, ctx, "");
    }

    /** Same as above; {@code ip} goes into the audit rows. */
    static Result handle(String method, String path, JsonObject body, SessionManager.SessionState session,
                         Context ctx, String ip) {
        boolean get = "GET".equalsIgnoreCase(method);
        boolean post = "POST".equalsIgnoreCase(method);
        switch (path) {
            case PATH_SUMMARY:
                return get ? summary(ctx) : Result.error(405, "Method not allowed");
            case PATH_RULES:
                return get ? rules(ctx) : Result.error(405, "Method not allowed");
            case PATH_SWITCH:
                return post ? switchRule(body, session, ctx, ip) : Result.error(405, "Method not allowed");
            case PATH_LIMITS:
                return get ? limits(ctx) : Result.error(405, "Method not allowed");
            case PATH_UPDATE:
                return post ? update(body, session, ctx, ip) : Result.error(405, "Method not allowed");
            default:
                return Result.error(404, "Not found");
        }
    }

    // ------------------------------------------------------------------ GET /api/rulebook

    static Result summary(Context ctx) {
        LoadedSources loaded = load(ctx);
        Switches switches = RulebookSources.switchesFrom(ctx.state());
        Map<String, Long> paused = RulePauses.now();
        List<RuleListing> rows = RulebookSources.listing(loaded, switches, readConf(ctx), paused);
        JsonObject out = new JsonObject();
        out.addProperty("merged_version", ctx.service().current().version());
        JsonArray sources = new JsonArray();
        sources.add(sourceRow(Source.BUILTIN, loaded.builtin(), RulebookRuntime.confOldIdNotices()));
        sources.add(sourceRow(Source.OFFICIAL, loaded.official(), List.of()));
        out.add("sources", sources);
        out.addProperty("switched_off", switchedOff(switches, rows));
        out.addProperty("paused", rows.stream().filter(r -> r.on() && paused.containsKey(r.id())).count());
        out.addProperty("needs_newer", rows.stream().filter(RuleListing::needsNewer).count());
        out.add("update", updateObject(ctx));
        return Result.ok(out);
    }

    /**
     * One source. The watchtower.conf notices about renamed ids go in the built-in row: the old ids came from
     * the built-in book, and that row is always there.
     */
    private static JsonObject sourceRow(Source source, LoadResult result, List<String> extraNotices) {
        JsonObject o = new JsonObject();
        o.addProperty("source", source.name().toLowerCase(Locale.ROOT));
        String version = result.book().version();
        if (version == null || version.isBlank()) {
            o.add("version", com.google.gson.JsonNull.INSTANCE);
        } else {
            o.addProperty("version", version);
        }
        o.addProperty("rules", result.book().rules().size());
        o.addProperty("diagnostics", result.diagnostics().size());
        JsonArray messages = new JsonArray();
        List<String> lines = new ArrayList<>(extraNotices);
        for (Diagnostic d : result.diagnostics()) {
            lines.add(plain(d));
        }
        for (int i = 0; i < lines.size() && i < MAX_MESSAGES; i++) {
            messages.add(lines.get(i));
        }
        o.add("messages", messages);
        return o;
    }

    private static String plain(Diagnostic d) {
        StringBuilder sb = new StringBuilder();
        if (d.file() != null && !d.file().isBlank()) {
            sb.append(d.file());
            if (d.line() > 0) {
                sb.append(" line ").append(d.line());
            }
            sb.append(": ");
        }
        sb.append(d.message());
        return sb.toString();
    }

    /** Switched-off rules that exist in a source. Switches for ids nobody knows are counted apart. */
    private static int switchedOff(Switches switches, List<RuleListing> rows) {
        int n = 0;
        for (RuleListing r : rows) {
            if (switches.isOff(r.id())) {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ GET /api/rulebook/limits

    /** The limits the Desk shows, with the number the live resolver gives now and where it came from. */
    static Result limits(Context ctx) {
        var snap = ctx.service().snapshot();
        LimitResolver resolver = snap.resolver();
        JsonArray rows = new JsonArray();
        for (Map.Entry<String, LimitDef> e : snap.book().limitDefs().entrySet()) {
            if (!e.getValue().display()) {
                continue;
            }
            double value = resolver.value(e.getKey());
            if (Double.isNaN(value)) {
                continue;
            }
            JsonObject row = new JsonObject();
            row.addProperty("name", e.getKey());
            row.addProperty("value", value);
            row.addProperty("source", resolver.source(e.getKey()).word());
            rows.add(row);
        }
        JsonObject out = new JsonObject();
        out.add("limits", rows);
        return Result.ok(out);
    }

    // ------------------------------------------------------------------ GET /api/rulebook/rules

    static Result rules(Context ctx) {
        LoadedSources loaded = load(ctx);
        Switches switches = RulebookSources.switchesFrom(ctx.state());
        List<RuleListing> rows = RulebookSources.listing(loaded, switches, readConf(ctx), RulePauses.now());
        Map<String, String> lastMatched = lastMatched(ctx);
        JsonObject out = new JsonObject();
        JsonArray arr = new JsonArray();
        for (RuleListing r : rows) {
            arr.add(row(r, lastMatched.get(r.id())));
        }
        out.add("rules", arr);
        out.add("unknown_switches", unknownSwitches(switches, rows));
        JsonObject groups = new JsonObject();
        WatchtowerConf conf = readConf(ctx);
        groups.add("detector_checks", DetectorCheckCatalog.toJson(conf.present()));
        JsonArray packSwitches = new JsonArray();
        List<String> keys = new ArrayList<>(IntelligencePackFields.KNOWN_SWITCHES);
        java.util.Collections.sort(keys);
        for (String key : keys) {
            JsonObject p = new JsonObject();
            p.addProperty("key", key);
            p.addProperty("on", confOn(conf, key));
            packSwitches.add(p);
        }
        groups.add("pack_switches", packSwitches);
        out.add("groups", groups);
        return Result.ok(out);
    }

    private static JsonObject row(RuleListing r, String lastMatchedAt) {
        JsonObject o = new JsonObject();
        o.addProperty("id", r.id());
        o.addProperty("title", r.title());
        o.addProperty("source", r.source().name().toLowerCase(Locale.ROOT));
        o.addProperty("version", r.version() == null || r.version().isBlank() ? null : r.version());
        o.addProperty("shows_on", r.showsOn());
        o.addProperty("on", r.on());
        o.addProperty("needs_newer", r.needsNewer());
        o.addProperty("waiting_for_data", r.waitingForData());
        o.addProperty("replaced_by", r.replacedBy());
        o.addProperty("note", r.note());
        o.addProperty("last_matched_at", lastMatchedAt);
        return o;
    }

    private static JsonArray unknownSwitches(Switches switches, List<RuleListing> rows) {
        Set<String> known = new LinkedHashSet<>();
        rows.forEach(r -> known.add(r.id()));
        List<String> ids = new ArrayList<>();
        for (String id : switches.byRuleId().keySet()) {
            if (!known.contains(id)) {
                ids.add(id);
            }
        }
        java.util.Collections.sort(ids);
        JsonArray out = new JsonArray();
        ids.forEach(out::add);
        return out;
    }

    /**
     * The newest time each rule id showed up: an {@code issues_live} row whose id or key is the rule id
     * ({@code last_seen}). No store keeps when a crash rule matched, so crash rules stay null.
     */
    private static Map<String, String> lastMatched(Context ctx) {
        Map<String, Instant> newest = new LinkedHashMap<>();
        Map<String, String> text = new LinkedHashMap<>();
        try {
            JsonElement live = ctx.ops() == null ? null : ctx.ops().readSection(IssuesLiveSchema.ISSUES_LIVE);
            if (live != null && live.isJsonArray()) {
                for (JsonElement el : live.getAsJsonArray()) {
                    if (el.isJsonObject()) {
                        JsonObject o = el.getAsJsonObject();
                        String seen = Json.str(o, IssuesLiveSchema.LAST_SEEN, "");
                        note(newest, text, Json.str(o, IssuesLiveSchema.ID, ""), seen);
                        note(newest, text, Json.str(o, IssuesLiveSchema.KEY, ""), seen);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // no ops data: the column stays empty
        }
        return text;
    }

    private static void note(Map<String, Instant> newest, Map<String, String> text, String id, String when) {
        if (id.isBlank() || when.isBlank()) {
            return;
        }
        Instant at;
        try {
            at = java.time.OffsetDateTime.parse(when).toInstant();
        } catch (RuntimeException notOffset) {
            try {
                at = Instant.parse(when);
            } catch (RuntimeException notInstant) {
                return;
            }
        }
        Instant old = newest.get(id);
        if (old == null || at.isAfter(old)) {
            newest.put(id, at);
            text.put(id, when);
        }
    }

    private static WatchtowerConf readConf(Context ctx) {
        try {
            return ctx.confPath() == null
                    ? WatchtowerConf.empty()
                    : WatchtowerConfStore.forConfFile(ctx.confPath()).currentFresh();
        } catch (RuntimeException e) {
            return WatchtowerConf.empty();
        }
    }

    /** A missing or blank key takes the key default, like {@link DetectorCheckCatalog}. */
    private static boolean confOn(WatchtowerConf conf, String key) {
        String raw = conf.raw(key).orElse(null);
        return dev.mcstatus.watchtower.core.config.ConfSwitch.onNamed(raw, key);
    }

    // ------------------------------------------------------------------ POST /api/rulebook/rules/switch

    private static Result switchRule(JsonObject body, SessionManager.SessionState session, Context ctx, String ip) {
        if (body == null || !body.has("id") || !body.get("id").isJsonPrimitive()
                || !body.get("id").getAsJsonPrimitive().isString() || body.get("id").getAsString().isBlank()
                || !body.has("on")) {
            return Result.error(400, BAD_REQUEST);
        }
        String id = body.get("id").getAsString().trim();
        JsonElement onEl = body.get("on");
        Boolean on;
        if (onEl.isJsonNull()) {
            on = null;
        } else if (onEl.isJsonPrimitive() && onEl.getAsJsonPrimitive().isBoolean()) {
            on = onEl.getAsBoolean();
        } else {
            return Result.error(400, BAD_REQUEST);
        }
        // The state batch holds the path lock. SWITCH_LOCK only keeps write, rebuild and swap together (see its note).
        LoadedSources loaded = load(ctx);
        Switches before = RulebookSources.switchesFrom(ctx.state());
        List<RuleListing> rows = RulebookSources.listing(loaded, before, readConf(ctx));
        RuleListing current = rows.stream().filter(r -> r.id().equals(id)).findFirst().orElse(null);
        if (current == null) {
            if (on == null && before.byRuleId().containsKey(id)) {
                return clear(id, before, session, ctx, ip);
            }
            return Result.error(404, NO_SUCH_RULE);
        }
        if (on == null) {
            return Result.error(400, BAD_REQUEST);
        }
        if (on && current.needsNewer()) {
            return Result.error(409, NEEDS_NEWER);
        }
        String group = builtinGroup(loaded, current);
        if (!group.isEmpty()) {
            // The conf key stays the switch: one line, applied on the next scan, no restart.
            if (!writeKey(ctx, group, on ? "true" : "false", session, ip)) {
                return Result.error(500, CONF_FAILED);
            }
            RuleListing now = RulebookSources.listing(loaded, before, readConf(ctx)).stream()
                    .filter(r -> r.id().equals(id)).findFirst().orElse(current);
            return Result.ok(row(now, lastMatched(ctx).get(id)));
        }
        Map<String, Boolean> next = new LinkedHashMap<>(before.byRuleId());
        if (on) {
            next.remove(id);
        } else {
            next.put(id, Boolean.FALSE);
        }
        JsonObject entry = on ? null
                : Switches.entry(false, java.time.OffsetDateTime.now().toString(), session.username());
        synchronized (SWITCH_LOCK) {
            if (!write(ctx, id, entry)) {
                return Result.error(500, SAVE_FAILED);
            }
            rebuild(ctx, loaded);
        }
        DashboardAudit.record("rule_switched", session, id, on ? "on" : "off", ip);
        Switches after = new Switches(next);
        RuleListing now = RulebookSources.listing(loaded, after, readConf(ctx)).stream()
                .filter(r -> r.id().equals(id)).findFirst().orElse(current);
        return Result.ok(row(now, lastMatched(ctx).get(id)));
    }

    /** The check-group conf key of this row's built-in rule, or empty when it is not one (or an admin rule won). */
    private static String builtinGroup(LoadedSources loaded, RuleListing row) {
        if (row.source() != Source.BUILTIN) {
            return "";
        }
        for (Rule r : loaded.builtin().book().rules()) {
            if (r.id().equals(row.id())) {
                return r.group();
            }
        }
        return "";
    }

    private static Result clear(String id, Switches before, SessionManager.SessionState session, Context ctx,
                                String ip) {
        synchronized (SWITCH_LOCK) {
            if (!write(ctx, id, null)) {
                return Result.error(500, SAVE_FAILED);
            }
            rebuild(ctx, load(ctx));
        }
        DashboardAudit.record("rule_switch_cleared", session, id, "cleared", ip);
        JsonObject out = new JsonObject();
        out.addProperty("id", id);
        out.addProperty("cleared", true);
        return Result.ok(out);
    }

    /**
     * Sets or removes one entry in the switches section of the bound state store. Other entries and the rest
     * of the document are kept; an empty section is removed.
     */
    private static boolean write(Context ctx, String id, JsonObject entry) {
        // The batch works by path because a store has no batch of its own. In production ctx.state() is the view of
        // this same path (contextFor), so reads through the context and this write reach the same file.
        try {
            dev.mcstatus.watchtower.core.report.state.StateManager.batch(WatchtowerPaths.statePath(ctx.serverDir()), e -> {
                JsonObject doc = e.document();
                JsonObject section = doc.has(SECTION) && doc.get(SECTION).isJsonObject()
                        ? doc.getAsJsonObject(SECTION) : new JsonObject();
                JsonObject before = section.deepCopy();
                if (entry == null) {
                    section.remove(id);
                } else {
                    section.add(id, entry);
                }
                if (section.equals(before)) {
                    e.skipWrite();
                    return;
                }
                if (section.size() == 0) {
                    doc.remove(SECTION);
                } else {
                    doc.add(SECTION, section);
                }
            });
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Builds the live book again from what was just loaded and the switches just saved, and swaps it in. */
    private static void rebuild(Context ctx, LoadedSources loaded) {
        dev.mcstatus.watchtower.core.rulebook.Rulebook next = RulebookSources.mergeWith(loaded, null, ctx.state(),
                new RebuildInputs(RulebookUpdate.officialEnabled(ctx.serverDir()), Map.of()));
        Runnable pause = beforeSwapForTest;
        if (pause != null) {
            pause.run();
        }
        ctx.service().swap(next);
    }

    /**
     * Held from the state write to the swap of the live book. Without it, two switches at once can read the state
     * one after the other but swap in the other order, and the live book then misses a switch the file has. It is
     * not the state path lock: the batch takes that lock inside, and nothing takes this one while holding it.
     */
    private static final Object SWITCH_LOCK = new Object();

    /** Test seam: runs after the new book is built and before it is swapped in. Null in production. */
    static volatile Runnable beforeSwapForTest;

    private static LoadedSources load(Context ctx) {
        InputStream builtin = RulebookService.builtinResourceStream();
        // The same keys the update step checks a download with (R15 T13, D19).
        List<byte[]> keys = keysForTest;
        return RulebookSources.load(ctx.serverDir(), builtin, ctx.modVersion(),
                keys != null ? keys : RulebookKeys.fromClasspath());
    }

    // ------------------------------------------------------------------ POST /api/rulebook/update

    /** Test seam: builds the body source for "check" from the User-Agent. Null in production (real HTTPS). */
    static volatile Function<String, RulebookBodySource> bodySourceForTest;
    /** Test seam: the public keys that check signatures. Null in production (the keys in the jar). */
    static volatile List<byte[]> keysForTest;

    static final String BAD_PIN = "A pinned version can only use letters, numbers, dots, dashes, plus signs and underscores.";
    private static final java.util.regex.Pattern PIN_OK = java.util.regex.Pattern.compile("[A-Za-z0-9._+-]{1,64}");

    private static RulebookUpdate.Handles handles(Context ctx) {
        List<byte[]> keys = keysForTest;
        return new RulebookUpdate.Handles(ctx.serverDir(), ctx.service(), ctx.state(), ctx.ops(),
                RulebookService::builtinResourceStream, keys != null ? keys : RulebookKeys.fromClasspath(),
                ctx.modVersion());
    }

    /**
     * Called by the settings route right after it wrote a rulebook key to watchtower.conf. Rebuilds the live
     * book from the conf as it now stands and fixes the "Loaded" line to match.
     */
    public static void reloadAfterSettings(Context ctx) {
        RulebookUpdate.reload(handles(ctx));
    }

    private static RulebookBodySource bodySource(Context ctx) {
        String agent = "WatchTower/" + ctx.modVersion();
        Function<String, RulebookBodySource> seam = bodySourceForTest;
        return seam != null ? seam.apply(agent) : RulebookBodies.lazy(agent);
    }

    private static Result update(JsonObject body, SessionManager.SessionState session, Context ctx, String ip) {
        String action = body != null && body.has("action") && body.get("action").isJsonPrimitive()
                && body.get("action").getAsJsonPrimitive().isString()
                ? body.get("action").getAsString().trim() : "";
        switch (action) {
            case "check":
                return check(session, ctx, ip);
            case "builtin":
            case "official":
                return writeSource(action, session, ctx, ip);
            case "pin":
                return pin(body, session, ctx, ip);
            case "rollback":
                return rollback(session, ctx, ip);
            default:
                return Result.error(400, BAD_REQUEST);
        }
    }

    private static Result check(SessionManager.SessionState session, Context ctx, String ip) {
        RulebookUpdate.Handles h = handles(ctx);
        Instant now = Instant.now();
        Path imported = WatchtowerFiles.rulebookImport(ctx.serverDir());
        boolean hadPair = Files.isRegularFile(imported.resolve("rulebook.json.gz"))
                && Files.isRegularFile(imported.resolve("rulebook.json.gz.sig"));
        RulebookUpdate.Attempt a = RulebookUpdate.importLocal(h, now);
        // An accepted import moves the pair out of import/, so a pair that is gone means a book went in.
        boolean imported_ = hadPair && !Files.isRegularFile(imported.resolve("rulebook.json.gz"));
        if (!imported_) {
            a = RulebookUpdate.attempt(h, now, bodySource(ctx));
        }
        DashboardAudit.record("rulebook_update", session, "check", a.result() + ": " + a.reason(), ip);
        JsonObject out = updateObject(ctx);
        out.addProperty("result", a.result());
        out.addProperty("applied", a.applied());
        return Result.ok(out);
    }

    private static Result writeSource(String value, SessionManager.SessionState session, Context ctx, String ip) {
        if (!writeKey(ctx, RulebookUpdate.SOURCE_KEY, value, session, ip)) {
            return Result.error(500, CONF_FAILED);
        }
        RulebookUpdate.reload(handles(ctx));
        DashboardAudit.record("rulebook_update", session, value, "ok", ip);
        return okResult(ctx);
    }

    private static Result pin(JsonObject body, SessionManager.SessionState session, Context ctx, String ip) {
        if (body == null || !body.has("version") || !body.get("version").isJsonPrimitive()
                || !body.get("version").getAsJsonPrimitive().isString()) {
            return Result.error(400, BAD_REQUEST);
        }
        String version = body.get("version").getAsString().trim();
        if (!version.isEmpty() && !PIN_OK.matcher(version).matches()) {
            return Result.error(400, BAD_PIN);
        }
        if (!writeKey(ctx, RulebookUpdate.PIN_KEY, version, session, ip)) {
            return Result.error(500, CONF_FAILED);
        }
        DashboardAudit.record("rulebook_update", session, "pin", version.isEmpty() ? "cleared" : version, ip);
        return okResult(ctx);
    }

    private static Result rollback(SessionManager.SessionState session, Context ctx, String ip) {
        RulebookUpdate.Attempt a = RulebookUpdate.rollback(handles(ctx), Instant.now());
        boolean good = "ok".equals(a.result()) && a.version() != null && !a.version().isBlank();
        if (!good) {
            DashboardAudit.append(AuditEvent.of("rulebook_rollback", session.username(), session.accountId(),
                    session.role(), "rollback", a.reason(), ip, AuditEvent.FAILED));
            JsonObject out = updateObject(ctx);
            out.addProperty("last_reason", a.reason());
            out.addProperty("result", "failed");
            out.addProperty("applied", false);
            return Result.ok(out);
        }
        // Without the pin the next daily check would fetch the newer book and undo the rollback.
        String restored = a.version();
        boolean pinned = PIN_OK.matcher(restored).matches()
                && writeKey(ctx, RulebookUpdate.PIN_KEY, restored, session, ip);
        DashboardAudit.record("rulebook_rollback", session, "rollback",
                "Restored " + restored + (pinned ? " and pinned it" : " but could not pin it"), ip);
        JsonObject out = updateObject(ctx);
        out.addProperty("result", a.result());
        out.addProperty("applied", a.applied());
        out.addProperty("last_reason", pinned
                ? "Restored " + restored + " and pinned updates to it."
                : "Restored " + restored + ", but the pin could not be saved. "
                        + "The next daily check may install the newer rulebook again.");
        return Result.ok(out);
    }

    static final String CONF_FAILED = "WatchTower could not save watchtower.conf. Nothing was changed.";

    /** One key, one write, one {@code conf_line_written} row naming the key and the new value. */
    private static boolean writeKey(Context ctx, String key, String value, SessionManager.SessionState session,
                                    String ip) {
        try {
            WatchtowerConfStore.forConfFile(ctx.confPath())
                    .update(text -> WatchtowerConfWriter.upsertLine(text, key, value));
        } catch (IOException | RuntimeException e) {
            return false;
        }
        DashboardAudit.record("conf_line_written", session, key + "=" + value, null, ip);
        return true;
    }

    private static Result okResult(Context ctx) {
        JsonObject out = updateObject(ctx);
        out.addProperty("result", "ok");
        return Result.ok(out);
    }

    /**
     * The twelve keys of {@code update}. Absent values are JSON null. Source comes from the conf the loader
     * reads, so it is always {@code official} or {@code builtin}.
     */
    static JsonObject updateObject(Context ctx) {
        WatchtowerConf conf = readConf(ctx);
        JsonObject st = readStatus(ctx);
        JsonObject o = new JsonObject();
        o.addProperty("updates_enabled", "on".equalsIgnoreCase(conf.raw(RulebookUpdate.UPDATES_KEY).orElse(dev.mcstatus.watchtower.core.config.ConfKeys.RULEBOOK_UPDATES.defaultValue()).strip()));
        o.addProperty("source", RulebookUpdate.officialEnabled(ctx.serverDir()) ? "official" : "builtin");
        String pin = conf.raw(RulebookUpdate.PIN_KEY).orElse("").strip();
        o.addProperty("pin", pin.isEmpty() ? null : pin);
        for (String k : List.of("loaded_version", "loaded_at", "current_version", "previous_version",
                "last_check_at", "last_result", "last_reason", "import_result", "import_reason")) {
            o.addProperty(k, statusText(st, k));
        }
        o.addProperty("last_reason_code", reasonCode(statusText(st, "last_reason")));
        return o;
    }

    /**
     * A code the Desk can read instead of a sentence. {@code not_published} means the host answered 404: no rulebook
     * has been put up for this version yet, which is not a failure. Anything else is null.
     */
    static String reasonCode(String reason) {
        if (reason == null) {
            return null;
        }
        String notPublished = RulebookText.say("text.outbound.rulebook_status", RulebookText.values("code", "404"));
        return reason.strip().equals(notPublished) ? "not_published" : null;
    }

    private static JsonObject readStatus(Context ctx) {
        try {
            Path p = WatchtowerFiles.rulebookStatus(ctx.serverDir());
            if (Files.isRegularFile(p)) {
                JsonElement e = com.google.gson.JsonParser.parseString(Files.readString(p));
                if (e.isJsonObject()) {
                    return e.getAsJsonObject();
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // no readable status: every field is null
        }
        return new JsonObject();
    }

    private static String statusText(JsonObject st, String key) {
        JsonElement e = st.get(key);
        if (e == null || !e.isJsonPrimitive()) {
            return null;
        }
        String s = e.getAsString();
        return s.isBlank() ? null : s;
    }

    // ------------------------------------------------------------------ HTTP plumbing

    static List<Route> routes(Deps deps) {
        return List.of(
                new Route("/api/rulebook", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, RulebookRoutes::handleSummary),
                new Route("/api/rulebook/rules", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, RulebookRoutes::handleRules),
                new Route("/api/rulebook/limits", Set.of("GET"), Access.FULL_SESSION, null, 0, Upload.NONE,
                        false, false, true, false, RulebookRoutes::handleLimits),
                new Route("/api/rulebook/rules/switch", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.SMALL, Upload.NONE,
                        true, true, true, false, RulebookRoutes::handleSwitch),
                new Route("/api/rulebook/update", Set.of("POST"), Access.FULL_SESSION, null, RequestBodies.SMALL, Upload.NONE,
                        true, true, true, false, RulebookRoutes::handleUpdate));
    }

    private static void handleSummary(Request req) throws IOException {
        serveRequest(req);
    }

    private static void handleRules(Request req) throws IOException {
        serveRequest(req);
    }

    private static void handleLimits(Request req) throws IOException {
        serveRequest(req);
    }

    private static void handleSwitch(Request req) throws IOException {
        serveRequest(req);
    }

    private static void handleUpdate(Request req) throws IOException {
        serveRequest(req);
    }

    private static void serveRequest(Request req) throws IOException {
        if (req.server() == null) {
            DashboardHttpServer.send(req.exchange(), 503, "text/plain", "Server not ready");
            return;
        }
        serve(req.exchange(), contextFor(req.server()), req.body());
    }

    /** The context for one request or reload on this server. Holds stores for the call only (D31). */
    public static Context contextFor(ServerContext serverContext) {
        Path serverDir = serverContext.serverDirectory().toAbsolutePath();
        return new Context(serverDir, WatchtowerPaths.confPath(serverDir),
                RulebookRuntime.service(), StorageHandles.stateView(WatchtowerPaths.statePath(serverContext)),
                StorageHandles.opsStoreForServer(serverContext.serverDirectory()), serverContext.modVersion());
    }

    /** Runs a route for a request that already passed the login and write gate. */
    static void serve(HttpExchange ex, Context ctx, byte[] bytes) throws IOException {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        JsonObject body = null;
        if ("POST".equalsIgnoreCase(method)) {
            if (!DashboardAuthHttp.isSameSiteJson(ex)) {
                send(ex, Result.error(403, RulebookText.say("text.common.refusal_cross_site", RulebookText.values())));
                return;
            }
            try {
                String raw = new String(bytes == null ? new byte[0] : bytes, java.nio.charset.StandardCharsets.UTF_8);
                body = new com.google.gson.Gson().fromJson(raw, JsonObject.class);
            } catch (RuntimeException unreadable) {
                body = null;
            }
        }
        Result r = handle(method, path, body, DashboardAuthHttp.sessionOf(ex), ctx, DashboardAuthHttp.clientIp(ex));
        send(ex, r);
    }

    /** Like {@code DashboardAuthHttp.sendJson}, but keeps null members: the Desk reads {@code replaced_by: null}. */
    private static void send(HttpExchange ex, Result r) throws IOException {
        byte[] bytes = WITH_NULLS.toJson(r.body()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        com.sun.net.httpserver.Headers h = ex.getResponseHeaders();
        DashboardAuthHttp.applySecurityHeaders(h);
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(r.status(), bytes.length);
        try (java.io.OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static final com.google.gson.Gson WITH_NULLS = new com.google.gson.GsonBuilder().serializeNulls().create();
}
