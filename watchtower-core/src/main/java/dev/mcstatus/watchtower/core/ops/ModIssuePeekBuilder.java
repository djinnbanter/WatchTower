package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.ModErrorCategory;
import dev.mcstatus.watchtower.core.analyze.ModLogCause;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.AdviceFallback;
import dev.mcstatus.watchtower.core.findings.AdviceRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.analyze.ModHintEngine;
import dev.mcstatus.watchtower.core.util.Json;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Builds live mod issue peek entries from scan-sourced mod log error aggregates.
 */
public final class ModIssuePeekBuilder {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final int MAX_PEEK_ENTRIES = 5;

    private ModIssuePeekBuilder() {
    }

    public static JsonArray buildPeekEntries(JsonArray modLogErrors, LimitResolver limits) {
        return buildPeekEntries(modLogErrors, 0, limits);
    }

    public static JsonArray buildPeekEntries(JsonArray modLogErrors, int seqBase, LimitResolver limits) {
        return buildPeekEntries(modLogErrors, seqBase, limits, null);
    }

    /**
     * Same, with the ids of the mods the server loads. With them, a data or recipe line that only names a mod that is
     * not loaded is optional compat data (info). Null or empty: no line is called optional for its namespace.
     */
    public static JsonArray buildPeekEntries(JsonArray modLogErrors, int seqBase, LimitResolver limits,
                                             java.util.Set<String> loadedModIds) {
        return buildPeekEntries(modLogErrors, seqBase, limits, loadedModIds, null);
    }

    /**
     * Same, with the installed mods list (e.g. {@code running_mods.mods}) so {@code MOD_VERSION_MISMATCH}
     * rows can identify a matching parent mod.
     */
    public static JsonArray buildPeekEntries(JsonArray modLogErrors, int seqBase, LimitResolver limits,
                                             java.util.Set<String> loadedModIds, JsonArray installedMods) {
        if (modLogErrors == null || modLogErrors.isEmpty()) {
            return new JsonArray();
        }
        List<JsonObject> ranked = new ArrayList<>();
        for (JsonObject row : ModLogCause.oneRowPerMod(modLogErrors)) {
            if (dev.mcstatus.watchtower.core.analyze.ModErrorCategory.isClientOnlyRow(row)) {
                continue;
            }
            ranked.add(row);
        }
        ranked.sort(Comparator
                .comparingInt((JsonObject o) -> severityRank(o)).reversed()
                .thenComparing(Comparator.<JsonObject>comparingInt(
                        o -> o.has("total") ? o.get("total").getAsInt() : 0).reversed()));

        JsonArray out = new JsonArray();
        int seq = seqBase;
        for (JsonObject row : ranked) {
            if (out.size() >= MAX_PEEK_ENTRIES) {
                break;
            }
            out.add(buildPeekEntry(row, seq++, limits, loadedModIds, installedMods));
        }
        return out;
    }

    public static JsonObject buildPeekEntry(JsonObject modErrorRow, LimitResolver limits) {
        return buildPeekEntry(modErrorRow, 0, limits);
    }

    public static JsonObject buildPeekEntry(JsonObject modErrorRow, int seq, LimitResolver limits) {
        return buildPeekEntry(modErrorRow, seq, limits, null);
    }

    public static JsonObject buildPeekEntry(JsonObject modErrorRow, int seq, LimitResolver limits,
                                            java.util.Set<String> loadedModIds) {
        return buildPeekEntry(modErrorRow, seq, limits, loadedModIds, null);
    }

    public static JsonObject buildPeekEntry(JsonObject modErrorRow, int seq, LimitResolver limits,
                                            java.util.Set<String> loadedModIds, JsonArray installedMods) {
        String modId = modErrorRow.has("mod_id") ? modErrorRow.get("mod_id").getAsString() : "unknown";
        int total = modErrorRow.has("total") ? modErrorRow.get("total").getAsInt() : 1;
        String ownCat = modErrorRow.has("top_category") ? modErrorRow.get("top_category").getAsString() : "logger_error";
        String topCat = leadingId(modErrorRow);
        String categoryLabel = !topCat.equals(ownCat) ? category(topCat).briefLabel() : modErrorRow.has("category_label")
                ? modErrorRow.get("category_label").getAsString()
                : topCat.replace('_', ' ');

        JsonObject entry = new JsonObject();
        entry.addProperty("id", "MOD-" + modId);
        entry.addProperty("mod_id", modId);
        // A chat line or a quote that has the words of a failed load is no failed load.
        boolean quietRow = quietMismatch(modErrorRow) || ModLogCause.unproven(modErrorRow, topCat);
        entry.addProperty("severity", quietRow ? "info" : severityName(modErrorRow, modId, loadedModIds));
        entry.addProperty("time", ZonedDateTime.now(ZoneId.systemDefault()).format(ISO));
        entry.addProperty("title", String.format(Locale.US, "%s — %d log error%s (%s)",
                modId, total, total == 1 ? "" : "s",
                quietMismatch(modErrorRow) ? "access transformer file missing" : categoryLabel));
        entry.addProperty("narrative", buildNarrative(modId, total, categoryLabel, modErrorRow));
        entry.addProperty("top_category", topCat);
        ModErrorCategory category = category(topCat);
        boolean quiet = quietMismatch(modErrorRow);
        entry.addProperty("summary", ModLogCause.issueWhy(modId, category, modErrorRow, quiet));
        JsonArray issueSteps = new JsonArray();
        ModLogCause.issueSteps(modId, category, modErrorRow, quiet).forEach(issueSteps::add);
        entry.add("issue_steps", issueSteps);
        if (modErrorRow.has("sample_line")) {
            entry.addProperty("sample_line", modErrorRow.get("sample_line").getAsString());
        }
        entry.addProperty("source", OpsCacheSchema.SOURCE_SCAN);
        entry.addProperty("resolved", false);
        // The explainer fields of the row (reason, verdict, what the files are for), so Problems and Issues say one thing.
        for (String key : List.of("reason_kind", "reason_title", "reason", "verdict", "verdict_label", "reasons", "display_name")) {
            if (modErrorRow.has(key)) {
                entry.add(key, modErrorRow.get(key).deepCopy());
            }
        }

        if (!quietRow && category.severityRank() >= 4) {
            applyInstallHint(entry, modId, category, total, modErrorRow, limits);
        }
        if (category == ModErrorCategory.MOD_VERSION_MISMATCH && !quietRow && installedMods != null) {
            applyParentModStep(entry, modId, installedMods);
        }

        JsonArray hints = new JsonArray();
        String sample = modErrorRow.has("sample_line") ? modErrorRow.get("sample_line").getAsString() : null;
        JsonObject bundle = ModHintEngine.buildHintBundle(modId, topCat, sample, limits);
        if (bundle.has("tech_hint_id") && bundle.has("hints") && !quiet) {
            bundle.getAsJsonArray("hints").forEach(hints::add);
        } else {
            // One set of steps in all places.
            issueSteps.forEach(hints::add);
        }
        entry.add("hints", hints);
        if (bundle.has("fix_steps") && !quiet) {
            entry.add("fix_steps", bundle.getAsJsonArray("fix_steps").deepCopy());
        }
        if (bundle.has("doc_url") && !quiet) {
            entry.addProperty("doc_url", bundle.get("doc_url").getAsString());
        }
        if (bundle.has("tech_hint_id")) {
            entry.addProperty("tech_hint_id", bundle.get("tech_hint_id").getAsString());
        }
        return entry;
    }

    private static void applyInstallHint(JsonObject entry, String modId, ModErrorCategory category, int total,
                                         JsonObject row, LimitResolver limits) {
        if (limits != null) {
            Facts bag = Facts.builder(FactCatalogue.builtin())
                    .put("mod.error_category", category.id())
                    .put("mod.category_rank", (double) category.severityRank())
                    .put("mod.error_count", (double) total)
                    .put("mod.boot_only", Json.bool(row, "boot_only", false))
                    .put("mod.priority_crash", false)
                    .build();
            AdviceDecision decision = AdviceRules
                    .decideAll(bag, java.util.Set.of("mod"), AdviceFallback.nothing(), limits)
                    .get("mod");
            if (decision != null && !decision.fromFallback() && decision.data().get("why") instanceof String) {
                if (decision.data().get("install_hint") instanceof String hintId && !hintId.isBlank()) {
                    entry.addProperty("install_hint", RulebookText.say(hintId,
                            RulebookText.values("mod", modId, "total", String.valueOf(total))));
                }
                return;
            }
        }
        if (category == ModErrorCategory.ENGINE_PACKAGING) {
            String hint = RulebookService.builtinBook().text().get("text.common.engine_packaging_install_hint");
            if (hint != null && !hint.isBlank()) {
                entry.addProperty("install_hint", hint);
            }
        }
    }

    private static void applyParentModStep(JsonObject entry, String modId, JsonArray installedMods) {
        JsonObject parent = null;
        for (JsonElement el : installedMods) {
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
        String name = Json.str(parent, "name", Json.str(parent, "display_name", Json.str(parent, "id", "")));
        String version = Json.str(parent, "version", "?");
        String step = RulebookText.say("text.dradvice.version_parent_step",
                RulebookText.values("mod", modId, "parent", name, "version", version));
        entry.addProperty("parent_mod", name);
        entry.addProperty("parent_note", step);
    }

    private static String buildNarrative(String modId, int total, String categoryLabel, JsonObject row) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "%s logged %d error line%s in the scan window",
                modId, total, total == 1 ? "" : "s"));
        if (categoryLabel != null && !categoryLabel.isBlank()) {
            sb.append(" (").append(categoryLabel).append(")");
        }
        sb.append(".");
        if (row.has("sample_line")) {
            String sample = row.get("sample_line").getAsString();
            if (sample.length() > 100) {
                sample = sample.substring(0, 100) + "…";
            }
            sb.append(" Sample: ").append(sample);
        }
        return sb.toString();
    }

    /** LL4 #2: a missing access transformer line alone stays info, as the advisor row does. */
    private static boolean quietMismatch(JsonObject row) {
        // Other errors count only when they are counted on this row: the same line again is no other error.
        return "mod_version_mismatch".equals(leadingId(row)) && !ModLogCause.unproven(row, "mod_version_mismatch")
                && !ModLogCause.hasOtherErrors(ModLogCause.provenCounts(row), "mod_version_mismatch");
    }

    /** The category the row is told with, as in the advice row. */
    private static String leadingId(JsonObject row) {
        ModErrorCategory lead = ModLogCause.leading(row);
        return lead != null ? lead.id() : row.has("top_category") ? row.get("top_category").getAsString() : "logger_error";
    }

    private static int severityRank(JsonObject row) {
        String id = leadingId(row);
        for (ModErrorCategory c : ModErrorCategory.values()) {
            if (c.id().equals(id)) {
                return c.severityRank();
            }
        }
        return ModErrorCategory.LOGGER_ERROR.severityRank();
    }

    private static ModErrorCategory category(String id) {
        for (ModErrorCategory c : ModErrorCategory.values()) {
            if (c.id().equals(id)) {
                return c;
            }
        }
        return ModErrorCategory.LOGGER_ERROR;
    }

    /** The data, recipe and loot categories: a broken file of a loaded mod is a warning (LL5 Patch 9). */
    private static final java.util.Set<String> DATA_CATEGORIES = java.util.Set.of(
            ModErrorCategory.RECIPE_MISSING_ITEM.id(), ModErrorCategory.RECIPE_COMPAT.id(),
            ModErrorCategory.RECIPE_FORMAT.id(), ModErrorCategory.REGISTRY_MISSING.id(),
            ModErrorCategory.LOOT_PARSE.id());

    private static final java.util.regex.Pattern ERROR_LEVEL = java.util.regex.Pattern.compile("/(?:ERROR|FATAL)\\]");

    /**
     * A failed load, a damaged jar and a broken config are critical. An ERROR line about a data, recipe or loot file
     * of a loaded mod is a warning, unless it is optional compat data ({@link NamespaceRelevance}). Any other error line
     * alone is info (LL4 G10).
     */
    static String severityName(JsonObject row, String modId, java.util.Set<String> loadedModIds) {
        if (severityRank(row) >= 4) {
            return "critical";
        }
        String sample = row.has("sample_line") ? row.get("sample_line").getAsString() : null;
        if (sample == null || !DATA_CATEGORIES.contains(leadingId(row)) || !ERROR_LEVEL.matcher(sample).find()) {
            return "info";
        }
        boolean known = loadedModIds != null && !loadedModIds.isEmpty();
        if (known && !loadedModIds.contains(modId)) {
            return "info";
        }
        if (NamespaceRelevance.hasSkipPhrase(sample)) {
            return "info";
        }
        // The row's own namespace is the file itself, not optional data of another mod.
        java.util.Set<String> loaded = known ? new java.util.HashSet<>(loadedModIds) : loadedModIds;
        if (known) {
            loaded.add(modId);
        }
        // Only a record of the game's own data loaders proves a broken file (ModLogCause keeps those as data_files);
        // a mod that quotes the words, or its own logger, stays info.
        JsonArray files = row.has("data_files") && row.get("data_files").isJsonArray()
                ? row.getAsJsonArray("data_files") : null;
        if (files == null || files.isEmpty()) {
            return "info";
        }
        // The sample line is cut, so the files say what is missing. Info only when every file misses an id of a mod
        // that is not loaded: one file that is broken for another reason keeps the warning.
        for (JsonElement f : files) {
            String missing = f.isJsonObject() && f.getAsJsonObject().has("missing")
                    ? f.getAsJsonObject().get("missing").getAsString() : null;
            if (!NamespaceRelevance.isOfAModNotLoaded(missing, loaded)) {
                return "warning";
            }
        }
        return "info";
    }
}
