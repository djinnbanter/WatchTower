package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.VersionCompare;
import dev.mcstatus.watchtower.core.util.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Rule-based mod fix / install recommendations from log error aggregates.
 */
public final class ModIssueAdvisor {

    private static final int MAX_RECOMMENDATIONS = 12;

    private ModIssueAdvisor() {
    }

    public record AdvisorResult(JsonArray recommendations, List<SevereModIssue> severeIssues) {
    }

    /**
     * True when a mod's top problem should count as a failed mod. A version mismatch (FML logs a missing access
     * transformer file and keeps loading) counts only when the same mod logged other errors as well (LL2 #1).
     */
    public static boolean isSevere(ModErrorCategory category, JsonObject cats, int total) {
        if (category == null || category.severityRank() < 4) {
            return false;
        }
        if (category == ModErrorCategory.MOD_VERSION_MISMATCH) {
            return ModLogCause.hasOtherErrors(cats, category.id());
        }
        return true;
    }

    private static final Set<String> NO_MOD = Set.of("client_noise", "unknown", "multiple");

    public record SevereModIssue(String modId, String message, ModErrorCategory category) {
    }

    public static AdvisorResult analyze(JsonObject optional, LimitResolver limits) {
        return analyze(optional, null, limits);
    }

    public static AdvisorResult analyze(JsonObject optional, JsonObject meta, LimitResolver limits) {
        JsonArray recommendations = new JsonArray();
        List<SevereModIssue> severe = new ArrayList<>();
        if (optional == null || !optional.has("mod_log_errors")) {
            checkCrashSummaries(optional, meta, recommendations, severe, limits);
            return new AdvisorResult(recommendations, severe);
        }
        JsonArray errors = optional.getAsJsonArray("mod_log_errors");
        Set<String> seen = new HashSet<>();
        List<JsonObject> ranked = new ArrayList<>(ModLogCause.oneRowPerMod(errors));
        ranked.sort(Comparator.comparingInt((JsonObject o) ->
                o.has("total") ? o.get("total").getAsInt() : 0).reversed());
        boolean priorityCrash = hasPriorityCrash(optional);

        for (JsonObject row : ranked) {
            if (recommendations.size() >= MAX_RECOMMENDATIONS) {
                break;
            }
            String modId = Json.str(row, "mod_id", null);
            // A word the reader uses for lines of no mod is no mod to give advice about.
            if (modId == null || modId.isBlank() || NO_MOD.contains(modId)) {
                continue;
            }
            int total = row.has("total") ? row.get("total").getAsInt() : 0;
            JsonObject cats = row.has("by_category") ? row.getAsJsonObject("by_category") : new JsonObject();
            ModErrorCategory topCat = cats.isEmpty() ? null : ModLogCause.leading(row);
            JsonObject proven = ModLogCause.provenCounts(row);
            if (topCat == null) {
                continue;
            }
            String key = modId + ":" + topCat.id();
            if (!seen.add(key)) {
                continue;
            }
            JsonObject rec = recommendation(modId, topCat, total, cats, row, priorityCrash, limits);
            boolean unproven = ModLogCause.unproven(row, topCat.id());
            if (ModLogCause.tells(topCat) && builtinWords(modId, topCat, total, row, priorityCrash, limits)) {
                sayRow(rec, modId, topCat, row, !isSevere(topCat, proven, total));
            }
            if (topCat == ModErrorCategory.MOD_VERSION_MISMATCH) {
                addParentModStep(rec, modId, optional);
                if (!isSevere(topCat, proven, total) && !unproven) {
                    quietAccessTransformer(rec, modId);
                } else if (!unproven) {
                    // A load failure or linkage error beside the line: the row needs the owner to act.
                    rec.addProperty("action_needed", true);
                }
            }
            if (unproven) {
                // Nothing is proven, so the advice row is as quiet as the issue row.
                rec.addProperty("severity", "info");
                rec.addProperty("action_needed", false);
                rec.addProperty("worry_level", "informational");
                List.of("should_worry", "parent_mod", "parent_note", "action", "action_detail", "install_hint").forEach(rec::remove);
                if (rec.has("blocking")) {
                    rec.addProperty("blocking", false);
                }
            }
            recommendations.add(rec);
            if (isSevere(topCat, proven, total) && !unproven && total > 0) {
                severe.add(new SevereModIssue(modId, rec.get("fix").getAsString(), topCat));
            }
        }
        checkCrashSummaries(optional, meta, recommendations, severe, limits);
        reconcileWithCrashes(recommendations, optional);
        return new AdvisorResult(recommendations, severe);
    }

    /**
     * LL4 #2: a missing access transformer line on its own is info. FML skips the entry and keeps loading, so the
     * row carries no action, no remove-the-mod steps and no blocking, and the update-conflict row never sees it.
     */
    private static void quietAccessTransformer(JsonObject rec, String modId) {
        var mod = RulebookText.values("mod", modId);
        String why = RulebookText.say(DR + "why_version_mismatch_alone", mod);
        rec.addProperty("why", why);
        rec.addProperty("fix", RulebookText.say(DR + "fix_version_mismatch_alone", mod));
        rec.addProperty("explanation", why);
        rec.addProperty("action_needed", false);
        rec.addProperty("worry_level", "informational");
        for (String key : new String[] {"action", "action_detail", "parent_mod", "parent_note", "should_worry"}) {
            rec.remove(key);
        }
        if (rec.has("blocking")) {
            rec.addProperty("blocking", false);
        }
    }

    /** LL4 task 14: the advice says what the lines prove, with the words of the issue row, and no update that nothing proves. */
    private static void sayRow(JsonObject rec, String modId, ModErrorCategory category, JsonObject row, boolean quiet) {
        String why = ModLogCause.issueWhy(modId, category, row, quiet);
        List<String> words = ModLogCause.issueSteps(modId, category, row, quiet);
        JsonArray steps = new JsonArray();
        words.forEach(steps::add);
        rec.addProperty("why", why);
        // A serious row says the backup first, also where only the fix is shown.
        rec.addProperty("fix", category.severityRank() >= 4 && !ModLogCause.unproven(row, category.id()) ? words.get(0) + " " + words.get(1) : words.get(1));
        rec.add("fix_steps", steps);
        if (rec.has("explanation")) {
            rec.addProperty("explanation", why);
        }
        if (category.severityRank() < 4) {
            for (String key : new String[] {"install_hint", "action", "action_detail"}) {
                rec.remove(key);
            }
        }
    }

    private static boolean builtinWords(String modId, ModErrorCategory category, int total, JsonObject row,
                                        boolean priorityCrash, LimitResolver limits) {
        AdviceDecision d = decisionFor(modId, category, total, Json.bool(row, "boot_only", false), priorityCrash, limits);
        return d.fromFallback() || !(d.data().get("why") instanceof String why) || BUILTIN_WHY.contains(why);
    }

    /**
     * When unacknowledged runtime/watchdog crashes exist, demote boot-only mod hygiene
     * recommendations so crash fix hints stay higher priority.
     */
    static void reconcileWithCrashes(JsonArray recommendations, JsonObject optional) {
        if (recommendations == null || recommendations.isEmpty() || optional == null) {
            return;
        }
        if (!hasPriorityCrash(optional)) {
            return;
        }
        List<JsonObject> crashLinked = new ArrayList<>();
        List<JsonObject> normal = new ArrayList<>();
        List<JsonObject> demoted = new ArrayList<>();
        for (JsonElement el : recommendations) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject rec = el.getAsJsonObject();
            boolean bootOnly = Json.bool(rec, "boot_only", false);
            boolean crashDerived = Json.bool(rec, "crash_derived", false)
                    || (rec.has("category") && ModErrorCategory.ENGINE_PACKAGING.id()
                    .equals(Json.str(rec, "category", null)));
            if (bootOnly) {
                rec.addProperty("severity", "info");
                rec.addProperty("demoted", true);
                rec.addProperty("demotion_reason", "boot_hygiene");
                rec.addProperty("blocking", false);
                if (rec.has("worry_level")) {
                    rec.addProperty("worry_level", "low");
                }
                if (rec.has("action_needed")) {
                    rec.addProperty("action_needed", false);
                }
                demoted.add(rec);
            } else if (crashDerived) {
                crashLinked.add(rec);
            } else {
                normal.add(rec);
            }
        }
        while (recommendations.size() > 0) {
            recommendations.remove(0);
        }
        for (JsonObject rec : crashLinked) {
            recommendations.add(rec);
        }
        for (JsonObject rec : normal) {
            recommendations.add(rec);
        }
        for (JsonObject rec : demoted) {
            recommendations.add(rec);
        }
    }

    private static boolean hasPriorityCrash(JsonObject optional) {
        if (!optional.has("crash_summaries") || !optional.get("crash_summaries").isJsonArray()) {
            return false;
        }
        for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject c = el.getAsJsonObject();
            if (Json.bool(c, "acknowledged", false) || Json.bool(c, "historical", false)) {
                continue;
            }
            String kind = Json.str(c, "failure_kind", null);
            if (kind == null) {
                continue;
            }
            if ("mod_runtime".equals(kind)
                    || "watchdog".equals(kind)
                    || "watchdog_pregen".equals(kind)
                    || "watchdog_followup".equals(kind)) {
                return true;
            }
        }
        return false;
    }

    private static void checkCrashSummaries(
            JsonObject optional,
            JsonObject meta,
            JsonArray recommendations,
            List<SevereModIssue> severe,
            LimitResolver limits) {
        if (optional == null || !optional.has("crash_summaries")) {
            return;
        }
        if (watchtowerInstallSufficient(meta, optional)) {
            return;
        }
        for (JsonElement el : optional.getAsJsonArray("crash_summaries")) {
            JsonObject c = el.getAsJsonObject();
            if (Json.bool(c, "historical", false)) {
                continue;
            }
            String exception = Json.str(c, "exception", null);
            if (exception != null && (exception.contains("dev.mcstatus.watchtower.core.report.ReportEngine")
                || exception.contains("dev.mcstatus.watchtower.core.report.engine.ReportEngine"))) {
                JsonObject rec = new JsonObject();
                String severeMessage;
                AdviceDecision d = engineMissingDecision(limits);
                if (d.fromFallback() || !(d.data().get("why") instanceof String)) {
                    rec.addProperty("mod_id", "watchtower");
                    rec.addProperty("category", ModErrorCategory.ENGINE_PACKAGING.id());
                    rec.addProperty("severity", "warning");
                    rec.addProperty("why", common("engine_missing_why"));
                    rec.addProperty("fix", dr("mod_fix_engine_missing"));
                    rec.addProperty("install_hint", common("engine_missing_install_hint"));
                    severeMessage = dr("mod_severe_engine_missing");
                } else {
                    Map<String, Object> vals = RulebookText.values("mod", "watchtower");
                    rec.addProperty("mod_id", "watchtower");
                    rec.addProperty("category", ModErrorCategory.ENGINE_PACKAGING.id());
                    rec.addProperty("severity", severityWord(d));
                    rec.addProperty("why", words(d, "why", vals));
                    rec.addProperty("fix", words(d, "fix", vals));
                    rec.addProperty("install_hint", words(d, "install_hint", vals));
                    severeMessage = words(d, "severe_message", vals);
                }
                rec.addProperty("count", 1);
                rec.addProperty("crash_derived", true);
                if (exception != null && !exception.isBlank()) {
                    rec.addProperty("sample_line", exception);
                }
                recommendations.add(rec);
                severe.add(new SevereModIssue("watchtower", severeMessage, ModErrorCategory.ENGINE_PACKAGING));
                return;
            }
        }
    }

    static boolean watchtowerInstallSufficient(JsonObject meta, JsonObject optional) {
        String engine = meta != null ? Json.str(meta, "engine_version", null) : null;
        if (engine == null || compareVersions(engine, "4.0.5") < 0) {
            return false;
        }
        String modVer = findWatchtowerModVersion(optional);
        return modVer != null && compareVersions(modVer, "2.0.5") >= 0;
    }

    private static String findWatchtowerModVersion(JsonObject optional) {
        if (optional == null) {
            return null;
        }
        String fromNative = modVersionIn(optional, "watchtower_native");
        if (fromNative != null) {
            return fromNative;
        }
        return modVersionIn(optional, "mods");
    }

    private static String modVersionIn(JsonObject optional, String key) {
        if (!optional.has(key)) {
            return null;
        }
        JsonElement el = optional.get(key);
        JsonArray mods;
        if (el.isJsonObject() && el.getAsJsonObject().has("mods")) {
            mods = el.getAsJsonObject().getAsJsonArray("mods");
        } else if (el.isJsonArray()) {
            mods = el.getAsJsonArray();
        } else {
            return null;
        }
        for (JsonElement m : mods) {
            if (!m.isJsonObject()) {
                continue;
            }
            JsonObject mod = m.getAsJsonObject();
            if ("watchtower".equals(Json.str(mod, "id", null))) {
                return Json.str(mod, "version", null);
            }
        }
        return null;
    }

    /** Orders by {@link VersionCompare}; a pair it cannot order reads as equal (R13 D12). */
    static int compareVersions(String a, String b) {
        return switch (VersionCompare.compare(a, b)) {
            case LESS -> -1;
            case GREATER -> 1;
            case EQUAL, INCOMPARABLE -> 0;
        };
    }

    /** The advice for one mod row: the rules answer, and the frozen advice below answers when no rule does. */
    static JsonObject recommendation(String modId, ModErrorCategory category, int total, JsonObject cats,
                                     JsonObject row, LimitResolver limits) {
        return recommendation(modId, category, total, cats, row, false, limits);
    }

    static JsonObject recommendation(String modId, ModErrorCategory category, int total, JsonObject cats,
                                     JsonObject row, boolean priorityCrash, LimitResolver limits) {
        AdviceDecision d = decisionFor(modId, category, total, Json.bool(row, "boot_only", false),
                priorityCrash, limits);
        if (d.fromFallback() || !(d.data().get("why") instanceof String)) {
            return frozenRecommendation(modId, category, total, cats, row, limits);
        }
        return ruleRecommendation(d, modId, category, total, cats, row, limits);
    }

    private static final String MOD_FAMILY = "mod";
    private static final String SEV_WARNING = "warning";
    private static final String SEV_INFO = "info";
    private static final String SEV_LOW = "low";

    /** A game-advice sentence from the built-in text, by its short name. Only the frozen fallback uses this. */
    /** Key prefix of the advice text in rulebook/text/dr-advice.yaml. */
    private static final String DR = "text.dradvice.";
    private static final String COMMON = "text.common.";

    /** The sentences the built-in rules name for the rows of {@link ModLogCause}. A rule that names another one keeps its words. */
    private static final Set<String> BUILTIN_WHY = Set.of(DR + "mod_why_missing_item", DR + "mod_why_compat",
            DR + "mod_why_format", DR + "mod_why_registry", DR + "mod_why_loot",
            DR + "log_why_load", DR + "log_why_version", DR + "log_why_corrupt", DR + "log_why_config",
            DR + "why_default", COMMON + "engine_packaging_why");

    private static String dr(String name) {
        return builtinText(DR + name);
    }

    private static String common(String name) {
        return builtinText(COMMON + name);
    }

    /** The built-in sentence, never the installed one: the frozen fallback must not change with a local book. */
    private static String builtinText(String id) {
        String t = dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook().text().get(id);
        return t == null ? id : t;
    }

    /** One decision for one mod row. The rules own the sentences, the action words and the worry words. */
    static AdviceDecision decisionFor(String modId, ModErrorCategory category, int total, boolean bootOnly,
                                      boolean priorityCrash, LimitResolver limits) {
        return decideMod(category.id(), category.severityRank(), total, bootOnly, priorityCrash, limits);
    }

    /** The decision for the crash row that says the WatchTower engine classes were missing. */
    static AdviceDecision engineMissingDecision(LimitResolver limits) {
        return decideMod("engine_missing", ModErrorCategory.ENGINE_PACKAGING.severityRank(), 1, false, false,
                limits);
    }

    /** The facts a mod advice bag carries. The fact-supply check reads this set. */
    public static final java.util.Set<String> FACT_NAMES = java.util.Set.of(
            "mod.error_category", "mod.category_rank", "mod.error_count", "mod.boot_only", "mod.priority_crash");

    public static java.util.Set<String> factNames() {
        return FACT_NAMES;
    }

    static Facts bagFor(String categoryId, int rank, int total, boolean bootOnly,
                        boolean priorityCrash) {
        return Facts.builder(FactCatalogue.builtin())
                .put("mod.error_category", categoryId)
                .put("mod.category_rank", (double) rank)
                .put("mod.error_count", (double) total)
                .put("mod.boot_only", bootOnly)
                .put("mod.priority_crash", priorityCrash)
                .build();
    }

    private static AdviceDecision decideMod(String categoryId, int rank, int total, boolean bootOnly,
                                            boolean priorityCrash, LimitResolver limits) {
        Facts bag = bagFor(categoryId, rank, total, bootOnly, priorityCrash);
        AdviceDecision d = AdviceRules.decideAll(bag, Set.of(MOD_FAMILY), AdviceFallback.nothing(), limits)
                .get(MOD_FAMILY);
        return d == null ? AdviceDecision.none() : d;
    }

    /** The severity word the report file uses: warn reads as warning, and the low verdict stays low. */
    private static String severityWord(AdviceDecision d) {
        return switch (d.severity()) {
            case "critical" -> "critical";
            case "warn" -> "warning";
            default -> "log_noise".equals(d.verdict()) ? "low" : "info";
        };
    }

    /** The sentence a rule names in its data, with the mod filled in. Empty when the rule names none. */
    private static String words(AdviceDecision d, String key, Map<String, Object> vals) {
        return d.data().get(key) instanceof String id ? RulebookText.say(id, vals) : "";
    }

    private static JsonObject ruleRecommendation(AdviceDecision d, String modId, ModErrorCategory category,
                                                 int total, JsonObject cats, JsonObject row,
                                                 LimitResolver limits) {
        Map<String, Object> data = d.data();
        String partner = null;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("mod", modId);
        vals.put("total", String.valueOf(total));
        vals.put("partner", partner != null ? partner : words(d, "partner_default", RulebookText.values()));
        Map<String, Object> actionVals = new LinkedHashMap<>(vals);
        if (partner == null) {
            actionVals.put("partner", words(d, "action_partner_default", RulebookText.values()));
        }

        JsonObject rec = new JsonObject();
        rec.addProperty("mod_id", modId);
        rec.addProperty("category", category.id());
        rec.addProperty("count", total);
        rec.addProperty("severity", severityWord(d));
        rec.add("by_category", cats.deepCopy());
        copySampleFields(row, rec);
        if (Json.bool(row, "boot_only", false)) {
            rec.addProperty("boot_only", true);
            rec.addProperty("blocking", category != ModErrorCategory.MOD_VERSION_MISMATCH || isSevere(category, cats, total));
        }

        if (data.containsKey("display_name")) {
            rec.addProperty("display_name", words(d, "display_name", vals));
        }
        String why = words(d, "why", vals);
        rec.addProperty("why", why);
        rec.addProperty("fix", words(d, "fix", vals));
        if (data.containsKey("install_hint")) {
            rec.addProperty("install_hint", words(d, "install_hint", vals));
        }
        if (data.get("steps") instanceof List<?> ids) {
            JsonArray steps = new JsonArray();
            for (Object id : ids) {
                steps.add(RulebookText.say(String.valueOf(id), vals));
            }
            rec.add("fix_steps", steps);
        }

        boolean explains = Boolean.TRUE.equals(data.get("explains"));
        if (!explains) {
            applyRuleWorry(rec, d, vals, null);
        }
        if (row.has("top_recipes") && row.getAsJsonArray("top_recipes").size() > 0) {
            rec.add("top_recipes", row.getAsJsonArray("top_recipes").deepCopy());
        }
        if (explains) {
            applyRuleWorry(rec, d, vals, why);
        }
        if (data.get("action") instanceof String action && !action.isEmpty()) {
            rec.addProperty("action", action);
            rec.addProperty("action_detail", words(d, "action_detail", actionVals));
        }
        applyHintBundle(rec, modId, category, row, limits);
        return rec;
    }

    private static void applyRuleWorry(JsonObject rec, AdviceDecision d, Map<String, Object> vals, String explanation) {
        if (explanation != null) {
            rec.addProperty("explanation", explanation);
        }
        Map<String, Object> data = d.data();
        if (data.get("worry_level") instanceof String level) {
            rec.addProperty("worry_level", level);
        }
        if (data.get("action_needed") instanceof Boolean needed) {
            rec.addProperty("action_needed", needed);
        }
        if (data.containsKey("should_worry")) {
            rec.addProperty("should_worry", words(d, "should_worry", vals));
        }
    }

    private static void applyHintBundle(JsonObject rec, String modId, ModErrorCategory category, JsonObject row,
                                        LimitResolver limits) {
        String sample = row.has("sample_line") ? row.get("sample_line").getAsString() : null;
        JsonObject hintBundle = ModHintEngine.buildHintBundle(modId, category.id(), sample, limits);
        if (hintBundle.has("fix_steps") && !rec.has("fix_steps")) {
            rec.add("fix_steps", hintBundle.getAsJsonArray("fix_steps").deepCopy());
        }
        if (hintBundle.has("doc_url")) {
            rec.addProperty("doc_url", hintBundle.get("doc_url").getAsString());
        }
        if (hintBundle.has("tech_hint_id")) {
            rec.addProperty("tech_hint_id", hintBundle.get("tech_hint_id").getAsString());
        }
    }

    /** Today's advice, frozen. It answers only when no rule does. */
    static JsonObject frozenRecommendation(
            String modId,
            ModErrorCategory category,
            int total,
            JsonObject cats,
            JsonObject row,
            LimitResolver limits) {
        JsonObject rec = new JsonObject();
        rec.addProperty("mod_id", modId);
        rec.addProperty("category", category.id());
        rec.addProperty("count", total);
        // A version mismatch is advice (info); it reaches the issues only through isSevere (LL2 #1).
        String severity = category == ModErrorCategory.MOD_VERSION_MISMATCH ? SEV_INFO
                : category.severityRank() >= 4 ? SEV_WARNING
                : category.severityRank() >= 2 ? SEV_INFO : SEV_LOW;
        rec.addProperty("severity", severity);
        rec.add("by_category", cats.deepCopy());

        copySampleFields(row, rec);
        if (Json.bool(row, "boot_only", false)) {
            rec.addProperty("boot_only", true);
            rec.addProperty("blocking", category != ModErrorCategory.MOD_VERSION_MISMATCH || isSevere(category, cats, total));
        }

        switch (category) {
            case RECIPE_MISSING_ITEM -> {
                rec.addProperty("why", "Recipes or tags reference items/blocks from " + modId
                        + " that are not registered at load time.");
                String missingFix = RulebookText.say("text.dradvice.mod_fix_missing_item", RulebookText.values("mod", modId));
                rec.addProperty("fix", missingFix);
                rec.addProperty("install_hint", RulebookText.say("text.dradvice.hint_missing_item",
                        RulebookText.values("mod", modId)));
            }
            case RECIPE_COMPAT -> {
                String partner = RulebookText.say("text.dradvice.mod_partner_default", RulebookText.values());
                rec.addProperty("why", "Integration recipes between " + modId + " and " + partner
                        + " reference missing items or serializers.");
                rec.addProperty("fix", "Update both " + modId + " and " + partner
                        + " to versions tested together, or ignore if the server runs normally.");
                rec.addProperty("install_hint", dr("mod_hint_compat"));
            }
            case RECIPE_FORMAT -> {
                rec.addProperty("why", "Recipe JSON or ingredient serializers for " + modId
                        + " do not match the NeoForge/Minecraft version.");
                rec.addProperty("fix", "Update " + modId + " to a build for your Minecraft/NeoForge version. If the file comes from a datapack or a KubeJS script, fix that file instead. Back up the file before you change it.");
                rec.addProperty("install_hint", dr("mod_hint_format"));
            }
            case REGISTRY_MISSING -> {
                rec.addProperty("why", "Items, blocks, or fluids from " + modId
                        + " are referenced but not registered.");
                String registryFix = RulebookText.say("text.dradvice.mod_fix_registry", RulebookText.values("mod", modId));
                rec.addProperty("fix", registryFix);
                rec.addProperty("install_hint", RulebookText.say("text.dradvice.mod_hint_registry",
                        RulebookText.values("mod", modId)));
            }
            case LOOT_PARSE -> {
                rec.addProperty("why", "Loot tables referencing " + modId + " resources failed to parse.");
                rec.addProperty("fix", "Update " + modId + " or remove broken loot/datapack overrides.");
                rec.addProperty("install_hint", dr("mod_hint_loot"));
            }
            case MOD_VERSION_MISMATCH -> {
                frozenWords(rec, modId, "log_why_version", "log_step_match", "log_step_look_backup", "log_step_match", "log_step_author");
            }
            case MOD_CORRUPT -> {
                frozenWords(rec, modId, "log_why_corrupt", "log_step_match", "log_step_corrupt", "log_step_match", "log_step_author");
            }
            case MOD_LOAD_FAILED -> {
                frozenWords(rec, modId, "log_why_load", "log_step_match", "log_step_load", "log_step_match", "log_step_author");
            }
            case SERVER_CONFIG_CORRUPT -> {
                frozenWords(rec, modId, "log_why_config", "log_step_config_fix",
                        "log_step_config_read", "log_step_config_none", "log_step_config_fix");
            }
            case CLIENT_ON_SERVER -> {
                rec.addProperty("display_name", ModErrorCategory.CLIENT_ON_SERVER_DISPLAY);
                rec.addProperty("why", ModErrorCategory.CLIENT_ON_SERVER_WHAT);
                rec.addProperty("fix", ModErrorCategory.CLIENT_ON_SERVER_WORRY);
                rec.addProperty("install_hint",
                        dr("mod_hint_client"));
                rec.addProperty("severity", "info");
                rec.addProperty("worry_level", "informational");
                rec.addProperty("action_needed", false);
                rec.addProperty("should_worry", ModErrorCategory.CLIENT_ON_SERVER_WORRY);
            }
            case ENGINE_PACKAGING -> {
                rec.addProperty("why", common("engine_packaging_why"));
                rec.addProperty("fix", dr("mod_fix_engine_packaging"));
                rec.addProperty("install_hint", common("engine_packaging_install_hint"));
            }
            case MOD_MISSING_MIGRATION -> {
                rec.addProperty("why", modId + " logged " + total + " error(s) in the lookback window.");
                rec.addProperty("fix", builtinText("text.advice.mod.missing_migration_fix"));
                rec.addProperty("install_hint", "If something does not work, send these lines to the author of " + modId + ".");
            }
            default -> {
                rec.addProperty("why", modId + " logged " + total + " error(s) in the lookback window.");
                rec.addProperty("fix", dr("mod_fix_default"));
                rec.addProperty("install_hint", "If something does not work, send these lines to the author of " + modId + ".");
            }
        }

        if (row.has("top_recipes") && row.getAsJsonArray("top_recipes").size() > 0) {
            rec.add("top_recipes", row.getAsJsonArray("top_recipes").deepCopy());
        }
        if (category != ModErrorCategory.CLIENT_ON_SERVER) {
            applyWorryMetadata(rec, category);
        }
        applyUpdateAction(rec, category, modId);
        applyHintBundle(rec, modId, category, row, limits);
        return rec;
    }

    private static void applyUpdateAction(
            JsonObject rec,
            ModErrorCategory category,
            String modId) {
        switch (category) {
            case RECIPE_COMPAT -> {
                String partner = RulebookText.say("text.dradvice.partner_paired", RulebookText.values());
                rec.addProperty("action", "pair_update");
                rec.addProperty("action_detail",
                        "Update both " + modId + " and " + partner + " to versions tested on your Minecraft version.");
            }
            case RECIPE_MISSING_ITEM, REGISTRY_MISSING -> {
                rec.addProperty("action", "install");
                rec.addProperty("action_detail", RulebookText.say("text.dradvice.action_install",
                        RulebookText.values("mod", modId)));
            }
            case RECIPE_FORMAT -> {
                rec.addProperty("action", "update");
                rec.addProperty("action_detail",
                        "Update " + modId + " to a build for your Minecraft/NeoForge version. If the file comes from a datapack or a KubeJS script, fix that file instead. Back up the file before you change it.");
            }
            default -> {
            }
        }
    }

    private static void applyWorryMetadata(JsonObject rec, ModErrorCategory category) {
        if (rec.has("why")) {
            rec.addProperty("explanation", rec.get("why").getAsString());
        }
        int rank = category.severityRank();
        if (rank >= 5) {
            rec.addProperty("worry_level", "critical");
            rec.addProperty("action_needed", true);
            rec.addProperty("should_worry",
                    dr("mod_worry_blocked"));
        } else if (rank >= 4) {
            rec.addProperty("worry_level", "action");
            rec.addProperty("action_needed", true);
            rec.addProperty("should_worry",
                    category == ModErrorCategory.SERVER_CONFIG_CORRUPT ? dr("mod_worry_config") : dr("mod_worry_listed_file"));
        } else if (rank >= 3) {
            rec.addProperty("worry_level", "monitor");
            rec.addProperty("action_needed", false);
            rec.addProperty("should_worry",
                    dr("mod_worry_gaps"));
        } else if (rank >= 2) {
            rec.addProperty("worry_level", "monitor");
            rec.addProperty("action_needed", false);
            rec.addProperty("should_worry",
                    dr("mod_worry_harmless"));
        } else if (rank >= 1) {
            rec.addProperty("worry_level", "low");
            rec.addProperty("action_needed", false);
            rec.addProperty("should_worry",
                    dr("mod_worry_noise"));
        }
        if (category == ModErrorCategory.MOD_VERSION_MISMATCH) {
            rec.addProperty("worry_level", "informational");
            rec.addProperty("action_needed", false);
        } else if (category == ModErrorCategory.CLIENT_ON_SERVER) {
            rec.addProperty("worry_level", "informational");
            rec.addProperty("action_needed", false);
            rec.addProperty("should_worry", ModErrorCategory.CLIENT_ON_SERVER_WORRY);
        }
    }

    private static void copySampleFields(JsonObject row, JsonObject rec) {
        if (row.has("sample_line")) {
            rec.addProperty("sample_line", row.get("sample_line").getAsString());
        }
        if (row.has("sample_lines") && row.get("sample_lines").isJsonArray()) {
            rec.add("sample_lines", row.getAsJsonArray("sample_lines").deepCopy());
        }
    }

    /**
     * A mod whose id starts with another installed mod's id (thirstcanteen and thirst) can add to that mod.
     * Name it, with its version, in a note beside the steps.
     */
    private static void addParentModStep(JsonObject rec, String modId, JsonObject optional) {
        if (optional == null || !optional.has("mods") || !optional.get("mods").isJsonArray()) {
            return;
        }
        JsonObject parent = null;
        for (JsonElement el : optional.getAsJsonArray("mods")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject m = el.getAsJsonObject();
            String id = Json.str(m, "id", "");
            if (id.length() >= 4 && !id.equals(modId) && modId.startsWith(id)
                    && (parent == null || id.length() > Json.str(parent, "id", "").length())) {
                parent = m;
            }
        }
        if (parent == null) {
            return;
        }
        String name = Json.str(parent, "name", Json.str(parent, "id", ""));
        String version = Json.str(parent, "version", "?");
        String step = RulebookText.say("text.dradvice.version_parent_step",
                RulebookText.values("mod", modId, "parent", name, "version", version));
        rec.addProperty("parent_mod", name);
        rec.addProperty("parent_note", step);
    }

    /** The built-in words of a frozen row: the sentence, the fix and the steps. */
    private static void frozenWords(JsonObject rec, String modId, String why, String fix, String... steps) {
        rec.addProperty("why", dr(why).replace("{mod}", modId));
        rec.addProperty("fix", dr(fix).replace("{mod}", modId));
        JsonArray out = new JsonArray();
        for (String step : steps) {
            out.add(dr(step).replace("{mod}", modId));
        }
        rec.add("fix_steps", out);
    }
}
