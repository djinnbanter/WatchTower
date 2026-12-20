package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.util.Times;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fills the placeholders in rule text.
 *
 * <p>{@code {fact}} inserts a fact. {@code {fact:fmt}} formats it. Formats: {@code int}, {@code 1dp},
 * {@code 2dp}, {@code pct} (a fraction, 0.25 gives 25%), {@code bytes} (units of 1024: B, KB, MB, GB, TB, one
 * decimal), {@code duration} (milliseconds, for example 1m 30s), {@code time} (HH:mm:ss UTC, from epoch
 * milliseconds) and {@code date} (yyyy-MM-dd, UTC). {@code {count:plural:crash:crashes}} gives "1 crash" or
 * "3 crashes". Digits never depend on the machine's language. A fact with no value shows
 * {@code unknown} and adds one diagnostic.
 */
public final class TextFormatter {

    /** The shown word for a missing value. */
    static final String UNKNOWN = "unknown";

    static final List<String> FORMATS = List.of("int", "1dp", "2dp", "pct", "bytes", "duration", "time", "date");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z][a-z0-9_.]*)(?::([^{}]*))?\\}");
    private static final String[] BYTE_UNITS = {"B", "KB", "MB", "GB", "TB"};
    private static final BigDecimal K = BigDecimal.valueOf(1024);
    private static final DateTimeFormatter TIME = Times.pattern("HH:mm:ss");
    private static final DateTimeFormatter DATE = Times.pattern("yyyy-MM-dd");

    private TextFormatter() {}

    /** Fills the placeholders of one template. Missing values show "unknown". */
    public static String format(String template, Facts facts, Locale words) {
        return format(template, facts, words, new ArrayList<>());
    }

    /**
     * Same, for plain values by name. A missing or null value shows "unknown". Numbers never follow
     * {@code words}: they are formatted with fixed rules (see the class note).
     */
    public static String format(String template, Map<String, Object> values, Locale words) {
        return format(template, name -> values == null ? null : values.get(name), new ArrayList<>());
    }

    static String format(String template, Facts facts, Locale words, List<Diagnostic> out) {
        return format(template, name -> facts.get(name).orElse(null), out);
    }

    private static String format(String template, Function<String, Object> lookup, List<Diagnostic> out) {
        if (template == null || template.isEmpty() || template.indexOf('{') < 0) {
            return template == null ? "" : template;
        }
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            String spec = m.group(2);
            m.appendReplacement(sb, Matcher.quoteReplacement(render(name, spec, lookup.apply(name), out)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * Problems with the placeholders of one template, in plain words: a format that does not exist or a
     * plural that does not have exactly a singular and a plural word. Empty when the template is fine.
     */
    static List<String> problems(String template) {
        List<String> found = new ArrayList<>();
        if (template == null || template.indexOf('{') < 0) {
            return found;
        }
        Matcher m = PLACEHOLDER.matcher(template);
        while (m.find()) {
            String spec = m.group(2);
            if (spec == null) {
                continue;
            }
            if (spec.equals("plural") || spec.startsWith("plural:")) {
                String[] words = spec.split(":", -1);
                if (words.length != 3 || words[1].isEmpty() || words[2].isEmpty()) {
                    found.add("{" + m.group(1) + ":" + spec + "} needs two words, for example {"
                            + m.group(1) + ":plural:crash:crashes}.");
                }
            } else if (!FORMATS.contains(spec)) {
                found.add("Unknown format '" + spec + "' in {" + m.group(1) + ":" + spec + "}. Use one of: "
                        + String.join(", ", FORMATS) + ", or plural:one:many.");
            }
        }
        return found;
    }

    /** Every fact name a template mentions, in order, repeats included. */
    static List<String> names(String template) {
        List<String> found = new ArrayList<>();
        if (template == null || template.indexOf('{') < 0) {
            return found;
        }
        Matcher m = PLACEHOLDER.matcher(template);
        while (m.find()) {
            found.add(m.group(1));
        }
        return found;
    }

    // ------------------------------------------------------------------ one placeholder

    private static String render(String name, String spec, Object v, List<Diagnostic> out) {
        if (v == null) {
            out.add(new Diagnostic(Level.WARNING, "", 0, null,
                    "The text uses {" + name + "} but that fact has no value, so it shows '" + UNKNOWN + "'."));
            return UNKNOWN;
        }
        if (spec == null) {
            return plain(v);
        }
        if (spec.startsWith("plural:")) {
            String[] w = spec.split(":", -1);
            if (v instanceof Number n && w.length == 3) {
                BigDecimal d = decimal(n);
                String count = d.setScale(0, RoundingMode.HALF_UP).toPlainString();
                return count + " " + (d.compareTo(BigDecimal.ONE) == 0 ? w[1] : w[2]);
            }
            return cannot(name, spec, v, out);
        }
        if (!(v instanceof Number n)) {
            return cannot(name, spec, v, out);
        }
        BigDecimal d = decimal(n);
        return switch (spec) {
            case "int" -> d.setScale(0, RoundingMode.HALF_UP).toPlainString();
            case "1dp" -> d.setScale(1, RoundingMode.HALF_UP).toPlainString();
            case "2dp" -> d.setScale(2, RoundingMode.HALF_UP).toPlainString();
            case "pct" -> d.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).toPlainString() + "%";
            case "bytes" -> bytes(d);
            case "duration" -> duration(d.setScale(0, RoundingMode.HALF_UP).longValue());
            case "time" -> TIME.format(Instant.ofEpochMilli(d.setScale(0, RoundingMode.HALF_UP).longValue())
                    .atZone(ZoneOffset.UTC)) + " UTC";
            case "date" -> DATE.format(Instant.ofEpochMilli(d.setScale(0, RoundingMode.HALF_UP).longValue())
                    .atZone(ZoneOffset.UTC));
            default -> cannot(name, spec, v, out);
        };
    }

    private static String cannot(String name, String spec, Object v, List<Diagnostic> out) {
        out.add(new Diagnostic(Level.WARNING, "", 0, null,
                "The text uses {" + name + ":" + spec + "} but that fact is not a number, so it shows '"
                        + UNKNOWN + "'."));
        return UNKNOWN;
    }

    // ------------------------------------------------------------------ values

    private static String plain(Object v) {
        if (v instanceof String s) {
            return s;
        }
        if (v instanceof Boolean b) {
            return b ? "yes" : "no";
        }
        if (v instanceof Number n) {
            return Finding.number(n);
        }
        if (v instanceof List<?> l) {
            List<String> parts = new ArrayList<>();
            l.forEach(x -> parts.add(plain(x)));
            return String.join(", ", parts);
        }
        return String.valueOf(v);
    }

    private static BigDecimal decimal(Number n) {
        if (n instanceof BigDecimal b) {
            return b;
        }
        if (n instanceof BigInteger bi) {
            return new BigDecimal(bi);
        }
        if (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte) {
            return BigDecimal.valueOf(n.longValue());
        }
        if (n instanceof Float f) {
            return new BigDecimal(Float.toString(f));
        }
        return new BigDecimal(Double.toString(n.doubleValue()));
    }

    private static String bytes(BigDecimal value) {
        BigDecimal v = value.abs();
        int unit = 0;
        while (v.compareTo(K) >= 0 && unit < BYTE_UNITS.length - 1) {
            v = v.divide(K, 12, RoundingMode.HALF_UP);
            unit++;
        }
        String sign = value.signum() < 0 ? "-" : "";
        if (unit == 0) {
            return sign + v.setScale(0, RoundingMode.HALF_UP).toPlainString() + " B";
        }
        BigDecimal r = v.setScale(1, RoundingMode.HALF_UP);
        if (r.compareTo(K) >= 0 && unit < BYTE_UNITS.length - 1) {
            r = r.divide(K, 12, RoundingMode.HALF_UP).setScale(1, RoundingMode.HALF_UP);
            unit++;
        }
        return sign + r.toPlainString() + " " + BYTE_UNITS[unit];
    }

    private static String duration(long ms) {
        String sign = ms < 0 ? "-" : "";
        long abs = Math.abs(ms);
        if (abs < 1000) {
            return sign + abs + " ms";
        }
        long total = abs / 1000;
        long days = total / 86400;
        long hours = total % 86400 / 3600;
        long minutes = total % 3600 / 60;
        long seconds = total % 60;
        List<String> parts = new ArrayList<>();
        if (days > 0) {
            parts.add(days + "d");
        }
        if (hours > 0) {
            parts.add(hours + "h");
        }
        if (minutes > 0) {
            parts.add(minutes + "m");
        }
        if (seconds > 0) {
            parts.add(seconds + "s");
        }
        return sign + String.join(" ", parts);
    }
}
