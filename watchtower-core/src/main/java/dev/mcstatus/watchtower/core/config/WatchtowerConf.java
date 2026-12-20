package dev.mcstatus.watchtower.core.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One parsed watchtower.conf. This is the only parser of the file; it only reads. Writing stays in the mod.
 *
 * <p>Rules, written once:
 * <ul>
 *   <li>A line is {@code KEY=VALUE} after leading spaces and tabs. KEY is {@code [A-Z][A-Z0-9_]*}. Spaces and
 *       tabs around {@code =} are allowed. A leading byte-order mark is dropped.</li>
 *   <li>{@code #} starts a comment only at the start of a line. A {@code #} inside a value stays.</li>
 *   <li>A value that starts and ends with the same quote character (double or single), with no further quote of that
 *       kind inside, loses those two quotes. Any other quotes stay as written. Nothing is unescaped.</li>
 *   <li>The last line for a key wins.</li>
 *   <li>A line that is not blank, not a comment and not KEY=VALUE is kept in {@link #ignoredLines()}.</li>
 *   <li>Bad UTF-8 reads with replacement characters; reading never fails on bytes.</li>
 * </ul>
 */
public final class WatchtowerConf {

    private static final Pattern LINE = Pattern.compile("^[ \\t]*([A-Z][A-Z0-9_]*)[ \\t]*=(.*)$");
    private static final WatchtowerConf EMPTY = new WatchtowerConf(Map.of(), Map.of(), List.of());

    private final Map<String, String> values;
    /** Value text before quotes were stripped. LIST keys split this, so one quoted item keeps its comma. */
    private final Map<String, String> listText;
    private final List<String> ignored;

    private WatchtowerConf(Map<String, String> values, Map<String, String> listText, List<String> ignored) {
        this.values = values;
        this.listText = listText;
        this.ignored = ignored;
    }

    public static WatchtowerConf empty() {
        return EMPTY;
    }

    /** Reads the file. A missing file is an empty conf. Bad UTF-8 never throws. */
    public static WatchtowerConf read(Path confFile) throws IOException {
        if (confFile == null || !Files.isRegularFile(confFile)) {
            return EMPTY;
        }
        return parse(new String(Files.readAllBytes(confFile), StandardCharsets.UTF_8));
    }

    public static WatchtowerConf parse(String text) {
        if (text == null || text.isEmpty()) {
            return EMPTY;
        }
        if (text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        Map<String, String> values = new LinkedHashMap<>();
        Map<String, String> listText = new LinkedHashMap<>();
        List<String> ignored = new ArrayList<>();
        for (String raw : text.split("\r\n|\n|\r", -1)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            Matcher m = LINE.matcher(line);
            if (!m.matches()) {
                ignored.add(line);
                continue;
            }
            String value = m.group(2).strip();
            values.put(m.group(1), stripQuotes(value));
            listText.put(m.group(1), value);
        }
        return new WatchtowerConf(Collections.unmodifiableMap(values), Collections.unmodifiableMap(listText),
                Collections.unmodifiableList(ignored));
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            if ((first == '"' || first == '\'') && value.charAt(value.length() - 1) == first
                    && value.indexOf(first, 1) == value.length() - 1) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    /** Keys the file holds, with their text after quotes were stripped. Unmodifiable. */
    public Map<String, String> present() {
        return values;
    }

    /** Lines that were not blank, not comments and not KEY=VALUE. Unmodifiable. */
    public List<String> ignoredLines() {
        return ignored;
    }

    public Optional<String> raw(String key) {
        return Optional.ofNullable(values.get(key));
    }

    public ConfSource source(String key) {
        return values.containsKey(key) ? ConfSource.FILE : ConfSource.DEFAULT;
    }

    /** The file value, or the key's default when the key is not in the file. A blank value stays blank. */
    public String string(ConfKey key) {
        String v = values.get(key.name());
        return v != null ? v : key.defaultValue();
    }

    /**
     * Blank or bad text reads the default. The value is clamped to the key's range only for keys marked
     * {@link ConfKey#clampOnRead()}; every other key reads as written.
     */
    public int integer(ConfKey key) {
        requireType(key, ConfKey.Type.INT, "integer");
        int fallback = Integer.parseInt(key.defaultValue());
        String v = values.get(key.name());
        if (v == null || v.isBlank()) {
            return clampInt(key, fallback);
        }
        try {
            return clampInt(key, Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            return clampInt(key, fallback);
        }
    }

    /** Same rules as {@link #integer(ConfKey)}, for decimal numbers. */
    public double decimal(ConfKey key) {
        requireType(key, ConfKey.Type.DOUBLE, "decimal");
        double fallback = Double.parseDouble(key.defaultValue());
        String v = values.get(key.name());
        if (v == null || v.isBlank()) {
            return clampDouble(key, fallback);
        }
        try {
            double parsed = Double.parseDouble(v.trim());
            return clampDouble(key, Double.isFinite(parsed) ? parsed : fallback);
        } catch (NumberFormatException e) {
            return clampDouble(key, fallback);
        }
    }

    /**
     * Blank or absent reads the default. Otherwise {@code 1}, {@code true} and {@code yes} (any case) are true and
     * every other text is false. Spec 3.1 said an unknown word reads the default; every reader today reads false,
     * so a conf that works today keeps its values.
     */
    public boolean bool(ConfKey key) {
        String v = values.get(key.name());
        if (v == null || v.isBlank()) {
            return Boolean.parseBoolean(key.defaultValue());
        }
        String w = v.trim().toLowerCase(Locale.ROOT);
        return w.equals("1") || w.equals("true") || w.equals("yes");
    }

    /** Splits the value (or the default) with {@link ConfList#split(String)}. */
    public List<String> list(ConfKey key) {
        String v = listText.get(key.name());
        if (v == null) {
            v = key.defaultValue();
        } else if (v.length() >= 2 && v.charAt(0) == '\'') {
            v = stripQuotes(v);
        }
        return ConfList.split(v);
    }

    private static void requireType(ConfKey key, ConfKey.Type want, String accessor) {
        if (key.type() != want) {
            throw new IllegalArgumentException(accessor + "() needs a " + want + " key, but " + key.name() + " is "
                    + key.type());
        }
    }

    private static int clampInt(ConfKey key, int v) {
        if (!key.clampOnRead()) {
            return v;
        }
        long out = v;
        if (key.min() != null) {
            out = Math.max(out, (long) Math.ceil(key.min()));
        }
        if (key.max() != null) {
            out = Math.min(out, (long) Math.floor(key.max()));
        }
        return (int) out;
    }

    private static double clampDouble(ConfKey key, double v) {
        if (!key.clampOnRead()) {
            return v;
        }
        double out = v;
        if (key.min() != null) {
            out = Math.max(out, key.min());
        }
        if (key.max() != null) {
            out = Math.min(out, key.max());
        }
        return out;
    }
}
