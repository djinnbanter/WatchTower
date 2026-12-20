package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.rulebook.RulebookHolder;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tells a mod-log error line that is optional compat data (a recipe or loot entry for a mod that is not installed,
 * or a line with a skip phrase from {@code list.mod_errors.optional_compat_skip}) from a broken file of a mod that is
 * there (LL5 Seam 5).
 */
public final class NamespaceRelevance {

    public static final String LIST = "list.mod_errors.optional_compat_skip";

    /** The game and the loader: always there, so an id of theirs is never another mod's optional data. */
    private static final Set<String> ALWAYS_LOADED = Set.of("minecraft", "neoforge", "forge", "c");

    /** An id such as {@code betamod:dust}: a namespace that starts with a letter, a colon, then a path. */
    private static final Pattern ID = Pattern.compile("(?<![A-Za-z0-9_.-])([a-z][a-z0-9_.-]*):([a-z0-9_./-]+)");

    private NamespaceRelevance() {
    }

    /**
     * True when the line is optional compat noise: it has a skip phrase, or it names an id whose namespace is not
     * loaded. With no mod list ({@code loadedModIds} null or empty) the namespace check is skipped, so a caller that
     * does not know the mods never hides a real error.
     */
    public static boolean isBenignOptionalNoise(String sampleLine, Set<String> loadedModIds) {
        if (sampleLine == null || sampleLine.isBlank()) {
            return false;
        }
        if (hasSkipPhrase(sampleLine)) {
            return true;
        }
        if (loadedModIds == null || loadedModIds.isEmpty()) {
            return false;
        }
        Matcher m = ID.matcher(sampleLine);
        while (m.find()) {
            String ns = m.group(1);
            if (!ALWAYS_LOADED.contains(ns) && !loadedModIds.contains(ns)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the id ({@code ns:path}) belongs to a mod that is not loaded. False with no mod list, for the game and
     * the loader, and for an id with no namespace.
     */
    public static boolean isOfAModNotLoaded(String id, Set<String> loadedModIds) {
        if (id == null || loadedModIds == null || loadedModIds.isEmpty()) {
            return false;
        }
        int colon = id.indexOf(':');
        if (colon <= 0) {
            return false;
        }
        String ns = id.substring(0, colon).toLowerCase(Locale.ROOT);
        return !ALWAYS_LOADED.contains(ns) && !loadedModIds.contains(ns);
    }

    /** True when the line has one of the skip phrases of {@code list.mod_errors.optional_compat_skip}. */
    public static boolean hasSkipPhrase(String sampleLine) {
        if (sampleLine == null) {
            return false;
        }
        String lower = sampleLine.toLowerCase(Locale.ROOT);
        for (String phrase : skipPhrases()) {
            if (!phrase.isBlank() && lower.contains(phrase.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> skipPhrases() {
        List<String> live = RulebookHolder.current().current().lists().get(LIST);
        if (live != null) {
            return live;
        }
        List<String> builtin = RulebookService.builtinBook().lists().get(LIST);
        return builtin != null ? builtin : List.of();
    }
}
