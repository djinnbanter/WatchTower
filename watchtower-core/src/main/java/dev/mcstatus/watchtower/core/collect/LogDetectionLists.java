package dev.mcstatus.watchtower.core.collect;

import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Three small log lists, read from the rulebook and compiled once per book:
 * <ul>
 *   <li>{@code list.log.silent_fails}: the log lines that mean a script or datapack failed without a crash.
 *       Item {@code <kind> <severity> <pathGroup> <lineGroup> <regex>}; a group number is 0 when the line has none.
 *       The pattern is case-insensitive. An optional {@code  next=<regex>} must be found after the trigger in the same
 *       line or in a later line of the same log record.</li>
 *   <li>{@code list.log.tech_mod_errors}: the lines of KubeJS and Applied Energistics that count as a problem.
 *       Item {@code <category> <regex> <keyword,keyword>}; the line must match the pattern (case-insensitive) and
 *       hold one of the keywords (lower case, read against the lower-cased line).</li>
 *   <li>{@code list.crash.client_class_lines}: the failure-detail lines that name a Minecraft client class. Item
 *       {@code regex-exact <pattern>}: case-sensitive, read line by line, the mod id in group 1.</li>
 * </ul>
 * This class holds no wording. A bad item is skipped with one warning in the log, and the rulebook check reports it.
 * It is not a hot class, so the patterns are compiled here and the scanners only read them.
 */
public final class LogDetectionLists {

    public static final String SILENT_FAILS_LIST = "list.log.silent_fails";
    public static final String TECH_MODS_LIST = "list.log.tech_mod_errors";
    public static final String CLIENT_CLASS_LIST = "list.crash.client_class_lines";

    /** A regex longer than this is a problem and is skipped. */
    public static final int MAX_PATTERN = 200;

    private static final String NEXT = " next=";
    private static final Set<String> SEVERITIES = Set.of("info", "warning", "critical");
    private static final Set<String> TECH_CATEGORIES = Set.of("kubejs_script", "ae2_grid");
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(LogDetectionLists.class.getName());

    /**
     * One silent-fail line shape: the kind and severity it gives and the groups that hold the path and line.
     * {@code next}, or null, must be found in the rest of the line or in a later line of the same record.
     */
    public record SilentFail(String kind, String severity, int pathGroup, int lineGroup, Pattern trigger, Pattern next) {
    }

    /** One tech mod line shape: the category it gives, the pattern and the words one of which must be in the line. */
    public record TechMod(String category, Pattern trigger, List<String> keywords) {
    }

    private record Parsed(List<SilentFail> silentFails, List<TechMod> techMods, List<Pattern> clientClassLines) {
    }

    private record Cached(Rulebook book, Parsed parsed) {
    }

    private static final AtomicReference<Cached> ACTIVE = new AtomicReference<>();

    private LogDetectionLists() {
    }

    private static Parsed active() {
        Rulebook book = RulebookHolder.current().current();
        Cached c = ACTIVE.get();
        if (c != null && c.book() == book) {
            return c.parsed();
        }
        Parsed built = parse(book);
        ACTIVE.set(new Cached(book, built));
        return built;
    }

    /** The silent-fail items of the live rulebook, in list order. */
    public static List<SilentFail> silentFails() {
        return active().silentFails();
    }

    /** The tech mod items of the live rulebook, in list order. */
    public static List<TechMod> techMods() {
        return active().techMods();
    }

    /** The client class line patterns of the live rulebook: case-sensitive, multi-line, mod id in group 1. */
    public static List<Pattern> clientClassLines() {
        return active().clientClassLines();
    }

    /** A list that is missing or empty in a pack book is replaced by the built-in book's list. */
    private static List<String> items(Rulebook book, String name) {
        List<String> got = book.lists().get(name);
        if (got == null || got.isEmpty()) {
            got = RulebookService.builtinBook().lists().get(name);
        }
        return got == null ? List.of() : got;
    }

    private static Parsed parse(Rulebook book) {
        List<SilentFail> silent = new ArrayList<>();
        for (String item : items(book, SILENT_FAILS_LIST)) {
            List<String> problems = new ArrayList<>();
            SilentFail s = parseSilentFail(item, problems);
            if (s != null) {
                silent.add(s);
            } else {
                problems.forEach(p -> LOG.warning(p + " The item is skipped."));
            }
        }
        List<TechMod> tech = new ArrayList<>();
        for (String item : items(book, TECH_MODS_LIST)) {
            List<String> problems = new ArrayList<>();
            TechMod t = parseTechMod(item, problems);
            if (t != null) {
                tech.add(t);
            } else {
                problems.forEach(p -> LOG.warning(p + " The item is skipped."));
            }
        }
        List<Pattern> client = new ArrayList<>();
        for (String item : items(book, CLIENT_CLASS_LIST)) {
            List<String> problems = new ArrayList<>();
            Pattern p = parseClientClass(item, problems);
            if (p != null) {
                client.add(p);
            } else {
                problems.forEach(m -> LOG.warning(m + " The item is skipped."));
            }
        }
        return new Parsed(List.copyOf(silent), List.copyOf(tech), List.copyOf(client));
    }

    /** What is wrong with a silent-fail list, one line per bad item. */
    public static List<String> silentFailProblems(List<String> items) {
        List<String> out = new ArrayList<>();
        if (items != null) {
            for (String item : items) {
                parseSilentFail(item, out);
            }
        }
        return out;
    }

    /** What is wrong with a tech mod list, one line per bad item. */
    public static List<String> techModProblems(List<String> items) {
        List<String> out = new ArrayList<>();
        if (items != null) {
            for (String item : items) {
                parseTechMod(item, out);
            }
        }
        return out;
    }

    /** What is wrong with a client class list, one line per bad item. */
    public static List<String> clientClassProblems(List<String> items) {
        List<String> out = new ArrayList<>();
        if (items != null) {
            for (String item : items) {
                parseClientClass(item, out);
            }
        }
        return out;
    }

    private static SilentFail parseSilentFail(String item, List<String> problems) {
        String[] p = item == null ? new String[0] : item.split(" +", 5);
        if (p.length < 5 || p[4].isEmpty()) {
            problems.add(SILENT_FAILS_LIST + ": '" + item
                    + "' needs '<kind> <severity> <pathGroup> <lineGroup> <regex>'.");
            return null;
        }
        if (!p[0].matches("[a-z][a-z_]*")) {
            problems.add(SILENT_FAILS_LIST + ": '" + shorten(item) + "' has kind '" + p[0]
                    + "', which is not lower-case words joined with _.");
            return null;
        }
        if (!SEVERITIES.contains(p[1])) {
            problems.add(SILENT_FAILS_LIST + ": '" + p[0] + "' has severity '" + p[1]
                    + "', not info, warning or critical.");
            return null;
        }
        int pathGroup = groupNumber(p[2]);
        int lineGroup = groupNumber(p[3]);
        if (pathGroup < 0 || lineGroup < 0) {
            problems.add(SILENT_FAILS_LIST + ": '" + shorten(item) + "' has group '"
                    + (pathGroup < 0 ? p[2] : p[3]) + "', not a number from 0 to 9.");
            return null;
        }
        if (p[4].length() > MAX_PATTERN) {
            problems.add(SILENT_FAILS_LIST + ": '" + shorten(item) + "' has a pattern over " + MAX_PATTERN
                    + " characters.");
            return null;
        }
        Pattern re;
        Pattern next = null;
        try {
            int at = p[4].indexOf(NEXT);
            re = Pattern.compile(at < 0 ? p[4] : p[4].substring(0, at), Pattern.CASE_INSENSITIVE);
            if (at >= 0) {
                next = Pattern.compile(p[4].substring(at + NEXT.length()), Pattern.CASE_INSENSITIVE);
            }
        } catch (PatternSyntaxException ex) {
            problems.add(SILENT_FAILS_LIST + ": '" + shorten(item) + "' is not a valid pattern: "
                    + ex.getDescription() + ".");
            return null;
        }
        int groups = re.matcher("").groupCount();
        int bad = Math.max(pathGroup, lineGroup);
        if (bad > groups) {
            problems.add(SILENT_FAILS_LIST + ": '" + shorten(item) + "' names group " + bad
                    + " but the pattern has only " + groups + ".");
            return null;
        }
        return new SilentFail(p[0], p[1], pathGroup, lineGroup, re, next);
    }

    private static int groupNumber(String s) {
        return s.matches("[0-9]") ? Integer.parseInt(s) : -1;
    }

    private static TechMod parseTechMod(String item, List<String> problems) {
        String text = item == null ? "" : item;
        int firstSpace = text.indexOf(' ');
        int lastSpace = text.lastIndexOf(' ');
        if (firstSpace <= 0 || lastSpace <= firstSpace || lastSpace == text.length() - 1) {
            problems.add(TECH_MODS_LIST + ": '" + item + "' needs '<category> <regex> <keyword,keyword>'.");
            return null;
        }
        String category = text.substring(0, firstSpace);
        String regex = text.substring(firstSpace + 1, lastSpace);
        String keywordText = text.substring(lastSpace + 1);
        if (!TECH_CATEGORIES.contains(category)) {
            problems.add(TECH_MODS_LIST + ": '" + shorten(item) + "' names a category that is not read here ('"
                    + category + "'). Use kubejs_script or ae2_grid.");
            return null;
        }
        List<String> keywords = new ArrayList<>();
        for (String k : keywordText.split(",", -1)) {
            if (k.isEmpty()) {
                problems.add(TECH_MODS_LIST + ": '" + shorten(item) + "' has an empty keyword.");
                return null;
            }
            if (!k.equals(k.toLowerCase(Locale.ROOT))) {
                problems.add(TECH_MODS_LIST + ": '" + shorten(item) + "' has keyword '" + k
                        + "', which must be lower case.");
                return null;
            }
            keywords.add(k);
        }
        if (regex.length() > MAX_PATTERN) {
            problems.add(TECH_MODS_LIST + ": '" + shorten(item) + "' has a pattern over " + MAX_PATTERN
                    + " characters.");
            return null;
        }
        try {
            return new TechMod(category, Pattern.compile(regex, Pattern.CASE_INSENSITIVE), List.copyOf(keywords));
        } catch (PatternSyntaxException ex) {
            problems.add(TECH_MODS_LIST + ": '" + shorten(item) + "' is not a valid pattern: "
                    + ex.getDescription() + ".");
            return null;
        }
    }

    private static Pattern parseClientClass(String item, List<String> problems) {
        String[] p = item == null ? new String[0] : item.split(" ", 2);
        if (p.length < 2 || p[1].isEmpty()) {
            problems.add(CLIENT_CLASS_LIST + ": '" + item + "' needs 'regex-exact <pattern>'.");
            return null;
        }
        if (!"regex-exact".equals(p[0])) {
            problems.add(CLIENT_CLASS_LIST + ": '" + shorten(item) + "' starts with '" + p[0]
                    + "', not 'regex-exact'.");
            return null;
        }
        if (p[1].length() > MAX_PATTERN) {
            problems.add(CLIENT_CLASS_LIST + ": '" + shorten(item) + "' has a pattern over " + MAX_PATTERN
                    + " characters.");
            return null;
        }
        Pattern re;
        try {
            re = Pattern.compile(p[1], Pattern.MULTILINE);
        } catch (PatternSyntaxException ex) {
            problems.add(CLIENT_CLASS_LIST + ": '" + shorten(item) + "' is not a valid pattern: "
                    + ex.getDescription() + ".");
            return null;
        }
        if (re.matcher("").groupCount() < 1) {
            problems.add(CLIENT_CLASS_LIST + ": '" + shorten(item) + "' has no group 1 for the mod id.");
            return null;
        }
        return re;
    }

    private static String shorten(String item) {
        return item.length() > 60 ? item.substring(0, 60) + "..." : item;
    }
}
