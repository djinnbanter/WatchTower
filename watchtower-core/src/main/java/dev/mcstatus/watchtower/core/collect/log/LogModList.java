package dev.mcstatus.watchtower.core.collect.log;

import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Reads the installed mod ids from the lines of {@code latest.log} that list the mods. The line wording is the
 * rulebook list {@code list.log.mod_list_lines}; this class holds no pattern. Each item is one case-insensitive
 * Java regex, 200 characters at most, whose group 1 is the mod id. A bad item is reported by
 * {@link #problems(List)} and skipped.
 *
 * <p>Besides id items there are four marker items, each started by a prefix: {@code reset:} starts a mod list (the ids
 * read so far are dropped), {@code end:} ends it, {@code partial:} marks a line inside a list that was cut off, and
 * {@code loaded:} reads the id of a mod that ran code in a stack frame. A list with a cut-off line is incomplete.
 * An incomplete list gives no ids from {@link #installed(List)}, so no caller treats a mod that the cut left out as
 * not installed. Loaded ids stay apart from the table ids.
 */
public final class LogModList {

    public static final String LIST = "list.log.mod_list_lines";

    /** A pattern longer than this is a problem and is skipped. Same limit as the fatal-line list. */
    public static final int MAX_PATTERN = 200;

    private static final int MAX_LINE = 2000;

    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(LogModList.class.getName());

    /** An item with this prefix marks the start of a mod list: the ids read so far are dropped. */
    public static final String RESET_PREFIX = "reset:";

    public static final String END_PREFIX = "end:";
    public static final String PARTIAL_PREFIX = "partial:";
    public static final String LOADED_PREFIX = "loaded:";

    /** What one pass over the lines found. {@code complete} is false when a cut-off line sits in the last list. */
    public record Result(Set<String> ids, Set<String> loaded, boolean complete) {}

    private final List<Pattern> patterns;
    private final List<Pattern> resets;
    private final List<Pattern> ends;
    private final List<Pattern> partials;
    private final List<Pattern> loadeds;

    private LogModList(List<Pattern> patterns, List<Pattern> resets, List<Pattern> ends, List<Pattern> partials,
                       List<Pattern> loadeds) {
        this.patterns = List.copyOf(patterns);
        this.resets = List.copyOf(resets);
        this.ends = List.copyOf(ends);
        this.partials = List.copyOf(partials);
        this.loadeds = List.copyOf(loadeds);
    }

    private static final class Holder {
        static final LogModList BUILTIN = of(RulebookService.builtinBook().lists().get(LIST));
    }

    /** The built-in book's list, parsed once. A missing list gives an empty set every time. */
    public static LogModList builtin() {
        return Holder.BUILTIN;
    }

    private record Cached(Rulebook book, LogModList lists) {}

    private static final AtomicReference<Cached> ACTIVE = new AtomicReference<>();

    /**
     * The list of the live rulebook, parsed once per book and rebuilt after a swap. A pack or OTA book that leaves the
     * list out falls back to the built-in list, so a partial book never turns the check off. A book that has the
     * list but empty is honoured and turns the check off, as in LogKnownIssues.active().
     * {@link #builtin()} stays the jar's own list for the rulebook check and tests.
     */
    public static LogModList active() {
        Rulebook book = RulebookHolder.current().current();
        Cached c = ACTIVE.get();
        if (c != null && c.book() == book) {
            return c.lists();
        }
        List<String> items = book.lists().get(LIST);
        LogModList built = items == null ? builtin() : of(items);
        ACTIVE.set(new Cached(book, built));
        return built;
    }

    /** Parses a list. A bad item is skipped with one warning in the log. */
    public static LogModList of(List<String> items) {
        List<Pattern> out = new ArrayList<>();
        List<Pattern> resets = new ArrayList<>();
        List<Pattern> ends = new ArrayList<>();
        List<Pattern> partials = new ArrayList<>();
        List<Pattern> loadeds = new ArrayList<>();
        if (items != null) {
            for (String item : items) {
                List<String> problems = new ArrayList<>();
                Pattern p = parse(item, problems);
                if (p != null) {
                    String prefix = prefixOf(item);
                    (prefix == null ? out
                            : prefix.equals(RESET_PREFIX) ? resets
                            : prefix.equals(END_PREFIX) ? ends
                            : prefix.equals(PARTIAL_PREFIX) ? partials : loadeds).add(p);
                } else {
                    problems.forEach(m -> LOG.warning(m + " The item is skipped."));
                }
            }
        }
        return new LogModList(out, resets, ends, partials, loadeds);
    }

    /** The marker prefix of an item, or null for an id item. */
    private static String prefixOf(String item) {
        if (item == null) {
            return null;
        }
        for (String p : new String[] {RESET_PREFIX, END_PREFIX, PARTIAL_PREFIX, LOADED_PREFIX}) {
            if (item.startsWith(p)) {
                return p;
            }
        }
        return null;
    }

    /** What is wrong with the list, one line per bad item. A missing or empty list is a problem too. */
    public static List<String> problems(List<String> items) {
        List<String> out = new ArrayList<>();
        if (items == null || items.isEmpty()) {
            out.add(LIST + " is missing or empty.");
            return out;
        }
        for (String item : items) {
            parse(item, out);
        }
        return out;
    }

    private static Pattern parse(String item, List<String> problems) {
        if (item == null || item.isEmpty()) {
            problems.add(LIST + ": an item is empty.");
            return null;
        }
        String prefix = prefixOf(item);
        boolean needsGroup = prefix == null || prefix.equals(LOADED_PREFIX);
        if (prefix != null) {
            item = item.substring(prefix.length()).strip();
        }
        String shown = item.length() > 60 ? item.substring(0, 60) + "..." : item;
        if (item.length() > MAX_PATTERN) {
            problems.add(LIST + ": '" + shown + "' has a pattern over " + MAX_PATTERN + " characters.");
            return null;
        }
        try {
            Pattern p = Pattern.compile(item, Pattern.CASE_INSENSITIVE);
            if (needsGroup && p.matcher("").groupCount() < 1) {
                problems.add(LIST + ": '" + shown + "' has no group 1 for the mod id.");
                return null;
            }
            return p;
        } catch (PatternSyntaxException ex) {
            problems.add(LIST + ": '" + shown + "' is not a valid pattern: " + ex.getDescription() + ".");
            return null;
        }
    }

    /**
     * The lower-case mod ids of the last list, or an empty set when no line matches or the list is incomplete (a line
     * of it was cut off). An empty set means no list: callers keep the mod the log names.
     */
    public Set<String> installed(List<String> lines) {
        return installed(lines, false);
    }

    /** Same as {@link #installed(List)}; {@code truncated} says the lines are only the head of a longer file. */
    public Set<String> installed(List<String> lines, boolean truncated) {
        Result r = read(lines, truncated);
        return r.complete() ? r.ids() : new LinkedHashSet<>();
    }

    /** The ids of the mods that ran code in a stack frame. They are not table ids and never make a list complete. */
    public Set<String> loaded(List<String> lines) {
        return read(lines).loaded();
    }

    private static boolean any(List<Pattern> list, String s) {
        for (Pattern p : list) {
            if (p.matcher(s).find()) {
                return true;
            }
        }
        return false;
    }

    private static String firstGroup(List<Pattern> list, String s) {
        for (Pattern p : list) {
            Matcher m = p.matcher(s);
            if (m.find() && m.group(1) != null && !m.group(1).isEmpty()) {
                return m.group(1).toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    /** One pass over the lines of a whole file. Same as {@link #read(List, boolean)} with a file that is not cut. */
    public Result read(List<String> lines) {
        return read(lines, false);
    }

    /** Width of the leading white space of a line. A tab counts as four. */
    private static int indent(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '	') {
                n += 4;
            } else if (c == ' ') {
                n++;
            } else {
                break;
            }
        }
        return n;
    }

    /**
     * One pass over the lines: the table ids of the last list, the loaded ids, and whether the list is whole.
     * A list ends on an {@code end:} line or on the first non-blank line that sits less deep than its rows, so a
     * report printed after the table cannot spoil it. {@code truncated} says the lines are only the head of a longer
     * file: a list still open at the last line is then incomplete.
     */
    public Result read(List<String> lines, boolean truncated) {
        Set<String> ids = new LinkedHashSet<>();
        Set<String> loaded = new LinkedHashSet<>();
        if (lines == null || patterns.isEmpty()) {
            return new Result(ids, loaded, true);
        }
        boolean inList = false;
        boolean cut = false;
        int base = 0;
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            String s = line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line;
            if (any(resets, s)) {
                ids.clear();
                inList = true;
                cut = false;
                base = indent(s);
                continue;
            }
            if (inList && !s.isBlank()) {
                if (any(ends, s)) {
                    inList = false;
                    continue;
                }
                if (indent(s) < base) {
                    inList = false;
                }
            }
            String frame = firstGroup(loadeds, s);
            if (frame != null) {
                loaded.add(frame);
            }
            String id = firstGroup(patterns, s);
            if (id != null) {
                ids.add(id);
                if (inList && indent(s) > base && ids.size() == 1) {
                    base = indent(s);
                }
            } else if (inList && any(partials, s)) {
                cut = true;
            }
        }
        if (truncated && inList) {
            cut = true;
        }
        return new Result(ids, loaded, !cut);
    }
}
