package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The one list of log lines that count as server lag, {@code list.log.lag_lines} in the rulebook.
 *
 * <p>Each item is {@code <who> <how> <text>}:
 * <ul>
 *   <li>{@code who} is {@code both} (the full log scan and the live tail count it) or {@code scan} (only the
 *       full log scan counts it);</li>
 *   <li>{@code how} is {@code contains} (exact, case-sensitive text) or {@code regex} (case-insensitive,
 *       found anywhere in the line);</li>
 *   <li>{@code text} is the rest of the item, spaces and all.</li>
 * </ul>
 * {@link dev.mcstatus.watchtower.core.collect.log.LogScanner} and
 * {@link dev.mcstatus.watchtower.core.ops.OpsLogTailScanner} both read this one list and each keeps its own
 * {@code who}.
 */
public final class LogLagLines {

    public static final String LIST = "list.log.lag_lines";

    /** A regex longer than this is a problem and is skipped. The disaster-recovery viewer uses the same limit. */
    public static final int MAX_PATTERN = 200;

    /**
     * A regex reads at most this many characters from the start of a line, so a pack pattern cannot stall a scan
     * on one very long line. The disaster-recovery viewer uses the same limit.
     */
    public static final int MAX_LINE = 2000;

    /**
     * The lines the scanners counted before the list moved into the rulebook. Used only when the book has no
     * usable list, so a broken or missing bundle does not turn lag counting off.
     */
    private static final List<String> FALLBACK = List.of(
            "both contains Can't keep up",
            "scan regex shtreimel\\.lag",
            "scan regex TabTPS.*MSPT|\\bMSPT\\b.*TabTPS",
            "scan regex ServerHangWatchdog|\\bwatchdog\\b.*\\bFATAL\\b|\\bFATAL\\b.*\\bwatchdog\\b");

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(LogLagLines.class.getName());

    /** The built-in fallback list. */
    public static List<String> fallbackItems() {
        return FALLBACK;
    }

    private record Entry(boolean tail, String contains, Pattern regex) {
        boolean matchesAtStart(String message) {
            if (contains != null) {
                return message.startsWith(contains);
            }
            return regex.matcher(message).lookingAt();
        }

        boolean matches(String line) {
            if (contains != null) {
                return line.contains(contains);
            }
            return regex.matcher(line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line).find();
        }
    }

    private final List<String> items;
    private final List<Entry> entries;

    private LogLagLines(List<String> items, List<Entry> entries) {
        this.items = List.copyOf(items);
        this.entries = List.copyOf(entries);
    }

    /** The built-in book's list, parsed once. */
    private static final class Holder {
        static final LogLagLines BUILTIN = of(RulebookService.builtinBook().lists().get(LIST));
    }

    public static LogLagLines builtin() {
        return Holder.BUILTIN;
    }

    private record Cached(dev.mcstatus.watchtower.core.rulebook.Rulebook book, LogLagLines lists) {}

    private static final java.util.concurrent.atomic.AtomicReference<Cached> ACTIVE =
            new java.util.concurrent.atomic.AtomicReference<>();

    /**
     * The lag lines of the live rulebook, parsed once per book and rebuilt after a swap. Scanners call this, so an
     * OTA or pack list reaches them. {@link #builtin()} stays the jar's own list for the rulebook check and tests.
     */
    public static LogLagLines active() {
        dev.mcstatus.watchtower.core.rulebook.Rulebook book =
                dev.mcstatus.watchtower.core.rulebook.RulebookHolder.current().current();
        Cached c = ACTIVE.get();
        if (c != null && c.book() == book) {
            return c.lists();
        }
        LogLagLines built = of(book.lists().get(LIST));
        ACTIVE.set(new Cached(book, built));
        return built;
    }

    /**
     * Parses a list. A bad item is skipped with one warning in the log; {@link #problems(List)} names it too.
     * A list that is missing or empty is replaced by the built-in lag lines. A list with no {@code both} item
     * keeps its valid items and gains the built-in lines, so the live tail still counts "Can't keep up".
     */
    public static LogLagLines of(List<String> items) {
        List<String> given = items == null ? List.of() : items;
        LogLagLines parsed = parseAll(given, true);
        if (parsed.entries.stream().anyMatch(Entry::tail)) {
            return parsed;
        }
        LOG.warning("The rulebook has no usable " + LIST + ", so lag counting adds the built-in lag lines.");
        LogLagLines builtIn = parseAll(FALLBACK, false);
        List<String> allItems = new ArrayList<>(given);
        allItems.addAll(FALLBACK);
        List<Entry> allEntries = new ArrayList<>(parsed.entries);
        allEntries.addAll(builtIn.entries);
        return new LogLagLines(allItems, allEntries);
    }

    private static LogLagLines parseAll(List<String> items, boolean warn) {
        List<Entry> out = new ArrayList<>();
        for (String item : items) {
            List<String> problems = new ArrayList<>();
            Entry e = parse(item, problems);
            if (e != null) {
                out.add(e);
            } else if (warn) {
                problems.forEach(p -> LOG.warning(p + " The item is skipped."));
            }
        }
        return new LogLagLines(items, out);
    }

    /** What is wrong with the list, one line per bad item. An empty list is a problem too. */
    public static List<String> problems(List<String> items) {
        List<String> out = new ArrayList<>();
        if (items == null || items.isEmpty()) {
            out.add(LIST + " is missing or empty.");
            return out;
        }
        boolean anyTail = false;
        for (String item : items) {
            Entry e = parse(item, out);
            anyTail |= e != null && e.tail();
        }
        if (!anyTail) {
            out.add(LIST + " has no 'both' item, so the live tail would count nothing.");
        }
        return out;
    }

    private static Entry parse(String item, List<String> problems) {
        String[] p = item == null ? new String[0] : item.split(" ", 3);
        if (p.length < 3 || p[2].isEmpty()) {
            problems.add(LIST + ": '" + item + "' needs '<both|scan> <contains|regex> <text>'.");
            return null;
        }
        boolean tail;
        switch (p[0]) {
            case "both" -> tail = true;
            case "scan" -> tail = false;
            default -> {
                problems.add(LIST + ": '" + item + "' starts with '" + p[0] + "', not 'both' or 'scan'.");
                return null;
            }
        }
        switch (p[1]) {
            case "contains" -> {
                return new Entry(tail, p[2], null);
            }
            case "regex" -> {
                if (p[2].length() > MAX_PATTERN) {
                    problems.add(LIST + ": '" + shorten(item) + "' has a pattern over " + MAX_PATTERN + " characters.");
                    return null;
                }
                try {
                    return new Entry(tail, null, Pattern.compile(p[2], Pattern.CASE_INSENSITIVE));
                } catch (PatternSyntaxException ex) {
                    problems.add(LIST + ": '" + item + "' is not a valid pattern: " + ex.getDescription() + ".");
                    return null;
                }
            }
            default -> {
                problems.add(LIST + ": '" + item + "' says '" + p[1] + "', not 'contains' or 'regex'.");
                return null;
            }
        }
    }

    private static String shorten(String item) {
        return item.length() > 60 ? item.substring(0, 60) + "..." : item;
    }

    /** The list as written in the book. */
    public List<String> items() {
        return items;
    }

    /** True when the full log scan counts this line as lag. */
    public boolean countedByScan(String line) {
        for (Entry e : entries) {
            if (e.matches(line)) {
                return true;
            }
        }
        return false;
    }

    /** True when the live tail counts this line as lag. */
    public boolean countedByTail(String line) {
        for (Entry e : entries) {
            if (e.tail() && e.matches(line)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The header of a server log line, up to the colon before the message: "[time] [thread/LEVEL] [logger]: ",
     * "[time] [thread/LEVEL]: " or Paper's "[HH:mm:ss LEVEL]: ".
     */
    private static final Pattern LOG_HEAD = Pattern.compile("^(?:\\[[^\\]]{1,80}\\]\\s*){1,3}:\\s*");
    private static final Pattern CLIENT_HEAD = Pattern.compile(
            "^(?:\\[[^\\]]{1,80}\\]\\s*)?\\[(?:Render thread|Client thread)/");

    /**
     * True for a "Can't keep up" line: a {@code both} item matches the start of the message, right after the log
     * header, on a line that is not a client thread's. Only these lines count toward {@code cant_keep_up_*} and the
     * live tail's tick-lag events. A chat line that quotes the words ("&lt;Bob&gt; Can't keep up!"), and the watchdog or
     * TabTPS lines the full scan keeps as lag evidence, do not (LL5 Seam 4). The level is not checked: the server
     * writes the line at WARN, but older tools and tests write it at INFO.
     */
    public boolean matchesCantKeepUp(String line) {
        if (line == null) {
            return false;
        }
        String s = line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line;
        if (CLIENT_HEAD.matcher(s).find()) {
            return false;
        }
        // A line with no log header (a console or panel line) is all message.
        java.util.regex.Matcher head = LOG_HEAD.matcher(s);
        String message = head.lookingAt() ? s.substring(head.end()) : s;
        for (Entry e : entries) {
            if (e.tail() && e.matchesAtStart(message)) {
                return true;
            }
        }
        return false;
    }
}
