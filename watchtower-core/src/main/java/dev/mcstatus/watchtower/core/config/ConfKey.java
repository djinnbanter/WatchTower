package dev.mcstatus.watchtower.core.config;

import java.util.regex.Pattern;

/**
 * One watchtower.conf key: its name, type, default and limits, with one plain sentence.
 *
 * <p>{@code defaultValue} is the value the running mod uses when the file does not hold the key. {@code min} and
 * {@code max} are the limits the key has anywhere in the product. {@code clampOnRead} is true only for keys whose
 * readers already clamp a hand-edited value today; every other range is applied by the settings save alone.
 * A {@code pattern} entry stands for many keys: its name is a regular expression and it is looked up with
 * {@link ConfKeys#find(String)}.
 *
 * @param note extra facts a reader of the table needs (builder overrides, engine-dependent clamps), or null
 */
public record ConfKey(
        String name,
        Type type,
        String defaultValue,
        Double min,
        Double max,
        boolean clampOnRead,
        boolean pattern,
        String sentence,
        String note) {

    public enum Type { STRING, INT, DOUBLE, BOOL, LIST, PATH }

    public ConfKey {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("conf key name is blank");
        }
        if (type == null || defaultValue == null) {
            throw new IllegalArgumentException("conf key " + name + " needs a type and a default");
        }
        if (sentence == null || sentence.isBlank()) {
            throw new IllegalArgumentException("conf key " + name + " needs a sentence");
        }
        if (clampOnRead && min == null && max == null) {
            throw new IllegalArgumentException("conf key " + name + " clamps on read but has no range");
        }
    }

    /** True when this entry is a pattern that matches {@code candidate}, or its exact name. */
    public boolean matches(String candidate) {
        if (candidate == null) {
            return false;
        }
        return pattern ? Pattern.matches(name, candidate) : name.equals(candidate);
    }

    /** A concrete key for a name matched by this pattern entry. */
    public ConfKey forName(String concreteName) {
        if (!pattern || !matches(concreteName)) {
            throw new IllegalArgumentException(concreteName + " does not match " + name);
        }
        return new ConfKey(concreteName, type, defaultValue, min, max, clampOnRead, false, sentence, note);
    }
}
