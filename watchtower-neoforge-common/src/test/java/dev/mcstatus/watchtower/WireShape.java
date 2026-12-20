package dev.mcstatus.watchtower;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The shape of one JSON answer: every field path the answer holds and the JSON types seen there (R45, D18 format).
 *
 * <p>Paths use {@code .} between object keys, {@code []} for array items and {@code {*}} for the value of a map
 * (an object whose keys are data: mod ids, player names, file names). The root sits at the empty path; a
 * top-level array answer has its items at {@code []}. A field is optional when one recorded answer has the
 * object that would hold it but not the field. A missing array item or map value says nothing: the list or map
 * was only empty.
 */
final class WireShape {

    /** The JSON types in the order the shape files list them. */
    static final List<String> TYPE_ORDER = List.of("string", "number", "boolean", "object", "array", "null");
    static final Comparator<String> BY_TYPE = Comparator.comparingInt(TYPE_ORDER::indexOf);
    static final String MAP = "{*}";
    static final String ITEMS = "[]";
    /** More keys than this makes an object a map (spec 3.1). */
    static final int MAP_KEY_LIMIT = 32;

    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{12}");

    /** The types seen at one path, and whether some answer had the parent object without it. */
    record Field(SortedSet<String> types, boolean optional) {
        Field {
            TreeSet<String> copy = new TreeSet<>(BY_TYPE);
            copy.addAll(types);
            types = Collections.unmodifiableSortedSet(copy);
        }

        static Field of(String type) {
            return new Field(new TreeSet<>(List.of(type)), false);
        }

        Field union(Field other, boolean optionalNow) {
            TreeSet<String> all = new TreeSet<>(BY_TYPE);
            all.addAll(types);
            all.addAll(other.types);
            return new Field(all, optional || other.optional || optionalNow);
        }

        Field asOptional() {
            return optional ? this : new Field(types, true);
        }
    }

    /** Every path, the root ({@code ""}) included. */
    private final SortedMap<String, Field> paths;

    private WireShape(SortedMap<String, Field> paths) {
        this.paths = Collections.unmodifiableSortedMap(paths);
    }

    /**
     * Records the shape of {@code root}. {@code forcedMaps} holds the map blocks from {@code maps.txt}: an entry
     * names a path (written as the shape writes it) or the tail of one after a {@code .}.
     */
    static WireShape of(JsonElement root, Set<String> forcedMaps) {
        return of(root, forcedMaps, Set.of());
    }

    /**
     * As above, with {@code notMaps}: exact paths ({@code ""} is the root) from {@code not-maps.txt} that stay
     * objects with typed keys even past {@link #MAP_KEY_LIMIT} keys (ruling D19).
     */
    static WireShape of(JsonElement root, Set<String> forcedMaps, Set<String> notMaps) {
        return walk("", root, new Rules(forcedMaps, notMaps));
    }

    /** Which objects are maps: {@code maps.txt} entries force one, {@code not-maps.txt} paths lift the key limit. */
    private record Rules(Set<String> forcedMaps, Set<String> notMaps) {
    }

    /** The two shapes as one: types are joined, and a field that one side's parent object lacks is optional. */
    static WireShape merge(WireShape a, WireShape b) {
        TreeMap<String, Field> out = new TreeMap<>();
        TreeSet<String> all = new TreeSet<>(a.paths.keySet());
        all.addAll(b.paths.keySet());
        for (String path : all) {
            Field fa = a.paths.get(path);
            Field fb = b.paths.get(path);
            if (fa != null && fb != null) {
                out.put(path, fa.union(fb, false));
            } else if (fa != null) {
                out.put(path, b.holdsParentObject(path) ? fa.asOptional() : fa);
            } else {
                out.put(path, a.holdsParentObject(path) ? fb.asOptional() : fb);
            }
        }
        return new WireShape(out);
    }

    /** The recorded fields, root left out. */
    SortedMap<String, Field> fields() {
        TreeMap<String, Field> out = new TreeMap<>(paths);
        out.remove("");
        return Collections.unmodifiableSortedMap(out);
    }

    boolean rootIsArray() {
        Field root = paths.get("");
        return root != null && root.types().contains("array") && !root.types().contains("object");
    }

    /**
     * The object keys the shape names: each path part with its {@code []} marks taken off. Map values
     * ({@code {*}}) are not keys.
     */
    SortedSet<String> keys() {
        TreeSet<String> out = new TreeSet<>();
        for (String path : paths.keySet()) {
            if (path.isEmpty()) {
                continue;
            }
            for (String part : path.split("\\.", -1)) {
                String base = part;
                while (base.endsWith(ITEMS)) {
                    base = base.substring(0, base.length() - ITEMS.length());
                }
                if (!base.isEmpty() && !MAP.equals(base)) {
                    out.add(base);
                }
            }
        }
        return out;
    }

    /** The D18 shape file for {@code route}: {@code {route, root?, fields}}. */
    JsonObject toJson(String route) {
        JsonObject out = new JsonObject();
        out.addProperty("route", route);
        if (rootIsArray()) {
            out.addProperty("root", "array");
        }
        JsonObject fields = new JsonObject();
        for (Map.Entry<String, Field> e : fields().entrySet()) {
            JsonArray types = new JsonArray();
            e.getValue().types().forEach(types::add);
            if (e.getValue().optional()) {
                JsonObject entry = new JsonObject();
                entry.add("types", types);
                entry.addProperty("optional", true);
                fields.add(e.getKey(), entry);
            } else {
                fields.add(e.getKey(), types);
            }
        }
        out.add("fields", fields);
        return out;
    }

    /** Reads a D18 shape file back. */
    static WireShape fromJson(JsonObject doc) {
        TreeMap<String, Field> out = new TreeMap<>();
        boolean array = doc.has("root") && "array".equals(doc.get("root").getAsString());
        out.put("", Field.of(array ? "array" : "object"));
        for (Map.Entry<String, JsonElement> e : doc.getAsJsonObject("fields").entrySet()) {
            JsonElement raw = e.getValue();
            JsonArray types;
            boolean optional = false;
            if (raw.isJsonArray()) {
                types = raw.getAsJsonArray();
            } else {
                JsonObject entry = raw.getAsJsonObject();
                types = entry.getAsJsonArray("types");
                optional = entry.has("optional") && entry.get("optional").getAsBoolean();
            }
            TreeSet<String> set = new TreeSet<>(BY_TYPE);
            for (JsonElement t : types) {
                set.add(t.getAsString());
            }
            out.put(e.getKey(), new Field(set, optional));
        }
        return new WireShape(out);
    }

    /** One line per path that differs: {@code path: was X, now Y}. Empty when the shapes match. */
    static List<String> diff(WireShape was, WireShape now) {
        List<String> lines = new ArrayList<>();
        if (was.rootIsArray() != now.rootIsArray()) {
            lines.add("(root): was " + (was.rootIsArray() ? "array" : "object")
                    + ", now " + (now.rootIsArray() ? "array" : "object"));
        }
        TreeSet<String> all = new TreeSet<>(was.fields().keySet());
        all.addAll(now.fields().keySet());
        for (String path : all) {
            Field a = was.paths.get(path);
            Field b = now.paths.get(path);
            if (a == null || b == null || !a.equals(b)) {
                lines.add(path + ": was " + describe(a) + ", now " + describe(b));
            }
        }
        return lines;
    }

    private static String describe(Field f) {
        if (f == null) {
            return "absent";
        }
        return f.types() + (f.optional() ? " optional" : "");
    }

    /** True when a key holds data, not a field name: a path, a namespaced id, a number, a uuid. */
    static boolean idLike(String key) {
        if (key.isEmpty()) {
            return true;
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '.' || c == ':' || c == '/' || c == '\\' || Character.isWhitespace(c)) {
                return true;
            }
        }
        return key.chars().allMatch(Character::isDigit) || UUID.matcher(key).matches();
    }

    /** True when a key cannot be written as a path part (D18a): it holds {@code .}, ends {@code []} or is {@code {*}}. */
    static boolean unsafeKey(String key) {
        return key.isEmpty() || key.contains(".") || key.endsWith(ITEMS) || key.contains(MAP);
    }

    static boolean forced(String path, Set<String> forcedMaps) {
        for (String entry : forcedMaps) {
            if (path.equals(entry) || path.endsWith("." + entry)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMap(String path, JsonObject object, Rules rules) {
        boolean listed = rules.notMaps().contains(path);
        if (listed && forced(path, rules.forcedMaps())) {
            throw new IllegalStateException(path + " is in both maps.txt and not-maps.txt");
        }
        if (forced(path, rules.forcedMaps()) || (!listed && object.size() > MAP_KEY_LIMIT)) {
            return true;
        }
        if (object.size() == 0) {
            return false;
        }
        boolean allIds = true;
        for (String key : object.keySet()) {
            if (unsafeKey(key)) {
                return true;
            }
            allIds &= idLike(key);
        }
        return allIds;
    }

    private static String child(String path, String key) {
        return path.isEmpty() ? key : path + "." + key;
    }

    private static WireShape walk(String path, JsonElement element, Rules rules) {
        TreeMap<String, Field> own = new TreeMap<>();
        if (element == null || element.isJsonNull()) {
            own.put(path, Field.of("null"));
            return new WireShape(own);
        }
        if (element.isJsonPrimitive()) {
            JsonPrimitive p = element.getAsJsonPrimitive();
            own.put(path, Field.of(p.isBoolean() ? "boolean" : p.isNumber() ? "number" : "string"));
            return new WireShape(own);
        }
        if (element.isJsonArray()) {
            own.put(path, Field.of("array"));
            WireShape shape = new WireShape(own);
            WireShape items = null;
            for (JsonElement item : element.getAsJsonArray()) {
                WireShape one = walk(path + ITEMS, item, rules);
                items = items == null ? one : merge(items, one);
            }
            return items == null ? shape : join(shape, items);
        }
        JsonObject object = element.getAsJsonObject();
        own.put(path, Field.of("object"));
        WireShape shape = new WireShape(own);
        if (isMap(path, object, rules)) {
            WireShape values = null;
            for (Map.Entry<String, JsonElement> e : object.entrySet()) {
                WireShape one = walk(child(path, MAP), e.getValue(), rules);
                values = values == null ? one : merge(values, one);
            }
            return values == null ? shape : join(shape, values);
        }
        for (Map.Entry<String, JsonElement> e : object.entrySet()) {
            shape = join(shape, walk(child(path, e.getKey()), e.getValue(), rules));
        }
        return shape;
    }

    /** Puts two shapes with no shared path side by side. */
    private static WireShape join(WireShape a, WireShape b) {
        TreeMap<String, Field> out = new TreeMap<>(a.paths);
        out.putAll(b.paths);
        return new WireShape(out);
    }

    /** True when this shape saw the object that would hold {@code path} (so its absence here is real). */
    private boolean holdsParentObject(String path) {
        if (path.isEmpty() || path.endsWith(ITEMS) || path.endsWith(MAP)) {
            return false;
        }
        int dot = path.lastIndexOf('.');
        Field parent = paths.get(dot < 0 ? "" : path.substring(0, dot));
        return parent != null && parent.types().contains("object");
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof WireShape other && paths.equals(other.paths);
    }

    @Override
    public int hashCode() {
        return paths.hashCode();
    }

    @Override
    public String toString() {
        return paths.toString();
    }
}
