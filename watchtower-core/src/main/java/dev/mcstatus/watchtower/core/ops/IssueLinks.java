package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.util.Json;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which Desk page an issue row points to. A rule says it in {@code result.link}. A row from an older id, with no
 * rule, gets the page its id has always implied. The Desk turns the page word into a button and its label.
 */
public final class IssueLinks {

    /** The page word (a {@code result.link} value, "none" for no button, or null when nothing names one) and the mod the page opens on, or "". */
    public record Link(String page, String modId) {}

    private static final String LIVE = "live";
    private static final String NONE = "none";
    private static final String CONTRAPTION_ID = "crash.create.contraption-null-axis";
    private static final String ISSUE_PREFIX = "issue.";
    private static final Pattern CLIENT_KEY = Pattern.compile("^CLIENT_ON_SERVER:(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLIENT_ID = Pattern.compile("^issue[.]mod[.]client-on-server[.](.+)$");

    private IssueLinks() {
    }

    public static Link forRow(JsonObject row, List<Rule> issueRules) {
        String id = field(row, "id");
        if (id.isEmpty()) {
            id = field(row, "key");
        }
        String severity = field(row, "severity").toLowerCase(Locale.ROOT);
        if (severity.equals("error") || severity.equals("danger")) {
            severity = "critical";
        }
        String page;
        if (id.startsWith(ISSUE_PREFIX) || id.equals(CONTRAPTION_ID)) {
            page = pageForRuleId(id, field(row, "rule_id"), severity, issueRules);
        } else {
            page = legacyPage(id, severity);
        }
        if (page == null || NONE.equals(page)) {
            return new Link(page, "");
        }
        String mod = "";
        if ("mods.client".equals(page)) {
            mod = clientMod(id, field(row, "mod_id"), field(row, "legacy_key"));
        } else if ("mods".equals(page)) {
            mod = field(row, "mod_id");
        }
        return new Link(page, mod);
    }

    private static String pageForRuleId(String id, String ruleId, String severity, List<Rule> rules) {
        if (id.equals(CONTRAPTION_ID)) {
            return "mods";
        }
        Rule rule = pick(rules, ruleId.isEmpty() ? id : ruleId);
        if (rule != null) {
            Object link = rule.resultSpec() == null ? null : rule.resultSpec().get("link");
            if (link != null) {
                return link.toString();
            }
        }
        return "critical".equals(severity) ? LIVE : null;
    }

    /** The rule with this id, else the longest rule id this id continues after a dot. */
    private static Rule pick(List<Rule> rules, String id) {
        Rule best = null;
        for (Rule r : rules) {
            String rid = r.id();
            if (id.equals(rid) || id.startsWith(rid + ".")) {
                if (best == null || rid.length() > best.id().length()) {
                    best = r;
                }
            }
        }
        return best;
    }

    /** Old ids (TICK_LAG, MOD_JAR_DRIFT:x) kept the page their name implies. */
    private static String legacyPage(String id, String severity) {
        if (id.contains("SOFT_HANG")) {
            return NONE;
        }
        if (id.contains("DISK") || id.contains("BACKUP")) {
            return "backups";
        }
        if (id.contains("MOD_JAR_DRIFT")) {
            return "mods.changes";
        }
        if (id.contains("SILENT_FAIL")) {
            return "logs";
        }
        if (id.contains("WORLD_PRESSURE")) {
            return "insights.world";
        }
        if (id.contains("JOIN_SYNC")) {
            return "session";
        }
        if (id.contains("CLIENT_ON_SERVER")) {
            return "mods.client";
        }
        if (id.contains("MOD") || id.contains("CLIENT")) {
            return "mods";
        }
        if (id.contains("CONFIG")) {
            return "insights.configs";
        }
        if ("critical".equals(severity) || id.contains("LAG") || id.contains("TPS") || id.contains("MSPT")) {
            return LIVE;
        }
        return null;
    }

    private static String clientMod(String id, String modId, String legacyKey) {
        if (!modId.isEmpty()) {
            return modId;
        }
        Matcher k = CLIENT_KEY.matcher(legacyKey);
        if (k.matches()) {
            return k.group(1);
        }
        String stripped = id.replaceFirst("(?i)^CLIENT_ON_SERVER:", "");
        if (!stripped.equals(id)) {
            return stripped;
        }
        Matcher m = CLIENT_ID.matcher(id);
        return m.matches() ? m.group(1) : "";
    }

    private static String field(JsonObject o, String k) {
        return Json.str(o, k, "");
    }
}
