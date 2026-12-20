package dev.mcstatus.watchtower.core.report.dr;

import java.util.Locale;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.frozen.ReportDrFrozen;
import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.ReportIssueRules;
import dev.mcstatus.watchtower.core.report.DrLogAnchorFinder;
import dev.mcstatus.watchtower.core.report.DrLogFileSelector;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compares mod sets from baseline (last successful start) vs latest failed attempt logs.
 */
public final class DrModListDiffAnalyzer {

    /** The report rule id this analyzer raises (R15b spec 5.3, call 5). */
    public static final String SET_CHANGED_ID = "issue.mod.set-changed";

    static final Set<String> REPORT_IDS = Set.of(SET_CHANGED_ID);

    /** The report facts the rule of that id reads. */
    public static final String FACT_MODS_ADDED = "report.dr.mods_added";
    public static final String FACT_MODS_REMOVED = "report.dr.mods_removed";
    public static final String FACT_MODS_UPDATED = "report.dr.mods_updated";
    public static final String FACT_CHANGED_MOD_IN_ISSUE = "report.dr.changed_mod_in_issue";

    /** The facts this analyzer puts in its report bag ({@link #reportBag}), every one on every report. */
    public static final Set<String> REPORT_FACT_NAMES = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            FACT_MODS_ADDED, FACT_MODS_REMOVED, FACT_MODS_UPDATED, FACT_CHANGED_MOD_IN_ISSUE)));

    private DrModListDiffAnalyzer() {
    }

    /** The report bag the mod-set rule reads: the change counts and whether a changed mod is named in an issue. */
    static Facts reportBag(int added, int removed, int updated, boolean changedModInIssue, ServerScope scope) {
        return Facts.builder(FactCatalogue.builtin())
                .put(FACT_MODS_ADDED, added)
                .put(FACT_MODS_REMOVED, removed)
                .put(FACT_MODS_UPDATED, updated)
                .put(FACT_CHANGED_MOD_IN_ISSUE, changedModInIssue)
                .scope(scope)
                .build();
    }

    public record ModChange(
            String id,
            String changeType,
            String fromVersion,
            String toVersion,
            String file,
            int line
    ) {
    }

    public record ModDiffResult(
            DrModListFromLogParser.ParsedModList baseline,
            DrModListFromLogParser.ParsedModList latest,
            List<ModChange> added,
            List<ModChange> removed,
            List<ModChange> updated,
            boolean hasChanges
    ) {
    }

    public static ModDiffResult analyze(DrLogFileSelector.DrLogSelection selection) {
        DrModListFromLogParser.ParsedModList baseline = null;
        DrLogAnchorFinder.LogAnchor anchor = selection.anchor();
        if (anchor.found() && anchor.sourcePath() != null) {
            baseline = DrModListFromLogParser.parse(anchor.sourcePath(), anchor.zipEntryPath());
        }

        DrModListFromLogParser.ParsedModList latest = null;
        List<DrLogFileSelector.SelectedLogFile> regular = selection.regular();
        if (!regular.isEmpty()) {
            DrLogFileSelector.SelectedLogFile last = regular.get(regular.size() - 1);
            latest = DrModListFromLogParser.parse(last.sourcePath(), last.zipEntryPath());
        }

        if (baseline == null || latest == null) {
            return new ModDiffResult(baseline, latest, List.of(), List.of(), List.of(), false);
        }

        Map<String, DrModListFromLogParser.ModEntry> baseMods = baseline.mods();
        Map<String, DrModListFromLogParser.ModEntry> latestMods = latest.mods();

        List<ModChange> added = new ArrayList<>();
        List<ModChange> removed = new ArrayList<>();
        List<ModChange> updated = new ArrayList<>();

        for (Map.Entry<String, DrModListFromLogParser.ModEntry> e : latestMods.entrySet()) {
            if (!baseMods.containsKey(e.getKey())) {
                DrModListFromLogParser.ModEntry m = e.getValue();
                added.add(new ModChange(m.id(), "added", null, m.version(), m.sourceFile(), m.line()));
            }
        }
        for (Map.Entry<String, DrModListFromLogParser.ModEntry> e : baseMods.entrySet()) {
            if (!latestMods.containsKey(e.getKey())) {
                DrModListFromLogParser.ModEntry m = e.getValue();
                removed.add(new ModChange(m.id(), "removed", m.version(), null, m.sourceFile(), m.line()));
            }
        }
        for (Map.Entry<String, DrModListFromLogParser.ModEntry> e : latestMods.entrySet()) {
            DrModListFromLogParser.ModEntry base = baseMods.get(e.getKey());
            if (base == null) {
                continue;
            }
            String bv = base.version();
            String lv = e.getValue().version();
            if (bv != null && lv != null && !bv.equals(lv)) {
                DrModListFromLogParser.ModEntry m = e.getValue();
                updated.add(new ModChange(m.id(), "updated", bv, lv, m.sourceFile(), m.line()));
            }
        }

        boolean hasChanges = !added.isEmpty() || !removed.isEmpty() || !updated.isEmpty();
        return new ModDiffResult(baseline, latest, added, removed, updated, hasChanges);
    }

    public static JsonObject toJson(ModDiffResult result, DrLogAnchorFinder.LogAnchor anchor) {
        JsonObject o = new JsonObject();
        if (anchor.found()) {
            JsonObject src = new JsonObject();
            src.addProperty("file", anchor.zipEntryPath());
            src.addProperty("line", anchor.line());
            if (anchor.anchorTime() != null) {
                src.addProperty("time", anchor.anchorTime().toString());
            }
            o.add("baseline_source", src);
        }
        o.add("added", changesJson(result.added()));
        o.add("removed", changesJson(result.removed()));
        o.add("updated", changesJson(result.updated()));
        o.addProperty("has_changes", result.hasChanges());
        return o;
    }

    private static JsonArray changesJson(List<ModChange> changes) {
        JsonArray arr = new JsonArray();
        for (ModChange c : changes) {
            JsonObject o = new JsonObject();
            o.addProperty("id", c.id());
            o.addProperty("change", c.changeType());
            if (c.fromVersion() != null) {
                o.addProperty("from", c.fromVersion());
            }
            if (c.toVersion() != null) {
                o.addProperty("to", c.toVersion());
            }
            JsonObject ev = new JsonObject();
            ev.addProperty("file", c.file());
            ev.addProperty("line", c.line());
            o.add("first_seen", ev);
            arr.add(o);
        }
        return arr;
    }

    public static void applyToFacts(com.google.gson.JsonObject facts, ModDiffResult diff, DrLogAnchorFinder.LogAnchor anchor) {
        applyToFacts(facts, diff, anchor, null, null);
    }

    /**
     * Same, with the rulebook the report runs ({@code null}: the installed one) and its limits ({@code null}: the
     * book's). The rule {@code issue.mod.set-changed} decides whether the row shows and its severity (R15b spec 5.3,
     * through {@link ReportIssueRules}); the sentence, fix steps and evidence are built here. A local report rule
     * with a new id adds one row with its own summary.
     */
    public static void applyToFacts(JsonObject facts, ModDiffResult diff, DrLogAnchorFinder.LogAnchor anchor,
                                    RulebookService rulebook, LimitResolver limits) {
        if (facts == null) {
            return;
        }
        com.google.gson.JsonObject optional = facts.has("optional") && facts.get("optional").isJsonObject()
                ? facts.getAsJsonObject("optional")
                : new com.google.gson.JsonObject();
        optional.add("dr_mod_diff", toJson(diff, anchor));
        facts.add("optional", optional);

        Set<String> failedMods = new HashSet<>();
        if (facts.has("issues") && facts.get("issues").isJsonArray()) {
            for (var el : facts.getAsJsonArray("issues")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("message")) {
                    String msg = el.getAsJsonObject().get("message").getAsString().toLowerCase(Locale.ROOT);
                    for (ModChange c : diff.added()) {
                        if (msg.contains(c.id())) {
                            failedMods.add(c.id());
                        }
                    }
                    for (ModChange c : diff.updated()) {
                        if (msg.contains(c.id())) {
                            failedMods.add(c.id());
                        }
                    }
                }
            }
        }

        Map<String, AdviceDecision> decided = ReportIssueRules.decideAll(rulebook,
                reportBag(diff.added().size(), diff.removed().size(), diff.updated().size(), !failedMods.isEmpty(),
                        ServerScope.fromMeta(DrCrashLoopAnalyzer.meta(facts))),
                REPORT_IDS, ReportDrFrozen.INSTANCE, limits);
        String severity = DrCrashLoopAnalyzer.severity(decided, SET_CHANGED_ID);
        if (!severity.isEmpty()) {
            List<String> changes = new ArrayList<>();
            if (!diff.added().isEmpty()) {
                changes.add(RulebookText.say("text.issue.dr_mods_added",
                        RulebookText.values("count", diff.added().size())));
            }
            if (!diff.removed().isEmpty()) {
                changes.add(RulebookText.say("text.issue.dr_mods_removed",
                        RulebookText.values("count", diff.removed().size())));
            }
            if (!diff.updated().isEmpty()) {
                changes.add(RulebookText.say("text.issue.dr_mods_updated",
                        RulebookText.values("count", diff.updated().size())));
            }
            String msg = RulebookText.say("text.issue.dr_mod_set_changed",
                    RulebookText.values("changes", String.join(" ", changes))).strip();

            JsonArray evidence = new JsonArray();
            for (ModChange c : concat(diff.added(), diff.removed(), diff.updated())) {
                if (evidence.size() >= 5) {
                    break;
                }
                JsonObject ev = new JsonObject();
                ev.addProperty("file", c.file());
                ev.addProperty("line", c.line());
                ev.addProperty("quote", c.id() + " " + c.changeType());
                evidence.add(ev);
            }

            DrCrashLoopAnalyzer.addDrIssue(facts, SET_CHANGED_ID, severity, msg,
                    List.of(RulebookText.say("text.issue.dr_mod_set_fix_review", Map.of()),
                            RulebookText.say("text.issue.dr_mod_set_fix_revert", Map.of())),
                    evidence);
        }
        DrCrashLoopAnalyzer.addLocalRows(facts, decided, REPORT_IDS);
    }

    @SafeVarargs
    private static List<ModChange> concat(List<ModChange>... lists) {
        List<ModChange> all = new ArrayList<>();
        for (List<ModChange> l : lists) {
            all.addAll(l);
        }
        return all;
    }
}
