package dev.mcstatus.watchtower.core.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Merges conf {@code issue_suppressions} with {@code state.json} suppressed_issues (CA-27).
 * Filters Issues queue only — never crash groups (G-05 safe).
 */
public final class IssueSuppressionStore {

    private final Set<String> confIds;
    private final Pattern confRegex;
    private final List<Suppression> stateEntries;
    private final Path statePath;
    /** New id (lower case) to the old id it replaced. Only the watchtower.conf entries are read through it. */
    private final Map<String, String> newToOld;
    /** True when the state file could not be read, so the admin's mutes are unknown this pass. */
    private final boolean stateReadFailed;

    public record Suppression(String id, String at, String by) {
        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            if (at != null) {
                o.addProperty("at", at);
            }
            if (by != null) {
                o.addProperty("by", by);
            }
            return o;
        }
    }

    private IssueSuppressionStore(
            Set<String> confIds,
            Pattern confRegex,
            List<Suppression> stateEntries,
            Path statePath,
            Map<String, String> newToOld,
            boolean stateReadFailed
    ) {
        this.stateReadFailed = stateReadFailed;
        this.confIds = Set.copyOf(confIds);
        this.confRegex = confRegex;
        this.stateEntries = List.copyOf(stateEntries);
        this.statePath = statePath;
        this.newToOld = Map.copyOf(newToOld);
    }

    public static IssueSuppressionStore load(Path statePath, String confCsv, String confRegex) {
        Set<String> ids = parseCsv(confCsv);
        Pattern pat = null;
        if (confRegex != null && !confRegex.isBlank()) {
            try {
                pat = Pattern.compile(confRegex, Pattern.CASE_INSENSITIVE);
            } catch (PatternSyntaxException ignored) {
                pat = null;
            }
        }
        List<Suppression> state = new ArrayList<>();
        boolean readFailed = false;
        if (statePath != null) {
            try {
                JsonArray arr = StateManager.getSuppressedIssues(statePath);
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject o = el.getAsJsonObject();
                    String id = o.has("id") ? o.get("id").getAsString() : null;
                    if (id == null || id.isBlank()) {
                        continue;
                    }
                    state.add(new Suppression(
                            id,
                            o.has("at") ? o.get("at").getAsString() : null,
                            o.has("by") ? o.get("by").getAsString() : "operator"
                    ));
                }
            } catch (Exception e) {
                // Soft-fail: no state mutes this pass, and the store says so, so nothing acts on their absence.
                readFailed = true;
                state.clear();
            }
        }
        return new IssueSuppressionStore(ids, pat, state, statePath, Map.of(), readFailed);
    }

    /**
     * A copy that also treats a renamed check as muted when watchtower.conf mutes the id it replaced.
     * The conf file is not changed. Keys are the new ids, values the old ids.
     */
    public IssueSuppressionStore withAliases(Map<String, String> newToOld) {
        Map<String, String> lower = new HashMap<>();
        if (newToOld != null) {
            newToOld.forEach((n, o) -> {
                if (n != null && o != null) {
                    lower.put(n.trim().toLowerCase(Locale.ROOT), o.trim());
                }
            });
        }
        return new IssueSuppressionStore(confIds, confRegex, stateEntries, statePath, lower, stateReadFailed);
    }

    /**
     * True when the state file could not be read. The admin's mutes are then unknown, not absent: a caller must
     * not lift a mute on that.
     */
    public boolean stateReadFailed() {
        return stateReadFailed;
    }

    public static final String BY_CONF = "conf";
    public static final String BY_ADMIN = "admin";

    /** True when watchtower.conf (the id list or the regex) names this id. State suppressions are not looked at. */
    public boolean confMutes(String issueId) {
        if (issueId == null || issueId.isBlank()) {
            return false;
        }
        String id = issueId.trim();
        for (String c : confIds) {
            if (c.equalsIgnoreCase(id)) {
                return true;
            }
        }
        return confRegex != null && confRegex.matcher(id).find();
    }

    /** The conf regex, tested against the fixed old ids that moved to this key (R11): the conf is never rewritten. */
    private boolean confRegexMutesLegacyId(String id) {
        if (confRegex == null) {
            return false;
        }
        for (String old : IssueIdMoves.legacyIds(id)) {
            if (confRegex.matcher(old).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * R44 and R11: a conf id written for an old join-clinic row (one per player), an old ranked mod id or an old
     * issue id still mutes the key it moved to. Many old ids can map to one new key, and one old id can map to
     * two (DISK_HIGH is the disk jump and the 85 percent check). A pattern id such as
     * {@code WORLD_PRESSURE:item_storm:minecraft:overworld} maps to its one new key. The conf file is not changed.
     * A regex is also tested against the old ids that moved to the key: the fixed ones here, and for a row with an
     * entity the exact old key the row holds in {@code legacy_key} (see {@link #mutedBy(String, String)}).
     */
    private boolean confMutesMovedKey(String id) {
        for (String c : confIds) {
            String start = IssueKeyMoves.legacyTarget(c).orElse(c);
            if (!start.equals(c) && start.equalsIgnoreCase(id)) {
                return true;
            }
            for (String moved : IssueIdMoves.newKeys(start)) {
                if (moved.equalsIgnoreCase(id)) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean isSuppressed(String issueId) {
        return !mutedBy(issueId).isEmpty();
    }

    /**
     * Who mutes this id right now: {@code "conf"} when watchtower.conf does (list, regex, an alias or a moved
     * key), {@code "admin"} when only state.json does, {@code ""} when nobody does. Conf wins when both do.
     */
    public String mutedBy(String issueId) {
        return mutedBy(issueId, "");
    }

    /**
     * Same as {@link #mutedBy(String)}, and a row that holds the exact old key it moved from also lets the conf
     * regex and the conf id list match that old key. This is the exact route: nothing is rebuilt from the new key.
     */
    public String mutedBy(String issueId, String legacyKey) {
        // The conf route first, so the conf label wins over an admin mute on the same row.
        if (legacyKey != null && !legacyKey.isBlank() && confMutesLegacyKey(legacyKey.trim())) {
            return BY_CONF;
        }
        return mutedByKey(issueId);
    }

    private boolean confMutesLegacyKey(String old) {
        for (String c : confIds) {
            if (c.equalsIgnoreCase(old)) {
                return true;
            }
        }
        return confRegex != null && confRegex.matcher(old).find();
    }

    private String mutedByKey(String issueId) {
        String own = mutedByOneKey(issueId);
        if (!own.isEmpty() || issueId == null) {
            return own;
        }
        // The old world row split into a warning rule and a critical one: a mute on either covers both.
        return IssueIdMoves.worldTwin(issueId.trim()).map(this::mutedByOneKey).orElse("");
    }

    private String mutedByOneKey(String issueId) {
        if (issueId == null || issueId.isBlank()) {
            return "";
        }
        String id = issueId.trim();
        if (confMutes(id)) {
            return BY_CONF;
        }
        String old = newToOld.get(id.toLowerCase(Locale.ROOT));
        if (old != null && confMutes(old)) {
            return BY_CONF;
        }
        if (confMutesMovedKey(id) || confRegexMutesLegacyId(id)) {
            return BY_CONF;
        }
        for (Suppression s : stateEntries) {
            if (s.id().equalsIgnoreCase(id)) {
                return BY_ADMIN;
            }
        }
        return "";
    }

    public JsonArray filterActive(JsonArray issues) {
        JsonArray out = new JsonArray();
        if (issues == null) {
            return out;
        }
        for (JsonElement el : issues) {
            if (!el.isJsonObject()) {
                out.add(el);
                continue;
            }
            JsonObject issue = el.getAsJsonObject();
            String id = issueIdOf(issue);
            if (!mutedBy(id).isEmpty()) {
                continue;
            }
            out.add(issue.deepCopy());
        }
        return out;
    }

    public JsonArray filterSuppressedOnly(JsonArray issues) {
        JsonArray out = new JsonArray();
        if (issues == null) {
            return out;
        }
        for (JsonElement el : issues) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject issue = el.getAsJsonObject();
            String id = issueIdOf(issue);
            if (!mutedBy(id).isEmpty()) {
                JsonObject copy = issue.deepCopy();
                copy.addProperty("suppressed", true);
                out.add(copy);
            }
        }
        return out;
    }

    public JsonObject snapshot() {
        JsonObject o = new JsonObject();
        JsonArray conf = new JsonArray();
        for (String id : confIds) {
            conf.add(id);
        }
        o.add("conf_ids", conf);
        if (confRegex != null) {
            o.addProperty("conf_regex", confRegex.pattern());
        }
        JsonArray state = new JsonArray();
        for (Suppression s : stateEntries) {
            state.add(s.toJson());
        }
        o.add("state", state);
        JsonArray all = new JsonArray();
        Set<String> seen = new LinkedHashSet<>();
        for (String id : confIds) {
            if (seen.add(id.toUpperCase(Locale.ROOT))) {
                JsonObject e = new JsonObject();
                e.addProperty("id", id);
                e.addProperty("source", "conf");
                all.add(e);
            }
        }
        for (Suppression s : stateEntries) {
            if (seen.add(s.id().toUpperCase(Locale.ROOT))) {
                JsonObject e = s.toJson();
                e.addProperty("source", "state");
                all.add(e);
            }
        }
        o.add("merged", all);
        return o;
    }

    public boolean suppress(String issueId, String by) throws IOException {
        if (issueId == null || issueId.isBlank() || statePath == null) {
            return false;
        }
        String id = issueId.trim();
        JsonArray arr = StateManager.getSuppressedIssues(statePath);
        for (JsonElement el : arr) {
            if (el.isJsonObject()) {
                JsonObject o = el.getAsJsonObject();
                if (o.has("id") && id.equalsIgnoreCase(o.get("id").getAsString())) {
                    return true;
                }
            }
        }
        JsonObject entry = new JsonObject();
        entry.addProperty("id", id);
        entry.addProperty("at", Instant.now().toString());
        entry.addProperty("by", by != null ? by : "operator");
        arr.add(entry);
        StateManager.setSuppressedIssues(statePath, arr);
        return true;
    }

    public boolean unsuppress(String issueId) throws IOException {
        if (issueId == null || issueId.isBlank() || statePath == null) {
            return false;
        }
        String id = issueId.trim();
        JsonArray arr = StateManager.getSuppressedIssues(statePath);
        JsonArray next = new JsonArray();
        boolean removed = false;
        for (JsonElement el : arr) {
            if (el.isJsonObject()) {
                JsonObject o = el.getAsJsonObject();
                if (o.has("id") && id.equalsIgnoreCase(o.get("id").getAsString())) {
                    removed = true;
                    continue;
                }
            }
            next.add(el);
        }
        if (removed) {
            StateManager.setSuppressedIssues(statePath, next);
        }
        return removed;
    }

    public static String issueIdOf(JsonObject issue) {
        if (issue == null) {
            return "";
        }
        for (String key : List.of("id", "issue_id", "code", "type")) {
            if (issue.has(key) && !issue.get(key).isJsonNull()) {
                try {
                    return issue.get(key).getAsString();
                } catch (Exception ignored) {
                    // continue
                }
            }
        }
        return "";
    }

    private static Set<String> parseCsv(String csv) {
        Set<String> out = new LinkedHashSet<>();
        if (csv == null || csv.isBlank()) {
            return out;
        }
        for (String part : csv.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }
}
