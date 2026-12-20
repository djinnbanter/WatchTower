package dev.mcstatus.watchtower.core.rulebook;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * The compiled {@code when} tree of one rule. Built once at load time (regexes included) and then
 * evaluated for every run. Package-private: only {@link Rule} and {@link RuleRunner} use it.
 *
 * <p>A leaf on a missing fact is "unknown". At the top of a rule, and under {@code all} and {@code any},
 * unknown counts as false. {@code not} of an unknown leaf is also false; only {@code present} is a real
 * yes or no when the fact is missing.
 */
abstract class Cond {

    /** Fact the {@code mod.installed} test reads. */
    static final String MODS_INSTALLED = "mods.installed_ids";
    /** Fact the {@code mod.version_below} test reads: entries look like {@code create=0.5.1}. */
    static final String MODS_VERSIONS = "mods.installed_versions";

    private static final int MAX_DEPTH = 30;
    private static final int MAX_VALUE_CHARS = 200;
    private static final Set<String> OPERATORS = Set.of("equals", "not_equals", "contains", "starts_with",
            "at_least", "at_most", "above", "below", "between", "in", "regex", "present");

    /** Three-way answer of one test. */
    enum Tri { YES, NO, UNKNOWN }

    /** Everything one evaluation needs. */
    static final class Ctx {
        final Facts facts;
        final Rulebook book;
        final RunLimits limits;
        final LongSupplier clock;
        /**
         * The clocks of the regex searches: the work clock charges {@link #regexLeft}, the wall clock bounds
         * one search. A single pair (both {@link #clock}) unless the caller gives one.
         */
        final RegexClock regexClock;
        /** Where a {limit} leaf reads its number; null means the book's own numbers. */
        final LimitResolver resolver;
        /** Facts of the leaves that answered yes. Combinators swap this while they evaluate their items. */
        Map<String, String> matched = new TreeMap<>();
        boolean timedOut;
        /** A search passed its wall ceiling (the machine was too busy to say). Stops the rule like a time-out. */
        boolean stalled;
        /**
         * Regex time left for this one rule evaluation, all list items together. Below zero means the
         * old rule: every item gets the whole per-regex limit.
         */
        long regexLeft = -1;

        Ctx(Facts facts, Rulebook book, RunLimits limits, LongSupplier clock) {
            this(facts, book, limits, null, clock);
        }

        Ctx(Facts facts, Rulebook book, RunLimits limits, LimitResolver resolver, LongSupplier clock) {
            this(facts, book, limits, resolver, clock, clock == null ? null : RegexClock.single(clock));
        }

        Ctx(Facts facts, Rulebook book, RunLimits limits, LimitResolver resolver, LongSupplier clock,
            RegexClock regexClock) {
            this.facts = facts;
            this.book = book;
            this.limits = limits;
            this.resolver = resolver;
            this.clock = clock;
            this.regexClock = regexClock;
        }

        void record(String fact, Object value) {
            matched.put(fact, shorten(asText(value)));
        }
    }

    abstract Tri eval(Ctx c);

    abstract int leaves();

    /** True when the tree has a {@code present} test, the only test that can be true on a missing fact. */
    abstract boolean hasPresent();

    // ------------------------------------------------------------------ parse

    static Cond parse(Node n, int depth) {
        return parse(n, depth, null);
    }

    /**
     * Collects the notices of one old-format rule while its tests are compiled. A regex that RE2/J
     * refuses is still compiled with {@code java.util.regex} and a notice is added here.
     */
    static final class Legacy {
        final List<String> notices = new ArrayList<>();
    }

    static Cond parse(Node n, int depth, Legacy legacy) {
        if (depth > MAX_DEPTH || !(n instanceof MappingNode m)) {
            throw new IllegalArgumentException("A test in this rule is not readable.");
        }
        Map<String, Node> keys = new java.util.LinkedHashMap<>();
        for (NodeTuple t : m.getValue()) {
            if (t.getKeyNode() instanceof ScalarNode k) {
                keys.put(k.getValue(), t.getValueNode());
            }
        }
        if (keys.containsKey("all") || keys.containsKey("any")) {
            boolean all = keys.containsKey("all");
            List<Cond> items = new ArrayList<>();
            if (keys.get(all ? "all" : "any") instanceof SequenceNode seq) {
                for (Node c : seq.getValue()) {
                    items.add(parse(c, depth + 1, legacy));
                }
            }
            return all ? new All(items) : new Any(items);
        }
        if (keys.containsKey("not")) {
            return new Not(parse(keys.get("not"), depth + 1, legacy));
        }
        if (keys.containsKey("mod.installed")) {
            List<String> ids = new ArrayList<>();
            Node v = keys.get("mod.installed");
            if (v instanceof SequenceNode seq) {
                seq.getValue().forEach(x -> ids.add(text(x).toLowerCase(Locale.ROOT)));
            } else {
                ids.add(text(v).toLowerCase(Locale.ROOT));
            }
            return new ModInstalled(ids);
        }
        if (keys.containsKey("mod") && keys.containsKey("version_below")) {
            return new ModBelow(text(keys.get("mod")).toLowerCase(Locale.ROOT), text(keys.get("version_below")));
        }
        String fact = text(keys.get("fact"));
        for (Map.Entry<String, Node> e : keys.entrySet()) {
            if (OPERATORS.contains(e.getKey())) {
                return Leaf.parse(fact, e.getKey(), e.getValue(), legacy);
            }
        }
        throw new IllegalArgumentException("A test on " + fact + " has no operator.");
    }

    /** Facts a tree reads beyond its {@code fact} keys: the mod tests read two fixed facts. */
    static void collectModFacts(Node n, Set<String> out, int depth) {
        if (depth > MAX_DEPTH) {
            return;
        }
        if (n instanceof MappingNode m) {
            for (NodeTuple t : m.getValue()) {
                if (t.getKeyNode() instanceof ScalarNode k) {
                    if (k.getValue().equals("mod.installed")) {
                        out.add(MODS_INSTALLED);
                    } else if (k.getValue().equals("version_below")) {
                        out.add(MODS_VERSIONS);
                    }
                }
                collectModFacts(t.getValueNode(), out, depth + 1);
            }
        } else if (n instanceof SequenceNode s) {
            s.getValue().forEach(c -> collectModFacts(c, out, depth + 1));
        }
    }

    // ------------------------------------------------------------------ combinators

    static final class All extends Cond {
        final List<Cond> items;

        All(List<Cond> items) { this.items = List.copyOf(items); }

        @Override Tri eval(Ctx c) {
            Map<String, String> outer = c.matched;
            Map<String, String> mine = new TreeMap<>();
            c.matched = mine;
            try {
                for (Cond i : items) {
                    if (i.eval(c) != Tri.YES) {
                        return Tri.NO;
                    }
                }
            } finally {
                c.matched = outer;
            }
            outer.putAll(mine);
            return Tri.YES;
        }

        @Override int leaves() { return items.stream().mapToInt(Cond::leaves).sum(); }

        @Override boolean hasPresent() { return items.stream().anyMatch(Cond::hasPresent); }
    }

    static final class Any extends Cond {
        final List<Cond> items;

        Any(List<Cond> items) { this.items = List.copyOf(items); }

        @Override Tri eval(Ctx c) {
            Tri result = Tri.NO;
            Map<String, String> outer = c.matched;
            Map<String, String> mine = new TreeMap<>();
            try {
                for (Cond i : items) {
                    Map<String, String> scratch = new TreeMap<>();
                    c.matched = scratch;
                    if (i.eval(c) == Tri.YES) {
                        result = Tri.YES;
                        mine.putAll(scratch);
                    }
                }
            } finally {
                c.matched = outer;
            }
            outer.putAll(mine);
            return result;
        }

        @Override int leaves() { return items.stream().mapToInt(Cond::leaves).sum(); }

        @Override boolean hasPresent() { return items.stream().anyMatch(Cond::hasPresent); }
    }

    static final class Not extends Cond {
        final Cond inner;

        Not(Cond inner) { this.inner = inner; }

        @Override Tri eval(Ctx c) {
            Map<String, String> outer = c.matched;
            c.matched = new TreeMap<>();
            Tri r;
            try {
                r = inner.eval(c);
            } finally {
                c.matched = outer;
            }
            return switch (r) {
                case YES -> Tri.NO;
                case NO -> Tri.YES;
                case UNKNOWN -> Tri.NO;
            };
        }

        @Override int leaves() { return inner.leaves(); }

        @Override boolean hasPresent() { return inner.hasPresent(); }
    }

    // ------------------------------------------------------------------ mod tests

    static final class ModInstalled extends Cond {
        final List<String> ids;

        ModInstalled(List<String> ids) { this.ids = List.copyOf(ids); }

        @Override Tri eval(Ctx c) {
            Object fv = c.facts.get(MODS_INSTALLED).orElse(null);
            if (!(fv instanceof List<?> have)) {
                return Tri.UNKNOWN;
            }
            for (String want : ids) {
                for (Object o : have) {
                    if (o != null && String.valueOf(o).toLowerCase(Locale.ROOT).equals(want)) {
                        c.record(MODS_INSTALLED, fv);
                        return Tri.YES;
                    }
                }
            }
            return Tri.NO;
        }

        @Override int leaves() { return 1; }

        @Override boolean hasPresent() { return false; }
    }

    static final class ModBelow extends Cond {
        final String mod;
        final String below;

        ModBelow(String mod, String below) {
            this.mod = mod;
            this.below = below;
        }

        @Override Tri eval(Ctx c) {
            Object fv = c.facts.get(MODS_VERSIONS).orElse(null);
            if (!(fv instanceof List<?> have)) {
                return Tri.UNKNOWN;
            }
            String prefix = mod + "=";
            for (Object o : have) {
                String s = String.valueOf(o);
                if (s.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    if (VersionCompare.compare(s.substring(prefix.length()), below) == VersionCompare.Result.LESS) {
                        c.record(MODS_VERSIONS, fv);
                        return Tri.YES;
                    }
                    return Tri.NO;
                }
            }
            return Tri.NO;
        }

        @Override int leaves() { return 1; }

        @Override boolean hasPresent() { return false; }
    }

    // ------------------------------------------------------------------ fact leaf

    /** A value in a rule: a literal, {limit}, {limit, times} or {list}. */
    private record Operand(Object literal, String limit, Double times, String list) {
        Object resolve(Ctx c) {
            Rulebook book = c.book;
            if (limit != null) {
                Object v = book.limits().get(limit);
                if (c.resolver != null && book.limitDefs().containsKey(limit)) {
                    double rv = c.resolver.value(limit);
                    if (!Double.isNaN(rv)) {
                        v = rv;
                    }
                }
                if (v instanceof Number num) {
                    return times == null ? num.doubleValue() : num.doubleValue() * times;
                }
                return times == null ? v : null;
            }
            if (list != null) {
                return book.lists().get(list);
            }
            return literal;
        }

        static Operand of(Node n) {
            if (n instanceof MappingNode m) {
                String limit = null;
                String list = null;
                Double times = null;
                for (NodeTuple t : m.getValue()) {
                    if (t.getKeyNode() instanceof ScalarNode k) {
                        String v = text(t.getValueNode());
                        switch (k.getValue()) {
                            case "limit" -> limit = v;
                            case "list" -> list = v;
                            case "times" -> times = Double.valueOf(v);
                            default -> { }
                        }
                    }
                }
                return new Operand(null, limit, times, list);
            }
            if (n instanceof SequenceNode seq) {
                List<String> items = new ArrayList<>();
                seq.getValue().forEach(c -> items.add(text(c)));
                return new Operand(List.copyOf(items), null, null, null);
            }
            return new Operand(literal((ScalarNode) n), null, null, null);
        }

        private static Object literal(ScalarNode s) {
            Tag t = s.getTag();
            if (t.equals(Tag.INT) || t.equals(Tag.FLOAT)) {
                try {
                    return Double.valueOf(s.getValue().replace("_", ""));
                } catch (NumberFormatException e) {
                    return s.getValue();
                }
            }
            if (t.equals(Tag.BOOL)) {
                return Boolean.valueOf(s.getValue().toLowerCase(Locale.ROOT).equals("true"));
            }
            return s.getValue();
        }
    }

    static final class Leaf extends Cond {
        final String fact;
        final String op;
        final List<Operand> args;
        final SafeRegex regex;

        private Leaf(String fact, String op, List<Operand> args, SafeRegex regex) {
            this.fact = fact;
            this.op = op;
            this.args = args;
            this.regex = regex;
        }

        static Leaf parse(String fact, String op, Node v) {
            return parse(fact, op, v, null);
        }

        static Leaf parse(String fact, String op, Node v, Legacy legacy) {
            if (op.equals("regex") && legacy != null) {
                return new Leaf(fact, op, List.of(), legacyRegex(text(v), legacy));
            }
            if (op.equals("regex")) {
                return new Leaf(fact, op, List.of(), SafeRegex.compile(text(v)));
            }
            if (op.equals("between") && v instanceof SequenceNode seq) {
                List<Operand> two = new ArrayList<>();
                seq.getValue().forEach(c -> two.add(Operand.of(c)));
                return new Leaf(fact, op, List.copyOf(two), null);
            }
            return new Leaf(fact, op, List.of(Operand.of(v)), null);
        }

        @Override int leaves() { return 1; }

        @Override boolean hasPresent() { return op.equals("present"); }

        @Override Tri eval(Ctx c) {
            Object fv = c.facts.get(fact).orElse(null);
            if (op.equals("present")) {
                boolean want = !Boolean.FALSE.equals(args.get(0).literal());
                if ((fv != null) != want) {
                    return Tri.NO;
                }
                if (fv != null) {
                    c.record(fact, fv);
                }
                return Tri.YES;
            }
            if (fv == null) {
                return Tri.UNKNOWN;
            }
            boolean r = switch (op) {
                case "equals" -> equalsValue(fv, args.get(0).resolve(c));
                case "not_equals" -> {
                    Object o = args.get(0).resolve(c);
                    yield o != null && !equalsValue(fv, o);
                }
                case "contains" -> contains(fv, args.get(0).resolve(c));
                case "starts_with" -> fv instanceof String s && args.get(0).resolve(c) instanceof String o
                        && fold(s).startsWith(fold(o));
                case "in" -> in(fv, args.get(0).resolve(c));
                case "above", "below", "at_least", "at_most" -> order(fv, args.get(0).resolve(c), op);
                case "between" -> args.size() == 2
                        && order(fv, args.get(0).resolve(c), "at_least")
                        && order(fv, args.get(1).resolve(c), "at_most");
                case "regex" -> regex(c, fv);
                default -> false;
            };
            if (!r) {
                return Tri.NO;
            }
            c.record(fact, fv);
            return Tri.YES;
        }

        /**
         * An old rule regex ignored case and let the dot match a line break. The same two flags are put in
         * front of the pattern for RE2/J. When RE2/J refuses the pattern (lookahead, backreference, flags
         * in the middle, or a length that only fits without the prefix), the pattern is compiled the old
         * way and a notice is kept so the author knows the rule runs on the slower engine.
         */
        private static SafeRegex legacyRegex(String original, Legacy legacy) {
            final int oldFlags = java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL;
            if (SafeRegex.startsWithInlineFlags(original)) {
                // The ignore-case prefix cannot go in front of flags the author wrote, so the old engine runs it.
                legacy.notices.add("The regex '" + original + "' starts with its own flags, such as (?i)."
                        + " It runs with the older Java engine so the answer stays the same.");
                return SafeRegex.compileLegacy(original, oldFlags);
            }
            String differs = engineDifference(original);
            if (differs != null) {
                legacy.notices.add("The regex '" + original + "' uses " + differs
                        + ", which the fast engine reads differently. It runs with the older Java engine"
                        + " so the answer stays the same.");
                return SafeRegex.compileLegacy(original, oldFlags);
            }
            try {
                return SafeRegex.compileGuarded("(?is)" + original, original, oldFlags);
            } catch (IllegalArgumentException re2) {
                SafeRegex old = SafeRegex.compileLegacy(original, oldFlags);
                legacy.notices.add("The regex '" + original + "' is not supported by the fast engine ("
                        + re2.getMessage() + "). It runs with the older Java engine instead.");
                return old;
            }
        }

        /**
         * A short name for the first thing in the pattern that the fast engine reads differently from
         * java.util.regex, or null when the pattern means the same on both. Escaped characters are skipped
         * as pairs, so an escaped backslash followed by a letter is not mistaken for a class. A letter that
         * only differs through Unicode case folding (s and k) is not listed here: the regex itself checks the
         * text for those two characters.
         */
        static String engineDifference(String p) {
            if (p.contains("[[:")) {
                return "a POSIX class";
            }
            boolean inClass = false;
            for (int i = 0; i < p.length(); i++) {
                char ch = p.charAt(i);
                if (ch > 127) {
                    return "a non-ASCII character";
                }
                if (ch == '$') {
                    return "the $ anchor";
                }
                if (ch == '\\' && i + 1 < p.length()) {
                    char n = p.charAt(++i);
                    if (n == 's' || n == 'S') {
                        return "\\" + n;
                    }
                    if (n == 'b' || n == 'B') {
                        return "a word boundary";
                    }
                    if (n == 'p' || n == 'P') {
                        return "a property class";
                    }
                    if (n == 'v' || n == 'V') {
                        return "\\" + n;
                    }
                    if (n >= '0' && n <= '9') {
                        return "a numbered escape";
                    }
                } else if (ch == '[') {
                    if (inClass) {
                        return "a class inside a class";
                    }
                    inClass = true;
                } else if (ch == ']') {
                    inClass = false;
                } else if (ch == '&' && inClass && i + 1 < p.length() && p.charAt(i + 1) == '&') {
                    return "a class intersection (&&)";
                }
            }
            return null;
        }

        /**
         * Searches each list item. The work clock charges {@code regexLeft}; the wall ceiling of each search is
         * ten times the per-regex limit, fixed (never below the search's own limit, so a single clock never
         * stalls). A time-out or a stall stops this rule's evaluation.
         */
        private boolean regex(Ctx c, Object fv) {
            if (c.timedOut || c.stalled) {
                return false;
            }
            Duration ceiling = wallCeiling(c.limits.perRegex());
            List<?> items = fv instanceof List<?> l ? l : List.of(String.valueOf(fv));
            for (Object item : items) {
                Duration limit = c.limits.perRegex();
                long began = 0;
                if (c.regexLeft >= 0) {
                    if (c.regexLeft == 0) {
                        c.timedOut = true;
                        return false;
                    }
                    limit = Duration.ofNanos(c.regexLeft);
                    began = c.regexClock.work();
                }
                SafeRegex.MatchOutcome out = regex.find(String.valueOf(item), limit, c.regexClock,
                        ceiling.compareTo(limit) < 0 ? limit : ceiling, c.limits.maxInputBytes());
                if (c.regexLeft >= 0) {
                    c.regexLeft = Math.max(0, c.regexLeft - (c.regexClock.work() - began));
                }
                if (out == SafeRegex.MatchOutcome.MATCH) {
                    return true;
                }
                if (out == SafeRegex.MatchOutcome.TIMEOUT) {
                    c.timedOut = true;
                    return false;
                }
                if (out == SafeRegex.MatchOutcome.STALLED) {
                    c.stalled = true;
                    return false;
                }
            }
            return false;
        }

        /** Ten times the per-regex limit; a limit too big to multiply keeps its own size. */
        private static Duration wallCeiling(Duration perRegex) {
            try {
                return perRegex.multipliedBy(10);
            } catch (ArithmeticException e) {
                return perRegex;
            }
        }
    }

    // ------------------------------------------------------------------ leaf helpers

    private static boolean equalsValue(Object fv, Object o) {
        if (o == null) {
            return false;
        }
        if (fv instanceof Number a && o instanceof Number b) {
            return Double.compare(a.doubleValue(), b.doubleValue()) == 0;
        }
        if (fv instanceof Number a && o instanceof String s) {
            return false;
        }
        return fv.equals(o);
    }

    private static boolean contains(Object fv, Object o) {
        if (!(o instanceof String want)) {
            return false;
        }
        if (fv instanceof String s) {
            return fold(s).contains(fold(want));
        }
        if (fv instanceof List<?> l) {
            for (Object item : l) {
                if (item != null && fold(String.valueOf(item)).equals(fold(want))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean in(Object fv, Object o) {
        if (!(fv instanceof String s) || !(o instanceof List<?> l)) {
            return false;
        }
        for (Object item : l) {
            if (item != null && fold(String.valueOf(item)).equals(fold(s))) {
                return true;
            }
        }
        return false;
    }

    private static boolean order(Object fv, Object o, String op) {
        int cmp;
        if (fv instanceof Number a && o instanceof Number b) {
            cmp = Double.compare(a.doubleValue(), b.doubleValue());
        } else if (fv instanceof String a && o instanceof String b) {
            switch (VersionCompare.compare(a, b)) {
                case LESS -> cmp = -1;
                case EQUAL -> cmp = 0;
                case GREATER -> cmp = 1;
                default -> {
                    return false;
                }
            }
        } else {
            return false;
        }
        return switch (op) {
            case "above" -> cmp > 0;
            case "below" -> cmp < 0;
            case "at_least" -> cmp >= 0;
            case "at_most" -> cmp <= 0;
            default -> false;
        };
    }

    private static String fold(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    static String text(Node n) {
        return n instanceof ScalarNode s && s.getValue() != null ? s.getValue() : "";
    }

    /** A fact value as plain text, the way matched facts show it. */
    static String asText(Object v) {
        if (v instanceof Number n) {
            return Finding.number(n);
        }
        if (v instanceof List<?> l) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < l.size(); i++) {
                sb.append(i == 0 ? "" : ", ").append(asText(l.get(i)));
            }
            return sb.append(']').toString();
        }
        return String.valueOf(v);
    }

    /** Caps at 200 characters without cutting a surrogate pair in half. */
    static String shorten(String s) {
        if (s.length() <= MAX_VALUE_CHARS) {
            return s;
        }
        int end = MAX_VALUE_CHARS;
        if (Character.isHighSurrogate(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(0, end);
    }
}
