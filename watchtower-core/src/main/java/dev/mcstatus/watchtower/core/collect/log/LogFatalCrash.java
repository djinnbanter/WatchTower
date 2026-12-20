package dev.mcstatus.watchtower.core.collect.log;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.FramePackages;
import dev.mcstatus.watchtower.core.collect.CrashReportParser;
import dev.mcstatus.watchtower.core.collect.CrashStack;
import dev.mcstatus.watchtower.core.collect.LogKnownIssues;
import dev.mcstatus.watchtower.core.collect.mods.ModResolver;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectSupport;
import dev.mcstatus.watchtower.core.report.SupportRedactor;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Builds a crash record from {@code latest.log} when the server stopped during boot and wrote no crash report.
 * The fatal lines are the rulebook list {@code list.log.fatal_lines}; this class holds no pattern. Each item is
 * {@code regex <pattern>}: case-insensitive, found anywhere in the line, 200 characters at most. An item
 * {@code mod=<pattern>} is not a fatal line: it finds the mod a fatal line names (case-insensitive, the mod id in
 * the first group that matched). An item may start with {@code announce}: it marks the crash-report announcement
 * line, whose exception text comes from the nearest exception class line above it. {@code announce needs-exception}
 * makes the line fatal only when such a line exists. An item that starts with {@code stopped} is the line of a server
 * that stops on an exception after it was running. {@code unowned} marks a line that stops the boot and proves no mod: it
 * starts a record only when no other line does. {@code announced} makes a line fatal only when a crash-report announcement
 * is below it. A bad item is reported by {@link #problems()} and skipped.
 *
 * <p>A record is made when the boot never reached {@code Done} and a fatal line is in the boot window, or when the boot
 * reached {@code Done} and the server then stopped on an exception. With a crash report there is no record. The record
 * goes through {@code CrashClassifier.sense} like a parsed crash report.
 */
public final class LogFatalCrash {

    public static final String LIST = "list.log.fatal_lines";

    /** A pattern longer than this is a problem and is skipped. Same limit as the lag-line list. */
    public static final int MAX_PATTERN = 200;

    /** The excerpt keeps at most this many lines of the fatal block. */
    public static final int MAX_EXCERPT_LINES = 200;

    private static final int MAX_LINE = 2000;
    private static final int MAX_FIELD = 200;
    private static final Pattern LOG_PREFIX = Pattern.compile(
            "^\\[[^\\]]*\\]\\s*\\[[^\\]]*\\]\\s*(?:\\[[^\\]]*\\]\\s*)?:\\s*");

    /** The library ids, lower-cased like the frame lookup, so an upper-case entry still matches. */
    static Set<String> libraryOf(List<String> items) {
        Set<String> out = new java.util.HashSet<>();
        if (items != null) {
            for (String item : items) {
                if (item != null) {
                    out.add(item.toLowerCase(Locale.ROOT));
                }
            }
        }
        return Set.copyOf(out);
    }

    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(LogFatalCrash.class.getName());

    private static final Pattern THROWN_CLASS = Pattern.compile(
            "^(?:[A-Za-z_$][\\w$]{0,99}\\.){1,20}[A-Za-z_$][\\w$]{0,99}(?=:|\\s*$)");
    private static final Pattern STACK_LINE = Pattern.compile("^\\s+at \\S");
    /** An exception class name: a dotted token ending in Exception or Error, then a colon or the end of the line. */
    private static final Pattern EXCEPTION_LINE = Pattern.compile(
            "(?:^|[\\s(])(?:[A-Za-z_$][\\w$]*\\.)+[A-Za-z_$][\\w$]*(?:Exception|Error)(?=:|\\s*$)");

    private record Item(Pattern pattern, boolean announce, boolean needsException, boolean stopped, boolean unowned,
            boolean announced, boolean saved, boolean alive) {
    }

    /** The level word of a log line: the text after the slash in the thread bracket, as in [main/ERROR]. */
    private static final Pattern LEVEL = Pattern.compile(
            "^\\[[^\\]]*\\]\\s*\\[[^\\]/]*/([A-Za-z]+)\\]");

    /** Same, and a level bracket that opens the line, as in [mixin/WARN]. */
    private static final Pattern LINE_LEVEL = Pattern.compile(
            "^(?:\\[[^\\]]*\\]\\s*)??\\[[^\\]/]*/(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL)\\]", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLIENT_THREAD = Pattern.compile("\\[(?:Render thread|Client thread)/");
    private static final Pattern WATCHDOG_TICK_LOG = Pattern.compile(
            "\\[(?:[^\\]]*/)?ServerWatchdog(?:/[^\\]]*)?\\]:[^\\n]*\\bA single server tick took \\d+(?:\\.\\d+)? seconds",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern STOPPING_SERVER = Pattern.compile("Stopping server", Pattern.CASE_INSENSITIVE);
    private static final String PREPARE_CRASH_UUID = "Preparing crash report with UUID";
    private static final String SAVED_CRASH_REPORT = "This crash report has been saved to:";
    private static final Item SYNTHETIC_ANNOUNCE = new Item(
            Pattern.compile("Preparing crash report with UUID"), true, true, false, false, false, false, false);

    private static final String LEVEL_KEY = "exception-level=";
    private static final String SCAN_KEY = "exception-scan=";

    private final List<Item> patterns;
    private final List<Item> stops;
    private final List<Item> saves;
    private final List<Item> alives;
    private final List<Pattern> modNames;
    private final List<Pattern> bullets;
    private final List<Pattern> weakMarks;
    private final List<String> problems;
    private final Set<String> levels;
    private final int scanLines;

    private LogFatalCrash(List<Item> patterns, List<Pattern> modNames, List<Pattern> bullets, List<Pattern> weakMarks,
                          List<String> problems, Set<String> levels, int scanLines) {
        this.patterns = patterns.stream().filter(p -> !p.stopped() && !p.saved() && !p.alive()).toList();
        this.saves = patterns.stream().filter(Item::saved).toList();
        this.alives = patterns.stream().filter(Item::alive).toList();
        this.stops = patterns.stream().filter(Item::stopped).toList();
        this.modNames = List.copyOf(modNames);
        this.bullets = List.copyOf(bullets);
        this.weakMarks = List.copyOf(weakMarks);
        this.problems = List.copyOf(problems);
        this.levels = Set.copyOf(levels);
        this.scanLines = scanLines;
    }

    private static boolean isSettingItem(String item) {
        return item != null && (item.startsWith(LEVEL_KEY) || item.startsWith(SCAN_KEY));
    }

    /** A setting item's problem, or null when it is fine. */
    private static String settingProblem(String item) {
        if (item.startsWith(LEVEL_KEY)) {
            return item.substring(LEVEL_KEY.length()).matches("[A-Za-z]+") ? null
                    : LIST + ": '" + item + "' needs one level word, such as exception-level=ERROR.";
        }
        String n = item.substring(SCAN_KEY.length());
        return n.matches("[0-9]{1,6}") && Integer.parseInt(n) > 0 ? null
                : LIST + ": '" + item + "' needs a whole number above 0, such as exception-scan=200.";
    }

    private static final class Holder {
        static final LogFatalCrash BUILTIN = of(RulebookService.builtinBook().lists().get(LIST));
    }

    /** The built-in book's list, parsed once. */
    public static LogFatalCrash builtin() {
        return Holder.BUILTIN;
    }

    private record Cached(Rulebook book, LogFatalCrash lists) {}

    private static final AtomicReference<Cached> ACTIVE = new AtomicReference<>();

    /**
     * The list of the live rulebook, parsed once per book and rebuilt after a swap. A pack or OTA book that leaves the
     * list out falls back to the built-in list, so a partial book never turns the check off. A book that has the
     * list but empty is honoured and turns the check off, as in LogKnownIssues.active().
     * {@link #builtin()} stays the jar's own list for the rulebook check and tests.
     */
    public static LogFatalCrash active() {
        Rulebook book = RulebookHolder.current().current();
        Cached c = ACTIVE.get();
        if (c != null && c.book() == book) {
            return c.lists();
        }
        List<String> items = book.lists().get(LIST);
        LogFatalCrash built = items == null ? builtin() : of(items);
        ACTIVE.set(new Cached(book, built));
        return built;
    }

    /** Parses a list. A bad item is skipped with one warning in the log. A missing list turns the check off. */
    public static LogFatalCrash of(List<String> items) {
        List<Item> out = new ArrayList<>();
        List<Pattern> mods = new ArrayList<>();
        List<Pattern> bullets = new ArrayList<>();
        List<Pattern> weak = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Set<String> levels = new java.util.HashSet<>();
        int scan = 0;
        if (items != null) {
            for (String item : items) {
                if (isSettingItem(item)) {
                    String bad = settingProblem(item);
                    if (bad != null) {
                        problems.add(bad);
                    } else if (item.startsWith(LEVEL_KEY)) {
                        levels.add(item.substring(LEVEL_KEY.length()).toUpperCase(Locale.ROOT));
                    } else {
                        scan = Integer.parseInt(item.substring(SCAN_KEY.length()));
                    }
                    continue;
                }
                if (isModItem(item)) {
                    Pattern m = parseMod(item, problems);
                    if (m != null) {
                        mods.add(m);
                    }
                    continue;
                }
                if (item != null && item.startsWith(BULLET_KEY)) {
                    Pattern b = parseKeyed(item, BULLET_KEY, true, problems);
                    if (b != null) {
                        bullets.add(b);
                    }
                    continue;
                }
                if (item != null && item.startsWith(WEAK_KEY)) {
                    Pattern w = parseKeyed(item, WEAK_KEY, false, problems);
                    if (w != null) {
                        weak.add(w);
                    }
                    continue;
                }
                Item p = parse(item, problems);
                if (p != null) {
                    out.add(p);
                }
            }
        }
        if (bullets.isEmpty() && weak.isEmpty() && items != null) {
            // A custom list with no block items keeps the built-in ones, so a bullet mod is still read.
            List<String> builtinItems = RulebookService.builtinBook().lists().get(LIST);
            if (builtinItems != null) {
                for (String item : builtinItems) {
                    if (item != null && item.startsWith(BULLET_KEY)) {
                        Pattern b = parseKeyed(item, BULLET_KEY, true, new ArrayList<>());
                        if (b != null) {
                            bullets.add(b);
                        }
                    } else if (item != null && item.startsWith(WEAK_KEY)) {
                        Pattern w = parseKeyed(item, WEAK_KEY, false, new ArrayList<>());
                        if (w != null) {
                            weak.add(w);
                        }
                    }
                }
            }
        }
        if (mods.isEmpty() || levels.isEmpty() || scan == 0) {
            // A custom list that names no mod pattern, level or scan size keeps the built-in ones.
            List<String> builtin = RulebookService.builtinBook().lists().get(LIST);
            if (builtin != null) {
                if (levels.isEmpty() || scan == 0) {
                    for (String item : builtin) {
                        if (isSettingItem(item) && settingProblem(item) == null) {
                            if (item.startsWith(LEVEL_KEY)) {
                                if (levels.isEmpty()) {
                                    levels.add(item.substring(LEVEL_KEY.length()).toUpperCase(Locale.ROOT));
                                }
                            } else if (scan == 0) {
                                scan = Integer.parseInt(item.substring(SCAN_KEY.length()));
                            }
                        }
                    }
                    if (levels.isEmpty()) {
                        levels.addAll(Set.of("ERROR", "FATAL"));
                    }
                }
                if (mods.isEmpty()) {
                    for (String item : builtin) {
                        if (isModItem(item)) {
                            Pattern m = parseMod(item, new ArrayList<>());
                            if (m != null) {
                                mods.add(m);
                            }
                        }
                    }
                }
            }
        }
        problems.forEach(p -> LOG.warning(p + " The item is skipped."));
        if (scan == 0) {
            scan = Integer.MAX_VALUE;
        }
        return new LogFatalCrash(out, mods, bullets, weak, problems, levels, scan);
    }

    private static final String BULLET_KEY = "bullet=";
    private static final String WEAK_KEY = "weak=";

    /**
     * A {@code bullet=<pattern>} or {@code weak=<pattern>} item: case-insensitive, 200 characters at most. A bullet
     * pattern has a group for the mod id and is read on every line of the fatal block. A weak pattern has no group:
     * it marks a bullet as a likely follow-on of an earlier failure when it is found on the bullet or the lines under it.
     */
    private static Pattern parseKeyed(String item, String key, boolean needsGroup, List<String> problems) {
        String pattern = item.substring(key.length());
        String shown = item.length() > 60 ? item.substring(0, 60) + "..." : item;
        if (pattern.isEmpty() || pattern.length() > MAX_PATTERN) {
            problems.add(LIST + ": '" + shown + "' needs '" + key + "<pattern>' of 1 to " + MAX_PATTERN + " characters.");
            return null;
        }
        Pattern re;
        try {
            re = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException ex) {
            problems.add(LIST + ": '" + shown + "' is not a valid pattern: " + ex.getDescription() + ".");
            return null;
        }
        if (needsGroup && re.matcher("").groupCount() < 1) {
            problems.add(LIST + ": '" + shown + "' has no group for the mod id.");
            return null;
        }
        return re;
    }

    private static boolean isModItem(String item) {
        return item != null && item.startsWith("mod=");
    }

    /** A {@code mod=<pattern>} item: case-insensitive, 200 characters at most, with a group for the mod id. */
    private static Pattern parseMod(String item, List<String> problems) {
        String pattern = item.substring("mod=".length());
        String shown = item.length() > 60 ? item.substring(0, 60) + "..." : item;
        if (pattern.isEmpty()) {
            problems.add(LIST + ": '" + item + "' needs 'mod=<pattern>'.");
            return null;
        }
        if (pattern.length() > MAX_PATTERN) {
            problems.add(LIST + ": '" + shown + "' has a pattern over " + MAX_PATTERN + " characters.");
            return null;
        }
        Pattern re;
        try {
            re = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException ex) {
            problems.add(LIST + ": '" + shown + "' is not a valid pattern: " + ex.getDescription() + ".");
            return null;
        }
        if (re.matcher("").groupCount() < 1) {
            problems.add(LIST + ": '" + shown + "' has no group for the mod id.");
            return null;
        }
        return re;
    }

    /** What is wrong with the list, one line per bad item. A missing or empty list is a problem too. */
    public static List<String> problems(List<String> items) {
        List<String> out = new ArrayList<>();
        if (items == null || items.isEmpty()) {
            out.add(LIST + " is missing or empty.");
            return out;
        }
        for (String item : items) {
            if (isSettingItem(item)) {
                String bad = settingProblem(item);
                if (bad != null) {
                    out.add(bad);
                }
            } else if (isModItem(item)) {
                parseMod(item, out);
            } else if (item != null && item.startsWith(BULLET_KEY)) {
                parseKeyed(item, BULLET_KEY, true, out);
            } else if (item != null && item.startsWith(WEAK_KEY)) {
                parseKeyed(item, WEAK_KEY, false, out);
            } else {
                parse(item, out);
            }
        }
        return out;
    }

    /** The problems found when this list was parsed. */
    public List<String> problems() {
        return problems;
    }

    /** An item may start with the id {@code announce}: it marks the crash-report announcement line. */
    private static Item parse(String item, List<String> problems) {
        boolean announce = false;
        boolean needsException = false;
        boolean stopped = item != null && item.startsWith("stopped ");
        if (stopped) {
            item = item.substring("stopped ".length());
        }
        boolean saved = item != null && item.startsWith("saved ");
        if (saved) {
            item = item.substring("saved ".length());
        }
        boolean alive = item != null && item.startsWith("alive ");
        if (alive) {
            item = item.substring("alive ".length());
        }
        boolean unowned = item != null && item.startsWith("unowned ");
        if (unowned) {
            item = item.substring("unowned ".length());
        }
        boolean announced = item != null && item.startsWith("announced ");
        if (announced) {
            item = item.substring("announced ".length());
        }
        if (item != null && item.startsWith("announce ")) {
            announce = true;
            item = item.substring("announce ".length());
            if (item.startsWith("needs-exception ")) {
                needsException = true;
                item = item.substring("needs-exception ".length());
            }
        }
        String[] p = item == null ? new String[0] : item.split(" ", 2);
        if (p.length < 2 || p[1].isEmpty()) {
            problems.add(LIST + ": '" + item + "' needs 'regex <pattern>'.");
            return null;
        }
        if (!"regex".equals(p[0])) {
            problems.add(LIST + ": '" + item + "' starts with '" + p[0] + "', not 'regex'.");
            return null;
        }
        if (p[1].length() > MAX_PATTERN) {
            problems.add(LIST + ": '" + (item.length() > 60 ? item.substring(0, 60) + "..." : item)
                    + "' has a pattern over " + MAX_PATTERN + " characters.");
            return null;
        }
        try {
            return new Item(Pattern.compile(p[1], Pattern.CASE_INSENSITIVE), announce, needsException, stopped, unowned, announced,
                    saved, alive);
        } catch (PatternSyntaxException ex) {
            problems.add(LIST + ": '" + item + "' is not a valid pattern: " + ex.getDescription() + ".");
            return null;
        }
    }

    /**
     * The first item that matches the line at {@code index}. An item marked {@code needs-exception} matches only
     * when an exception class line is above it in this boot; with none above, the line is not fatal.
     */
    private Item fatalItem(List<String> lines, int index) {
        String line = lines.get(index);
        if (line == null) {
            return null;
        }
        String s = line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line;
        if (CLIENT_THREAD.matcher(s).find()) {
            return null;
        }
        for (Item p : patterns) {
            if (p.pattern().matcher(s).find()) {
                if (p.needsException() && exceptionAbove(lines, index) == null) {
                    continue;
                }
                if (p.announced() && !(lastLines(lines).announced() > index) || p.unowned() && lastLines(lines).alive() > index) {
                    continue;
                }
                return p;
            }
        }
        if (patterns.stream().anyMatch(Item::announce)
                && LogLineNormalizer.isServerFatalThread(s)
                && isErrorOrFatal(s)
                && s.contains(PREPARE_CRASH_UUID)
                && exceptionAbove(lines, index) != null) {
            return SYNTHETIC_ANNOUNCE;
        }
        return null;
    }

    private static boolean isErrorOrFatal(String s) {
        Matcher m = LINE_LEVEL.matcher(s);
        if (!m.find()) {
            return false;
        }
        String lvl = m.group(1);
        return "ERROR".equalsIgnoreCase(lvl) || "FATAL".equalsIgnoreCase(lvl);
    }

    private boolean isCrashReportAnnouncement(String s) {
        return s.contains(PREPARE_CRASH_UUID)
                || patterns.stream().anyMatch(p -> p.announce() && p.pattern().matcher(s).find());
    }

    private boolean isSavedCrashLine(String s) {
        return s.contains(SAVED_CRASH_REPORT)
                || saves.stream().anyMatch(p -> p.pattern().matcher(s).find());
    }

    /** Where the last announcement and the last line of a living server are, or -1. */
    private record LastLines(int announced, int alive) {
    }

    /** A list of lines that works its {@link LastLines} out once. */
    private static final class Window extends java.util.AbstractList<String> {
        private final List<String> lines;
        private LastLines last;

        Window(List<String> lines) {
            this.lines = lines;
        }

        @Override
        public String get(int index) {
            return lines.get(index);
        }

        @Override
        public int size() {
            return lines.size();
        }
    }

    private LastLines lastLines(List<String> lines) {
        Window w = lines instanceof Window known ? known : new Window(lines);
        if (w.last == null) {
            int announced = -1;
            int alive = -1;
            for (int i = lines.size() - 1; i >= 0 && (announced < 0 || alive < 0); i--) {
                String s = cutLine(lines.get(i));
                if (announced < 0 && !CLIENT_THREAD.matcher(s).find()
                        && ((s.contains("FATAL]") && patterns.stream().anyMatch(p -> p.announce() && p.pattern().matcher(s).find()))
                        || (LogLineNormalizer.isServerFatalThread(s) && isErrorOrFatal(s) && s.contains(PREPARE_CRASH_UUID)))) {
                    announced = i;
                }
                if (alive < 0 && alives.stream().anyMatch(p -> p.pattern().matcher(s).find())) {
                    alive = i;
                }
            }
            w.last = new LastLines(announced, alive);
        }
        return w.last;
    }

    /** True when the line is fatal by its text alone. */
    public boolean fatalByText(String line) {
        String s = cutLine(line);
        return patterns.stream().anyMatch(p -> !p.announce() && !p.unowned() && !p.announced() && p.pattern().matcher(s).find());
    }

    /** The mods a line of the loader says have failed. */
    public List<String> failedMods(String line) {
        return bulletMods(java.util.Collections.singletonList(line), 0, 1, id -> true, i -> false);
    }

    private static final Pattern JAVA_VERSION = Pattern.compile("^(?:Caused by: )?(java\\.lang\\.UnsupportedClassVersionError: .*)$");

    /** The class version error in a record above that names the failed mod, or null. The row of that error is gone, so the crash row says it. */
    private String javaVersionAbove(List<String> lines, int first, String mod) {
        boolean own = false;
        for (int i = 0; i < first; i++) {
            String s = cutLine(lines.get(i));
            own = own && !LINE_LEVEL.matcher(s).find() || failedMods(s).contains(mod);
            Matcher m = JAVA_VERSION.matcher(s);
            if (own && m.find()) {
                return m.group(1);
            }
        }
        return null;
    }

    /** True when the line is fatal only with an announcement below it. */
    public boolean firstTaskLine(String line) {
        String s = cutLine(line);
        return patterns.stream().anyMatch(p -> p.announced() && p.pattern().matcher(s).find());
    }

    private static final Pattern MAIN_THREAD = Pattern.compile("^Exception in thread \"[^\"]*\" ");

    /**
     * The mod a caught error above proved, when the crash row shows the same error and names none. The entry is the one at
     * {@code from}: its own line may hold the exception too.
     */
    private static String provenAbove(List<String> lines, int first, int from, Set<String> installed) {
        List<String> entry = new ArrayList<>();
        String head = lines.get(from) == null ? "" : lines.get(from);
        entry.add(MAIN_THREAD.matcher(LOG_PREFIX.matcher(head).replaceFirst("")).replaceFirst(""));
        for (int i = from + 1; i < lines.size() && entry.size() < CrashStack.MAX_LINES
                && !LINE_LEVEL.matcher(cutLine(lines.get(i))).find(); i++) {
            entry.add(cutLine(lines.get(i)));
        }
        CrashStack.Stack stack = CrashStack.read(entry);
        if (stack.blocks().isEmpty()) {
            return null;
        }
        LogKnownIssues.Scan scan = LogKnownIssues.active().newScan(installed);
        for (int i = 0; i < first; i++) {
            scan.line(lines.get(i));
        }
        scan.finish();
        Set<String> mods = scan.caught(CrashStack.errorKey(stack));
        return mods.size() == 1 ? mods.iterator().next() : null;
    }

    /** The first line of the entry whose exception an announcement at {@code first} shows. */
    private int entryAbove(List<String> lines, int first) {
        int from = first;
        while (from > 0) {
            Matcher m = LINE_LEVEL.matcher(cutLine(lines.get(from - 1)));
            if (m.find() && levels.contains(m.group(1).toUpperCase(Locale.ROOT))) {
                break;
            }
            from--;
        }
        return Math.max(0, from - 1);
    }

    /** The same, when its line may prove a mod. */
    private Item ownedItem(List<String> lines, int index) {
        Item item = fatalItem(lines, index);
        return item != null && !item.unowned() ? item : null;
    }

    /** The level word of the nearest line at or above {@code from} that has one, in this boot, or null. */
    private static String levelOf(List<String> lines, int from) {
        for (int i = from; i >= 0; i--) {
            String line = lines.get(i);
            if (line == null) {
                continue;
            }
            if (line.contains("ModLauncher starting")) {
                return null;
            }
            Matcher m = LEVEL.matcher(line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line);
            if (m.find()) {
                return m.group(1).toUpperCase(Locale.ROOT);
            }
        }
        return null;
    }

    /**
     * True when the line at {@code index} is below a failure: its own level is TRACE, DEBUG, INFO or WARN, or it has no
     * level and stands under a TRACE, DEBUG or WARN entry. A bare line under an INFO entry may be a program's own error
     * output, so it still counts. A level the list names (exception-level=) is never below a failure.
     */
    private boolean belowFatal(List<String> lines, int index) {
        return belowFatal(lines, index, false);
    }

    private static final Set<String> QUIET = Set.of("TRACE", "DEBUG", "WARN", "WARNING");

    /**
     * The lines of a log row's excerpt without its TRACE, DEBUG and WARN entries: what a later warning says is not why the
     * boot failed. An excerpt that opens with such an entry is kept whole.
     */
    public static String loudText(String excerpt) {
        if (excerpt == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        boolean quiet = false;
        boolean firstLine = true;
        for (String line : excerpt.split("\n", -1)) {
            Matcher m = LINE_LEVEL.matcher(line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line);
            if (m.find()) {
                quiet = QUIET.contains(m.group(1).toUpperCase(Locale.ROOT));
                if (firstLine && quiet) {
                    return excerpt;
                }
            }
            if (!quiet) {
                out.append(firstLine ? "" : "\n").append(line);
            }
            firstLine = false;
        }
        return out.toString();
    }

    /** {@code bareInfo}: a line with no level under an INFO entry is below fatal too. */
    private boolean belowFatal(List<String> lines, int index, boolean bareInfo) {
        for (int i = index; i >= 0; i--) {
            String line = lines.get(i);
            if (line == null) {
                continue;
            }
            Matcher m = LINE_LEVEL.matcher(line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line);
            if (m.find()) {
                String level = m.group(1).toUpperCase(Locale.ROOT);
                return !levels.contains(level) && switch (level) {
                    case "TRACE", "DEBUG", "WARN", "WARNING" -> true;
                    case "INFO" -> bareInfo || i == index;
                    default -> false;
                };
            }
            if (line.contains("ModLauncher starting")) {
                return false;
            }
        }
        return false;
    }

    /**
     * The nearest line above {@code first}, in this boot and within the scan size, that names an exception class
     * and belongs to an entry of a listed level (exception-level=). A line with no level prefix, such as a stack
     * line, belongs to the nearest leveled line above it. Null when there is none.
     */
    private String exceptionAbove(List<String> lines, int first) {
        int stop = (int) Math.max(0L, (long) first - scanLines);
        for (int i = first - 1; i >= stop; i--) {
            String line = lines.get(i);
            if (line == null) {
                continue;
            }
            if (line.contains("ModLauncher starting")) {
                return null;
            }
            String text = LOG_PREFIX.matcher(line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line)
                    .replaceFirst("").strip();
            if (EXCEPTION_LINE.matcher(text).find()) {
                // An exception line with no leveled line above it has no level, so it never counts.
                String level = levelOf(lines, i);
                if (level != null && levels.contains(level)) {
                    return text;
                }
            }
        }
        return null;
    }

    /**
     * The crash record for a boot that stopped, or empty. Empty when the boot reached {@code Done}, when a crash
     * report exists, or when no line of the window is fatal (an owner stop is not a crash).
     */
    /**
     * One review key per boot: the time of the first fatal line (or the first timed line of the window), so a
     * rescan of the same boot keeps the key and a later boot gets a new one.
     */
    static String bootKey(List<String> bootLines, int first, ZonedDateTime fatalWhen) {
        ZonedDateTime at = fatalWhen;
        for (int i = 0; at == null && i < bootLines.size(); i++) {
            at = CollectSupport.parseLogTs(bootLines.get(i));
        }
        if (at != null) {
            return "latest-" + at.format(dev.mcstatus.watchtower.core.util.Times.pattern("yyyyMMdd-HHmmss")) + ".log";
        }
        String basis = bootLines.get(first) == null ? "" : bootLines.get(first);
        return "latest-" + Integer.toHexString(basis.hashCode()) + ".log";
    }

    public Optional<JsonObject> fromBootWindow(List<String> bootLines, boolean reachedDone, boolean crashReportPresent) {
        return fromBootWindow(bootLines, reachedDone, crashReportPresent, Set.of());
    }

    /**
     * Same, with the installed mod ids. A mod the first fatal line names must be installed; with no installed ids
     * (no list in the log) the named mod is kept, since nothing can be checked. With no named mod, the first stack
     * frame that maps to exactly one installed mod names it. A frame that maps to two or more installed mods stops
     * the walk with no name.
     */
    public Optional<JsonObject> fromBootWindow(List<String> bootLines, boolean reachedDone,
                                               boolean crashReportPresent, Set<String> installed) {
        Set<String> have = installed == null ? Set.of() : installed;
        if (crashReportPresent || bootLines == null || bootLines.isEmpty()
                || (patterns.isEmpty() && stops.isEmpty())) {
            return Optional.empty();
        }
        List<String> unwrapped = LogLineNormalizer.unwrapWrapperPrefixes(bootLines);
        List<String> normalized = new ArrayList<>(unwrapped.size());
        for (String line : unwrapped) {
            normalized.add(LogLineNormalizer.normalizeLogLine(line, true));
        }
        bootLines = new Window(normalized);
        // A boot that reached Done gives a record only for the one entry the server stopped on,
        // or a post-Done ServerWatchdog tick hang.
        int[] stop = reachedDone ? stopEntry(bootLines, false) : null;
        int watchdogAt = -1;
        boolean shutdownHang = false;
        if (reachedDone && stop == null) {
            watchdogAt = postDoneWatchdogIndex(bootLines);
            if (watchdogAt < 0) {
                return Optional.empty();
            }
            shutdownHang = hasStoppingServerBefore(bootLines, watchdogAt);
        }
        // The record starts at the first line that is fatal by its text and its level. With none, it starts at the
        // first line whose text matches, and that line never names a mod.
        int first = watchdogAt >= 0 ? watchdogAt : (stop == null ? -1 : stop[0]);
        Item firstItem = null;
        boolean owns = stop != null || watchdogAt >= 0;
        for (int i = 0; i < bootLines.size() && !owns; i++) {
            Item it = fatalItem(bootLines, i);
            if (it == null) {
                continue;
            }
            owns = !it.unowned() && !belowFatal(bootLines, i);
            if (first < 0 || owns) {
                first = i;
                firstItem = it;
            }
        }
        if (watchdogAt < 0 && stop == null) {
            int[] candidateStop = stopEntry(bootLines, true);
            if (!owns || (candidateStop != null && (first < 0 || candidateStop[0] < first))) {
                if (candidateStop != null) {
                    stop = candidateStop;
                    first = stop[0];
                    firstItem = null;
                    owns = true;
                }
            }
        }
        if (first < 0) {
            return Optional.empty();
        }
        if (stop != null) {
            // The excerpt of a stop ends with its entry: what comes later is not the failure.
            bootLines = new Window(bootLines.subList(0, stop[1]));
        }
        int end = Math.min(bootLines.size(), first + MAX_EXCERPT_LINES);
        // The excerpt is cut for the page. Who threw is read to the end of the entry, which may be far longer.
        int ownerEnd = Math.min(bootLines.size(), first + CrashStack.MAX_LINES);
        StringBuilder excerpt = new StringBuilder();
        for (int i = first; i < end; i++) {
            String line = bootLines.get(i) == null ? "" : bootLines.get(i);
            if (line.length() > MAX_LINE) {
                line = line.substring(0, MAX_LINE);
            }
            if (excerpt.length() > 0) {
                excerpt.append('\n');
            }
            excerpt.append(SupportRedactor.redactLine(line.stripTrailing()));
        }
        String firstLine = SupportRedactor.redactLine(bootLines.get(first).strip());
        String text = LOG_PREFIX.matcher(firstLine).replaceFirst("");
        if (text.length() > MAX_FIELD) {
            text = text.substring(0, MAX_FIELD);
        }
        if (stop != null) {
            text = SupportRedactor.redactLine(bootLines.get(first + 1).strip());
            text = text.length() > MAX_FIELD ? text.substring(0, MAX_FIELD) : text;
        } else if (firstItem != null && firstItem.announce()) {
            String above = exceptionAbove(bootLines, first);
            if (above != null) {
                above = SupportRedactor.redactLine(above);
                text = above.length() > MAX_FIELD ? above.substring(0, MAX_FIELD) : above;
            }
        }
        JsonObject rec = new JsonObject();
        rec.addProperty("source", "latest_log");
        ZonedDateTime when = CollectSupport.parseLogTs(bootLines.get(first));
        rec.addProperty("file", bootKey(bootLines, first, when));
        if (when != null) {
            rec.addProperty("time", CollectSupport.iso(when));
        }
        rec.addProperty("quote", firstLine.length() > MAX_FIELD ? firstLine.substring(0, MAX_FIELD) : firstLine);
        rec.addProperty("summary", text);
        rec.addProperty("description", text);
        rec.addProperty("exception", text);
        if (watchdogAt >= 0) {
            Integer wdMs = CrashReportParser.extractWatchdogMs(text);
            if (wdMs != null) {
                rec.addProperty("watchdog_tick_ms", wdMs);
            }
        }
        if (shutdownHang) {
            rec.addProperty("shutdown_hang", true);
        }
        // A mod with a TRANSFORMER/<id>@ frame in this boot is loaded, whatever the mod list says.
        Set<String> loaded = loadedIds(bootLines);
        Set<String> onServer = null;
        if (!have.isEmpty()) {
            onServer = new java.util.HashSet<>(have);
            onServer.addAll(loaded);
        }
        java.util.function.Predicate<String> isMod = id -> have.isEmpty() || have.contains(id) || loaded.contains(id);
        java.util.LinkedHashSet<String> failed = new java.util.LinkedHashSet<>();
        String mod = null;
        for (Pattern namedMod : owns ? modNames : List.<Pattern>of()) {
            java.util.regex.Matcher named = namedMod.matcher(firstLine);
            if (!named.find()) {
                continue;
            }
            String id = null;
            for (int g = 1; g <= named.groupCount() && id == null; g++) {
                id = named.group(g);
            }
            if (id != null) {
                id = id.toLowerCase(Locale.ROOT);
                // A wrapper's mixin is not the owner.
                if (isMod.test(id) && !ModResolver.builtin().isWrapper(id)) {
                    mod = id;
                }
                break;
            }
        }
        // Two fatal lines that name different mods blame neither: the log does not say which one broke the boot.
        boolean severalNamed = false;
        if (mod != null) {
            // A line with no level under an INFO entry clears the owner only when the owner is such a line itself.
            boolean leveledOwner = !belowFatal(bootLines, first, true);
            for (int i = first + 1; i < ownerEnd; i++) {
                String other = bootLines.get(i) == null ? "" : bootLines.get(i);
                // Only another fatal line owns a failure. A line of a lower level (a mixin WARN) never does, whatever it says.
                if (ownedItem(bootLines, i) == null || belowFatal(bootLines, i, leveledOwner)) {
                    continue;
                }
                for (Pattern namedMod : modNames) {
                    java.util.regex.Matcher named = namedMod.matcher(other);
                    if (!named.find()) {
                        continue;
                    }
                    String id = null;
                    for (int g = 1; g <= named.groupCount() && id == null; g++) {
                        id = named.group(g);
                    }
                    id = id == null ? null : id.toLowerCase(Locale.ROOT);
                    if (id != null && !id.equals(mod) && isMod.test(id) && !ModResolver.builtin().isWrapper(id)) {
                        severalNamed = true;
                        failed.add(mod);
                        failed.add(id);
                    }
                    break;
                }
            }
            if (severalNamed) {
                mod = null;
            }
        }
        if (owns && mod == null && !severalNamed) {
            // The loader's own bullet ("X (id) has failed to load correctly") comes first. Two different mods in
            // bullets name none: the row lists them all.
            List<String> window = bootLines;
            List<String> named = bulletMods(window, first, ownerEnd, isMod, i -> belowFatal(window, i));
            if (named.size() > 1) {
                severalNamed = true;
                failed.addAll(named);
            } else if (!named.isEmpty()) {
                mod = named.get(0);
            }
        }
        if ((owns || stop != null) && mod == null && !severalNamed) {
            List<List<String>> entries = fatalEntries(bootLines, first, ownerEnd);
            mod = modFromStacks(entries, onServer);
            CrashStack.Stack stack = firstStack(entries);
            if (stack != null && CrashStack.thrownByMixin(stack)) {
                rec.addProperty("thrown_by_mixin", true);
            }
            // The fatal line may be a message of the game: an error of the machine under it is said by the rules of such errors.
            String host = stack == null ? null : CrashStack.hostHead(stack);
            if (host != null) {
                String cause = SupportRedactor.redactLine(CrashStack.plainHead(host));
                rec.addProperty("root_exception", cause);
            }
            String foreign = mod != null || host != null || calledOnly(entries) ? null : firstClassOf(entries);
            if (foreign != null) {
                rec.addProperty("first_class", foreign);
            }
        }
        if (mod == null && !severalNamed && failed.isEmpty()) {
            String proven = provenAbove(bootLines, first,
                    stop == null && firstItem != null && firstItem.announce() ? entryAbove(bootLines, first) : first,
                    onServer);
            mod = proven != null && isMod.test(proven) ? proven : null;
        }
        if (mod != null && !rec.has("root_exception")) {
            String needs = javaVersionAbove(bootLines, first, mod);
            if (needs != null) {
                rec.addProperty("root_exception", SupportRedactor.redactLine(needs));
            }
        }
        if (!failed.isEmpty()) {
            JsonArray list = new JsonArray();
            failed.forEach(list::add);
            rec.add("failed_mods", list);
        }
        if (bootLines.stream().anyMatch(l -> CLIENT_LOG.matcher(l == null ? "" : l.substring(0, Math.min(l.length(), 2000))).find())) {
            rec.addProperty("client_report", true);
        }
        if (mod != null) {
            rec.addProperty("primary_mod_id", mod);
        }
        rec.addProperty("log_excerpt", excerpt.toString());
        return Optional.of(rec);
    }

    private static final Pattern TRANSFORMER_FRAME = Pattern.compile(
            "TRANSFORMER/([a-z][\\w-]*)@[^/\\s]+/([^\\s(]*)", Pattern.CASE_INSENSITIVE);

    /** The ids that have a TRANSFORMER/id@version frame anywhere in the boot window. */
    private static Set<String> loadedIds(List<String> lines) {
        java.util.HashSet<String> out = new java.util.HashSet<>();
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            Matcher m = TRANSFORMER_FRAME.matcher(line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line);
            while (m.find()) {
                out.add(m.group(1).toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static boolean platformId(String id) {
        return Set.of("minecraft", "neoforge", "forge", "fabricloader", "java", "mc-bootstrap").contains(id);
    }

    /**
     * The mods the loader's own lines name ("X (id) has failed to load correctly"), in order, each once. A bullet whose
     * lines carry a weak mark (a config event unloading, which is often a follow-on of an earlier failure) counts only
     * when no other bullet exists. A library the loader names as failed is still named. {@code accept} decides whether an
     * id is a mod of this server; {@code skip} leaves a line out.
     */
    public List<String> bulletMods(List<String> lines, int from, int to, java.util.function.Predicate<String> accept,
                                   java.util.function.IntPredicate skip) {
        java.util.LinkedHashSet<String> strong = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> weak = new java.util.LinkedHashSet<>();
        List<Integer> bulletAt = new ArrayList<>();
        List<String> bulletId = new ArrayList<>();
        for (int i = from; i < to; i++) {
            String cut = cutLine(lines.get(i));
            for (Pattern b : bullets) {
                Matcher m = b.matcher(cut);
                if (!m.find()) {
                    continue;
                }
                String id = null;
                for (int g = 1; g <= m.groupCount() && id == null; g++) {
                    id = m.group(g);
                }
                id = id == null ? null : id.toLowerCase(Locale.ROOT);
                if (id != null && !platformId(id) && !skip.test(i) && accept.test(id)) {
                    bulletAt.add(i);
                    bulletId.add(id);
                }
                break;
            }
        }
        for (int k = 0; k < bulletAt.size(); k++) {
            int end = k + 1 < bulletAt.size() ? bulletAt.get(k + 1) : to;
            boolean isWeak = false;
            for (int i = bulletAt.get(k); i < end && !isWeak; i++) {
                String cut = cutLine(lines.get(i));
                isWeak = weakMarks.stream().anyMatch(w -> w.matcher(cut).find());
            }
            (isWeak ? weak : strong).add(bulletId.get(k));
        }
        return List.copyOf(strong.isEmpty() ? weak : strong);
    }

    /**
     * What the loader says about one mod: each bullet that names it and the lines under it, up to the first frame, cause,
     * suppressed stack, other bullet or log entry. A bullet inside a suppressed stack is not read. Empty when there is none.
     */
    public String bulletText(String excerpt, String id) {
        StringBuilder out = new StringBuilder();
        boolean open = false;
        boolean suppressed = false;
        for (String line : excerpt == null ? new String[0] : excerpt.split("\n")) {
            String cut = cutLine(line);
            String text = cut.strip();
            boolean entry = LINE_LEVEL.matcher(cut).find();
            suppressed = !entry && (suppressed || text.startsWith("Suppressed:"));
            String named = null;
            for (Pattern b : bullets) {
                Matcher m = b.matcher(cut);
                if (m.find()) {
                    for (int g = 1; g <= m.groupCount() && named == null; g++) {
                        named = m.group(g);
                    }
                    break;
                }
            }
            if (named != null) {
                open = !suppressed && named.equalsIgnoreCase(id);
            } else if (entry || text.isEmpty() || text.startsWith("at ") || text.startsWith("Caused by:") || text.startsWith("Suppressed:")
                    || text.startsWith("- ")) {
                open = false;
            }
            if (open) {
                out.append(cut).append('\n');
            }
        }
        return out.toString();
    }

    private static String cutLine(String line) {
        return line == null ? "" : line.length() > MAX_LINE ? line.substring(0, MAX_LINE) : line;
    }


    private static final class Entry {
        private final List<String> lines = new ArrayList<>();
        private boolean use;
        /** The answer of belowFatal for the lines under the opening line, once it was asked. */
        private Boolean below;
    }

    /** {@link #belowFatal} of a line of an open entry. The lines under the opening line all have one answer, kept once. */
    private boolean below(List<String> lines, int index, Entry open) {
        if (open.lines.isEmpty()) {
            return belowFatal(lines, index);
        }
        if (open.below == null) {
            open.below = belowFatal(lines, index);
        }
        return open.below;
    }

    /**
     * The parts of the fatal block that may name a mod by their frames: the entry of the first fatal line, then each
     * later entry that holds a fatal line of its own or a whole crash report. An entry of another kind (a WARN about a
     * skin, an INFO line) says nothing about the failure. Lines of other threads in a thread dump are left out. Null when
     * such an entry goes on after the last line that is read: the cause may be below, so no frame names a mod.
     */
    private List<List<String>> fatalEntries(List<String> lines, int from, int to) {
        Entries read = readEntries(lines, from, to);
        if (read.open() != null && read.open().use && to < lines.size()
                && !LINE_LEVEL.matcher(cutLine(lines.get(to))).find()) {
            return null;
        }
        return read.used();
    }

    private record Entries(Entry open, List<List<String>> used) {
    }

    private Entries readEntries(List<String> lines, int from, int to) {
        List<Entry> all = new ArrayList<>();
        Entry open = null;
        boolean other = false;
        for (int i = from; i < to; i++) {
            String line = cutLine(lines.get(i));
            boolean opens = LINE_LEVEL.matcher(line).find();
            String bare = LOG_PREFIX.matcher(line).replaceFirst("");
            String thread = CrashStack.threadOfLine(bare);
            if (thread != null) {
                other = !thread.equals("Server thread");
            } else if (opens) {
                other = false;
            }
            if (opens || open == null) {
                Entry next = new Entry();
                next.use = open == null;
                open = next;
                all.add(next);
            }
            if (!open.use && (line.contains("---- Minecraft Crash Report ----")
                    || (ownedItem(lines, i) != null && !below(lines, i, open)))) {
                open.use = true;
            }
            if (!other) {
                open.lines.add(opens ? bare : line);
            }
        }
        List<List<String>> out = new ArrayList<>();
        for (Entry e : all) {
            if (e.use) {
                out.add(e.lines);
            }
        }
        return new Entries(open, out);
    }

    /**
     * The lines of a log row's excerpt that are the failure itself: its first entry and each later entry that is fatal.
     * A chat line, a warning or a caught error in between is left out.
     */
    public String fatalText(String excerpt) {
        return excerpt == null ? null : String.join("\n", fatalEntryTexts(excerpt));
    }

    /** The same lines, one text for each entry. */
    public List<String> fatalEntryTexts(String excerpt) {
        if (excerpt == null) {
            return List.of();
        }
        List<String> lines = new Window(List.of(excerpt.split("\n", -1)));
        return readEntries(lines, 0, lines.size()).used().stream().map(e -> String.join("\n", e)).toList();
    }

    private static int postDoneWatchdogIndex(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            String s = cutLine(lines.get(i));
            if (LogLineNormalizer.isServerFatalThread(s) && isErrorOrFatal(s)
                    && WATCHDOG_TICK_LOG.matcher(s).find()) {
                return i;
            }
        }
        return -1;
    }

    private static boolean hasStoppingServerBefore(List<String> lines, int beforeIndex) {
        for (int i = 0; i < beforeIndex; i++) {
            String s = lines.get(i);
            if (s != null && STOPPING_SERVER.matcher(cutLine(s)).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Where the server stopped on an exception: the first line and the line after the last one of its entry, or null. The
     * exception stands on the next line, and the stop is proven: a crash report announcement or a saved line comes later in
     * the same boot, or the log ends with the entry and its whole stack.
     */
    /**
     * The entry a server stopped on: a stop line, its exception on the next line, and proof that it stopped (a crash
     * report announcement or saved line later, or the log ends with the whole entry). {@code noDone}: the boot never
     * reached Done, so a later "Stopping server" line of the server also proves it (LL5 Patch 12).
     */
    private int[] stopEntry(List<String> lines, boolean noDone) {
        for (int i = 0; i + 1 < lines.size(); i++) {
            String line = cutLine(lines.get(i));
            if (CLIENT_THREAD.matcher(line).find()
                    || stops.stream().noneMatch(s -> s.pattern().matcher(line).find())) {
                continue;
            }
            String next = cutLine(lines.get(i + 1));
            Matcher thrown = EXCEPTION_LINE.matcher(next);
            // A class of any name is an exception when its stack follows.
            if ((!thrown.find() || thrown.start() != 0) && !(THROWN_CLASS.matcher(next).find()
                    && i + 2 < lines.size() && STACK_LINE.matcher(cutLine(lines.get(i + 2))).find())) {
                continue;
            }
            int end = i + 1;
            while (end < lines.size() && !LINE_LEVEL.matcher(cutLine(lines.get(end))).find()) {
                end++;
            }
            // Nothing comes after the whole stack: it is the last thing the server said.
            if (end >= lines.size() && CrashStack.stackEnds(lines.subList(i + 1, end))) {
                return new int[]{i, end};
            }
            for (int k = end; k < lines.size(); k++) {
                String s = cutLine(lines.get(k));
                if (!LogLineNormalizer.isServerFatalThread(s)) {
                    continue;
                }
                if (isErrorOrFatal(s) && (isSavedCrashLine(s) || isCrashReportAnnouncement(s))) {
                    return new int[]{i, end};
                }
                if (noDone && STOPPING_SERVER.matcher(s).find()) {
                    return new int[]{i, end};
                }
            }
            return null;
        }
        return null;
    }

    /** A line that only the log of a player's game has: its render thread, or the loader that starts a client. */
    private static final Pattern CLIENT_LOG = Pattern.compile("^\\[[^\\]]{1,60}\\] \\[(?:Render thread/"
            + "|main/INFO\\][^\\n]{0,100}: ModLauncher running: args \\[[^\\]\\n]{0,1500}?--launchTarget, [a-z_-]*client)");

    /** True when the entry whose first frame has no id shows that it only called the code that asked for a client class. */
    private static boolean calledOnly(List<List<String>> entries) {
        for (List<String> entry : entries == null ? List.<List<String>>of() : entries) {
            CrashStack.Stack stack = CrashStack.read(CrashStack.reportLines(entry));
            if (CrashStack.firstClass(stack) != null) {
                return CrashStack.clientClassOfAnother(stack);
            }
        }
        return false;
    }

    /** The mod the fatal entries prove, or null: the first entry that says anything ({@link CrashStack#thrownOwner}). */
    private static String modFromStacks(List<List<String>> entries, Set<String> installed) {
        for (List<String> entry : entries == null ? List.<List<String>>of() : entries) {
            CrashStack.Stack stack = CrashStack.read(CrashStack.reportLines(entry));
            CrashStack.Owner o = CrashStack.thrownOwner(stack, installed, entry.stream().anyMatch(l -> CrashStack.threadOfLine(l) != null));
            if (o.id() != null || o.unclear()) {
                // Bare frame dumps without a JVM exception header (e.g. ModLoadingException summary + frames) still require one mod;
                // a real thrown exception block preserves the sole proven thrownOwner.
                return headlessSeveral(stack) ? null : o.id();
            }
            CrashStack.Owner hung = CrashStack.suppressedOwner(stack, installed);
            if (hung.id() != null || hung.unclear()) {
                return hung.id();
            }
        }
        return null;
    }

    /** True when the innermost block with a mod frame has no exception head and has frames of two or more mods. */
    private static boolean headlessSeveral(CrashStack.Stack stack) {
        for (int i = stack.blocks().size() - 1; i >= 0; i--) {
            CrashStack.Block b = stack.blocks().get(i);
            int ids = CrashStack.owners(b.frames()).size();
            if (ids > 0) {
                return b.head().isEmpty() && ids > 1;
            }
        }
        return false;
    }

    /** The stack of the first entry that holds one, or null. */
    private static CrashStack.Stack firstStack(List<List<String>> entries) {
        for (List<String> entry : entries == null ? List.<List<String>>of() : entries) {
            CrashStack.Stack stack = CrashStack.read(CrashStack.reportLines(entry));
            if (!stack.blocks().isEmpty() && !stack.blocks().get(0).head().isEmpty()) {
                return stack;
            }
        }
        return null;
    }

    /** The class of the first frame with no id, when no frame of any fatal entry has the id of a mod ({@link CrashStack#firstClass}). */
    private static String firstClassOf(List<List<String>> entries) {
        String out = null;
        for (List<String> entry : entries == null ? List.<List<String>>of() : entries) {
            CrashStack.Stack stack = CrashStack.read(CrashStack.reportLines(entry));
            if (CrashStack.isStackOverflow(stack) || !CrashStack.owners(stack.suppressed()).isEmpty()
                    || stack.blocks().stream().anyMatch(b -> !CrashStack.owners(b.frames()).isEmpty())) {
                return null;
            }
            String first = CrashStack.firstClass(stack);
            if (out != null && first != null && !first.equals(out)) {
                return null;
            }
            out = out == null ? first : out;
        }
        return out;
    }
}
