package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import dev.mcstatus.watchtower.core.findings.RunBudget;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Runs the rules of one {@link Rulebook} against one set of {@link Facts}.
 *
 * <p>Findings come back in a fixed order: priority (higher first), then specificity (narrower
 * {@code applies_to}, then more tests), then rule id in byte order. The time budget of the whole run is
 * checked between rules; when it is spent the run stops, {@code partial} is true and a diagnostic
 * names the first rule that was not run. A rule whose regex runs out of time three times in a row is
 * paused for an hour, then runs again as a trial; each failed trial doubles the pause, up to a day. Two
 * scans at the same time may both run the trial; the strike state and its logs stay correct (see
 * {@link RuleStrikes}). All clocks come from the clock arguments, so tests do not depend on real time.
 */
public final class RuleRunner {

    /**
     * The windows a pass runs when the caller names none: the live scan's. An issue rule whose {@code window} is
     * outside a pass's set is not run and not listed as skipped. Other kinds of rule have no window.
     */
    public static final Set<String> LIVE_WINDOWS = Set.of("live", "both");

    /** Regex time-outs in a row that pause a rule. */
    static final int MAX_TIMEOUTS = 3;

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(RuleRunner.class.getName());
    private static final Set<String> LOGGED_FAILURES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private RuleRunner() {}

    /** Logs the stack once per rule id and JVM. The run result and its diagnostics are not changed by this. */
    private static void logFirstFailure(String ruleId, Throwable e) {
        if (LOGGED_FAILURES.add(ruleId)) {
            LOG.log(java.util.logging.Level.WARNING, "Rule " + ruleId + " could not be checked.", e);
        }
    }

    /** Test hook: forget which rule ids already logged a stack. */
    static void forgetLoggedFailures() {
        LOGGED_FAILURES.clear();
    }

    /** Told what happened to each rule in a budgeted run. Called from the thread that runs the rules. */
    public interface Observer {
        /** A rule was evaluated (it passed the budget check and its facts were known). */
        void ran(String ruleId);

        /** A rule gave no answer; {@code reason} is one of the {@code SkippedRule} reason words. */
        void skipped(String ruleId, String reason, String message, List<String> missingFacts);
    }

    public static RunResult run(Rulebook book, Facts facts, RunLimits limits, LongSupplier nanoClock) {
        return run(book, facts, limits, LimitResolver.bookOnly(book), nanoClock);
    }

    /**
     * Runs one rule alone on {@code facts}, inside a copy of {@code context} that holds only that rule. The rulebook
     * check and the load-time rule tests both ask "does this rule give a finding on this sample" through here. The
     * caller picks the rule object: a live rule keeps its strikes, {@link Rule#withFreshTimeouts()} starts clean.
     */
    public static RunResult runAlone(Rulebook context, Rule rule, Facts facts, RunLimits limits,
                                     LongSupplier wallClock, RegexClock regexClock) {
        return run(aloneBook(context, rule), facts, limits, wallClock, regexClock);
    }

    /**
     * The copy of {@code context} that holds only {@code rule}. A caller that wants a failure here to be loud, not
     * read as "no finding", builds it before the run and keeps it outside its own try.
     */
    public static Rulebook aloneBook(Rulebook context, Rule rule) {
        return new Rulebook(context.id(), context.version(), List.of(rule), context.limits(),
                context.lists(), context.text(), rule.factsRead());
    }

    /** Same run; regex searches use {@code regexClock}, the scan budget reads {@code wallClock}. */
    public static RunResult run(Rulebook book, Facts facts, RunLimits limits, LongSupplier wallClock,
                                RegexClock regexClock) {
        return run(book, facts, limits, LimitResolver.bookOnly(book), wallClock, regexClock);
    }

    /** Same run, with every {@code {limit: x}} leaf reading its number from {@code resolver} (conf over book). */
    public static RunResult run(Rulebook book, Facts facts, RunLimits limits, LimitResolver resolver,
                                LongSupplier nanoClock) {
        return run(book, facts, limits, resolver, nanoClock, RegexClock.single(nanoClock));
    }

    /**
     * Same run, with {@code resolver} for the limits and {@code regexClock} for the regex searches. The scan
     * budget reads only {@code wallClock}.
     */
    public static RunResult run(Rulebook book, Facts facts, RunLimits limits, LimitResolver resolver,
                                LongSupplier wallClock, RegexClock regexClock) {
        return run(book, facts, limits, resolver, wallClock, regexClock, LIVE_WINDOWS);
    }

    /** Same run, keeping only the issue rules whose {@code window} is in {@code windows}. */
    public static RunResult run(Rulebook book, Facts facts, RunLimits limits, LimitResolver resolver,
                                LongSupplier wallClock, RegexClock regexClock, Set<String> windows) {
        long start = wallClock.getAsLong();
        ServerScope scope = facts.scope();
        List<Rule> todo = new ArrayList<>();
        for (Rule r : book.rules()) {
            if (inWindow(r, windows) && usable(r, scope, start)) {
                todo.add(r);
            }
        }
        long budget = SafeRegex.nanos(limits.perScan());
        RunResult r = execute(sortForRun(todo), book, facts, limits, resolver, wallClock, regexClock,
                () -> wallClock.getAsLong() - start >= budget, true, -1, null);
        return new RunResult(r.findings(), r.skipped(), r.partial(), wallClock.getAsLong() - start);
    }

    /**
     * One pass of the rules of one kind over one fact set, inside the {@code budget} of the whole call.
     * {@code sorted} comes from the book load ({@link RulebookService.Snapshot#sortedRules()}), so nothing is
     * sorted here. When the wall budget is spent, every rule still to run is reported to {@code observer}
     * as skipped with the reason {@code budget}, and no clock is read again. The regex budget covers all
     * the list items of one rule evaluation together.
     */
    public static RunResult run(List<Rule> sorted, Rulebook book, Facts facts, RunLimits limits,
                                LimitResolver resolver, RunBudget budget, String showsOn, Observer observer) {
        return run(sorted, book, facts, limits, resolver, budget, showsOn, observer, LIVE_WINDOWS);
    }

    /**
     * Same pass, keeping only the issue rules whose {@code window} is in {@code windows}. A rule outside the
     * windows is not evaluated and not reported to {@code observer}, so it never counts as unchecked.
     */
    public static RunResult run(List<Rule> sorted, Rulebook book, Facts facts, RunLimits limits,
                                LimitResolver resolver, RunBudget budget, String showsOn, Observer observer,
                                Set<String> windows) {
        ServerScope scope = facts.scope();
        List<Rule> todo = new ArrayList<>();
        for (Rule r : sorted) {
            if (!r.showsOn().equals(showsOn) || !inWindow(r, windows)) {
                continue;
            }
            if (r.disabled() || r.when() == null) {
                continue;
            }
            // The clock is read only for a rule that has a pause set.
            long pausedMinutes = RuleStrikes.pausedMinutesLeft(r, budget::nowNanos);
            boolean applies = scope == null || appliesTo(r, scope);
            if (pausedMinutes == 0 && applies) {
                todo.add(r);
            } else if (observer != null && pausedMinutes == 0) {
                observer.skipped(r.id(), "scope", "Rule " + r.id() + " does not apply to this server ("
                        + describe(scope) + ").", List.of());
            } else if (observer != null && applies) {
                observer.skipped(r.id(), "switched_off", "Rule " + r.id() + " is paused for about " + pausedMinutes
                        + " more minutes after slow regex searches.", List.of());
            }
        }
        return execute(todo, book, facts, limits, resolver, budget::nowNanos, budget.regexClock(),
                budget::exhausted, false, SafeRegex.nanos(budget.regexBudget()), observer);
    }

    /** True when {@code r} runs in a pass over {@code windows}. Only issue rules carry a window. */
    private static boolean inWindow(Rule r, Set<String> windows) {
        return !"issues".equals(r.showsOn()) || windows.contains(r.window());
    }

    /** Able to run at {@code nowNanos}: on, has a {@code when}, not paused, and applies to {@code scope}. */
    private static boolean usable(Rule r, ServerScope scope, long nowNanos) {
        return !r.disabled() && r.when() != null && !RuleStrikes.paused(r, nowNanos)
                && (scope == null || appliesTo(r, scope));
    }

    private static String describe(ServerScope s) {
        return "Minecraft " + (s.minecraftVersion().isEmpty() ? "unknown" : s.minecraftVersion())
                + ", loader " + (s.loader().isEmpty() ? "unknown" : s.loader())
                + ", WatchTower " + (s.watchtowerVersion().isEmpty() ? "unknown" : s.watchtowerVersion());
    }

    /**
     * The shared loop. {@code stopAtFirst} is the old behaviour (stop at the first rule the budget stops);
     * otherwise every remaining rule is reported. {@code regexNanos} below zero means the old per-item regex limit.
     */
    private static RunResult execute(List<Rule> todo, Rulebook book, Facts facts, RunLimits limits,
                                     LimitResolver resolver, LongSupplier nanoClock, RegexClock regexClock,
                                     BooleanSupplier overBudget, boolean stopAtFirst, long regexNanos,
                                     Observer observer) {
        List<Finding> findings = new ArrayList<>();
        List<Diagnostic> skipped = new ArrayList<>();
        boolean partial = false;
        FactCatalogue catalogue = book.facts();

        for (Rule rule : todo) {
            String unknown = firstUnknown(rule, catalogue);
            if (unknown != null) {
                String note = Diagnostic.UNKNOWN_FACT + unknown + " (rule " + rule.id() + " was skipped).";
                skipped.add(new Diagnostic(Level.WARNING, "", 0, rule.id(), note));
                if (observer != null) {
                    observer.skipped(rule.id(), "unknown_fact", note, List.of(unknown));
                }
                continue;
            }
            // A local or official rule on a fact nobody supplies yet waits. A built-in rule never does: the
            // publish check refuses it. Only the budgeted path (a Findings call) reports this.
            if (observer != null && rule.source() != Source.BUILTIN) {
                String waiting = firstPlannedMissing(rule, catalogue, facts);
                if (waiting != null) {
                    observer.skipped(rule.id(), "planned_fact", "Rule " + rule.id() + " reads " + waiting
                            + ", which WatchTower does not collect yet.", List.of(waiting));
                    continue;
                }
            }
            // Indexed by facts read: a rule with every fact missing cannot match unless it tests "present".
            // It costs no clock read and never counts toward the time budget.
            if (!rule.canMatchWhenAbsent() && rule.factsRead().stream().noneMatch(f -> facts.get(f).isPresent())) {
                continue;
            }
            if (overBudget.getAsBoolean()) {
                partial = true;
                String note = "The time budget for this scan ran out before rule " + rule.id()
                        + " could run. That rule and the ones after it were not checked.";
                skipped.add(new Diagnostic(Level.WARNING, "", 0, rule.id(), note));
                if (observer != null) {
                    observer.skipped(rule.id(), "budget", note, List.of());
                }
                if (stopAtFirst) {
                    break;
                }
                continue;
            }
            if (observer != null) {
                observer.ran(rule.id());
            }
            Cond.Ctx ctx = new Cond.Ctx(facts, book, limits, resolver, nanoClock, regexClock);
            ctx.regexLeft = regexNanos;
            Cond.Tri answer;
            String caseSeverity = null;
            try {
                answer = rule.when().eval(ctx);
                if (answer == Cond.Tri.YES && !rule.severityCases().isEmpty()) {
                    caseSeverity = pickCase(rule, ctx);
                }
            } catch (RuntimeException | StackOverflowError e) {
                logFirstFailure(rule.id(), e);
                String note = "Rule " + rule.id() + " could not be checked (" + e.getClass().getSimpleName() + ").";
                skipped.add(new Diagnostic(Level.WARNING, "", 0, rule.id(), note));
                if (observer != null) {
                    observer.skipped(rule.id(), "error", note, List.of());
                }
                continue;
            }
            if (ctx.timedOut) {
                RuleStrikes.Hit hit = RuleStrikes.hit(rule, nanoClock.getAsLong());
                String note = "Rule " + rule.id() + " hit the regex time limit (TIMEOUT), time-out " + hit.count()
                        + " of " + MAX_TIMEOUTS + "." + (hit.pausedMinutes() > 0
                        ? " The rule is paused for " + hit.pausedMinutes() + " minutes." : "");
                if (hit.pausedMinutes() > 0) {
                    // Once per pause: only the strike that starts a pause gets a pause length.
                    LOG.warning(note);
                }
                skipped.add(new Diagnostic(Level.WARNING, "", 0, rule.id(), note));
                if (observer != null) {
                    observer.skipped(rule.id(), "timeout", note, List.of());
                }
                continue;
            }
            if (ctx.stalled) {
                // The search was starved of CPU, not slow: no answer (even under "not"), no strike.
                String note = "Rule " + rule.id() + " did not finish its search (STALLED) because the server was busy."
                        + " It runs again on the next scan.";
                skipped.add(new Diagnostic(Level.WARNING, "", 0, rule.id(), note));
                if (observer != null) {
                    observer.skipped(rule.id(), "stalled", note, List.of());
                }
                continue;
            }
            if (RuleStrikes.clean(rule, nanoClock)) {
                LOG.info("Rule " + rule.id() + " is back on after a pause.");
            }
            if (answer == Cond.Tri.YES) {
                findings.add(finding(rule, book, facts, ctx, skipped, caseSeverity));
            }
        }
        return new RunResult(findings, skipped, partial, 0);
    }

    /**
     * The word of the first {@code severity.cases} entry whose test is true, with the rule's own context (limits,
     * regex budget and clocks); null when none is, so the rule's {@code else} is used. A case on a missing fact is
     * not true. The facts a case reads are not added to the finding's matched evidence.
     */
    private static String pickCase(Rule rule, Cond.Ctx ctx) {
        Map<String, String> evidence = ctx.matched;
        try {
            for (Rule.SeverityCase c : rule.severityCases()) {
                ctx.matched = new TreeMap<>();
                if (c.when().eval(ctx) == Cond.Tri.YES) {
                    return c.severity();
                }
                if (ctx.timedOut || ctx.stalled) {
                    return null;
                }
            }
            return null;
        } finally {
            ctx.matched = evidence;
        }
    }

    // ------------------------------------------------------------------ order

    private static final Comparator<Rule> BASE_ORDER = Comparator
            .comparingInt(Rule::priority).reversed()
            .thenComparing(Comparator.comparingInt(RuleRunner::specificity).reversed())
            .thenComparing(Comparator.comparingInt(RuleRunner::appliesEntries))
            .thenComparing(Comparator.comparingInt((Rule r) -> r.when().leaves()).reversed());

    /**
     * Puts rules in run order: priority (higher first), specificity, test count, then rule id in byte order.
     * The id bytes are worked out once per rule here, not once per comparison. The rules need a {@code when}.
     */
    static List<Rule> sortForRun(Collection<Rule> rules) {
        Map<Rule, byte[]> ids = new IdentityHashMap<>();
        for (Rule r : rules) {
            ids.put(r, r.id().getBytes(StandardCharsets.UTF_8));
        }
        List<Rule> out = new ArrayList<>(rules);
        out.sort(BASE_ORDER.thenComparing((a, b) -> java.util.Arrays.compareUnsigned(ids.get(a), ids.get(b))));
        return List.copyOf(out);
    }

    /** 0, 1 or 2 narrowing lists: a list that is not the "all" tag narrows the rule. */
    private static int specificity(Rule r) {
        int s = 0;
        if (!r.appliesMinecraft().contains("all versions")) {
            s++;
        }
        if (!r.appliesLoader().contains("all loaders")) {
            s++;
        }
        return s;
    }

    private static int appliesEntries(Rule r) {
        return r.appliesMinecraft().size() + r.appliesLoader().size();
    }

    // ------------------------------------------------------------------ applies_to

    static boolean appliesTo(Rule r, ServerScope scope) {
        return versionMatches(r.appliesMinecraft(), scope.minecraftVersion())
                && loaderMatches(r.appliesLoader(), scope.loader())
                && watchtowerMatches(r.appliesWatchtower(), scope.watchtowerVersion());
    }

    /** Same grammar as the Minecraft list: an exact version or a {@code .x} prefix. Empty means no limit. */
    private static boolean watchtowerMatches(String wanted, String have) {
        return wanted.isEmpty() || versionMatches(List.of(wanted), have);
    }

    private static boolean versionMatches(List<String> wanted, String have) {
        if (wanted.isEmpty()) {
            return true;
        }
        for (String w : wanted) {
            if (w.equals("all versions") || w.equals(have)) {
                return true;
            }
            if (w.endsWith(".x") && !have.isEmpty()) {
                String prefix = w.substring(0, w.length() - 1);
                if (have.startsWith(prefix) || have.equals(prefix.substring(0, prefix.length() - 1))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean loaderMatches(List<String> wanted, String have) {
        if (wanted.isEmpty()) {
            return true;
        }
        for (String w : wanted) {
            if (w.equals("all loaders") || w.equalsIgnoreCase(have)) {
                return true;
            }
        }
        return false;
    }

    /** First planned fact the rule reads that this run has no value for; null when there is none. */
    private static String firstPlannedMissing(Rule rule, FactCatalogue catalogue, Facts facts) {
        for (String f : rule.factsRead()) {
            if (catalogue.get(f).map(FactCatalogue.FactDef::planned).orElse(false) && facts.get(f).isEmpty()) {
                return f;
            }
        }
        return null;
    }

    private static String firstUnknown(Rule rule, FactCatalogue catalogue) {
        for (String f : rule.factsRead()) {
            if (catalogue.get(f).isEmpty()) {
                return f;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ finding

    private static Finding finding(Rule rule, Rulebook book, Facts facts, Cond.Ctx ctx, List<Diagnostic> skipped,
                                   String caseSeverity) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : rule.resultSpec().entrySet()) {
            Object v = resolveResult(e.getKey(), e.getValue(), facts, caseSeverity);
            if (v != null) {
                result.put(e.getKey(), v);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        if (rule.dataCopy() != null) {
            facts.get(rule.dataCopy()).ifPresent(v -> data.put(rule.dataCopy(), v));
        }
        return new Finding(rule.id(), rule.showsOn(), rule.priority(), result, text(rule, book, facts, skipped), data,
                rule.source(), book.version(), ctx.matched, summaryReadsRawText(rule, book));
    }

    /**
     * severity and mod may be { from, fallback }; severity may be { cases, else }, already picked as
     * {@code caseSeverity} (null means else). Everything else is kept as written.
     */
    private static Object resolveResult(String key, Object value, Facts facts, String caseSeverity) {
        if (key.equals("severity") && value instanceof Map<?, ?> m && m.containsKey("cases")) {
            return caseSeverity != null ? caseSeverity : m.get("else");
        }
        if (value instanceof Map<?, ?> m && m.containsKey("from")) {
            Object got = facts.get(String.valueOf(m.get("from"))).orElse(null);
            if (got != null && !(key.equals("severity") && !isSeverityWord(got))) {
                return got;
            }
            Object fb = m.get("fallback");
            if (key.equals("mod") && fb != null) {
                return facts.get(String.valueOf(fb)).orElse(null);
            }
            return fb;
        }
        return value;
    }

    /** A fact that is meant to give a severity but holds some other word uses the rule's fallback word. */
    private static boolean isSeverityWord(Object v) {
        if (!(v instanceof String s)) {
            return false;
        }
        String w = s.trim().toLowerCase(java.util.Locale.ROOT);
        return w.equals("critical") || w.equals("warning") || w.equals("info");
    }

    /** True when the unfilled summary template uses a placeholder that is not on the safe crash summary list. */
    static boolean summaryReadsRawText(Rule rule, Rulebook book) {
        String summary = str(rule.textSpec().get("summary"));
        if (summary.isEmpty() && rule.textId() != null) {
            summary = book.text().getOrDefault(rule.textId(), "");
        }
        for (String name : TextFormatter.names(summary)) {
            if (!CrashSummaryFacts.allows(name)) {
                return true;
            }
        }
        return false;
    }

    /** Builds the finding's words and fills the placeholders. A missing fact adds a diagnostic naming the rule. */
    private static Text text(Rule rule, Rulebook book, Facts facts, List<Diagnostic> skipped) {
        Map<String, Object> t = rule.textSpec();
        List<Diagnostic> notes = new ArrayList<>();
        String title = fill(str(t.get("title")), facts, notes);
        String summary = str(t.get("summary"));
        if (summary.isEmpty() && rule.textId() != null) {
            summary = book.text().getOrDefault(rule.textId(), "");
        }
        summary = fill(summary, facts, notes);
        String detail = fill(str(t.get("detail")), facts, notes);
        List<String> steps = new ArrayList<>();
        if (t.get("fix_steps") instanceof List<?> l) {
            l.forEach(x -> steps.add(fill(String.valueOf(x), facts, notes)));
        }
        for (Diagnostic d : notes) {
            skipped.add(new Diagnostic(d.level(), d.file(), d.line(), rule.id(),
                    "Rule " + rule.id() + ": " + d.message()));
        }
        return new Text(title, summary, detail, steps);
    }

    private static String fill(String template, Facts facts, List<Diagnostic> notes) {
        return TextFormatter.format(template, facts, java.util.Locale.US, notes);
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
