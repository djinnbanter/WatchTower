package dev.mcstatus.watchtower.core.rulebook;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One rule that matched. {@code result} holds the page-specific answer (severity, mod, key suffix and so
 * on) with any {@code from/fallback} already worked out. {@code data} holds the fact copied by
 * {@code data.copy}. {@code matchedFacts} holds each fact a test read, as text capped at 200 characters.
 */
public record Finding(String ruleId, String showsOn, int priority, Map<String, Object> result, Text text,
                      Map<String, Object> data, Source source, String rulebookVersion,
                      Map<String, String> matchedFacts, boolean summaryUsesRawText) {

    /** The usual form: the sentence does not read raw crash or log text. */
    public Finding(String ruleId, String showsOn, int priority, Map<String, Object> result, Text text,
                   Map<String, Object> data, Source source, String rulebookVersion,
                   Map<String, String> matchedFacts) {
        this(ruleId, showsOn, priority, result, text, data, source, rulebookVersion, matchedFacts, false);
    }

    public Finding {
        result = result == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(result));
        data = data == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(data));
        matchedFacts = matchedFacts == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(matchedFacts));
        rulebookVersion = rulebookVersion == null ? "" : rulebookVersion;
    }

    /**
     * One JSON text for a list of findings, the same bytes on every machine and in the JavaScript
     * twin. Object keys are sorted by UTF-16 code unit and there is no white space. Whole numbers are
     * written as integers and other numbers as the shortest decimal that reads back the same. Quote,
     * backslash, new line, carriage return and tab use short escapes, other control characters use
     * {@code \}u00XX, and every other character is written as it is.
     */
    public static String canonicalJson(List<Finding> findings) {
        StringBuilder sb = new StringBuilder();
        List<Object> list = new java.util.ArrayList<>();
        for (Finding f : findings) {
            list.add(f.asMap());
        }
        write(sb, list, 0);
        return sb.toString();
    }

    private Map<String, Object> asMap() {
        Map<String, Object> m = new TreeMap<>();
        m.put("ruleId", ruleId);
        m.put("showsOn", showsOn);
        m.put("priority", priority);
        m.put("result", result);
        Map<String, Object> t = new TreeMap<>();
        t.put("title", text == null ? "" : text.title());
        t.put("summary", text == null ? "" : text.summary());
        t.put("detail", text == null ? "" : text.detail());
        t.put("fixSteps", text == null ? List.of() : text.fixSteps());
        m.put("text", t);
        m.put("data", data);
        m.put("source", source == null ? "" : source.name());
        m.put("rulebookVersion", rulebookVersion);
        m.put("matchedFacts", matchedFacts);
        return m;
    }

    // ------------------------------------------------------------------ writer

    private static void write(StringBuilder sb, Object v, int depth) {
        if (depth > 60) {
            throw new IllegalArgumentException("A finding is nested too deeply to write.");
        }
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String s) {
            string(sb, s);
        } else if (v instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (v instanceof Number n) {
            sb.append(number(n));
        } else if (v instanceof Enum<?> e) {
            string(sb, e.name());
        } else if (v instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((k, val) -> sorted.put(String.valueOf(k), val));
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : sorted.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                string(sb, e.getKey());
                sb.append(':');
                write(sb, e.getValue(), depth + 1);
            }
            sb.append('}');
        } else if (v instanceof Iterable<?> it) {
            sb.append('[');
            boolean first = true;
            for (Object o : it) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                write(sb, o, depth + 1);
            }
            sb.append(']');
        } else {
            string(sb, String.valueOf(v));
        }
    }

    /** Whole numbers as integers, others as the shortest decimal that reads back the same. */
    static String number(Number n) {
        if (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte) {
            return Long.toString(n.longValue());
        }
        if (n instanceof BigInteger bi) {
            return bi.toString();
        }
        BigDecimal bd;
        if (n instanceof BigDecimal b) {
            bd = b;
        } else if (n instanceof Float f) {
            if (!Float.isFinite(f)) {
                return "null";
            }
            bd = new BigDecimal(Float.toString(f));
        } else {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                return "null";
            }
            bd = new BigDecimal(Double.toString(d));
        }
        if (bd.signum() == 0) {
            return "0";
        }
        bd = bd.stripTrailingZeros();
        return bd.scale() <= 0 ? bd.toBigIntegerExact().toString() : bd.toPlainString();
    }

    private static void string(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
