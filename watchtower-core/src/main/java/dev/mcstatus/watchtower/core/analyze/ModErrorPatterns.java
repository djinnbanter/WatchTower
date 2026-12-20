package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * The log lines that name a mod problem, {@code list.log.mod_errors}, and the logger names that are not mods,
 * {@code list.log.vanilla_loggers}. {@link ModErrorCategory} holds the order it tries the categories in and what each
 * capture group means; this class holds no wording.
 *
 * <p>A mod error item is {@code <category> <mode> <pattern>}. The category is a {@link ModErrorCategory} name in lower
 * case. The mode is {@code contains} (case-sensitive text), {@code regex} (case-insensitive), {@code regex-exact}
 * (case-sensitive) or {@code regex-error} (case-insensitive, and only on an error line). The items of one category keep
 * the order they have in the list; the engine reads them by place.
 *
 * <p>A vanilla logger item is {@code prefix <text>}, {@code tail <text>} or {@code name <text>}.
 */
public final class ModErrorPatterns {

    public static final String LIST = "list.log.mod_errors";
    public static final String VANILLA_LIST = "list.log.vanilla_loggers";

    /** A regex longer than this is a problem and is skipped. */
    public static final int MAX_PATTERN = 200;

    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(ModErrorPatterns.class.getName());

    private enum Mode { CONTAINS, REGEX, REGEX_EXACT, REGEX_ERROR }

    /** One item: text to find, or a compiled regex. */
    public static final class Item {
        private final Mode mode;
        private final String text;
        private final Pattern regex;
        private final java.util.concurrent.ConcurrentHashMap<String, Pattern> withMod = new java.util.concurrent.ConcurrentHashMap<>();

        private Item(Mode mode, String text, Pattern regex) {
            this.mode = mode;
            this.text = text;
            this.regex = regex;
        }

        /** True when the line has this item's text or pattern (and is an error line for {@code regex-error}). */
        public boolean found(String line) {
            if (regex == null) {
                return line.contains(text);
            }
            return match(line) != null;
        }

        /** The matcher of a regex item after a successful find, else null. A {@code contains} item gives null. */
        public Matcher match(String line) {
            if (regex == null) {
                return null;
            }
            if (mode == Mode.REGEX_ERROR && !ModErrorCategory.isErrorLine(line)) {
                return null;
            }
            Matcher m = regex.matcher(line);
            return m.find() ? m : null;
        }

        /** Like match, with every literal {mod} in the pattern replaced by modRegex (a regex). Null for a plain item. */
        Matcher matchWithMod(String modRegex, String line) {
            if (regex == null) {
                return null;
            }
            Pattern re = withMod.computeIfAbsent(modRegex, k ->
                    Pattern.compile(regex.pattern().replace(MOD_PLACE, k), regex.flags()));
            Matcher m = re.matcher(line);
            return m.find() ? m : null;
        }
    }

    /** The placeholder an item of place 6 of mod_load_failed uses for the needed mod. */
    private static final String MOD_PLACE = "\\{mod\\}";
    private static final String ANY_MOD = "[\\w.-]+";

    private record Parsed(ModErrorCategory category, Item item) {}

    private final Map<ModErrorCategory, List<Item>> byCategory;
    private final Set<String> vanillaPrefixes;
    private final Set<String> vanillaTails;
    private final Set<String> vanillaNames;

    private ModErrorPatterns(Map<ModErrorCategory, List<Item>> byCategory, Set<String> prefixes, Set<String> tails,
            Set<String> names) {
        this.byCategory = byCategory;
        this.vanillaPrefixes = Set.copyOf(prefixes);
        this.vanillaTails = Set.copyOf(tails);
        this.vanillaNames = Set.copyOf(names);
    }

    private static final class Holder {
        static final ModErrorPatterns BUILTIN = of(
                RulebookService.builtinBook().lists().get(LIST),
                RulebookService.builtinBook().lists().get(VANILLA_LIST));
    }

    /** The built-in book's lists, parsed once. */
    public static ModErrorPatterns builtin() {
        return Holder.BUILTIN;
    }

    private record Cached(Rulebook book, ModErrorPatterns patterns) {}

    private static final AtomicReference<Cached> ACTIVE = new AtomicReference<>();

    /** The lists of the live rulebook, parsed once per book and rebuilt after a swap. */
    public static ModErrorPatterns active() {
        Rulebook book = RulebookHolder.current().current();
        Cached c = ACTIVE.get();
        if (c != null && c.book() == book) {
            return c.patterns();
        }
        ModErrorPatterns built = of(book.lists().get(LIST), book.lists().get(VANILLA_LIST));
        ACTIVE.set(new Cached(book, built));
        return built;
    }

    /**
     * Parses the lists. A bad item is skipped with one warning. A list that is missing or empty is replaced by the
     * built-in book's list, so a pack book without these lists does not switch mod error detection off.
     */
    static ModErrorPatterns of(List<String> errorItems, List<String> vanillaItems) {
        List<String> errors = errorItems;
        List<String> vanilla = vanillaItems;
        if (errors == null || errors.isEmpty()) {
            errors = RulebookService.builtinBook().lists().get(LIST);
        }
        if (vanilla == null || vanilla.isEmpty()) {
            vanilla = RulebookService.builtinBook().lists().get(VANILLA_LIST);
        }
        Map<ModErrorCategory, List<Item>> map = new EnumMap<>(ModErrorCategory.class);
        for (String item : errors == null ? List.<String>of() : errors) {
            List<String> problems = new ArrayList<>();
            Parsed parsed = parseError(item, problems);
            if (parsed != null) {
                map.computeIfAbsent(parsed.category(), k -> new ArrayList<>()).add(parsed.item());
            } else {
                problems.forEach(p -> LOG.warning(p + " The item is skipped."));
            }
        }
        Set<String> prefixes = new HashSet<>();
        Set<String> tails = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (String item : vanilla == null ? List.<String>of() : vanilla) {
            List<String> problems = new ArrayList<>();
            String[] p = parseVanilla(item, problems);
            if (p == null) {
                problems.forEach(m -> LOG.warning(m + " The item is skipped."));
            } else if (p[0].equals("prefix")) {
                prefixes.add(p[1]);
            } else if (p[0].equals("name")) {
                names.add(p[1]);
            } else {
                tails.add(p[1]);
            }
        }
        return new ModErrorPatterns(map, prefixes, tails, names);
    }

    /** The text cut at each match of a regex item. The whole text when the place is missing or holds plain text. */
    String[] split(ModErrorCategory category, int n, String text) {
        List<Item> items = byCategory.get(category);
        if (items == null || n >= items.size() || items.get(n).regex == null) {
            return new String[] {text};
        }
        return items.get(n).regex.split(text);
    }

    /** What is wrong with the lists, one line per bad item. */
    public static List<String> problems(List<String> errorItems, List<String> vanillaItems) {
        List<String> out = new ArrayList<>();
        if (errorItems != null) {
            for (String item : errorItems) {
                parseError(item, out);
            }
        }
        if (vanillaItems != null) {
            for (String item : vanillaItems) {
                parseVanilla(item, out);
            }
        }
        return out;
    }

    private static Parsed parseError(String item, List<String> problems) {
        String[] p = item == null ? new String[0] : item.split(" ", 3);
        if (p.length < 3 || p[2].isEmpty()) {
            problems.add(LIST + ": '" + item + "' needs '<category> <contains|regex|regex-exact|regex-error> <pattern>'.");
            return null;
        }
        ModErrorCategory category;
        try {
            category = ModErrorCategory.valueOf(p[0].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            problems.add(LIST + ": '" + shorten(item) + "' names a category that does not exist ('" + p[0] + "').");
            return null;
        }
        if (!p[0].equals(p[0].toLowerCase(Locale.ROOT))) {
            problems.add(LIST + ": '" + shorten(item) + "' must write the category in lower case.");
            return null;
        }
        switch (p[1]) {
            case "contains" -> {
                return new Parsed(category, new Item(Mode.CONTAINS, p[2], null));
            }
            case "regex", "regex-exact", "regex-error" -> {
                if (p[2].length() > MAX_PATTERN) {
                    problems.add(LIST + ": '" + shorten(item) + "' has a pattern over " + MAX_PATTERN + " characters.");
                    return null;
                }
                Mode mode = p[1].equals("regex") ? Mode.REGEX
                        : p[1].equals("regex-exact") ? Mode.REGEX_EXACT : Mode.REGEX_ERROR;
                try {
                    Pattern re = mode == Mode.REGEX_EXACT
                            ? Pattern.compile(p[2])
                            : Pattern.compile(p[2], Pattern.CASE_INSENSITIVE);
                    return new Parsed(category, new Item(mode, null, re));
                } catch (PatternSyntaxException ex) {
                    problems.add(LIST + ": '" + shorten(item) + "' is not a valid pattern: " + ex.getDescription() + ".");
                    return null;
                }
            }
            default -> {
                problems.add(LIST + ": '" + shorten(item) + "' says '" + p[1]
                        + "', not 'contains', 'regex', 'regex-exact' or 'regex-error'.");
                return null;
            }
        }
    }

    private static String[] parseVanilla(String item, List<String> problems) {
        String[] p = item == null ? new String[0] : item.split(" ", 2);
        if (p.length < 2 || p[1].isEmpty()) {
            problems.add(VANILLA_LIST + ": '" + item + "' needs '<prefix|tail|name> <text>'.");
            return null;
        }
        if (!Set.of("prefix", "tail", "name").contains(p[0])) {
            problems.add(VANILLA_LIST + ": '" + item + "' starts with '" + p[0] + "', not 'prefix', 'tail' or 'name'.");
            return null;
        }
        return new String[] {p[0], p[1].toLowerCase(Locale.ROOT)};
    }

    private static String shorten(String item) {
        return item.length() > 60 ? item.substring(0, 60) + "..." : item;
    }

    /** The n-th item (from 0) of a category, or null when the book has fewer. */
    public Item item(ModErrorCategory category, int n) {
        List<Item> items = byCategory.get(category);
        return items != null && n < items.size() ? items.get(n) : null;
    }

    /** True when the n-th item of the category finds the line. A missing item finds nothing. */
    public boolean found(ModErrorCategory category, int n, String line) {
        Item i = item(category, n);
        return i != null && i.found(line);
    }

    /** The matcher of the n-th item after a successful find, or null. */
    public Matcher match(ModErrorCategory category, int n, String line) {
        Item i = item(category, n);
        return i == null ? null : i.match(line);
    }

    /**
     * True when the line is the second line of a dependency message ("Currently, X is ..."): place 6 of
     * mod_load_failed with any mod id in the place of {mod}. Such a line belongs to the line above it, not to a logger.
     */
    public boolean isDependencyContinuation(String line) {
        Item i = item(ModErrorCategory.MOD_LOAD_FAILED, 5);
        return i != null && i.matchWithMod(ANY_MOD, line) != null;
    }

    /**
     * What a dependency message says is installed for the mod: group 1 of place 6 on the first line of the text that
     * has it, or null when no line does. The caller reads place 7 ({@link #found}) to tell "not installed".
     */
    public String installedState(String text, String mod) {
        Item i = item(ModErrorCategory.MOD_LOAD_FAILED, 5);
        if (i == null || text == null) {
            return null;
        }
        String quoted = Pattern.quote(mod);
        for (String ln : text.split("\\R")) {
            Matcher m = i.matchWithMod(quoted, ln);
            if (m != null && m.groupCount() >= 1 && m.group(1) != null) {
                return m.group(1);
            }
        }
        return null;
    }

    /** True when the logger name starts with a vanilla or loader prefix. */
    public boolean isVanillaPrefix(String name) {
        for (String p : vanillaPrefixes) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** True when the short logger name is a vanilla class name. */
    public boolean isVanillaTail(String tail) {
        return vanillaTails.contains(tail);
    }

    /** True when the word is a class name of the loader or the game. Such a name alone proves no mod. */
    public boolean isVanillaName(String name) {
        return vanillaNames.contains(name);
    }
}
