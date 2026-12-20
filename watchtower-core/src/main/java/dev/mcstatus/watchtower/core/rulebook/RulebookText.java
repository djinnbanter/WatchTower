package dev.mcstatus.watchtower.core.rulebook;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The words of the live rulebook, for code that has no service in hand. Startup installs the live book
 * ({@code RulebookRuntime.install}) and each swap of the live service installs the next one, so a
 * reload reaches {@link #say} at once. With nothing installed the built-in book's text is used.
 * Building or reading the built-in book never replaces an installed one.
 */
public final class RulebookText {

    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(RulebookText.class.getName());
    /** Ids already reported as missing, so a busy screen logs each one once. */
    private static final java.util.Set<String> MISSING_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The jar version the words are made for. Set at startup; null when unknown (tests, the CLI). */
    private static volatile String jarVersion;

    private RulebookText() {}

    /** Sets the jar version that {@link #versionStamp()} reports. Null clears it. */
    public static void setJarVersion(String version) {
        jarVersion = version == null || version.isBlank() ? null : version;
    }

    /** Makes this book's text the live text. Null goes back to the built-in text. Held by {@link RulebookHolder}. */
    public static void install(Rulebook book) {
        RulebookHolder.installText(book);
    }

    /** The book whose text is live, or null when none is installed (the built-in text answers). For cache keys. */
    public static Rulebook installedBook() {
        return RulebookHolder.installedText();
    }

    /** The version of the book whose text is live (the built-in book when none is installed). */
    public static String bookVersion() {
        Rulebook b = RulebookHolder.installedText();
        if (b == null) {
            b = RulebookService.builtinBook();
        }
        return b.version();
    }

    /**
     * What stored wording was made with: the jar version and the live rulebook version, joined by a bar. Stored text
     * carrying another stamp is made again on the next scan.
     */
    public static String versionStamp(String jarVersion) {
        return (jarVersion == null ? "" : jarVersion) + "|" + bookVersion();
    }

    /** {@link #versionStamp(String)} for the running jar, or empty when the jar version is not known. */
    public static String versionStamp() {
        String jar = jarVersion;
        return jar == null ? "" : versionStamp(jar);
    }

    /** The text template for an id, or null when no book has it. */
    public static String template(String textId) {
        Rulebook b = RulebookHolder.installedText();
        if (b == null) {
            b = RulebookService.builtinBook();
        }
        return b.text().get(textId);
    }

    /** The text for an id with its values filled in. An unknown id returns the id itself. */
    public static String say(String textId, Map<String, Object> values) {
        String t = template(textId);
        if (t == null) {
            if (MISSING_LOGGED.add(textId)) {
                LOG.warning("No rulebook text has the id '" + textId + "', so the screen shows the id itself.");
            }
            return textId;
        }
        return TextFormatter.format(t, values, Locale.US);
    }

    /**
     * Name/value pairs for {@link #say}, in the order given. Unlike {@code Map.of} a value may be null (it reads as
     * unknown). Needs an even count and String names.
     */
    public static Map<String, Object> values(Object... keyValuePairs) {
        if (keyValuePairs.length % 2 != 0) {
            throw new IllegalArgumentException("values needs name/value pairs, got " + keyValuePairs.length + " arguments");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keyValuePairs.length; i += 2) {
            if (!(keyValuePairs[i] instanceof String name)) {
                throw new IllegalArgumentException("values name at position " + i + " is not a String: " + keyValuePairs[i]);
            }
            m.put(name, keyValuePairs[i + 1]);
        }
        return m;
    }
}
