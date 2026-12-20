package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.RegexClock;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.RuleRunner;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * The one entry that runs every kind of rule. One call is one {@link RunBudget}: the wall time is shared by
 * all kinds and all crash fact sets in the call. Issue, insight and advice findings keep only the ones that
 * can raise something, then pass the {@link SeverityCeiling}.
 */
public final class Findings {

    private final RulebookService service;
    private final LongSupplier clock;
    private final RegexClock regexClock;

    /**
     * One clock for everything: the scan budget and the regex searches both read {@code clock}, a monotonic
     * nanosecond source such as {@code System::nanoTime}. Tests use this form.
     */
    public Findings(RulebookService service, LongSupplier clock) {
        this(service, clock, RegexClock.single(clock));
    }

    private Findings(RulebookService service, LongSupplier clock, RegexClock regexClock) {
        this.service = service;
        this.clock = clock;
        this.regexClock = regexClock;
    }

    /**
     * The entry production uses: the scan budget reads {@code System.nanoTime} and the regex searches use
     * {@link RegexClock#live()}, so a busy server does not make a regex look slow.
     */
    public static Findings live(RulebookService service) {
        return new Findings(service, System::nanoTime, RegexClock.live());
    }

    /** The clock pair the regex searches use. */
    RegexClock regexClock() {
        return regexClock;
    }

    /** The rulebook service this entry runs, so a caller that needs the same book (crash rules) reads it from here. */
    public RulebookService service() {
        return service;
    }

    /** The live limits of the rulebook this entry runs. */
    public dev.mcstatus.watchtower.core.rulebook.LimitResolver limitResolver() {
        return service.limitResolver();
    }

    /** The live scan's pass: issue rules whose window is {@code live} or {@code both}. */
    public FindingSet evaluate(FactSet facts) {
        return evaluate(facts, RuleRunner.LIVE_WINDOWS);
    }

    /**
     * One pass that keeps only the issue rules whose {@code window} is in {@code windows} ({@code live},
     * {@code report}, {@code both}). A rule outside them is not run and not listed as skipped. Crash, insight and
     * advice rules have no window and always run.
     */
    public FindingSet evaluate(FactSet facts, Set<String> windows) {
        RulebookService.Snapshot snap = service.snapshot();
        RunLimits limits = service.limits();
        RunBudget budget = RunBudget.start(clock, regexClock, limits.perScan(), limits.perRegex());
        Tally tally = new Tally();
        // One bag per entity, all inside the one budget, the way crash runs one fact set per crash.
        List<Finding> issues = new ArrayList<>();
        List<BagFindings> byBag = new ArrayList<>();
        // With entity bags, a rule that reads an entity fact runs on the entity bags that carry one, and every
        // other rule runs on the server bag only. Without them (a plain bag list) every rule runs on every bag.
        List<Rule> serverRules = snap.sortedRules();
        List<Rule> entityRules = List.of();
        if (facts.entitySplit()) {
            serverRules = new ArrayList<>();
            entityRules = new ArrayList<>();
            for (Rule r : snap.sortedRules()) {
                (readsEntityFact(r) ? entityRules : serverRules).add(r);
            }
        }
        serverRules = builtinFirst(serverRules);
        entityRules = builtinFirst(entityRules);
        int index = 0;
        for (Facts bag : facts.issueBags()) {
            List<Rule> rules = !facts.entitySplit() || index == 0 ? serverRules : entityRulesFor(entityRules, bag);
            index++;
            List<Finding> raised = run(RuleKind.ISSUE, snap, rules, limits, bag, budget, tally, windows);
            issues.addAll(raised);
            byBag.add(new BagFindings(bag, raised));
        }
        // Issue rules go first in the one budget, so a tight budget never leaves open issue rows unchecked
        // while crash rules had their turn (R11 A30).
        List<Finding> crash = new ArrayList<>();
        for (Facts f : facts.crash()) {
            crash.addAll(run(RuleKind.CRASH, snap, limits, f, budget, tally, windows));
        }
        List<Finding> insights = run(RuleKind.INSIGHT, snap, limits, facts.insights(), budget, tally, windows);
        List<Finding> advice = run(RuleKind.ADVICE, snap, limits, facts.advice(), budget, tally, windows);
        RunStats stats = new RunStats(tally.ran, 1, budget.usedNanos(), budget.hit());
        return new FindingSet(crash, issues, insights, advice, new ArrayList<>(tally.skipped.values()), stats,
                byBag);
    }

    /** The same order, with built-in rules ahead of official and local ones (a stable split). */
    private static List<Rule> builtinFirst(List<Rule> rules) {
        List<Rule> first = new ArrayList<>(rules.size());
        List<Rule> rest = new ArrayList<>();
        for (Rule r : rules) {
            (r.source() == dev.mcstatus.watchtower.core.rulebook.Source.BUILTIN ? first : rest).add(r);
        }
        first.addAll(rest);
        return first;
    }

    private static boolean readsEntityFact(Rule r) {
        Set<String> entityFacts = EntityFacts.names();
        for (String f : r.factsRead()) {
            if (entityFacts.contains(f)) {
                return true;
            }
        }
        return false;
    }

    /** True when some loaded rule reads an entity fact, so the entity bags are worth building. */
    public boolean readsEntityFacts() {
        for (Rule r : service.snapshot().sortedRules()) {
            if (readsEntityFact(r)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The entity rules that read a fact this bag supplied itself. A fact copied from the server bag does not count,
     * so a rule never runs on another kind of entity.
     */
    private static List<Rule> entityRulesFor(List<Rule> entityRules, Facts bag) {
        List<Rule> out = new ArrayList<>();
        Set<String> entityFacts = EntityFacts.names();
        for (Rule r : entityRules) {
            for (String f : r.factsRead()) {
                if (entityFacts.contains(f) && bag.own().contains(f)) {
                    out.add(r);
                    break;
                }
            }
        }
        return out;
    }

    private List<Finding> run(RuleKind kind, RulebookService.Snapshot snap, RunLimits limits, Facts facts,
                              RunBudget budget, Tally tally, Set<String> windows) {
        return run(kind, snap, snap.sortedRules(), limits, facts, budget, tally, windows);
    }

    private List<Finding> run(RuleKind kind, RulebookService.Snapshot snap, List<Rule> rules, RunLimits limits,
                              Facts facts, RunBudget budget, Tally tally, Set<String> windows) {
        if (facts == null || rules.isEmpty()) {
            return List.of();
        }
        if (kind == RuleKind.ISSUE) {
            rules = withoutSwitchedOffGroups(rules, tally);
            if (rules.isEmpty()) {
                return List.of();
            }
        }
        List<Finding> found = RuleRunner.run(rules, snap.book(), facts, limits,
                snap.resolver(), budget, kind.showsOn(), tally, windows).findings();
        if (kind == RuleKind.CRASH) {
            return found;
        }
        return SeverityCeiling.cap(kind, RuleFindingsSink.raising(found));
    }

    /**
     * Drops the built-in issue rules whose group switch in watchtower.conf is off, and lists each as skipped with
     * the reason {@code group_off}. The conf is the one the service holds now, so a hand edit applies on the next scan.
     */
    private List<Rule> withoutSwitchedOffGroups(List<Rule> rules, Tally tally) {
        List<Rule> kept = null;
        for (int i = 0; i < rules.size(); i++) {
            Rule r = rules.get(i);
            if (service.groupOff(r)) {
                if (kept == null) {
                    kept = new ArrayList<>(rules.subList(0, i));
                }
                tally.skipped(r.id(), SkippedRule.GROUP_OFF, "Rule " + r.id() + " is off: " + r.group()
                        + " is switched off in watchtower.conf.", List.of());
            } else if (kept != null) {
                kept.add(r);
            }
        }
        return kept == null ? rules : kept;
    }

    /** Collects what the runner reports for one call. A rule is listed once per reason. */
    private static final class Tally implements RuleRunner.Observer {
        int ran;
        final Map<String, SkippedRule> skipped = new LinkedHashMap<>();

        @Override
        public void ran(String ruleId) {
            ran++;
        }

        @Override
        public void skipped(String ruleId, String reason, String message, List<String> missingFacts) {
            skipped.putIfAbsent(ruleId + "|" + reason, new SkippedRule(ruleId, missingFacts, reason, message));
        }
    }
}
