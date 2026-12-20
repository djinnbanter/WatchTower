package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;

import java.util.Locale;

/**
 * The pack update briefing: one lead sentence, a title per band and a badge per band, worked out from the update
 * rows' {@code impact_verdict}. The Desk shows these words as sent and adds the count it lists. The band rule is the one the Desk used
 * ({@code deskImpactBand}): safe, caution, break/breaking, anything else is unknown.
 */
public final class ModUpdateBriefing {

    private ModUpdateBriefing() {}

    /** The band of one update row. */
    public static String bandOf(JsonObject row) {
        String v = row != null && row.has("impact_verdict") && row.get("impact_verdict").isJsonPrimitive()
                ? row.get("impact_verdict").getAsString().trim().toLowerCase(Locale.ROOT) : "";
        return switch (v) {
            case "safe" -> "safe";
            case "caution" -> "caution";
            case "break", "breaking" -> "breaking";
            default -> "unknown";
        };
    }

    /**
     * Keeps {@code optional.update_briefing} in step with {@code optional.modrinth_updates}. Every writer of that list
     * calls this, so a later report never carries rows with an old or missing briefing.
     */
    public static void sync(JsonObject optional) {
        if (optional == null) {
            return;
        }
        JsonArray updates = optional.has("modrinth_updates") && optional.get("modrinth_updates").isJsonArray()
                ? optional.getAsJsonArray("modrinth_updates") : new JsonArray();
        JsonArray mods = optional.has("mods") && optional.get("mods").isJsonArray()
                ? optional.getAsJsonArray("mods") : null;
        optional.add("update_briefing", build(updates, mods));
    }

    /** The briefing for these update rows alone (may be null). */
    public static JsonObject build(JsonArray updates) {
        return build(updates, null);
    }

    /**
     * {@code {lead, sections, badges, footer}} for these update rows (may be null). A mod the catalog marks outdated with a
     * newer version number, but that has no update row, is listed by the Desk as unknown, so it counts as unknown here too.
     */
    public static JsonObject build(JsonArray updates, JsonArray mods) {
        int caution = 0;
        int breaking = 0;
        int unknown = 0;
        int total = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        if (updates != null) {
            for (JsonElement el : updates) {
                if (!el.isJsonObject()) {
                    continue;
                }
                total++;
                JsonObject row = el.getAsJsonObject();
                if (row.has("mod_id") && row.get("mod_id").isJsonPrimitive()) {
                    seen.add(row.get("mod_id").getAsString());
                }
                switch (bandOf(row)) {
                    case "safe" -> { }
                    case "caution" -> caution++;
                    case "breaking" -> breaking++;
                    default -> unknown++;
                }
            }
        }
        if (mods != null) {
            for (JsonElement el : mods) {
                if (el.isJsonObject() && catalogOnlyOutdated(el.getAsJsonObject(), seen)) {
                    total++;
                    unknown++;
                }
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("lead", lead(total, caution, breaking, unknown));
        JsonObject sections = new JsonObject();
        sections.addProperty("safe", say("section_safe"));
        sections.addProperty("caution", say("section_caution"));
        sections.addProperty("breaking", say("section_breaking"));
        sections.addProperty("unknown", say("section_unknown"));
        out.add("sections", sections);
        JsonObject badges = new JsonObject();
        badges.addProperty("safe", say("badge_safe"));
        badges.addProperty("caution", say("badge_caution"));
        badges.addProperty("breaking", say("badge_breaking"));
        badges.addProperty("unknown", say("badge_unknown"));
        out.add("badges", badges);
        JsonObject footer = new JsonObject();
        footer.addProperty("breaking", template("footer_breaking"));
        footer.addProperty("caution", template("footer_caution"));
        footer.addProperty("unknown", template("footer_unknown"));
        footer.addProperty("safe", template("footer_safe"));
        footer.addProperty("swap_none", say("swap_none"));
        footer.addProperty("swap_one", say("swap_one"));
        footer.addProperty("swap_many", template("swap_many"));
        out.add("footer", footer);
        return out;
    }

    private static boolean catalogOnlyOutdated(JsonObject mod, java.util.Set<String> seen) {
        if (!mod.has("modrinth_outdated") || !mod.get("modrinth_outdated").isJsonPrimitive()
                || !mod.get("modrinth_outdated").getAsBoolean()) {
            return false;
        }
        if (!mod.has("id") || !mod.get("id").isJsonPrimitive() || seen.contains(mod.get("id").getAsString())) {
            return false;
        }
        return mod.has("modrinth_compatible_version_number")
                && mod.get("modrinth_compatible_version_number").isJsonPrimitive()
                && !mod.get("modrinth_compatible_version_number").getAsString().isBlank();
    }

    static String lead(int total, int caution, int breaking, int unknown) {
        if (total == 0) {
            return say("none");
        }
        String jars = total == 1 ? say("jars_one") : say("jars_many", "total", String.valueOf(total));
        if (breaking > 0) {
            return say("lead_breaking", "jars", jars, "detail",
                    counted(breaking, say("breaking_one"), say("breaking_many", "count", String.valueOf(breaking))));
        }
        if (caution > 0) {
            return say("lead_caution", "jars", jars, "detail",
                    counted(caution, say("caution_one"), say("caution_many", "count", String.valueOf(caution))));
        }
        if (unknown > 0) {
            return say("lead_unknown", "jars", jars, "detail",
                    counted(unknown, say("unknown_one"), say("unknown_many", "count", String.valueOf(unknown))));
        }
        return say("lead_safe", "jars", jars);
    }

    private static String counted(int n, String one, String many) {
        return n == 1 ? one : many;
    }

    /** A text with its {count} left in, for the Desk to fill with the number of rows it lists. */
    // text-ids: text.mods.briefing.footer_breaking, text.mods.briefing.footer_caution
    // text-ids: text.mods.briefing.footer_unknown, text.mods.briefing.footer_safe, text.mods.briefing.swap_many
    private static String template(String name) {
        String id = "text.mods.briefing." + name;
        String t = RulebookText.template(id);
        return t == null ? id : t;
    }

    private static String say(String name, Object... values) {
        return RulebookText.say("text.mods.briefing." + name, RulebookText.values(values));
    }
}
