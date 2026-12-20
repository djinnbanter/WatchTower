package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.status.StatusStamp;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.DetectorSettings;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeys;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;
import dev.mcstatus.watchtower.core.ops.issues.Pass;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Turns rulebook findings into rows on the pages. This part holds the pure helpers (the severity cap,
 * the filter for findings that can raise something, the issue row key) and the issue ledger writer.
 */
public final class RuleFindingsSink {

    public static final int OPEN_CAP = 20;
    public static final String HELD_BACK_ID = "issue.rulebook.held-back";
    public static final String CLEAN_SCANS = "rulebook_clean_scans";

    /** What a fingerprint holds for a named fact that is absent. */
    static final String FP_ABSENT = "-";
    public static final String NOTICE_PREFIX = "issue.rulebook.";
    public static final String CAP_NOTE =
            "Lowered from critical. Only built-in rules can raise a critical finding.";
    public static final String HELD_BACK_MESSAGE =
            "Some rules were held back. A source already has 20 open rule-made issues.";

    static final int DEFAULT_RESOLVE_AFTER = 2;
    static final int MAX_RESOLVE_AFTER = 10;

    /** Rule rows count passes only (no minutes and no limits), so the built-in book is enough here. */
    private static final class Lifecycle {
        static final IssueLifecycle ONE = new IssueLifecycle(LimitResolver.bookOnly(RulebookService.builtinBook()));
    }

    public RuleFindingsSink() {
    }

    /**
     * Returns new findings. The input list and its findings are not changed.
     *
     * The ceiling for an issue finding: a rule that is not built in cannot raise critical, so critical becomes
     * warning. The table lives in {@code SeverityCeiling}; {@code Findings} applies it by kind for every caller
     * that runs rules. This form is for code that holds issue findings only.
     */
    public static List<Finding> capSeverity(List<Finding> findings) {
        return dev.mcstatus.watchtower.core.findings.SeverityCeiling.cap(
                dev.mcstatus.watchtower.core.findings.RuleKind.ISSUE, findings);
    }

    /** Keeps findings with a new-format rule id and a non-blank answer key for their page. */
    public static List<Finding> raising(List<Finding> findings) {
        List<Finding> out = new ArrayList<>();
        for (Finding f : findings) {
            if (!RulebookSchema.isValidRuleId(f.ruleId())) {
                continue;
            }
            String key = raisingKey(f.showsOn());
            if (key == null) {
                continue;
            }
            if (f.result().get(key) instanceof String s && !s.isBlank()) {
                out.add(f);
            }
        }
        return out;
    }

    private static String raisingKey(String showsOn) {
        if (showsOn == null) {
            return null;
        }
        return switch (showsOn) {
            case "issues", "insights" -> "severity";
            case "advice" -> "verdict";
            case "crashes" -> "type";
            default -> null;
        };
    }

    /**
     * A copy of the ops cache whose {@code issues_live} holds only the rows the Java checks made: no rule-made
     * rows and no rulebook notices. A rule on {@code issues.open_count} must not count its own row. Both the
     * live scan and the report path read issue facts from this copy.
     */
    public static JsonObject javaOnlyFactRoot(JsonObject cache, java.util.List<IssuesLiveRecord> rows) {
        JsonObject root = new JsonObject();
        for (java.util.Map.Entry<String, com.google.gson.JsonElement> e : cache.entrySet()) {
            root.add(e.getKey(), e.getValue());
        }
        java.util.List<IssuesLiveRecord> javaRows = new java.util.ArrayList<>();
        for (IssuesLiveRecord r : rows) {
            if (r.ruleId().isBlank() && !isRulebookNotice(r.id())) {
                javaRows.add(r);
            }
        }
        IssuesLiveStore.writeAll(root, javaRows, null);
        return root;
    }

    public static boolean isRulebookNotice(String issueId) {
        return issueId != null && issueId.toLowerCase(Locale.ROOT).startsWith(NOTICE_PREFIX);
    }

    /**
     * The row key: the rule id, plus one segment per {@code key_suffix} fact. The result is a row key,
     * not a rule id, so it is never checked as one.
     */
    public static String issueKey(Finding finding, Facts facts) {
        return issueKey(finding.ruleId(), finding.result().get("key_suffix"), facts::get);
    }

    /** The same key from the parts: the rule id, its {@code key_suffix} as written, and where the facts come from. */
    public static String issueKey(String ruleId, Object keySuffix, java.util.function.Function<String, Optional<Object>> facts) {
        StringBuilder key = new StringBuilder(ruleId);
        if (keySuffix instanceof List<?> names) {
            for (Object n : names) {
                if (!(n instanceof String name)) {
                    continue;
                }
                Optional<Object> v = facts.apply(name);
                if (v.isEmpty()) {
                    continue;
                }
                String seg = sanitize(String.valueOf(v.get()));
                if (!seg.isEmpty()) {
                    key.append('.').append(seg);
                }
            }
        }
        return key.toString();
    }

    // ------------------------------------------------------------------ issues

    /**
     * The in-document form, used inside a save the caller already holds. Applies the issue findings to the
     * ledger through {@link IssueLifecycle}, moves any old {@code rulebook_clean_scans} counts onto the rows,
     * and removes that key from {@code doc}. It never saves. Findings whose {@code showsOn} is not
     * {@code issues} are ignored. Returns the new ledger list.
     */
    public List<IssuesLiveRecord> toIssues(List<Finding> findings, Facts facts, JsonObject doc,
            List<IssuesLiveRecord> ledger, String nowIso) {
        return toIssues(findings, facts, doc, ledger, nowIso, Set.of(), false);
    }

    /**
     * Same as the five-parameter form, but says which rules the run did not check. A row of a rule in
     * {@code uncheckedRuleIds}, or every row when {@code partial} is true, was not evaluated: it keeps its
     * clean-pass count as it is, because a rule that did not run has not missed the scan.
     */
    public List<IssuesLiveRecord> toIssues(List<Finding> findings, Facts facts, JsonObject doc,
            List<IssuesLiveRecord> ledger, String nowIso, Set<String> uncheckedRuleIds, boolean partial) {
        return toIssues(findings, f -> facts, doc, ledger, nowIso, uncheckedRuleIds, partial, PassInputs.DEFAULT);
    }

    /**
     * What the live pass knows that the rule pass must know too: which checks are switched off, whether backup
     * tracking is on, and the disk-fill warn days. Built-in rows close the way their old keys did, and that needs these.
     */
    public record PassInputs(DetectorSettings detectors, boolean backupTracking, double diskFillWarnDays,
            LimitResolver limits) {
        public static final PassInputs DEFAULT = new PassInputs(DetectorSettings.allOn(), true, 0);

        public PassInputs {
            detectors = detectors == null ? DetectorSettings.allOn() : detectors;
        }

        /** No limit resolver: the lifecycle uses the built-in book's limits and ignores conf. */
        public PassInputs(DetectorSettings detectors, boolean backupTracking, double diskFillWarnDays) {
            this(detectors, backupTracking, diskFillWarnDays, null);
        }
    }

    /**
     * The full form. {@code factsOf} gives the facts of the bag that raised a finding, so a row key and a
     * fingerprint read their own entity. The rule pass is built from the same inputs as the live pass: the ops
     * document (so an input block counts as present), the detectors, backup tracking and the startup profile.
     */
    public List<IssuesLiveRecord> toIssues(List<Finding> findings, java.util.function.Function<Finding, Facts> factsOf,
            JsonObject doc, List<IssuesLiveRecord> ledger, String nowIso, Set<String> uncheckedRuleIds, boolean partial,
            PassInputs inputs) {
        PassInputs in = inputs == null ? PassInputs.DEFAULT : inputs;
        Set<String> unchecked = uncheckedRuleIds == null ? Set.of() : uncheckedRuleIds;
        JsonObject target = doc == null ? new JsonObject() : doc;
        List<IssuesLiveRecord> cur = migrateCleanScans(
                ledger == null ? new ArrayList<>() : new ArrayList<>(ledger), readCounts(target));

        Map<String, Integer> openBySource = new HashMap<>();
        for (IssuesLiveRecord r : cur) {
            if (isOpenRuleRow(r) && !r.ruleSource().isBlank()) {
                openBySource.merge(r.ruleSource(), 1, Integer::sum);
            }
        }

        Set<String> seen = new LinkedHashSet<>();
        List<IssuesLiveRecord> detected = new ArrayList<>();
        boolean heldBack = false;
        List<Finding> list = findings == null ? new ArrayList<>() : findings;
        for (Finding f : list) {
            if (f == null || !"issues".equals(f.showsOn())) {
                continue;
            }
            Facts facts = factsOf.apply(f);
            String key = issueKey(f, facts);
            String nk = key.trim().toUpperCase(Locale.ROOT);
            if (!seen.add(nk)) {
                continue;
            }
            String source = sourceWord(f.source());
            IssuesLiveRecord prev = find(cur, nk);
            boolean isNew = prev == null
                    || IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(prev.status());
            boolean builtin = f.source() == Source.BUILTIN;
            if (isNew && !builtin && openBySource.getOrDefault(source, 0) >= OPEN_CAP) {
                heldBack = true;
                continue;
            }
            detected.add(toRecord(f, key, source, facts));
            if (isNew && !builtin) {
                openBySource.merge(source, 1, Integer::sum);
            }
        }

        // Every open rule row of a rule that ran this pass was evaluated; one that no finding raised counts down.
        Set<String> evaluated = new HashSet<>();
        if (!partial) {
            for (IssuesLiveRecord r : cur) {
                if (isOpenRuleRow(r) && !unchecked.contains(r.ruleId())) {
                    evaluated.add(r.normalizedKey());
                }
            }
        }
        JsonObject profile = target.has(OpsCacheSchema.STARTUP_PROFILE)
                && target.get(OpsCacheSchema.STARTUP_PROFILE).isJsonObject()
                ? target.getAsJsonObject(OpsCacheSchema.STARTUP_PROFILE) : null;
        Pass pass = Pass.builder(IssueKeys.RULE, IssueKeys.LIVE, nowIso)
                .ops(target)
                .detected(detected)
                .evaluatedKeys(evaluated)
                .detectors(in.detectors())
                .backupTracking(in.backupTracking())
                .startupProfile(profile)
                .runStart(Pass.PROCESS_START)
                .diskFillWarnDays(in.diskFillWarnDays())
                .prune(false)
                .build();
        cur = (in.limits() == null ? Lifecycle.ONE : new IssueLifecycle(in.limits())).apply(cur, pass);
        for (IssuesLiveRecord d : detected) {
            cur = refreshRuleFields(cur, d.normalizedKey(), d);
        }
        cur = applyHeldBack(cur, heldBack, nowIso);
        // Only now are the old counts on the rows; a fault above leaves the doc key for the next pass.
        target.remove(CLEAN_SCANS);
        return cur;
    }

    /**
     * Before R44 a rule row's clean scans were counted in the doc key {@code rulebook_clean_scans}. Each count
     * moves once onto the open row it belongs to, as its {@code clear_passes}. An open rule row whose pass count
     * is out of range reads as the default, as the old counter did.
     */
    static List<IssuesLiveRecord> migrateCleanScans(List<IssuesLiveRecord> rows, Map<String, Integer> counts) {
        List<IssuesLiveRecord> out = new ArrayList<>(rows.size());
        for (IssuesLiveRecord r : rows) {
            if (!isOpenRuleRow(r)) {
                out.add(r);
                continue;
            }
            IssuesLiveRecord.Builder b = null;
            if (r.ruleResolveAfter() < 1 || r.ruleResolveAfter() > MAX_RESOLVE_AFTER) {
                b = r.toBuilder().ruleResolveAfter(DEFAULT_RESOLVE_AFTER);
            }
            Integer old = counts.get(r.key());
            if (old != null && r.clearPasses() == 0) {
                b = (b != null ? b : r.toBuilder()).clearPasses(old);
            }
            out.add(b != null ? b.build() : r);
        }
        return out;
    }

    /**
     * The store form: one {@code OpsStore.save} that reads the ledger, calls the in-document form and writes.
     * It does not apply {@code ConditionSuppress}; {@code OpsCacheWriter.refreshIssuesLive} is the live path.
     */
    public void toIssues(List<Finding> findings, Facts facts, OpsStore ops, String nowIso) throws IOException {
        StatusStamp.save(ops, save -> {
            JsonObject doc = save.document();
            List<IssuesLiveRecord> merged = toIssues(findings, facts, doc, IssuesLiveStore.readAll(doc), nowIso);
            IssuesLiveStore.writeAll(doc, merged, nowIso);
            doc.addProperty(OpsCacheSchema.SCHEMA_VERSION_KEY, OpsCacheSchema.SCHEMA_VERSION);
            doc.addProperty(OpsCacheSchema.UPDATED_AT, nowIso);
            if (save.sequenced()) {
                doc.addProperty(OpsCacheSchema.OPS_CACHE_SEQ, save.bumpSeq());
            }
        });
    }

    // ------------------------------------------------------------------ crashes

    /**
     * Labels a crash row with where its matching rule came from ({@code rule_source}, not for built-in rules)
     * and with the rule's filled sentence ({@code rule_summary}, built-in rules too). It never writes the
     * crash kind or any other key: the crash rule evaluator already set the kind.
     */
    public void toCrashes(List<Finding> findings, CrashRows rows) {
        if (findings == null || rows == null || rows.row() == null) {
            return;
        }
        JsonObject row = rows.row();
        JsonElement el = row.get("rule_id");
        if (el == null || !el.isJsonPrimitive()) {
            return;
        }
        String id = el.getAsString();
        if (!RulebookSchema.isValidRuleId(id) || rows.alreadyMatched().contains(id)) {
            return;
        }
        for (Finding f : findings) {
            if (f != null && id.equals(f.ruleId()) && "crashes".equals(f.showsOn())
                    && f.source() != null && f.source() != Source.BUILTIN) {
                row.addProperty("rule_source", sourceWord(f.source()));
                break;
            }
        }
        String sentence = ruleSummaryFor(findings, id);
        if (sentence != null) {
            row.addProperty("rule_summary", sentence);
        }
    }

    /**
     * The matched rule's own sentence, placeholders filled. Built-in rules too. A rule with no result type
     * only names the cause and says where (the ticking block, the mod that failed to load); it is the most
     * specific sentence, so it comes first. Then the owner of {@code id}. Then the highest-priority crash
     * finding that has a sentence. A sentence that uses raw crash text is never picked. Null when none fits.
     * The report path and the live scan both use this one picker.
     */
    public static String ruleSummaryFor(List<Finding> findings, String id) {
        if (findings == null) {
            return null;
        }
        Finding named = null;
        Finding owner = null;
        Finding best = null;
        for (Finding f : findings) {
            if (f == null || !"crashes".equals(f.showsOn()) || f.summaryUsesRawText() || summaryOf(f).isEmpty()) {
                continue;
            }
            if (!f.result().containsKey("type") && (named == null || f.priority() > named.priority())) {
                named = f;
            }
            if (id != null && id.equals(f.ruleId())) {
                owner = f;
            }
            if (best == null || f.priority() > best.priority()) {
                best = f;
            }
        }
        Finding pick = named != null ? named : owner != null ? owner : best;
        return pick != null ? summaryOf(pick) : null;
    }

    /** The longest rule_summary written to a crash row. /api/reports/latest is seen by viewers. */
    static final int RULE_SUMMARY_MAX = 300;

    private static String summaryOf(Finding f) {
        Text t = f.text();
        String s = t == null || t.summary() == null ? "" : t.summary().strip();
        if (s.length() <= RULE_SUMMARY_MAX) {
            return s;
        }
        String cut = s.substring(0, RULE_SUMMARY_MAX);
        int space = cut.lastIndexOf(' ');
        if (space > 0 && !Character.isWhitespace(s.charAt(RULE_SUMMARY_MAX))) {
            cut = cut.substring(0, space);
        }
        return cut.stripTrailing();
    }

    // ------------------------------------------------------------------ insights and advice

    /** Appends one card per insight finding after the cards already there. Nothing is sorted or trimmed. */
    public void toInsights(List<Finding> findings, InsightsOut out) {
        if (findings == null || out == null) {
            return;
        }
        for (Finding f : findings) {
            if (f == null || !"insights".equals(f.showsOn())) {
                continue;
            }
            Text text = textOf(f);
            boolean capped = Boolean.TRUE.equals(f.result().get("capped"));
            JsonObject card = new JsonObject();
            card.addProperty("id", f.ruleId());
            card.addProperty("severity", severityResult(f, "warning"));
            card.addProperty("title", text.title().isBlank() ? text.summary() : text.title());
            card.addProperty("detail", capped ? text.detail() + " " + CAP_NOTE : text.detail());
            Object tab = f.result().get("card");
            card.addProperty("tab", tab instanceof String s && !s.isBlank() ? s : "performance");
            card.addProperty("rule_id", f.ruleId());
            card.addProperty("rule_source", sourceWord(f.source()));
            if (capped) {
                card.addProperty("capped", true);
            }
            out.cards().add(card);
        }
    }

    /** Appends one card per advice finding to {@code rule_advice}, created on the first add. */
    public void toAdvice(List<Finding> findings, AdviceOut out) {
        if (findings == null || out == null) {
            return;
        }
        for (Finding f : findings) {
            if (f == null || !"advice".equals(f.showsOn())) {
                continue;
            }
            Text text = textOf(f);
            boolean capped = Boolean.TRUE.equals(f.result().get("capped"));
            JsonObject card = new JsonObject();
            card.addProperty("id", f.ruleId());
            card.addProperty("verdict", stringResult(f, "verdict", ""));
            card.addProperty("severity", severityResult(f, "info"));
            card.addProperty("title", text.title());
            card.addProperty("summary", capped ? text.summary() + " " + CAP_NOTE : text.summary());
            card.addProperty("detail", text.detail());
            com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
            text.fixSteps().forEach(steps::add);
            card.add("fix_steps", steps);
            if (f.data().get("copy") instanceof String copy) {
                card.addProperty("copy", copy);
            }
            card.addProperty("rule_id", f.ruleId());
            card.addProperty("rule_source", sourceWord(f.source()));
            if (capped) {
                card.addProperty("capped", true);
            }
            out.cards().add(card);
        }
    }

    private static Text textOf(Finding f) {
        return f.text() == null ? new Text("", "", "", List.of()) : f.text();
    }

    private static String stringResult(Finding f, String key, String fallback) {
        return f.result().get(key) instanceof String s && !s.isBlank()
                ? s.trim().toLowerCase(Locale.ROOT) : fallback;
    }

    /** A severity word is critical, warning or info. Any other word is warning; no word gives the fallback. */
    private static String severityResult(Finding f, String fallback) {
        if (!(f.result().get("severity") instanceof String s) || s.isBlank()) {
            return fallback;
        }
        String w = s.trim().toLowerCase(Locale.ROOT);
        return w.equals("critical") || w.equals("warning") || w.equals("info") ? w : "warning";
    }

    /**
     * The evidence fingerprint. A built-in row uses the rule id plus the values of the facts named in
     * {@code result.fingerprint}, never the rulebook version, so a rulebook update does not reopen a reviewed
     * row. Official and local rows keep {@code ruleId@version}.
     */
    static String fingerprint(Finding f, Facts facts) {
        if (f.source() != Source.BUILTIN) {
            return f.ruleId() + "@" + f.rulebookVersion();
        }
        StringBuilder fp = new StringBuilder(f.ruleId());
        if (f.result().get("fingerprint") instanceof List<?> names && facts != null) {
            for (Object n : names) {
                if (n instanceof String name) {
                    // A fact that is absent still holds its place, so two different gaps never read the same.
                    fp.append('|').append(facts.get(name).map(String::valueOf).orElse(FP_ABSENT));
                }
            }
        }
        return fp.toString();
    }

    private static IssuesLiveRecord toRecord(Finding f, String key, String source, Facts facts) {
        Text text = f.text() == null ? new Text("", "", "", List.of()) : f.text();
        String message = text.summary();
        if (Boolean.TRUE.equals(f.result().get("capped"))) {
            message = message + " " + CAP_NOTE;
        }
        String severity = severityResult(f, "warning");
        IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                .id(key)
                .key(key)
                .severity(severity)
                .status(IssuesLiveSchema.STATUS_OPEN)
                .source(IssuesLiveSchema.SOURCE_OPS)
                .message(message)
                .evidenceFingerprint(fingerprint(f, facts))
                .ruleId(f.ruleId())
                .ruleSource(source)
                .rulePriority(f.priority())
                .ruleResolveAfter(resolveAfter(f));
        // A step that renders empty (for example "no suspect mod") is left off the row. A built-in rule may fill
        // one step with several lines (the external-kill hints, the world-risk evidence); each line is a step.
        boolean builtin = f.source() == Source.BUILTIN;
        for (String step : text.fixSteps()) {
            if (step == null || step.isBlank()) {
                continue;
            }
            if (!builtin) {
                b.addFixStep(step);
                continue;
            }
            for (String line : step.split("\\R")) {
                if (!line.isBlank()) {
                    b.addFixStep(line);
                }
            }
        }
        if (!builtin) {
            return b.build();
        }
        // The players of a join row come from the group fact, one per line.
        facts.get("join.group.players").ifPresent(v -> {
            for (String p : String.valueOf(v).split("\\R")) {
                if (!p.isBlank()) {
                    b.addPlayer(p);
                }
            }
        });
        // The mods of the data-files row come from the group fact, one line each, and show as its evidence.
        facts.get("data_files.lines").ifPresent(v -> {
            for (String line : String.valueOf(v).split("\\R")) {
                if (!line.isBlank()) {
                    b.addEvidenceRef(line);
                }
            }
        });
        // A built-in row that replaces an old Java check keeps the old key, so a conf mute on the old id still
        // reaches it. R11 (Q6): the intelligence pack no longer rewords these rows; the rule's own text is shown.
        Optional<String> legacy = f.ruleId().startsWith("issue.join.")
                ? IssueIdMoves.legacyJoinKey(factText(facts, "join.group.kind"), String.join("", rawSuffix(f, facts)))
                : IssueIdMoves.legacyKeyFor(f.ruleId(), rawSuffix(f, facts));
        if (legacy.isEmpty()) {
            return b.build();
        }
        return b.legacyKey(legacy.get()).build();
    }

    private static String factText(Facts facts, String name) {
        return facts == null ? "" : facts.get(name).map(String::valueOf).orElse("");
    }

    /** The values of the {@code key_suffix} facts as they are, before they are cleaned into a key segment. */
    private static String[] rawSuffix(Finding f, Facts facts) {
        List<String> raw = new ArrayList<>();
        if (f.result().get("key_suffix") instanceof List<?> names && facts != null) {
            for (Object n : names) {
                if (n instanceof String name) {
                    facts.get(name).ifPresent(v -> raw.add(String.valueOf(v)));
                }
            }
        }
        return raw.toArray(new String[0]);
    }

    /** An integer from 1 to 10 on the rule, otherwise 2. */
    static int resolveAfter(Finding f) {
        Object v = f.result().get("resolve_after_scans");
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (d == Math.rint(d) && d >= 1 && d <= MAX_RESOLVE_AFTER) {
                return (int) d;
            }
        }
        return DEFAULT_RESOLVE_AFTER;
    }

    private static String sourceWord(Source s) {
        return s == null ? "" : s.name().toLowerCase(Locale.ROOT);
    }

    private static boolean isOpenRuleRow(IssuesLiveRecord r) {
        return !r.ruleId().isBlank()
                && !HELD_BACK_ID.equalsIgnoreCase(r.id())
                && IssueLifecycle.isOpen(r);
    }

    /** The rule row of a key in the live window, else the row with no window that the lifecycle will adopt. */
    private static IssuesLiveRecord find(List<IssuesLiveRecord> rows, String normalizedKey) {
        IssuesLiveRecord windowless = null;
        for (IssuesLiveRecord r : rows) {
            if (!r.normalizedKey().equals(normalizedKey)) {
                continue;
            }
            String w = r.window() == null ? "" : r.window().trim();
            if (IssueKeys.LIVE.equals(w)) {
                return r;
            }
            if (w.isEmpty() && windowless == null) {
                windowless = r;
            }
        }
        return windowless;
    }

    /** The upsert keeps the old rule fields; a newer rulebook may have changed the priority or scan count. */
    private static List<IssuesLiveRecord> refreshRuleFields(List<IssuesLiveRecord> rows, String normalizedKey,
            IssuesLiveRecord incoming) {
        List<IssuesLiveRecord> out = new ArrayList<>(rows.size());
        for (IssuesLiveRecord r : rows) {
            if (r.normalizedKey().equals(normalizedKey) && !r.ruleId().isBlank()
                    && IssueKeys.LIVE.equals(r.window())) {
                out.add(r.toBuilder()
                        .ruleId(incoming.ruleId())
                        .ruleSource(incoming.ruleSource())
                        .rulePriority(incoming.rulePriority())
                        .ruleResolveAfter(incoming.ruleResolveAfter())
                        .legacyKey(r.legacyKey().isBlank() ? incoming.legacyKey() : r.legacyKey())
                        .build());
            } else {
                out.add(r);
            }
        }
        return out;
    }

    private static List<IssuesLiveRecord> applyHeldBack(List<IssuesLiveRecord> rows, boolean heldBack,
            String nowIso) {
        if (heldBack) {
            return IssuesLiveStore.upsert(rows, IssuesLiveRecord.builder()
                    .id(HELD_BACK_ID)
                    .key(HELD_BACK_ID)
                    .severity("info")
                    .status(IssuesLiveSchema.STATUS_OPEN)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .message(HELD_BACK_MESSAGE)
                    .build(), nowIso);
        }
        IssuesLiveRecord notice = find(rows, HELD_BACK_ID.toUpperCase(Locale.ROOT));
        if (IssueLifecycle.isOpen(notice)) {
            return IssuesLiveStore.resolve(rows, HELD_BACK_ID, nowIso);
        }
        return rows;
    }

    private static Map<String, Integer> readCounts(JsonObject doc) {
        Map<String, Integer> out = new LinkedHashMap<>();
        JsonElement el = doc.get(CLEAN_SCANS);
        if (el != null && el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                JsonElement v = e.getValue();
                if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber() && v.getAsInt() > 0) {
                    out.put(e.getKey(), v.getAsInt());
                }
            }
        }
        return out;
    }

    private static String sanitize(String raw) {
        return dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves.segment(raw);
    }
}
