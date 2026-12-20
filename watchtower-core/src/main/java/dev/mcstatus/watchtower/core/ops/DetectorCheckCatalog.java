package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DetectorCheckCatalog {

    /**
     * A detector switch and the name Settings shows for it. A check tied to a rule ({@code titleRule}) has no
     * fixed name: its name is that rule's title in the live rulebook, read on each call.
     */
    public record Check(String key, String fixedName, String titleRule) {

        public Check(String key, String name) {
            this(key, name, null);
        }

        static Check titled(String key, String ruleId) {
            return new Check(key, null, ruleId);
        }

        public String name() {
            return titleRule == null ? fixedName : ruleTitle(titleRule);
        }
    }

    public static final List<Check> CHECKS = List.of(
            new Check("WORLD_PRESSURE_ENABLED", "Overloaded world"),
            new Check("CLIENT_ON_SERVER_ISSUES_ENABLED", "Client mod on the server"),
            new Check("JOIN_CLINIC_ENABLED", "Player cannot join"),
            new Check("SILENT_FAIL_DETECT_ENABLED", "Quiet script failure"),
            new Check("EXTERNAL_KILL_DETECT_ENABLED", "Host killed the process"),
            Check.titled("WORLD_RISK_ENABLED", "issue.world.risk-disabled"));

    private static final Set<String> KNOWN_KEYS = Set.copyOf(
            CHECKS.stream().map(Check::key).toList());

    private DetectorCheckCatalog() {}

    /**
     * A rule's title from the book whose words are live ({@link RulebookText#installedBook}), else from the
     * built-in book, else the rule id. Read on each call, so a rulebook reload reaches Settings.
     */
    static String ruleTitle(String ruleId) {
        String title = titleIn(RulebookText.installedBook(), ruleId);
        if (title.isEmpty()) {
            title = titleIn(RulebookService.builtinBook(), ruleId);
        }
        return title.isEmpty() ? ruleId : title;
    }

    private static String titleIn(Rulebook book, String ruleId) {
        if (book == null) {
            return "";
        }
        for (Rule rule : book.rules()) {
            if (ruleId.equals(rule.id())) {
                return rule.title();
            }
        }
        return "";
    }

    public static boolean known(String key) {
        return KNOWN_KEYS.contains(key);
    }

    public static JsonArray toJson(Map<String, String> conf) {
        Map<String, String> map = conf == null ? Map.of() : conf;
        JsonArray out = new JsonArray();
        for (Check check : CHECKS) {
            JsonObject row = new JsonObject();
            row.addProperty("key", check.key());
            row.addProperty("name", check.name());
            row.addProperty("enabled", readBool(map, check.key()));
            out.add(row);
        }
        return out;
    }

    public static Map<String, String> updates(JsonObject checks) {
        Map<String, String> out = new LinkedHashMap<>();
        if (checks == null) {
            return out;
        }
        for (Map.Entry<String, JsonElement> entry : checks.entrySet()) {
            String key = entry.getKey();
            if (!known(key)) {
                continue;
            }
            JsonElement value = entry.getValue();
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
                continue;
            }
            out.put(key, value.getAsBoolean() ? "true" : "false");
        }
        return out;
    }

    /** Missing or blank takes the key default; {@code 1}, {@code true}, and {@code yes} are true. */
    private static boolean readBool(Map<String, String> map, String key) {
        return dev.mcstatus.watchtower.core.config.ConfSwitch.onNamed(map.get(key), key);
    }
}
