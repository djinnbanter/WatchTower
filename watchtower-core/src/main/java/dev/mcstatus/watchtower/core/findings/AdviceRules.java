package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.Finding;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RegexClock;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RuleRunner;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import dev.mcstatus.watchtower.core.rulebook.RunResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The advice seam. It runs the advice rules of the installed book on one fact bag and answers one
 * {@link AdviceDecision} per family: the matching rule with the highest priority. If the installed book has
 * no winner for the family, or its rule pass fails, the built-in book is run. If that has none either, the
 * caller's {@link AdviceFallback} answers. It never throws and never returns null, so a verdict is never blanked.
 *
 * <p>A family is the group segment of the rule id ({@code advice.gc.heap-bound} is {@code gc}), unless the
 * rule's {@code result.data.family} names one (for example {@code gc.action}). There is no wall-budget skip
 * here: advice rules are cheap and the answer must not depend on how busy the server is.
 *
 * <p>Each family always has one answer. A local rule that disables a built-in advice rule therefore falls
 * through to the next matching installed rule, and to the built-in book only when no installed rule matches.
 */
public final class AdviceRules {

    private static final Logger LOG = Logger.getLogger(AdviceRules.class.getName());
    private static final Duration NO_BUDGET = Duration.ofMinutes(10);

    /**
     * One rule pass over one service. A seam so a test can break one book. {@link #observe} gives the findings
     * plus what the runner told its observer; a pass written as a plain lambda keeps no record.
     */
    @FunctionalInterface
    interface Pass {
        List<Finding> run(RulebookService service, Facts bag);

        /** The findings plus the observer record of the same run. */
        default PassRecord observe(RulebookService service, Facts bag) {
            return PassRecord.unrecorded(run(service, bag));
        }

        /** A pass whose run is given whole, record included. For tests that stand in for the runner. */
        static Pass recorded(java.util.function.BiFunction<RulebookService, Facts, PassRecord> fn) {
            return new Pass() {
                @Override
                public List<Finding> run(RulebookService service, Facts bag) {
                    return observe(service, bag).findings();
                }

                @Override
                public PassRecord observe(RulebookService service, Facts bag) {
                    return fn.apply(service, bag);
                }
            };
        }
    }

    /**
     * What one pass did: its findings, the book it ran, the ids the runner evaluated ({@code ran}, told before the
     * rule's test, so a rule that then timed out is in both lists) and each skipped id with its reason words.
     * {@code recorded} is false for a pass that kept no record: then nothing can be read as "ran".
     */
    record PassRecord(List<Finding> findings, Rulebook book, java.util.Set<String> ran,
                      Map<String, java.util.Set<String>> skipped, boolean recorded) {

        PassRecord {
            findings = findings == null ? List.of() : List.copyOf(findings);
            ran = ran == null ? java.util.Set.of() : java.util.Set.copyOf(ran);
            Map<String, java.util.Set<String>> s = new LinkedHashMap<>();
            if (skipped != null) {
                skipped.forEach((k, v) -> s.put(k, java.util.Set.copyOf(v)));
            }
            skipped = java.util.Collections.unmodifiableMap(s);
        }

        static PassRecord unrecorded(List<Finding> findings) {
            return new PassRecord(findings, null, null, null, false);
        }
    }

    /** Collects a {@link PassRecord}'s ids. One per pass, on the thread that runs the rules. */
    private static final class Recorder implements RuleRunner.Observer {
        private final java.util.Set<String> ran = new java.util.LinkedHashSet<>();
        private final Map<String, java.util.Set<String>> skipped = new LinkedHashMap<>();

        @Override
        public void ran(String ruleId) {
            ran.add(ruleId);
        }

        @Override
        public void skipped(String ruleId, String reason, String message, List<String> missingFacts) {
            skipped.computeIfAbsent(ruleId, k -> new java.util.LinkedHashSet<>()).add(reason);
        }
    }

    /** The real pass: the service's advice rules, in run order, over one bag, with the service's limits. */
    static final Pass REAL_PASS = passWith(null);

    /**
     * The real pass, reading every {@code {limit: x}} from {@code limits} when it is given (a caller that was
     * handed its own resolver keeps that resolver's numbers), else from the service.
     */
    static Pass passWith(LimitResolver limits) {
        return passWith(limits, "advice");
    }

    /** The same pass for one kind of rule ({@code advice} or {@code insights}). */
    static Pass passWith(LimitResolver limits, String kind) {
        return passWith(limits, kind, RuleRunner.LIVE_WINDOWS);
    }

    /**
     * The same pass, running only the issue rules whose {@code window} is in {@code windows}, with an observer, so
     * {@link Pass#observe} can say which rules ran and which were skipped and why.
     */
    static Pass passWith(LimitResolver limits, String kind, java.util.Set<String> windows) {
        return new Pass() {
            @Override
            public List<Finding> run(RulebookService service, Facts bag) {
                return observe(service, bag).findings();
            }

            @Override
            public PassRecord observe(RulebookService service, Facts bag) {
                RulebookService.Snapshot snap = service.snapshot();
                RunLimits run = service.limits();
                RunBudget budget = RunBudget.start(System::nanoTime, RegexClock.live(), NO_BUDGET, run.perRegex());
                Recorder rec = new Recorder();
                RunResult r = RuleRunner.run(snap.sortedRules(), snap.book(), bag, run,
                        limits != null ? limits : snap.resolver(), budget, kind, rec, windows);
                return new PassRecord(r.findings(), snap.book(), rec.ran, rec.skipped, true);
            }
        };
    }

    /** One once-flag per rule kind, so a fault in one kind never silences the log for another. */
    private static final java.util.Set<String> LOGGED_KINDS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private AdviceRules() {
    }

    /**
     * Makes this the service whose advice rules answer. Null goes back to the built-in book alone. The service is
     * held by {@link RulebookHolder}, the one live rulebook (spec 9.4).
     */
    public static void install(RulebookService service) {
        RulebookHolder.install(service);
    }

    /** Clears the installed service, but only if it is this one (a newer install stays). */
    public static void uninstall(RulebookService service) {
        RulebookHolder.uninstall(service);
    }

    /** The installed service, or null. Read by the insight seam, which shares the one installed book. */
    static RulebookService liveService() {
        return RulebookHolder.installed();
    }

    /** The live service's book, or null when none is installed. For cache keys. */
    public static Rulebook liveBook() {
        RulebookService service = RulebookHolder.installed();
        return service == null ? null : service.current();
    }

    /** The answer for {@code family} on {@code bag}. Never throws, never null. */
    public static AdviceDecision decide(String family, Facts bag, AdviceFallback fallback) {
        return decide(RulebookHolder.installed(), null, family, bag, fallback, REAL_PASS);
    }

    /** Same, with the numbers read from {@code limits} (the caller's resolver) instead of the service's. */
    public static AdviceDecision decide(String family, Facts bag, AdviceFallback fallback, LimitResolver limits) {
        return decide(RulebookHolder.installed(), null, family, bag, fallback, passWith(limits));
    }

    /**
     * Same, with the books and the pass given. A null {@code local} means none installed; a null
     * {@code builtin} means the shipped built-in book.
     */
    static AdviceDecision decide(RulebookService local, RulebookService builtin, String family, Facts bag,
                                 AdviceFallback fallback, Pass pass) {
        try {
            if (bag != null && family != null) {
                RulebookService shipped = builtin != null ? builtin : shippedBuiltin();
                AdviceDecision d = winner(local, family, bag, pass);
                if (d == null && local != shipped) {
                    d = winner(shipped, family, bag, pass);
                }
                if (d != null) {
                    return d;
                }
            }
        } catch (RuntimeException | StackOverflowError e) {
            logOnce("advice", e);
        }
        return fallbackAnswer("advice", fallback, family, bag);
    }

    /**
     * One answer per asked family from one rule pass per book (the installed book, then the built-in book only
     * if some family is still open). A family has no id-group fallback here: only a rule whose
     * {@code result.data.family} names it takes part, so a local rule without one never answers. The winner is
     * chosen as in {@link #decide}. The advice severity ({@code critical}, {@code warn}, {@code info}) is written
     * into the decision's data under {@code severity}; a family whose winning rule has a severity that is not a schema word keeps its fallback.
     * Every asked family gets an answer, from its own fallback if no rule won. Never throws, never null.
     */
    public static Map<String, AdviceDecision> decideAll(Facts bag, java.util.Set<String> families,
                                                        AdviceFallback fallback, LimitResolver limits) {
        return decideAll(RulebookHolder.installed(), null, families, bag, fallback, passWith(limits));
    }

    /** Same, with the books and the pass given. A null {@code local} means none installed. */
    static Map<String, AdviceDecision> decideAll(RulebookService local, RulebookService builtin,
                                                 java.util.Set<String> families, Facts bag,
                                                 AdviceFallback fallback, Pass pass) {
        return decideAll(ADVICE, local, builtin, families, bag, fallback, pass);
    }

    /**
     * What differs between the rule kinds that share {@link #decideAll}: the {@code shows_on} word, which family
     * a finding answers for ({@code null} when it answers none) and how its schema severity is written into the
     * decision ({@code null} for a word the seam does not trust).
     *
     * <p>{@code ranMeansAnswer} is the report seam's rule (R15b spec 5.2): a rule with the asked id that ran and
     * did not fire, or that the admin switched off, answers "no row" ({@link AdviceDecision#noRow}), and the next
     * book and the fallback are not asked. {@code windows} are the issue windows its pass runs. {@code ceiling}
     * is the kind whose {@link SeverityCeiling} the findings pass through first; null for none.
     */
    record Kind(String showsOn, java.util.function.Function<Finding, String> familyOf,
                java.util.function.Function<String, String> severityWord, boolean ranMeansAnswer,
                java.util.Set<String> windows, RuleKind ceiling) {

        /** A kind where a rule that did not fire leaves its family to the next book and the fallback. */
        Kind(String showsOn, java.util.function.Function<Finding, String> familyOf,
             java.util.function.Function<String, String> severityWord) {
            this(showsOn, familyOf, severityWord, false, RuleRunner.LIVE_WINDOWS, null);
        }
    }

    /** Advice: the family is {@code result.data.family}; the severity is written as the advice word. */
    static final Kind ADVICE = new Kind("advice", AdviceRules::explicitFamily, AdviceRules::adviceSeverity);

    /**
     * One answer per asked family, for one rule kind. See {@link #decideAll(Facts, java.util.Set, AdviceFallback, LimitResolver)}.
     * For a {@code ranMeansAnswer} kind the map also holds, after the asked ids, a row for each rule of the
     * installed book that fired with an id the built-in book does not have (a local rule's own row).
     */
    static Map<String, AdviceDecision> decideAll(Kind kind, RulebookService local, RulebookService builtin,
                                                 java.util.Set<String> families, Facts bag,
                                                 AdviceFallback fallback, Pass pass) {
        Map<String, AdviceDecision> out = new LinkedHashMap<>();
        if (families == null) {
            return out;
        }
        // asked string -> trimmed family to match (null when blank: no rule can answer it)
        Map<String, String> asked = new LinkedHashMap<>();
        java.util.Set<String> want = new java.util.LinkedHashSet<>();
        for (String f : families) {
            String t = f == null || f.isBlank() ? null : f.trim();
            asked.put(f, t);
            if (t != null) {
                want.add(t);
            }
        }
        Map<String, AdviceDecision> won = new LinkedHashMap<>();
        java.util.Set<String> blocked = new java.util.HashSet<>();
        Map<String, AdviceDecision> added = new LinkedHashMap<>();
        try {
            if (bag != null && !want.isEmpty()) {
                RulebookService shipped = builtin != null ? builtin : shippedBuiltin();
                Rulebook shippedBook = local != shipped && shipped != null ? shipped.current() : null;
                collect(kind, local, shippedBook, want, bag, pass, won, blocked, added);
                if (won.size() + blocked.size() < want.size() && local != shipped) {
                    collect(kind, shipped, null, want, bag, pass, won, blocked, added);
                }
            }
        } catch (RuntimeException | StackOverflowError e) {
            logOnce(kind.showsOn(), e);
        }
        asked.forEach((family, trimmed) -> {
            AdviceDecision d = trimmed == null ? null : won.get(trimmed);
            out.put(family, d != null ? d : fallbackAnswer(kind.showsOn(), fallback, family, bag));
        });
        added.forEach(out::putIfAbsent);
        return out;
    }

    /**
     * One pass over one book; fills {@code won} for families that have no winner yet. A family whose winning rule
     * carries a severity that is not a schema word goes into {@code blocked}: it keeps its frozen answer and no
     * lower rule or later book answers it (as {@link #decide}, where an installed winner is final).
     * A failed pass adds none.
     *
     * <p>For a {@code ranMeansAnswer} kind, an asked id with no firing rule is "no row" in this book when the
     * pass's record shows a rule with that id in the kind's windows took part and was not skipped (it ran and did
     * not fire, or every fact it reads was absent), or the admin switched it off: the rule is marked
     * {@code disabled} in this book, or {@code shippedBook} has the id and this merged book dropped it. Any skip
     * (an R57 pause, which the runner names {@code switched_off}, a scope skip, a time-out, a stall, an error, the
     * budget, an unknown or planned fact) leaves the id undecided, also when the rule ran first. So does a book
     * with no rule for the id in the kind's windows, except a local copy narrowed out of them while the built-in
     * rule runs there: that is "no row" (R15b D32). Undecided ids go to the next book, then the fallback.
     */
    private static void collect(Kind kind, RulebookService service, Rulebook shippedBook, java.util.Set<String> want,
                                Facts bag, Pass pass, Map<String, AdviceDecision> won, java.util.Set<String> blocked,
                                Map<String, AdviceDecision> added) {
        if (service == null) {
            return;
        }
        try {
            PassRecord rec = kind.ranMeansAnswer() ? pass.observe(service, bag)
                    : PassRecord.unrecorded(pass.run(service, bag));
            List<Finding> findings = kind.ceiling() == null ? rec.findings()
                    : SeverityCeiling.cap(kind.ceiling(), rec.findings());
            Rulebook ranBook = rec.book() != null ? rec.book() : service.current();
            Map<String, Finding> best = new LinkedHashMap<>();
            for (Finding f : findings) {
                if (f == null || !kind.showsOn().equals(f.showsOn())) {
                    continue;
                }
                String family = kind.familyOf().apply(f);
                if (family == null || won.containsKey(family) || blocked.contains(family)) {
                    continue;
                }
                if (!want.contains(family) && !addsRow(kind, shippedBook, family, added)) {
                    continue;
                }
                Finding b = best.get(family);
                if (b == null || f.priority() > b.priority()
                        || (f.priority() == b.priority() && f.ruleId().compareTo(b.ruleId()) < 0)) {
                    best.put(family, f);
                }
            }
            best.forEach((family, f) -> {
                Object raw = f.result().get("severity");
                String sev = raw instanceof String s ? kind.severityWord().apply(s) : null;
                if (sev == null && (raw != null || kind.ranMeansAnswer())) {
                    if (want.contains(family)) {
                        blocked.add(family);
                    }
                    return;
                }
                AdviceDecision d = toDecision(f, ranBook);
                if (sev != null) {
                    Map<String, Object> data = new LinkedHashMap<>(d.data());
                    data.put("severity", sev);
                    if (kind.ranMeansAnswer()) {
                        if (Boolean.TRUE.equals(f.result().get("capped"))) {
                            data.put("capped", Boolean.TRUE);
                        }
                        if (f.text() != null) {
                            data.put("title", f.text().title());
                            data.put("summary", f.text().summary());
                        }
                    }
                    d = new AdviceDecision(d.ruleId(), d.verdict(), d.action(), data, d.textId());
                }
                (want.contains(family) ? won : added).put(family, d);
            });
            if (kind.ranMeansAnswer() && rec.recorded()) {
                Rulebook book = rec.book() != null ? rec.book() : service.current();
                for (String id : want) {
                    if (!won.containsKey(id) && !blocked.contains(id) && noRow(kind, id, book, shippedBook, rec)) {
                        won.put(id, AdviceDecision.noRow(id));
                    }
                }
            }
        } catch (RuntimeException | StackOverflowError e) {
            logOnce(kind.showsOn(), e);
        }
    }

    /** True when an unasked finding with this id is a local rule's own row: the built-in book has no such id. */
    private static boolean addsRow(Kind kind, Rulebook shippedBook, String id, Map<String, AdviceDecision> added) {
        return kind.ranMeansAnswer() && shippedBook != null && !added.containsKey(id)
                && rulesWithId(shippedBook, kind, id).isEmpty();
    }

    /** See {@link #collect}: true when {@code book} decided "no row" for {@code id}. */
    private static boolean noRow(Kind kind, String id, Rulebook book, Rulebook shippedBook, PassRecord rec) {
        List<Rule> rules = rulesWithId(book, kind, id);
        if (rules.isEmpty()) {
            // The merged book drops a rule the admin switched off or marked disabled; the built-in book keeps it.
            return shippedBook != null && !rulesWithId(shippedBook, kind, id).isEmpty();
        }
        List<Rule> inWindow = rules.stream().filter(r -> kind.windows().contains(r.window())).toList();
        if (inWindow.isEmpty()) {
            // A local copy narrowed out of the kind's windows, of a built-in rule that runs there, is the admin's
            // "no row" (R15b D32). A book whose only rules are live leaves the id to the next book.
            return shippedBook != null && rulesWithId(shippedBook, kind, id).stream()
                    .anyMatch(r -> kind.windows().contains(r.window()));
        }
        if (inWindow.stream().allMatch(Rule::disabled)) {
            return true;
        }
        if (rec.skipped().containsKey(id)) {
            return false;
        }
        return true;
    }

    private static List<Rule> rulesWithId(Rulebook book, Kind kind, String id) {
        if (book == null) {
            return List.of();
        }
        List<Rule> out = new ArrayList<>();
        for (Rule r : book.rules()) {
            if (id.equals(r.id()) && kind.showsOn().equals(r.showsOn())) {
                out.add(r);
            }
        }
        return out;
    }

    /** The advice word for a schema severity: critical, warn (from warning), info. Null for any other word. */
    public static String adviceSeverity(String schemaSeverity) {
        if (schemaSeverity == null) {
            return null;
        }
        return switch (schemaSeverity.trim()) {
            case "critical" -> "critical";
            case "warning" -> "warn";
            case "info" -> "info";
            default -> null;
        };
    }

    private static String explicitFamily(Finding f) {
        return f.result().get("data") instanceof Map<?, ?> m && m.get("family") instanceof String s && !s.isBlank()
                ? s.trim() : null;
    }

    private static AdviceDecision winner(RulebookService service, String family, Facts bag, Pass pass) {
        if (service == null) {
            return null;
        }
        try {
            Finding best = null;
            PassRecord rec = pass.observe(service, bag);
            for (Finding f : rec.findings()) {
                if (f == null || !"advice".equals(f.showsOn()) || !family.equals(familyOf(f))) {
                    continue;
                }
                if (best == null || f.priority() > best.priority()
                        || (f.priority() == best.priority() && f.ruleId().compareTo(best.ruleId()) < 0)) {
                    best = f;
                }
            }
            return best == null ? null : toDecision(best, rec.book() != null ? rec.book() : service.current());
        } catch (RuntimeException | StackOverflowError e) {
            logOnce("advice", e);
            return null;
        }
    }

    private static AdviceDecision fallbackAnswer(String kind, AdviceFallback fallback, String family, Facts bag) {
        try {
            AdviceDecision d = fallback == null ? null : fallback.answer(family, bag);
            if (d == null) {
                return AdviceDecision.none();
            }
            // A fallback answer never names a sentence: the advisor says today's (R15b spec 5.8).
            return d.fromFallback() && d.textId().isEmpty() ? d
                    : new AdviceDecision(AdviceDecision.FALLBACK_ID, d.verdict(), d.action(), d.data());
        } catch (RuntimeException | StackOverflowError e) {
            logOnce(kind, e);
            return AdviceDecision.none();
        }
    }

    /** The decision for a winning finding; its {@code textId} is the {@code text_id} of that rule in {@code book}. */
    private static AdviceDecision toDecision(Finding f, Rulebook book) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (f.result().get("data") instanceof Map<?, ?> m) {
            m.forEach((k, v) -> data.put(String.valueOf(k), v));
        }
        data.putAll(f.data());
        String verdict = f.result().get("verdict") instanceof String s ? s.trim() : "";
        Object action = f.result().get("action");
        if (action == null) {
            action = data.get("action");
        }
        return new AdviceDecision(f.ruleId(), verdict, action == null ? "" : String.valueOf(action), data,
                textIdOf(f, book));
    }

    /**
     * The {@code text_id} of the rule that gave {@code f}: the rule of {@code book} with the same id and page, from
     * the same source when the book holds more than one. Empty when the rule names none or is not found.
     */
    private static String textIdOf(Finding f, Rulebook book) {
        if (book == null) {
            return "";
        }
        String any = null;
        for (Rule r : book.rules()) {
            if (!f.ruleId().equals(r.id()) || !java.util.Objects.equals(f.showsOn(), r.showsOn())) {
                continue;
            }
            String id = r.textId() == null ? "" : r.textId();
            if (f.source() == null || f.source() == r.source()) {
                return id;
            }
            if (any == null) {
                any = id;
            }
        }
        return any == null ? "" : any;
    }

    /** The family of a rule id: its group segment ({@code advice.gc.x} gives {@code gc}). */
    public static String familyOfId(String ruleId) {
        if (ruleId == null) {
            return "";
        }
        String[] parts = ruleId.split("\\.");
        return parts.length >= 2 ? parts[1] : "";
    }

    /** The family of a finding: {@code result.data.family} if the rule names one, else the id's group. */
    public static String familyOf(Finding f) {
        if (f.result().get("data") instanceof Map<?, ?> m && m.get("family") instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        return familyOfId(f.ruleId());
    }

    private static String familyOf(Rule r) {
        if (r.resultSpec().get("data") instanceof Map<?, ?> m && m.get("family") instanceof String s
                && !s.isBlank()) {
            return s.trim();
        }
        return familyOfId(r.id());
    }

    /**
     * One line per family and priority that two enabled advice rules of the book share, empty when none do.
     * Two rules that tie cannot be ranked, so a built-in book with a tie must never ship (a test checks it).
     */
    public static List<String> ties(Rulebook book) {
        Map<String, List<String>> seen = new TreeMap<>();
        for (Rule r : book.rules()) {
            if (r.disabled() || !"advice".equals(r.showsOn())) {
                continue;
            }
            seen.computeIfAbsent(familyOf(r) + " @ priority " + r.priority(), k -> new ArrayList<>()).add(r.id());
        }
        List<String> out = new ArrayList<>();
        seen.forEach((k, ids) -> {
            if (ids.size() > 1) {
                ids.sort(Comparator.naturalOrder());
                out.add(k + ": " + String.join(", ", ids));
            }
        });
        return out;
    }

    /** The built-in service, the same object every call (ruling D10). */
    private static RulebookService shippedBuiltin() {
        return RulebookHolder.builtin();
    }

    /** Lets a test see the first log line of each kind again. */
    static void resetLogFlags() {
        LOGGED_KINDS.clear();
    }

    private static void logOnce(String kind, Throwable e) {
        if (LOGGED_KINDS.add(kind)) {
            String what = "insights".equals(kind) ? "An insight rule pass failed, so the frozen card answer is used: "
                    : "An advice rule pass failed, so the fallback answer is used: ";
            LOG.log(Level.WARNING, what + e);
        }
    }
}
