package dev.mcstatus.watchtower.core.collect.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.List;

/**
 * Says why an update row has its band: a reason code and label, one plain sentence, the list of checks behind it,
 * the checks that came back inconclusive, and a line under the confidence. The words live in
 * {@code rulebook/text/mod-changes.yaml} ({@code text.mods.impact.*}); this class only picks and fills them.
 *
 * <p>Row fields written: {@code impact_reason} (needs_mod, update_together, others_rely, could_not_check, clear),
 * {@code impact_label}, {@code impact_summary}, {@code impact_checks[]} ({id, label, state ok|warn|fail|unknown, detail}),
 * {@code impact_inconclusive[]} ({mod_id, display_name, why}), {@code dependency_state} (listed, none_listed,
 * fetch_failed, unreadable, old_cache, not_checked) and {@code confidence_why}.
 */
final class ModUpdateImpactExplainer {

    private static final int NAMES_SHOWN = 3;

    private ModUpdateImpactExplainer() {
    }

    /** The cause behind the dependency list, in one word. */
    static String depState(ModrinthLookupService.SideInfo info) {
        if (info == null) {
            return "not_checked";
        }
        String state = info.dependencyState();
        if (state != null && !state.isBlank()) {
            return state;
        }
        return info.compatibleDependencies() != null && !info.compatibleDependencies().isEmpty()
                ? "listed" : "old_cache";
    }

    /** One inconclusive check. {@code whyKey} is a {@code why_*} text name; {@code range} fills it when it has a gap. */
    static JsonObject inconclusive(String modId, String displayName, String whyKey, String range) {
        JsonObject o = new JsonObject();
        o.addProperty("mod_id", modId);
        if (displayName != null && !displayName.isBlank()) {
            o.addProperty("display_name", displayName);
        }
        // text-ids: text.mods.impact.why_range_unreadable, text.mods.impact.why_no_candidate
        // text-ids: text.mods.impact.why_version_unknown
        o.addProperty("why", RulebookText.say("text.mods.impact." + whyKey, RulebookText.values("range", range)));
        return o;
    }

    static void apply(
            JsonObject row,
            ModUpdateImpactAnalyzer.Verdict v,
            String depState,
            List<JsonObject> blockers,
            List<JsonObject> coUpdates,
            List<JsonObject> dependents,
            List<JsonObject> inconclusive,
            boolean hadUnknown,
            String related,
            JsonObject partner,
            String partnerName) {
        boolean dataMissing = !"listed".equals(depState) && !"none_listed".equals(depState);
        List<String> needInstall = namesOfKind(blockers, "need_install", related);
        List<String> needNewerLib = namesOfKind(blockers, "need_newer_library", null);
        List<String> conflicts = namesOfKind(blockers, "conflict", null);
        List<String> outOfRange = namesOfKind(blockers, "need_co_update", null);
        List<JsonObject> neededUpdates = neededLibraryUpdates(coUpdates);
        List<String> neededNames = namesOf(neededUpdates);
        boolean pairMissing = related != null && partner == null;
        boolean pairPresent = related != null && partner != null;

        String reason = reasonCode(v, needInstall, needNewerLib, conflicts, outOfRange,
                pairMissing, pairPresent, neededNames, dependents, hadUnknown, dataMissing, !inconclusive.isEmpty());
        row.addProperty("impact_reason", reason);
        row.addProperty("dependency_state", depState);
        row.addProperty("impact_label", label(reason));
        row.addProperty("impact_summary", summary(reason, depState, dataMissing, blockers, needInstall, needNewerLib,
                conflicts, outOfRange, pairMissing, partnerName, neededUpdates, neededNames, dependents, inconclusive));

        JsonArray checks = new JsonArray();
        checks.add(depsInstalledCheck(needInstall, needNewerLib, neededNames, pairMissing, dataMissing));
        checks.add(rangeCheck(dependents));
        checks.add(dependentsCheck(dependents, depState));
        checks.add(conflictsCheck(conflicts, dataMissing));
        checks.add(dataCheck(depState));
        if (related != null) {
            checks.add(pairCheck(pairPresent, partnerName != null ? partnerName : related));
        }
        row.add("impact_checks", checks);

        JsonArray lost = new JsonArray();
        for (JsonObject o : inconclusive) {
            lost.add(o);
        }
        row.add("impact_inconclusive", lost);
        row.addProperty("confidence_why", confidenceWhy(v.confidence(), !inconclusive.isEmpty() || hadUnknown));
    }

    private static String reasonCode(
            ModUpdateImpactAnalyzer.Verdict v, List<String> needInstall, List<String> needNewerLib,
            List<String> conflicts, List<String> outOfRange, boolean pairMissing, boolean pairPresent,
            List<String> neededNames, List<JsonObject> dependents,
            boolean hadUnknown, boolean dataMissing, boolean hasInconclusive) {
        if ("safe".equals(v.verdict())) {
            return "clear";
        }
        if ("break".equals(v.verdict())) {
            if (!needInstall.isEmpty() || !needNewerLib.isEmpty() || !conflicts.isEmpty() || pairMissing) {
                return "needs_mod";
            }
            return outOfRange.isEmpty() ? "needs_mod" : "update_together";
        }
        if (pairPresent || !neededNames.isEmpty()) {
            return "update_together";
        }
        if (hasInconclusive || hadUnknown || dataMissing) {
            return "could_not_check";
        }
        return dependents.isEmpty() ? "could_not_check" : "others_rely";
    }

    private static String label(String reason) {
        return switch (reason) {
            case "needs_mod" -> RulebookText.say("text.mods.impact.label_needs_mod", RulebookText.values());
            case "update_together" -> RulebookText.say("text.mods.impact.label_update_together", RulebookText.values());
            case "others_rely" -> RulebookText.say("text.mods.impact.label_others_rely", RulebookText.values());
            case "could_not_check" -> RulebookText.say("text.mods.impact.label_could_not_check", RulebookText.values());
            default -> RulebookText.say("text.mods.impact.label_clear", RulebookText.values());
        };
    }

    private static String summary(
            String reason, String depState, boolean dataMissing, List<JsonObject> blockers,
            List<String> needInstall, List<String> needNewerLib, List<String> conflicts,
            List<String> outOfRange, boolean pairMissing, String partnerName,
            List<JsonObject> neededUpdates, List<String> neededNames,
            List<JsonObject> dependents, List<JsonObject> inconclusive) {
        switch (reason) {
            case "needs_mod": {
                List<String> parts = new ArrayList<>();
                if (!needInstall.isEmpty()) {
                    parts.add(RulebookText.say("text.mods.impact.reason_needs_install",
                            RulebookText.values("mods", join(needInstall))));
                }
                if (!needNewerLib.isEmpty()) {
                    String detail = firstBlockerDetail(blockers, "need_newer_library");
                    if (needNewerLib.size() == 1 && detail != null && !detail.isBlank()) {
                        parts.add(detail);
                    } else {
                        parts.add("This update needs a newer version of " + join(needNewerLib) + ".");
                    }
                }
                if (pairMissing) {
                    parts.add(RulebookText.say("text.mods.impact.reason_pair_missing",
                            RulebookText.values("mods", partnerName)));
                }
                if (!conflicts.isEmpty()) {
                    parts.add(RulebookText.say("text.mods.impact.reason_conflict",
                            RulebookText.values("mods", join(conflicts))));
                }
                return parts.isEmpty()
                        ? RulebookText.say("text.mods.impact.reason_update_together", RulebookText.values("mods", join(outOfRange)))
                        : String.join(" ", parts);
            }
            case "update_together":
                if (!neededUpdates.isEmpty()) {
                    if (neededUpdates.size() == 1) {
                        String why = Json.str(neededUpdates.get(0), "why", null);
                        if (why != null && !why.isBlank()) {
                            return why.endsWith(".") ? why + " Update them together." : why + ". Update them together.";
                        }
                    }
                    return "This update needs " + join(neededNames) + " updated too. Update them together.";
                }
                if (!outOfRange.isEmpty()) {
                    return RulebookText.say("text.mods.impact.reason_update_together",
                            RulebookText.values("mods", join(outOfRange)));
                }
                return RulebookText.say("text.mods.impact.reason_pair", RulebookText.values("mods", partnerName));
            case "others_rely":
                // text-ids: text.mods.impact.reason_others_rely, text.mods.impact.reason_others_rely_unlisted
                return RulebookText.say(
                        "none_listed".equals(depState)
                                ? "text.mods.impact.reason_others_rely_unlisted"
                                : "text.mods.impact.reason_others_rely",
                        RulebookText.values("mods", join(dependentNames(dependents, null))));
            case "could_not_check": {
                if (!inconclusive.isEmpty()) {
                    List<String> names = new ArrayList<>();
                    for (JsonObject o : inconclusive) {
                        names.add(nameOf(o));
                    }
                    return RulebookText.say("text.mods.impact.reason_ranges", RulebookText.values("mods", join(names)));
                }
                // text-ids: text.mods.impact.reason_none_listed, text.mods.impact.reason_fetch_failed
                // text-ids: text.mods.impact.reason_unreadable, text.mods.impact.reason_old_cache
                // text-ids: text.mods.impact.reason_not_checked
                String key = dataMissing ? depState : "none_listed";
                return RulebookText.say("text.mods.impact." + "reason_" + key, RulebookText.values());
            }
            default:
                return RulebookText.say("text.mods.impact.reason_clear", RulebookText.values());
        }
    }

    // ---- checks ----

    private static JsonObject check(String id, String state, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        // text-ids: text.mods.impact.check_deps_installed, text.mods.impact.check_versions_in_range
        // text-ids: text.mods.impact.check_dependents, text.mods.impact.check_conflicts
        // text-ids: text.mods.impact.check_dep_data, text.mods.impact.check_pair
        o.addProperty("label", RulebookText.say("text.mods.impact." + "check_" + id, RulebookText.values()));
        o.addProperty("state", state);
        o.addProperty("detail", detail);
        return o;
    }

    private static String say(String name, Object... values) {
        return RulebookText.say("text.mods.impact." + name, RulebookText.values(values));
    }

    private static JsonObject depsInstalledCheck(
            List<String> needInstall, List<String> needNewerLib, List<String> neededNames,
            boolean pairMissing, boolean dataMissing) {
        if (!needInstall.isEmpty()) {
            return check("deps_installed", "fail", say("detail_deps_fail", "mods", join(needInstall)));
        }
        if (!needNewerLib.isEmpty()) {
            return check("deps_installed", "fail", "Needs newer: " + join(needNewerLib) + ".");
        }
        if (!neededNames.isEmpty()) {
            return check("deps_installed", "warn", "Update together: " + join(neededNames) + ".");
        }
        if (dataMissing) {
            return check("deps_installed", "unknown", say("detail_no_data"));
        }
        return check("deps_installed", "ok", say("detail_deps_ok"));
    }

    private static JsonObject rangeCheck(List<JsonObject> dependents) {
        List<String> no = dependentNames(dependents, "no");
        List<String> unknown = dependentNames(dependents, "unknown");
        if (!no.isEmpty()) {
            return check("versions_in_range", "fail", say("detail_range_fail", "mods", join(no)));
        }
        if (!unknown.isEmpty()) {
            return check("versions_in_range", "unknown", say("detail_range_unknown", "mods", join(unknown)));
        }
        // text-ids: text.mods.impact.detail_range_none, text.mods.impact.detail_range_ok
        return check("versions_in_range", "ok",
                say(dependents.isEmpty() ? "detail_range_none" : "detail_range_ok"));
    }

    private static JsonObject dependentsCheck(List<JsonObject> dependents, String depState) {
        if (dependents.isEmpty()) {
            return check("dependents", "ok", say("detail_dependents_none"));
        }
        boolean allIn = dependentNames(dependents, "yes").size() == dependents.size();
        String state = allIn && "listed".equals(depState) ? "ok" : "warn";
        return check("dependents", state, say("detail_dependents_some", "mods", join(dependentNames(dependents, null))));
    }

    private static JsonObject conflictsCheck(List<String> conflicts, boolean dataMissing) {
        if (!conflicts.isEmpty()) {
            return check("conflicts", "fail", say("detail_conflicts_fail", "mods", join(conflicts)));
        }
        if (dataMissing) {
            return check("conflicts", "unknown", say("detail_no_data"));
        }
        return check("conflicts", "ok", say("detail_conflicts_ok"));
    }

    private static JsonObject dataCheck(String depState) {
        return switch (depState) {
            case "listed" -> check("dep_data", "ok", say("detail_data_listed"));
            case "none_listed" -> check("dep_data", "warn", say("reason_none_listed"));
            // text-ids: text.mods.impact.reason_fetch_failed, text.mods.impact.reason_unreadable
            // text-ids: text.mods.impact.reason_old_cache, text.mods.impact.reason_not_checked
            default -> check("dep_data", "unknown", say("reason_" + depState));
        };
    }

    private static JsonObject pairCheck(boolean present, String name) {
        return present
                ? check("pair", "ok", say("detail_pair_ok", "mods", name))
                : check("pair", "fail", say("detail_pair_fail", "mods", name));
    }

    private static String confidenceWhy(String confidence, boolean someUnanswered) {
        if ("low".equals(confidence)) {
            return say("confidence_low");
        }
        if ("medium".equals(confidence)) {
            // text-ids: text.mods.impact.confidence_medium_unknown, text.mods.impact.confidence_medium_rely
            return say(someUnanswered ? "confidence_medium_unknown" : "confidence_medium_rely");
        }
        return say("confidence_high");
    }

    // ---- names ----

    private static List<JsonObject> neededLibraryUpdates(List<JsonObject> coUpdates) {
        List<JsonObject> out = new ArrayList<>();
        if (coUpdates == null) {
            return out;
        }
        for (JsonObject c : coUpdates) {
            if ("needed_by_new_version".equals(Json.str(c, "reason", null))) {
                out.add(c);
            }
        }
        return out;
    }

    private static List<String> namesOf(List<JsonObject> rows) {
        List<String> out = new ArrayList<>();
        for (JsonObject r : rows) {
            out.add(nameOf(r));
        }
        return out;
    }

    private static String firstBlockerDetail(List<JsonObject> blockers, String kind) {
        for (JsonObject b : blockers) {
            if (kind.equals(Json.str(b, "kind", null))) {
                return Json.str(b, "detail", null);
            }
        }
        return null;
    }

    private static List<String> namesOfKind(List<JsonObject> blockers, String kind, String exceptModId) {
        List<String> out = new ArrayList<>();
        for (JsonObject b : blockers) {
            if (kind.equals(Json.str(b, "kind", null)) && !java.util.Objects.equals(exceptModId, Json.str(b, "mod_id", null))) {
                out.add(nameOf(b));
            }
        }
        return out;
    }

    private static List<String> dependentNames(List<JsonObject> dependents, String inRange) {
        List<String> out = new ArrayList<>();
        for (JsonObject d : dependents) {
            if (inRange == null || inRange.equals(Json.str(d, "in_range", null))) {
                out.add(nameOf(d));
            }
        }
        return out;
    }

    private static String nameOf(JsonObject o) {
        String n = Json.str(o, "display_name", null);
        return n != null && !n.isBlank() ? n : Json.str(o, "mod_id", "?");
    }

    private static String join(List<String> names) {
        if (names.isEmpty()) {
            return "";
        }
        if (names.size() <= NAMES_SHOWN) {
            return names.size() == 2 ? names.get(0) + " and " + names.get(1) : String.join(", ", names);
        }
        return RulebookText.say("text.mods.impact.more_mods", RulebookText.values(
                "shown", String.join(", ", names.subList(0, NAMES_SHOWN)),
                "rest", String.valueOf(names.size() - NAMES_SHOWN)));
    }
}
