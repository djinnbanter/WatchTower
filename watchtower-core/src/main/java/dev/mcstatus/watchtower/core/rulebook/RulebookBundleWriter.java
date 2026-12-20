package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Turns rule files into the gzip JSON bundle that {@link RulebookLoader#loadBundle} reads. It takes
 * file paths and YAML text only, so it never touches the disk. The command-line tool that packs a
 * folder reads the files and passes them in.
 *
 * <p>Shape: {@code id, version, limits, [limitMeta], lists, text, facts, rules: [ { file, rule } ]}, where
 * {@code limitMeta} is optional ({@code {name: {conf, min, max, display}}}, only for limits with any of
 * those) and {@code limits} stays name to number;
 * {@code facts} lists every catalogue fact any of the rules reads (name, type, unit, drComputable) and
 * {@code rule} is the JSON form of the YAML tree.
 */
final class RulebookBundleWriter {

    private static final Pattern WHOLE_NUMBER = Pattern.compile("[-+]?\\d+");
    private static final Gson GSON = new Gson();

    /** One rule file: the path inside the rule folder and its YAML text. */
    record RuleFile(String path, String yaml) {}

    /** The values the bundle carries besides its rules. */
    record Header(String id, String version, Map<String, Object> limits, Map<String, List<String>> lists,
                  Map<String, String> text, String minWatchtower, String maxWatchtower,
                  Map<String, LimitDef> limitDefs, Map<String, List<String>> textArgs) {
        Header(String id, String version, Map<String, Object> limits, Map<String, List<String>> lists,
               Map<String, String> text) {
            this(id, version, limits, lists, text, "", "");
        }

        Header(String id, String version, Map<String, Object> limits, Map<String, List<String>> lists,
               Map<String, String> text, String minWatchtower, String maxWatchtower) {
            this(id, version, limits, lists, text, minWatchtower, maxWatchtower, null, null);
        }

        Header(String id, String version, Map<String, Object> limits, Map<String, List<String>> lists,
               Map<String, String> text, String minWatchtower, String maxWatchtower,
               Map<String, LimitDef> limitDefs) {
            this(id, version, limits, lists, text, minWatchtower, maxWatchtower, limitDefs, null);
        }

        Header {
            limits = limits == null ? Map.of() : limits;
            lists = lists == null ? Map.of() : lists;
            text = text == null ? Map.of() : text;
            limitDefs = limitDefs == null ? Map.of() : limitDefs;
            textArgs = textArgs == null ? Map.of() : textArgs;
        }
    }

    private RulebookBundleWriter() {}

    /** The bundle as gzip bytes. */
    static byte[] write(Header header, List<RuleFile> files) {
        byte[] raw = json(header, files).toString().getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        } catch (IOException e) {
            throw new IllegalStateException("The bundle could not be compressed.", e);
        }
        return out.toByteArray();
    }

    /** The bundle JSON before compression. */
    static JsonObject json(Header header, List<RuleFile> files) {
        JsonObject root = new JsonObject();
        root.addProperty("id", header.id() == null ? "" : header.id());
        root.addProperty("version", header.version() == null ? "" : header.version());
        // Bundle format (ruling D9). A reader refuses a format newer than it knows; no format reads as 1.
        root.addProperty("format", RulebookLoader.BUNDLE_FORMAT);
        // Written only when set, so a one-rule bundle with no bounds keeps the shape it had before the header work.
        if (header.minWatchtower() != null && !header.minWatchtower().isEmpty()) {
            root.addProperty("min_watchtower", header.minWatchtower());
        }
        if (header.maxWatchtower() != null && !header.maxWatchtower().isEmpty()) {
            root.addProperty("max_watchtower", header.maxWatchtower());
        }
        // limits stays name -> number, so old readers and signed packs see the shape they always did.
        root.add("limits", GSON.toJsonTree(header.limits()));
        root.add("lists", GSON.toJsonTree(header.lists()));
        root.add("text", GSON.toJsonTree(header.text()));
        // Optional: the args each text/*.yaml entry declared. Written only when there are some.
        if (!header.textArgs().isEmpty()) {
            root.add("textArgs", GSON.toJsonTree(header.textArgs()));
        }
        // Optional: metadata for the limits that have any. A reader that does not know it ignores it.
        JsonObject meta = new JsonObject();
        header.limitDefs().forEach((name, d) -> {
            if (d != null && d.hasMeta() && header.limits().containsKey(name)) {
                JsonObject m = new JsonObject();
                if (d.conf() != null && !d.conf().isBlank()) {
                    m.addProperty("conf", d.conf());
                    if (dev.mcstatus.watchtower.core.config.ConfKeys.find(d.conf())
                            .map(k -> k.type() == dev.mcstatus.watchtower.core.config.ConfKey.Type.INT).orElse(false)) {
                        m.addProperty("int", true);
                    }
                }
                if (d.min() != null) {
                    m.addProperty("min", d.min());
                }
                if (d.max() != null) {
                    m.addProperty("max", d.max());
                }
                if (d.display()) {
                    m.addProperty("display", true);
                }
                meta.add(name, m);
            }
        });
        if (meta.size() > 0) {
            root.add("limitMeta", meta);
        }
        TreeSet<String> read = new TreeSet<>();
        JsonArray rules = new JsonArray();
        for (RuleFile f : files) {
            Node tree = compose(f);
            if (tree instanceof MappingNode map) {
                Rule rule = Rule.fromNode(map, Source.OFFICIAL);
                read.addAll(rule.factsRead());
                read.addAll(placeholderFacts(rule));
            }
            JsonObject entry = new JsonObject();
            entry.addProperty("file", f.path());
            entry.add("rule", toJson(tree, 0));
            rules.add(entry);
        }
        JsonArray facts = new JsonArray();
        FactCatalogue catalogue = FactCatalogue.builtin();
        for (String name : read) {
            catalogue.get(name).ifPresent(def -> {
                JsonObject o = new JsonObject();
                o.addProperty("name", def.name());
                o.addProperty("type", def.type().name());
                o.addProperty("unit", def.unit());
                o.addProperty("drComputable", def.drComputable());
                if (def.planned()) {
                    o.addProperty("planned", true);
                }
                facts.add(o);
            });
        }
        root.add("facts", facts);
        root.add("rules", rules);
        return root;
    }

    /**
     * Facts a rule names only inside the words it shows, such as {@code {mc.tps.overworld.mspt}} in its
     * summary. Rule.factsRead does not list these because the rule never tests them, but the bundle's fact
     * list should, so a reader knows which facts the words need.
     */
    private static List<String> placeholderFacts(Rule rule) {
        List<String> out = new ArrayList<>();
        Map<String, Object> text = rule.textSpec();
        if (text == null) {
            return out;
        }
        for (String key : List.of("title", "summary", "detail", "fix_steps")) {
            Object v = text.get(key);
            if (v instanceof String str) {
                out.addAll(TextFormatter.names(str));
            } else if (v instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof String str) {
                        out.addAll(TextFormatter.names(str));
                    }
                }
            }
        }
        return out;
    }

    private static Node compose(RuleFile f) {
        LoaderOptions o = new LoaderOptions();
        o.setAllowDuplicateKeys(false);
        o.setMaxAliasesForCollections(0);
        o.setNestingDepthLimit(30);
        Node root = new Yaml(o).compose(new StringReader(f.yaml()));
        if (root == null) {
            throw new IllegalArgumentException("The rule file " + f.path() + " is empty.");
        }
        return root;
    }

    private static JsonElement toJson(Node n, int depth) {
        if (depth > 30) {
            throw new IllegalArgumentException("A rule is nested more than 30 levels deep.");
        }
        if (n instanceof MappingNode m) {
            JsonObject o = new JsonObject();
            for (NodeTuple t : m.getValue()) {
                o.add(((ScalarNode) t.getKeyNode()).getValue(), toJson(t.getValueNode(), depth + 1));
            }
            return o;
        }
        if (n instanceof SequenceNode s) {
            JsonArray a = new JsonArray();
            s.getValue().forEach(c -> a.add(toJson(c, depth + 1)));
            return a;
        }
        ScalarNode sc = (ScalarNode) n;
        Tag tag = sc.getTag();
        String v = sc.getValue();
        if (tag.equals(Tag.NULL)) {
            return JsonNull.INSTANCE;
        }
        if (tag.equals(Tag.BOOL)) {
            return new JsonPrimitive(Boolean.valueOf("true".equalsIgnoreCase(v)));
        }
        if (tag.equals(Tag.INT)) {
            String plain = v.replace("_", "");
            if (!WHOLE_NUMBER.matcher(plain).matches()) {
                throw new IllegalArgumentException("The number '" + v + "' must be written in plain digits.");
            }
            return new JsonPrimitive(new java.math.BigInteger(plain.startsWith("+") ? plain.substring(1) : plain));
        }
        if (tag.equals(Tag.FLOAT)) {
            double d = Double.parseDouble(v.replace("_", ""));
            if (!Double.isFinite(d) || d == Math.rint(d) && Math.abs(d) < 1e15 && !v.contains(".")) {
                throw new IllegalArgumentException("The number '" + v + "' cannot be written in a bundle.");
            }
            return new JsonPrimitive(d);
        }
        return new JsonPrimitive(v);
    }
}
