package dev.mcstatus.watchtower.core.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseError;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parse TOML into a form field tree; apply value edits in-place (preserve layout/comments).
 * Loader-free — uses TomlJ (shaded at runtime in the core jar).
 */
public final class TomlFormModel {

    private static final Pattern KEY_LINE = Pattern.compile(
            "^\\s*([A-Za-z0-9_.-]+)\\s*=.*$");
    private static final Pattern ASSIGN = Pattern.compile(
            "^(\\s*)([A-Za-z0-9_.-]+)(\\s*=\\s*)(.*)$");
    private static final Pattern TABLE_HDR = Pattern.compile(
            "^\\s*\\[([^\\]]+)]\\s*(?:#.*)?$");

    private TomlFormModel() {
    }

    public record ParseResult(boolean formOk, JsonArray fields, List<String> warnings) {
    }

    public static ParseResult parse(String tomlText) {
        List<String> warnings = new ArrayList<>();
        if (tomlText == null) {
            warnings.add("empty");
            return new ParseResult(false, new JsonArray(), warnings);
        }
        String refusal = findRefusal(tomlText);
        if (refusal != null) {
            warnings.add("unsupported_structure: " + refusal);
            return new ParseResult(false, new JsonArray(), warnings);
        }
        TomlParseResult result = Toml.parse(tomlText);
        if (result.hasErrors()) {
            for (TomlParseError err : result.errors()) {
                warnings.add(err.toString());
            }
            return new ParseResult(false, new JsonArray(), warnings);
        }
        Meta hints = extractMeta(tomlText);
        try {
            JsonArray fields = new JsonArray();
            walkTable(result, "", "", fields, hints);
            return new ParseResult(true, fields, warnings);
        } catch (UnsupportedStructureException e) {
            warnings.add(e.getMessage() != null ? e.getMessage() : "unsupported_structure");
            return new ParseResult(false, new JsonArray(), warnings);
        }
    }


    /**
     * Patch leaf values into existing TOML text. Preserves comments, blanks, indentation,
     * key order, section layout and every line ending byte for byte. Only a line whose value the
     * admin changed is rewritten; its inline comment and the spacing before it are kept.
     * Unknown/new paths are not inserted. A file the form cannot round-trip is refused.
     * Empty original falls back to {@link #serialize}.
     */
    public static String applyValues(String originalToml, JsonArray fields) {
        if (fields == null) {
            throw new IllegalArgumentException("fields required");
        }
        Map<String, JsonElement> values = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        Map<String, String> raws = new LinkedHashMap<>();
        collectLeafValues(fields, values, kinds, raws);
        if (originalToml == null || originalToml.isEmpty()) {
            return serialize(fields);
        }
        ParseResult parsedOriginal = parse(originalToml);
        if (!parsedOriginal.formOk()) {
            throw new IllegalArgumentException("file cannot be edited with the form");
        }
        Map<String, JsonElement> originals = new LinkedHashMap<>();
        collectLeafValues(parsedOriginal.fields(), originals, new LinkedHashMap<>(), new LinkedHashMap<>());

        Matcher nl = LINE_BREAK.matcher(originalToml);
        StringBuilder out = new StringBuilder(originalToml.length() + 16);
        String currentTable = "";
        int pos = 0;
        while (true) {
            boolean more = nl.find();
            int lineEnd = more ? nl.start() : originalToml.length();
            String raw = originalToml.substring(pos, lineEnd);
            Matcher table = TABLE_HDR.matcher(raw);
            if (table.matches()) {
                currentTable = table.group(1).trim();
                out.append(raw);
            } else {
                out.append(patchLine(raw, currentTable, values, kinds, raws, originals));
            }
            if (!more) {
                break;
            }
            out.append(nl.group());
            pos = nl.end();
        }
        return out.toString();
    }

    private static String patchLine(
            String raw,
            String currentTable,
            Map<String, JsonElement> values,
            Map<String, String> kinds,
            Map<String, String> raws,
            Map<String, JsonElement> originals
    ) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("[")) {
            return raw;
        }
        Matcher assign = ASSIGN.matcher(raw);
        if (!assign.matches()) {
            return raw;
        }
        String key = assign.group(2);
        String path = currentTable.isEmpty() ? key : currentTable + "." + key;
        JsonElement next = values.get(path);
        if (next == null) {
            return raw;
        }
        String rhs = assign.group(4);
        int valueEnd = valueEnd(rhs);
        String oldText = rhs.substring(0, valueEnd);
        String typed = raws.get(path);
        JsonElement prev = originals.get(path);
        boolean unchanged = prev != null && jsonValuesEqual(prev, next)
                && (typed == null || typed.trim().equals(oldText));
        if (unchanged) {
            return raw;
        }
        return assign.group(1) + key + assign.group(3) + formatLeaf(kinds.get(path), next, typed)
                + rhs.substring(valueEnd);
    }

    /** End of the value text in a right-hand side: before trailing blanks and any inline comment. */
    private static int valueEnd(String rhs) {
        int i = 0;
        int n = rhs.length();
        int end = n;
        while (i < n) {
            char c = rhs.charAt(i);
            if (c == '"') {
                i = skipBasic(rhs, i);
            } else if (c == '\'') {
                int close = rhs.indexOf('\'', i + 1);
                i = close < 0 ? n : close + 1;
            } else if (c == '#') {
                end = i;
                break;
            } else {
                i++;
            }
        }
        while (end > 0 && (rhs.charAt(end - 1) == ' ' || rhs.charAt(end - 1) == '\t')) {
            end--;
        }
        return end;
    }

    private static int skipBasic(String s, int open) {
        int i = open + 1;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == '"') {
                return i + 1;
            } else {
                i++;
            }
        }
        return s.length();
    }

    private static final long MAX_SAFE = 9007199254740991L;
    private static final Pattern HEADER_OK = Pattern.compile("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*");
    private static final Pattern BARE_KEY = Pattern.compile("[A-Za-z0-9_-]+");
    // TOML 1.0 number grammar as tomlj parses it: no leading zeros, "_" only between digits.
    private static final String DEC_INT = "(?:0|[1-9](?:_?\\d)*)";
    private static final Pattern INT_TEXT = Pattern.compile("[+-]?" + DEC_INT);
    private static final Pattern RADIX_TEXT = Pattern.compile(
            "0x[0-9A-Fa-f](?:_?[0-9A-Fa-f])*|0o[0-7](?:_?[0-7])*|0b[01](?:_?[01])*");
    private static final Pattern FLOAT_TEXT = Pattern.compile(
            "[+-]?" + DEC_INT + "(?:\\.\\d(?:_?\\d)*(?:[eE][+-]?\\d(?:_?\\d)*)?|[eE][+-]?\\d(?:_?\\d)*)");
    private static final Pattern SPECIAL_TEXT = Pattern.compile("[+-]?(?:inf|nan)");
    private static final Pattern LINE_BREAK = Pattern.compile("\\r?\\n");

    /**
     * First shape the form cannot round-trip, or null. The names match the Desk form
     * (toml-form.ts) so both sides refuse the same files.
     */
    static String findRefusal(String text) {
        Set<String> headers = new HashSet<>();
        Set<String> keys = new HashSet<>();
        String table = "";
        for (String raw : text.split("\\r?\\n", -1)) {
            String t = raw.trim();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            if (t.startsWith("[[")) {
                return "array_of_tables";
            }
            if (t.startsWith("[")) {
                int close = t.indexOf(']');
                if (close < 0) {
                    continue;
                }
                String rest = t.substring(close + 1).trim();
                if (!rest.isEmpty() && !rest.startsWith("#")) {
                    continue;
                }
                String inner = t.substring(1, close).trim();
                if (!HEADER_OK.matcher(inner).matches()) {
                    return "dotted_header";
                }
                if (!headers.add(inner)) {
                    return "duplicate_key";
                }
                table = inner;
                continue;
            }
            int eq = t.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String key = t.substring(0, eq).trim();
            if (!BARE_KEY.matcher(key).matches()) {
                if (key.indexOf('.') >= 0 || key.indexOf('"') >= 0 || key.indexOf('\'') >= 0) {
                    return "dotted_header";
                }
                continue;
            }
            String path = table.isEmpty() ? key : table + "." + key;
            if (!keys.add(path)) {
                return "duplicate_key";
            }
            String shape = valueRefusal(t.substring(eq + 1));
            if (shape != null) {
                return shape;
            }
        }
        return null;
    }

    private static boolean tokenChar(char c) {
        return Character.isLetterOrDigit(c) || c == '+' || c == '-' || c == '_' || c == '.' || c == ':';
    }

    private static String valueRefusal(String rhs) {
        int n = rhs.length();
        int depth = 0;
        int i = 0;
        while (i < n) {
            char c = rhs.charAt(i);
            if (c == '"') {
                if (rhs.startsWith("\"\"\"", i)) {
                    return "multiline_string";
                }
                i = skipBasic(rhs, i);
            } else if (c == '\'') {
                if (rhs.startsWith("'''", i)) {
                    return "multiline_string";
                }
                int close = rhs.indexOf('\'', i + 1);
                i = close < 0 ? n : close + 1;
            } else if (c == '#') {
                break;
            } else if (c == '{') {
                return "inline_table";
            } else if (c == '[') {
                depth++;
                i++;
            } else if (c == ']') {
                depth--;
                i++;
            } else if (tokenChar(c)) {
                int start = i;
                while (i < n && tokenChar(rhs.charAt(i))) {
                    i++;
                }
                String token = rhs.substring(start, i);
                BigInteger big = intValue(token);
                if (big != null && big.abs().compareTo(BigInteger.valueOf(MAX_SAFE)) > 0) {
                    return "big_integer";
                }
            } else {
                i++;
            }
        }
        return depth > 0 ? "multiline_array" : null;
    }

    /** Value of a decimal, hex, octal or binary integer token; null when the token is not one. */
    private static BigInteger intValue(String token) {
        if (INT_TEXT.matcher(token).matches()) {
            return new BigInteger(token.replace("_", ""));
        }
        if (RADIX_TEXT.matcher(token).matches()) {
            int radix = token.charAt(1) == 'x' ? 16 : token.charAt(1) == 'o' ? 8 : 2;
            return new BigInteger(token.substring(2).replace("_", ""), radix);
        }
        return null;
    }

    /** True when the text is not an integer, or is beyond the safe-integer limit. */
    private static boolean tooBig(String intText) {
        BigInteger v = intValue(intText);
        return v == null || v.abs().compareTo(BigInteger.valueOf(MAX_SAFE)) > 0;
    }

    /** Text written for a changed leaf. A number keeps the text the admin typed. */
    private static String formatLeaf(String kind, JsonElement value, String typed) {
        if (!"integer".equals(kind) && !"number".equals(kind)) {
            return formatTomlValue(value);
        }
        boolean integer = "integer".equals(kind);
        if (typed != null) {
            String t = typed.trim();
            if (integer) {
                if (tooBig(t)) {
                    throw new IllegalArgumentException("invalid number");
                }
                return t;
            }
            if (INT_TEXT.matcher(t).matches()) {
                return t + ".0";
            }
            if (SPECIAL_TEXT.matcher(t).matches()) {
                return t;
            }
            if (!FLOAT_TEXT.matcher(t).matches() || !Double.isFinite(Double.parseDouble(t.replace("_", "")))) {
                throw new IllegalArgumentException("invalid number");
            }
            return t;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("invalid number");
        }
        if (integer) {
            double asDouble = value.getAsDouble();
            if (asDouble != Math.rint(asDouble)) {
                throw new IllegalArgumentException("invalid number");
            }
            long l = value.getAsLong();
            if (Math.abs(l) > MAX_SAFE) {
                throw new IllegalArgumentException("invalid number");
            }
            return Long.toString(l);
        }
        double d = value.getAsDouble();
        if (!Double.isFinite(d)) {
            throw new IllegalArgumentException("invalid number");
        }
        return Double.toString(d);
    }

    /** Clean rewrite from field tree. Prefer {@link #applyValues} when an original file exists. */
    public static String serialize(JsonArray fields) {
        if (fields == null) {
            throw new IllegalArgumentException("fields required");
        }
        StringBuilder sb = new StringBuilder();
        List<JsonObject> rootScalars = new ArrayList<>();
        List<JsonObject> tables = new ArrayList<>();
        for (JsonElement el : fields) {
            if (!el.isJsonObject()) {
                throw new IllegalArgumentException("invalid field");
            }
            JsonObject o = el.getAsJsonObject();
            String kind = o.get("kind").getAsString();
            if ("table".equals(kind)) {
                tables.add(o);
            } else {
                rootScalars.add(o);
            }
        }
        for (JsonObject leaf : rootScalars) {
            writeLeaf(sb, leaf, 0);
        }
        if (!rootScalars.isEmpty() && !tables.isEmpty()) {
            sb.append('\n');
        }
        for (int i = 0; i < tables.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            writeTable(sb, tables.get(i), tables.get(i).get("path").getAsString());
        }
        return sb.toString();
    }

    /** What the comments above one setting say. Every part is optional. */
    static final class Info {
        final List<String> comment = new ArrayList<>();
        String defaultText;
        String rangeText;
        List<String> allowed;
        final List<String> legacy = new ArrayList<>();
    }

    /** Per-setting notes plus the comment above each section. */
    static final class Meta {
        final Map<String, Info> leaves = new LinkedHashMap<>();
        final Map<String, String> sections = new LinkedHashMap<>();
    }

    private static final Pattern NUM = Pattern.compile("[+-]?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");
    private static final Pattern RANGE_BOTH = Pattern.compile("^(" + NUM.pattern() + ")\\s*~\\s*(" + NUM.pattern() + ")$");
    private static final Pattern RANGE_ONE = Pattern.compile("^(>=|<=|>|<)\\s*(" + NUM.pattern() + ")$");

    static Meta extractMeta(String tomlText) {
        Meta meta = new Meta();
        if (tomlText == null || tomlText.isBlank()) {
            return meta;
        }
        String currentTable = "";
        Info pending = new Info();
        int arrayDepth = 0;
        for (String raw : tomlText.split("\\R", -1)) {
            String trimmed = raw.trim();
            if (arrayDepth > 0) {
                // Inside a multi-line array: its lines are values, whatever they start with.
                arrayDepth = Math.max(0, arrayDepth + bracketDelta(trimmed));
                continue;
            }
            if (trimmed.startsWith("[")) {
                String inner = headerName(trimmed);
                if (!pending.comment.isEmpty()) {
                    meta.sections.put(inner, String.join("\n", pending.comment));
                }
                pending = new Info();
                currentTable = inner;
                continue;
            }
            if (trimmed.startsWith("#")) {
                String body = trimmed.substring(1).trim();
                String lower = body.toLowerCase(Locale.ROOT);
                if (lower.startsWith("default:")) {
                    pending.defaultText = body.substring(8).trim();
                    pending.legacy.add(body);
                } else if (lower.startsWith("range:")) {
                    pending.rangeText = body.substring(6).trim();
                    pending.legacy.add(body);
                } else if (lower.startsWith("allowed values:")) {
                    List<String> vals = new ArrayList<>();
                    for (String part : body.substring(15).split(",")) {
                        String v = part.trim();
                        if (!v.isEmpty()) {
                            vals.add(v);
                        }
                    }
                    pending.allowed = vals;
                } else if (!body.isEmpty() && !body.matches("\\.+")) {
                    pending.comment.add(body);
                }
                continue;
            }
            if (trimmed.isEmpty()) {
                pending = new Info();
                continue;
            }
            Matcher m = KEY_LINE.matcher(raw);
            if (m.matches()) {
                String key = m.group(1);
                String path = currentTable.isEmpty() ? key : currentTable + "." + key;
                meta.leaves.put(path, pending);
                arrayDepth = Math.max(0, bracketDelta(raw));
            }
            pending = new Info();
        }
        return meta;
    }

    /** The table name of a header line: what sits between the brackets, cut at the first closing one outside quotes. */
    private static String headerName(String line) {
        int start = 0;
        while (start < line.length() && line.charAt(start) == '[') {
            start++;
        }
        char quote = 0;
        int end = line.length();
        for (int i = start; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == ']') {
                end = i;
                break;
            }
        }
        return line.substring(start, end).trim();
    }

    /** Opening minus closing brackets on a line, ignoring quoted text and anything after a comment mark. */
    private static int bracketDelta(String line) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '#') {
                break;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            }
        }
        return depth;
    }

    private static JsonObject rangeJson(String text) {
        JsonObject r = new JsonObject();
        r.addProperty("text", text);
        Matcher both = RANGE_BOTH.matcher(text);
        if (both.matches()) {
            r.addProperty("min", both.group(1));
            r.addProperty("max", both.group(2));
            return r;
        }
        Matcher one = RANGE_ONE.matcher(text);
        if (one.matches()) {
            String op = one.group(1);
            if (op.startsWith(">")) {
                r.addProperty("min", one.group(2));
                if (op.length() == 1) {
                    r.addProperty("min_open", true);
                }
            } else {
                r.addProperty("max", one.group(2));
                if (op.length() == 1) {
                    r.addProperty("max_open", true);
                }
            }
        }
        return r;
    }

    private static void addInfo(JsonObject node, Info info) {
        if (info == null) {
            return;
        }
        if (!info.legacy.isEmpty()) {
            node.addProperty("hint", String.join(" · ", info.legacy));
        }
        if (!info.comment.isEmpty()) {
            node.addProperty("comment", String.join("\n", info.comment));
        }
        if (info.defaultText != null && !info.defaultText.isEmpty()) {
            node.addProperty("default", info.defaultText);
        }
        if (info.rangeText != null && !info.rangeText.isEmpty()) {
            node.add("range", rangeJson(info.rangeText));
        }
        if (info.allowed != null && !info.allowed.isEmpty()) {
            JsonArray a = new JsonArray();
            info.allowed.forEach(a::add);
            node.add("allowed", a);
        }
    }


    private static void collectLeafValues(
            JsonArray fields,
            Map<String, JsonElement> out,
            Map<String, String> kinds,
            Map<String, String> raws
    ) {
        for (JsonElement el : fields) {
            if (!el.isJsonObject()) {
                throw new IllegalArgumentException("invalid field");
            }
            JsonObject o = el.getAsJsonObject();
            if (!o.has("kind") || !o.has("path")) {
                throw new IllegalArgumentException("invalid field");
            }
            String kind = o.get("kind").getAsString();
            if ("table".equals(kind)) {
                JsonArray children = o.getAsJsonArray("children");
                if (children != null) {
                    collectLeafValues(children, out, kinds, raws);
                }
                continue;
            }
            switch (kind) {
                case "bool", "integer", "number", "string", "array" -> {
                    if (!o.has("value")) {
                        throw new IllegalArgumentException("invalid field");
                    }
                    String path = o.get("path").getAsString();
                    out.put(path, o.get("value"));
                    kinds.put(path, kind);
                    JsonElement raw = o.get("raw");
                    if (raw != null && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString()) {
                        raws.put(path, raw.getAsString());
                    }
                }
                default -> throw new IllegalArgumentException("invalid field kind: " + kind);
            }
        }
    }

    private static boolean jsonValuesEqual(JsonElement a, JsonElement b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.isJsonPrimitive() && b.isJsonPrimitive()) {
            JsonPrimitive pa = a.getAsJsonPrimitive();
            JsonPrimitive pb = b.getAsJsonPrimitive();
            if (pa.isBoolean() && pb.isBoolean()) {
                return pa.getAsBoolean() == pb.getAsBoolean();
            }
            if (pa.isString() && pb.isString()) {
                return pa.getAsString().equals(pb.getAsString());
            }
            if (pa.isNumber() && pb.isNumber()) {
                return Double.compare(pa.getAsDouble(), pb.getAsDouble()) == 0;
            }
            return false;
        }
        if (a.isJsonArray() && b.isJsonArray()) {
            JsonArray aa = a.getAsJsonArray();
            JsonArray bb = b.getAsJsonArray();
            if (aa.size() != bb.size()) {
                return false;
            }
            for (int i = 0; i < aa.size(); i++) {
                if (!jsonValuesEqual(aa.get(i), bb.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return a.equals(b);
    }

    private static String formatTomlValue(JsonElement value) {
        StringBuilder sb = new StringBuilder();
        appendValue(sb, value);
        return sb.toString();
    }

    private static void walkTable(
            TomlTable table,
            String sectionPath,
            String sectionKey,
            JsonArray out,
            Meta hints
    ) {
        for (String key : table.keySet()) {
            String dotted = sectionPath.isEmpty() ? key : sectionPath + "." + key;
            if (table.isTable(key)) {
                TomlTable child = table.getTable(key);
                JsonObject node = new JsonObject();
                node.addProperty("kind", "table");
                node.addProperty("key", key);
                node.addProperty("path", dotted);
                node.addProperty("section", sectionPath);
                String sectionComment = hints.sections.get(dotted);
                if (sectionComment != null) {
                    node.addProperty("comment", sectionComment);
                }
                JsonArray children = new JsonArray();
                walkTable(child, dotted, key, children, hints);
                node.add("children", children);
                out.add(node);
            } else if (table.isArray(key)) {
                TomlArray arr = table.getArray(key);
                out.add(leaf(key, dotted, sectionPath, arrayToJson(arr), hints));
            } else if (table.isBoolean(key)) {
                out.add(leaf(key, dotted, sectionPath, new JsonPrimitive(Boolean.TRUE.equals(table.getBoolean(key))), hints));
            } else if (table.isLong(key)) {
                out.add(leaf(key, dotted, sectionPath, new JsonPrimitive(table.getLong(key)), "integer", hints));
            } else if (table.isDouble(key)) {
                out.add(leaf(key, dotted, sectionPath, doubleValue(table.getDouble(key)), "number", hints));
            } else if (table.isString(key)) {
                out.add(leaf(key, dotted, sectionPath, new JsonPrimitive(table.getString(key)), hints));
            } else {
                throw new UnsupportedStructureException("unsupported_structure: value at " + dotted);
            }
        }
    }

    /** A float the Desk cannot carry as a JSON number (inf, nan) travels as opaque text. */
    private static JsonPrimitive doubleValue(double d) {
        if (Double.isNaN(d)) {
            return new JsonPrimitive("nan");
        }
        if (Double.isInfinite(d)) {
            return new JsonPrimitive(d > 0 ? "inf" : "-inf");
        }
        return new JsonPrimitive(d);
    }

    private static JsonArray arrayToJson(TomlArray arr) {
        JsonArray out = new JsonArray();
        for (int i = 0; i < arr.size(); i++) {
            Object v = arr.get(i);
            if (v instanceof Boolean b) {
                out.add(b);
            } else if (v instanceof Long l) {
                out.add(l);
            } else if (v instanceof Integer n) {
                out.add(n.longValue());
            } else if (v instanceof Double d) {
                if (!Double.isFinite(d)) {
                    throw new UnsupportedStructureException("unsupported_structure: array element");
                }
                out.add(d);
            } else if (v instanceof Float f) {
                if (!Float.isFinite(f)) {
                    throw new UnsupportedStructureException("unsupported_structure: array element");
                }
                out.add(f.doubleValue());
            } else if (v instanceof String s) {
                out.add(s);
            } else if (v instanceof TomlArray nested) {
                out.add(arrayToJson(nested));
            } else if (v instanceof TomlTable) {
                throw new UnsupportedStructureException("unsupported_structure: array of tables");
            } else {
                throw new UnsupportedStructureException("unsupported_structure: array element");
            }
        }
        return out;
    }

    private static JsonObject leaf(
            String key,
            String path,
            String section,
            JsonElement value,
            Meta hints
    ) {
        String kind;
        if (value.isJsonArray()) {
            kind = "array";
        } else if (value.isJsonPrimitive()) {
            JsonPrimitive p = value.getAsJsonPrimitive();
            if (p.isBoolean()) {
                kind = "bool";
            } else if (p.isNumber()) {
                kind = "number";
            } else {
                kind = "string";
            }
        } else {
            kind = "string";
        }
        return leaf(key, path, section, value, kind, hints);
    }

    private static JsonObject leaf(
            String key,
            String path,
            String section,
            JsonElement value,
            String kind,
            Meta hints
    ) {
        JsonObject node = new JsonObject();
        node.addProperty("kind", kind);
        node.addProperty("key", key);
        node.addProperty("path", path);
        node.addProperty("section", section != null ? section : "");
        node.add("value", value);
        addInfo(node, hints.leaves.get(path));
        return node;
    }

    private static void writeTable(StringBuilder sb, JsonObject table, String dottedPath) {
        sb.append('[').append(dottedPath).append("]\n");
        JsonArray children = table.getAsJsonArray("children");
        if (children == null) {
            return;
        }
        List<JsonObject> nested = new ArrayList<>();
        for (JsonElement el : children) {
            JsonObject child = el.getAsJsonObject();
            if ("table".equals(child.get("kind").getAsString())) {
                nested.add(child);
            } else {
                writeLeaf(sb, child, 0);
            }
        }
        for (JsonObject n : nested) {
            sb.append('\n');
            writeTable(sb, n, n.get("path").getAsString());
        }
    }

    private static void writeLeaf(StringBuilder sb, JsonObject leaf, int indent) {
        if (!leaf.has("kind") || !leaf.has("key") || !leaf.has("value")) {
            throw new IllegalArgumentException("invalid field");
        }
        String kind = leaf.get("kind").getAsString();
        switch (kind) {
            case "bool", "integer", "number", "string", "array" -> {
                // ok
            }
            default -> throw new IllegalArgumentException("invalid field kind: " + kind);
        }
        String key = leaf.get("key").getAsString();
        sb.append("  ".repeat(Math.max(0, indent)));
        sb.append(key).append(" = ");
        appendValue(sb, leaf.get("value"));
        sb.append('\n');
    }

    private static void appendValue(StringBuilder sb, JsonElement value) {
        if (value == null || value.isJsonNull()) {
            sb.append("\"\"");
            return;
        }
        if (value.isJsonPrimitive()) {
            JsonPrimitive p = value.getAsJsonPrimitive();
            if (p.isBoolean()) {
                sb.append(p.getAsBoolean());
            } else if (p.isNumber()) {
                Number n = p.getAsNumber();
                if (n instanceof Double || n instanceof Float || p.getAsString().contains(".")) {
                    sb.append(p.getAsDouble());
                } else {
                    sb.append(p.getAsLong());
                }
            } else {
                sb.append('"').append(escapeToml(p.getAsString())).append('"');
            }
            return;
        }
        if (value.isJsonArray()) {
            sb.append('[');
            JsonArray arr = value.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                appendValue(sb, arr.get(i));
            }
            sb.append(']');
            return;
        }
        throw new IllegalArgumentException("cannot serialize value");
    }

    private static String escapeToml(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7f) {
                        sb.append(String.format("\\u%04X", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static final class UnsupportedStructureException extends RuntimeException {
        UnsupportedStructureException(String message) {
            super(message);
        }
    }
}
