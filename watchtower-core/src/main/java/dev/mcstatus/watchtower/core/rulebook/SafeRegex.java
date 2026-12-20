package dev.mcstatus.watchtower.core.rulebook;

import java.time.Duration;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;

/**
 * A regex with a time limit. {@link #compile} uses RE2/J (no lookaround, no backreferences, linear
 * time) and is what rulebook rules use. {@link #compileLegacy} uses {@code java.util.regex} for old
 * rules that need lookahead or backreferences. Both read the text through one deadline wrapper, and
 * a timeout is reported as {@link MatchOutcome#TIMEOUT}, never thrown.
 */
public final class SafeRegex {

    /** Longest pattern accepted, in characters. */
    public static final int MAX_PATTERN_CHARS = 500;
    /** Longest field searched whole. Longer text keeps the first and last half of this. */
    public static final int MAX_FIELD_CHARS = 256 * 1024;

    public enum MatchOutcome { MATCH, NO_MATCH, TIMEOUT, STALLED }

    private interface Engine {
        boolean find(CharSequence text);
    }

    private static final java.util.regex.Pattern INLINE_FLAGS =
            java.util.regex.Pattern.compile("\\(\\?(?:[imsU]+(?:-[imsU]*)?|-[imsU]+)[):]");

    private final String source;
    private final Engine engine;
    /** Used instead of {@link #engine} on text that holds a character RE2/J folds to s or k. Null for most regexes. */
    private final Engine foldFallback;

    private SafeRegex(String source, Engine engine) {
        this(source, engine, null);
    }

    private SafeRegex(String source, Engine engine, Engine foldFallback) {
        this.source = source;
        this.engine = engine;
        this.foldFallback = foldFallback;
    }

    /** Compiles with RE2/J. Throws {@link IllegalArgumentException} with a plain message if the pattern is not allowed. */
    public static SafeRegex compile(String pattern) {
        checkLength(pattern);
        checkInlineFlags(pattern);
        final com.google.re2j.Pattern compiled;
        try {
            compiled = com.google.re2j.Pattern.compile(pattern);
        } catch (com.google.re2j.PatternSyntaxException e) {
            throw new IllegalArgumentException(
                    "Regex not supported: " + e.getDescription() + " (in: " + pattern + ")", e);
        }
        return new SafeRegex(pattern, text -> compiled.matcher(text).find());
    }

    /** Compiles with {@code java.util.regex} for old rules that need lookahead or backreferences. */
    public static SafeRegex compileLegacy(String pattern) {
        checkLength(pattern);
        final java.util.regex.Pattern compiled;
        try {
            compiled = java.util.regex.Pattern.compile(pattern);
        } catch (java.util.regex.PatternSyntaxException e) {
            throw new IllegalArgumentException(
                    "Regex not valid: " + e.getDescription() + " (in: " + pattern + ")", e);
        }
        return new SafeRegex(pattern, text -> {
            Matcher m = compiled.matcher(text);
            return m.find();
        });
    }

    /**
     * Same as {@link #compileLegacy(String)} with {@code java.util.regex} flags such as
     * {@code CASE_INSENSITIVE | DOTALL}. Used for old crash rules, which were always matched with both.
     * The length limit applies to the pattern as the rule author wrote it.
     */
    static SafeRegex compileLegacy(String pattern, int flags) {
        checkLength(pattern);
        final java.util.regex.Pattern compiled;
        try {
            compiled = java.util.regex.Pattern.compile(pattern, flags);
        } catch (java.util.regex.PatternSyntaxException e) {
            throw new IllegalArgumentException(
                    "Regex not valid: " + e.getDescription() + " (in: " + pattern + ")", e);
        }
        return new SafeRegex(pattern, text -> compiled.matcher(text).find());
    }

    /**
     * For an old crash rule: {@code re2Pattern} (the original with its ignore-case prefix) runs on RE2/J, and
     * {@code original} with the old {@code java.util.regex} flags is kept for one case. RE2/J ignores case
     * with Unicode folding, so a literal s or k, a range such as [a-z] or an escape such as \x6b also matches
     * the long s (U+017F) and the Kelvin sign (U+212A). The old engine did not. The old pattern is always
     * kept, and when the text has one of those two characters the old engine answers. Throws {@link IllegalArgumentException} like {@link #compile}.
     */
    static SafeRegex compileGuarded(String re2Pattern, String original, int flags) {
        SafeRegex fast = compile(re2Pattern);
        final java.util.regex.Pattern old;
        try {
            old = java.util.regex.Pattern.compile(original, flags);
        } catch (java.util.regex.PatternSyntaxException e) {
            return fast;
        }
        return new SafeRegex(fast.source, fast.engine, text -> old.matcher(text).find());
    }

    /** True when the pattern starts with inline flags such as {@code (?i)}. */
    static boolean startsWithInlineFlags(String pattern) {
        return pattern != null && INLINE_FLAGS.matcher(pattern).lookingAt();
    }

    public MatchOutcome find(CharSequence text, Duration limit) {
        return find(text, limit, RegexClock.live(), ceilingOf(limit));
    }

    /** Test seam: same as {@link #find(CharSequence, Duration)} with an injected clock. */
    public MatchOutcome find(CharSequence text, Duration limit, LongSupplier nanoClock) {
        return find(text, limit, nanoClock, MAX_FIELD_CHARS);
    }

    /**
     * Searches with a work clock and a wall clock. {@code limit} is spent on the work clock and gives
     * {@link MatchOutcome#TIMEOUT}; {@code wallCeiling} is spent on the wall clock and gives
     * {@link MatchOutcome#STALLED} (the machine was too busy to say).
     */
    public MatchOutcome find(CharSequence text, Duration limit, RegexClock clocks, Duration wallCeiling) {
        return find(text, limit, clocks, wallCeiling, MAX_FIELD_CHARS);
    }

    /**
     * Searches at most {@code maxChars} characters (never more than {@link #MAX_FIELD_CHARS}; zero or less
     * means the largest). A longer text is searched as its first and its last half of that, apart, so a
     * match never runs across the cut. The two halves spend one time budget.
     */
    MatchOutcome find(CharSequence text, Duration limit, LongSupplier nanoClock, int maxChars) {
        return find(text, limit, RegexClock.single(nanoClock), ceilingOf(limit), maxChars);
    }

    MatchOutcome find(CharSequence text, Duration limit, RegexClock clocks, Duration wallCeiling, int maxChars) {
        String s = normalise(text);
        DeadlineCharSequence.Clock clock =
                new DeadlineCharSequence.Clock(clocks, nanos(limit), nanos(wallCeiling));
        int cap = maxChars <= 0 || maxChars > MAX_FIELD_CHARS ? MAX_FIELD_CHARS : maxChars;
        int window = cap / 2;
        Engine use = foldFallback != null && (s.indexOf('\u017F') >= 0 || s.indexOf('\u212A') >= 0)
                ? foldFallback : engine;
        try {
            if (s.length() <= cap) {
                return use.find(DeadlineCharSequence.view(s, 0, s.length(), clock))
                        ? MatchOutcome.MATCH : MatchOutcome.NO_MATCH;
            }
            if (use.find(DeadlineCharSequence.view(s, 0, window, clock))) {
                return MatchOutcome.MATCH;
            }
            return use.find(DeadlineCharSequence.view(s, s.length() - window, s.length(), clock))
                    ? MatchOutcome.MATCH : MatchOutcome.NO_MATCH;
        } catch (DeadlineCharSequence.DeadlineExceeded | StackOverflowError e) {
            return MatchOutcome.TIMEOUT;
        } catch (DeadlineCharSequence.Stalled e) {
            return MatchOutcome.STALLED;
        }
    }

    /** The default wall ceiling: ten times the limit (a null limit is refused later, by {@link #nanos}). */
    private static Duration ceilingOf(Duration limit) {
        if (limit == null) {
            return null;
        }
        try {
            return limit.multipliedBy(10);
        } catch (ArithmeticException e) {
            return limit;
        }
    }

    /** The limit in nanoseconds. Refuses null; a limit too big for a long is cut to about 146 years. */
    static long nanos(Duration limit) {
        if (limit == null) {
            throw new IllegalArgumentException("A regex search needs a time limit.");
        }
        long cap = Long.MAX_VALUE / 2;
        try {
            return Math.min(limit.toNanos(), cap);
        } catch (ArithmeticException e) {
            return limit.isNegative() ? 0L : cap;
        }
    }

    public String pattern() {
        return source;
    }

    @Override
    public String toString() {
        return source;
    }

    /** Strips a leading byte-order mark and turns CRLF into LF so Windows files match like Linux ones. */
    private static String normalise(CharSequence text) {
        String s = text.toString();
        if (!s.isEmpty() && s.charAt(0) == '\uFEFF') {
            s = s.substring(1);
        }
        if (s.indexOf('\r') >= 0) {
            s = s.replace("\r\n", "\n");
        }
        return s;
    }

    private static void checkLength(String pattern) {
        if (pattern == null || pattern.isEmpty()) {
            throw new IllegalArgumentException("Regex is empty.");
        }
        if (pattern.length() > MAX_PATTERN_CHARS) {
            throw new IllegalArgumentException("Regex is " + pattern.length()
                    + " characters long. The limit is " + MAX_PATTERN_CHARS + ".");
        }
    }

    private static void checkInlineFlags(String pattern) {
        boolean inClass = false;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '\\') {
                i++;
            } else if (inClass) {
                if (c == ']') {
                    inClass = false;
                }
            } else if (c == '[') {
                inClass = true;
            } else if (c == '(' && i > 0 && INLINE_FLAGS.matcher(pattern).region(i, pattern.length()).lookingAt()) {
                throw new IllegalArgumentException(
                        "Inline flags such as (?i) are only allowed at the very start of a regex (found at position "
                                + i + ").");
            }
        }
    }
}
