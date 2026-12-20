package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Loads a rulebook from a folder of YAML files or from a gzip JSON bundle.
 *
 * <p>Folder layout: {@code <root>/rules/<area>/<group>/<name>.yaml}, one rule per file, read in sorted
 * path order. Only files under {@code rules/} are rules. {@code <root>/rulebook.yaml} is the header (id,
 * version, min_watchtower, max_watchtower, limits, lists, text); with no header the book gets the id
 * {@code folder} and an empty version. {@link #bundleFolder} packs a checked folder into the bundle form.
 *
 * <p>Bundle shape: a gzip file (at most 2 MiB; at most 8 MiB once unpacked) holding one JSON object:
 * <pre>
 * { "id": "...", "version": "...",
 *   "limits": { "name": 1.5 }, "lists": { "name": ["a", "b"] }, "text": { "key": "words" },
 *   "facts": [ { "name": "mc.tps.overworld.mspt", "type": "NUMBER", "unit": "ms", "drComputable": true },
 *              { "name": "storage.world.size_gb", "type": "NUMBER", "unit": "GB", "drComputable": false,
 *                "planned": true } ],
 *   "rules": [ { "file": "rules/issue/lag/mspt-high.yaml", "rule": { ...JSON form of the YAML tree... } } ] }
 * </pre>
 * {@code facts} (name, type, unit, drComputable, and {@code planned} when true, for each fact the rules read)
 * is informational: the book's fact list is worked out from its rules; a reader that does not know
 * {@code planned} ignores it. Each rule is turned
 * back into SnakeYAML nodes and sent through the same checks as a YAML file. JSON strings become quoted
 * text, JSON numbers become plain numbers.
 *
 * <p>Every problem comes back as a {@link Diagnostic}. One bad rule never stops the others, and nothing
 * here throws on bad input.
 */
public final class RulebookLoader {

    static final int MAX_FILE_CODE_POINTS = 200_000;
    static final int MAX_BUNDLE_BYTES = 2 * 1024 * 1024;
    static final int MAX_BUNDLE_UNPACKED_BYTES = 8 * 1024 * 1024;
    /** The bundle format this WatchTower writes and reads (ruling D9). A bundle with no format is format 1. */
    static final int BUNDLE_FORMAT = 1;
    private static final int MAX_DEPTH = 30;
    private static final Set<Tag> PLAIN_TAGS = Set.of(Tag.STR, Tag.INT, Tag.FLOAT, Tag.BOOL, Tag.NULL, Tag.MAP, Tag.SEQ);
    private static final Pattern WHOLE_NUMBER = Pattern.compile("[-+]?\\d+");

    /**
     * Hook for the runner task: runs a rule's own {@code tests:} and returns one plain-English line per
     * failing test (empty when all pass). Built-in and official rules with a failure are dropped with an
     * ERROR; local rules are kept with a WARNING.
     */
    @FunctionalInterface
    interface TestHook {
        TestHook NONE = (rule, ruleRoot) -> List.of();

        List<String> failures(Rule rule, MappingNode ruleRoot);

        /**
         * Same, with the limits, lists and text of the book the rule is loaded into. The loader calls
         * this one; the default drops the book and calls the two-argument form.
         */
        default List<String> failures(Rule rule, MappingNode ruleRoot, Rulebook context) {
            return failures(rule, ruleRoot);
        }
    }

    private RulebookLoader() {}

    /**
     * Loads {@code <root>/rules}. Each rule's {@code tests:} run against the sample files in
     * {@code <root>/samples/<name>.json}. A built-in or official rule with a failing test is dropped
     * with an ERROR; a local rule is kept with a WARNING.
     */
    public static LoadResult loadFolder(Path root, Source source) {
        return loadFolder(root, source, RuleTestHook.reading(name -> readSample(root, name)));
    }

    /** Text of {@code <root>/samples/<name>.json}, or null when there is no such file. */
    private static String readSample(Path root, String name) {
        try {
            Path file = root.resolve("samples").resolve(name + ".json");
            if (!Files.isRegularFile(file) || Files.size(file) > 1024 * 1024) {
                return null;
            }
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Loads a bundle. A bundle carries no sample files, so the rule tests are not run here; they ran
     * when the bundle was built from its folder.
     */
    public static LoadResult loadBundle(InputStream json, Source source) {
        return loadBundle(json, source, TestHook.NONE);
    }

    /**
     * Same as {@link #loadFolder(Path, Source)} but only the rule files {@code include} accepts are read.
     * {@code RulebookSources} uses it to keep old-format crash packs away from this loader.
     */
    public static LoadResult loadFolder(Path root, Source source, java.util.function.Predicate<Path> include) {
        return loadFolder(root, source, RuleTestHook.reading(name -> readSample(root, name)), include);
    }

    static LoadResult loadFolder(Path root, Source source, TestHook hook) {
        return loadFolder(root, source, hook, p -> true);
    }

    private static LoadResult loadFolder(Path root, Source source, TestHook hook,
                                         java.util.function.Predicate<Path> include) {
        Run run = new Run(source, hook);
        try {
            loadFolderInto(root, run, include);
        } catch (RuntimeException e) {
            run.diagnostics.add(new Diagnostic(Level.ERROR, "", 0, null,
                    "The rule folder could not be read (" + e.getClass().getSimpleName() + ")."));
        }
        return run.result();
    }

    static LoadResult loadBundle(InputStream json, Source source, TestHook hook) {
        Run run = new Run(source, hook);
        try {
            return loadBundleInto(json, run);
        } catch (RuntimeException | StackOverflowError e) {
            run.diagnostics.add(new Diagnostic(Level.ERROR, "bundle", 0, null,
                    "The rule bundle could not be read (" + e.getClass().getSimpleName() + ")."));
            return new LoadResult(emptyBook(), run.diagnostics);
        }
    }

    // ------------------------------------------------------------------ folder

    private static void loadFolderInto(Path root, Run run) {
        loadFolderInto(root, run, p -> true);
    }

    private static void loadFolderInto(Path root, Run run, java.util.function.Predicate<Path> include) {
        if (root == null || !Files.isDirectory(root)) {
            run.error("", 0, null, "The rule folder '" + root + "' does not exist.");
            return;
        }
        Path rulesDir = root.resolve("rules");
        if (!Files.isDirectory(rulesDir)) {
            run.error("", 0, null, "The rule folder has no 'rules' folder inside it.");
            return;
        }
        readHeader(root, run);
        readEntryFolders(root, run);
        run.checkText(HEADER_FILE + " text", false);
        Map<String, Path> files = new java.util.TreeMap<>();
        try (Stream<Path> walk = Files.walk(rulesDir)) {
            walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".yaml")
                            && include.test(p))
                    .forEach(p -> files.put(relative(root, p), p));
        } catch (IOException | RuntimeException e) {
            run.error("rules", 0, null, "The rules folder could not be listed.");
        }
        for (Map.Entry<String, Path> e : files.entrySet()) {
            String rel = e.getKey();
            try {
                Node tree = readYaml(e.getValue(), rel, run);
                if (tree != null) {
                    run.accept(tree, rel);
                }
            } catch (RuntimeException | StackOverflowError ex) {
                run.error(rel, 0, null, "This file could not be checked (" + ex.getClass().getSimpleName() + ").");
            }
        }
    }

    /**
     * Checks a rule folder as an OFFICIAL rulebook and, when it has no ERROR, writes the gzip JSON bundle
     * to {@code outGz}. A rule whose own {@code tests:} fail is an ERROR. Nothing is written when there is
     * any ERROR. The folder must have a {@code rulebook.yaml} header. Returns everything the check said.
     */
    public static LoadResult bundleFolder(Path root, Path outGz) {
        Run run = new Run(Source.OFFICIAL, RuleTestHook.reading(name -> readSample(root, name)));
        try {
            if (root != null && Files.isDirectory(root) && !Files.isRegularFile(root.resolve(HEADER_FILE))) {
                run.error(HEADER_FILE, 0, null, "The rule folder has no '" + HEADER_FILE
                        + "' header. A bundle needs its id and version.");
            }
            loadFolderInto(root, run);
        } catch (RuntimeException e) {
            run.error("", 0, null, "The rule folder could not be read (" + e.getClass().getSimpleName() + ").");
        }
        LoadResult result = run.result();
        if (result.diagnostics().stream().anyMatch(d -> d.level() == Level.ERROR)) {
            return result;
        }
        try {
            List<RulebookBundleWriter.RuleFile> files = new ArrayList<>();
            for (String rel : run.keptFiles) {
                files.add(new RulebookBundleWriter.RuleFile(rel, run.fileText.get(rel)));
            }
            byte[] packed = RulebookBundleWriter.write(new RulebookBundleWriter.Header(run.id, run.version,
                    run.limits, run.lists, run.text, run.minWatchtower, run.maxWatchtower,
                    result.book().limitDefs(), run.textArgs), files);
            if (packed.length > MAX_BUNDLE_BYTES) {
                run.error("bundle", 0, null, "The bundle is larger than 2 MB, which the loader will not read.");
                return run.result();
            }
            Path parent = outGz.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            SafeFiles.write(outGz, packed, Durability.NO_SYNC);
        } catch (IOException | RuntimeException e) {
            run.error("bundle", 0, null, "The bundle could not be written (" + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()) + ").");
            return run.result();
        }
        return result;
    }

    // ------------------------------------------------------------------ header

    static final String HEADER_FILE = "rulebook.yaml";
    private static final Set<String> HEADER_KEYS = Set.of("id", "version", "min_watchtower", "max_watchtower",
            "limits", "lists", "text");

    /**
     * Reads {@code <root>/rulebook.yaml} when it exists: id, version, min_watchtower, max_watchtower,
     * limits (numbers), lists (lists of text) and text (text with {fact} placeholders). A folder with no
     * header keeps the id "folder" and an empty version.
     */
    private static void readHeader(Path root, Run run) {
        Path file = root.resolve(HEADER_FILE);
        if (!Files.isRegularFile(file)) {
            return;
        }
        Node tree = readYaml(file, HEADER_FILE, run);
        if (tree == null) {
            return;
        }
        if (!(tree instanceof MappingNode map)) {
            run.error(HEADER_FILE, line(tree), null, "The header file must be a set of 'key: value' lines.");
            return;
        }
        for (NodeTuple t : map.getValue()) {
            if (!(t.getKeyNode() instanceof ScalarNode k)) {
                run.error(HEADER_FILE, line(t.getKeyNode()), null, "Header keys must be plain words.");
                continue;
            }
            String key = k.getValue();
            Node v = t.getValueNode();
            if (!HEADER_KEYS.contains(key)) {
                run.error(HEADER_FILE, line(k), null, "Unknown header key '" + key + "'. Allowed: id, version, "
                        + "min_watchtower, max_watchtower, limits, lists, text.");
                continue;
            }
            switch (key) {
                case "id" -> run.id = headerScalar(v, key, run);
                case "version" -> run.version = headerScalar(v, key, run);
                case "min_watchtower" -> run.minWatchtower = headerScalar(v, key, run);
                case "max_watchtower" -> run.maxWatchtower = headerScalar(v, key, run);
                case "limits" -> run.limits = headerLimits(v, run);
                case "lists" -> run.lists = headerLists(v, run);
                default -> run.text = headerText(v, run);
            }
        }
        if (run.id.isEmpty()) {
            run.error(HEADER_FILE, 0, null, "The header needs a non-empty 'id'.");
        }
    }

    private static String headerScalar(Node v, String key, Run run) {
        if (v instanceof ScalarNode s && !s.getTag().equals(Tag.NULL)) {
            return s.getValue();
        }
        run.error(HEADER_FILE, line(v), null, "'" + key + "' must be a single value, such as 2026.10.31.");
        return "";
    }

    private static Map<String, Object> headerLimits(Node v, Run run) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!(v instanceof MappingNode m)) {
            run.error(HEADER_FILE, line(v), null, "'limits' must be a set of 'name: number' entries.");
            return out;
        }
        for (NodeTuple t : m.getValue()) {
            if (!(t.getKeyNode() instanceof ScalarNode k)) {
                run.error(HEADER_FILE, line(t.getKeyNode()), null, "Limit names must be plain words.");
                continue;
            }
            Object n = number(t.getValueNode());
            if (n == null) {
                run.error(HEADER_FILE, line(t.getValueNode()), null,
                        "Limit '" + k.getValue() + "' must be a plain number.");
            } else {
                out.put(k.getValue(), n);
            }
        }
        return out;
    }

    /** A plain YAML number as Long or Double, or null when the node is anything else. */
    private static Object number(Node v) {
        if (v instanceof ScalarNode s) {
            try {
                if (s.getTag().equals(Tag.INT)) {
                    String digits = s.getValue().replace("_", "");
                    return Long.parseLong(digits.startsWith("+") ? digits.substring(1) : digits);
                } else if (s.getTag().equals(Tag.FLOAT)) {
                    double d = Double.parseDouble(s.getValue().replace("_", ""));
                    return Double.isFinite(d) ? (Object) d : null;
                }
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ limits, lists, text folders

    private static final Set<String> LIMIT_KEYS = Set.of("name", "value", "conf", "display", "min", "max");
    private static final Set<String> LIST_KEYS = Set.of("name", "items");
    /**
     * Shape of a {@code text/*.yaml} entry (sprint R8): {@code name} (the text id), {@code args} (the
     * placeholder names the words may use; a list of plain words, may be empty or left out when the words
     * have no placeholder) and {@code text} (the words). Every {@code {name...}} placeholder must be in
     * {@code args} and every arg must be used, else ERROR. These entries are exempt from the fact-name
     * check that header text gets. A bundle carries the args as an optional {@code textArgs} object
     * (text id to list of names), written only when there is one, so an old bundle with no
     * {@code textArgs} still loads and its text keeps the fact-name check.
     */
    private static final Set<String> TEXT_ENTRY_KEYS = Set.of("name", "text", "args");

    /**
     * Reads {@code <root>/limits/*.yaml}, {@code lists/*.yaml} and {@code text/*.yaml} when they exist, in
     * sorted file order. Each file holds a list of entries (or one entry as a single mapping); the shape
     * is documented on {@link RulebookSchema}. A name that is already defined (in the header or an earlier
     * file) is an ERROR. These add to whatever the header gave.
     */
    private static void readEntryFolders(Path root, Run run) {
        run.limits = new LinkedHashMap<>(run.limits);
        run.lists = new LinkedHashMap<>(run.lists);
        run.text = new LinkedHashMap<>(run.text);
        for (String dir : List.of("limits", "lists", "text")) {
            Path folder = root.resolve(dir);
            if (!Files.isDirectory(folder)) {
                continue;
            }
            Map<String, Path> files = new java.util.TreeMap<>();
            try (Stream<Path> walk = Files.walk(folder)) {
                walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".yaml"))
                        .forEach(p -> files.put(relative(root, p), p));
            } catch (IOException | RuntimeException e) {
                run.error(dir, 0, null, "The '" + dir + "' folder could not be listed.");
            }
            for (Map.Entry<String, Path> e : files.entrySet()) {
                String rel = e.getKey();
                try {
                    Node tree = readYaml(e.getValue(), rel, run);
                    if (tree == null) {
                        continue;
                    }
                    run.fileText.remove(rel);
                    List<Node> items = tree instanceof SequenceNode seq ? seq.getValue() : List.of(tree);
                    for (Node item : items) {
                        entry(dir, item, rel, run);
                    }
                } catch (RuntimeException | StackOverflowError ex) {
                    run.error(rel, 0, null, "This file could not be checked (" + ex.getClass().getSimpleName() + ").");
                }
            }
        }
    }

    private static void entry(String dir, Node item, String rel, Run run) {
        if (!(item instanceof MappingNode m)) {
            run.error(rel, line(item), null, "Each entry must be a set of 'key: value' lines.");
            return;
        }
        Set<String> allowed = switch (dir) {
            case "limits" -> LIMIT_KEYS;
            case "lists" -> LIST_KEYS;
            default -> TEXT_ENTRY_KEYS;
        };
        Map<String, Node> fields = new LinkedHashMap<>();
        for (NodeTuple t : m.getValue()) {
            if (!(t.getKeyNode() instanceof ScalarNode k)) {
                run.error(rel, line(t.getKeyNode()), null, "Entry keys must be plain words.");
                return;
            }
            if (!allowed.contains(k.getValue())) {
                run.error(rel, line(k), null, "Unknown key '" + k.getValue() + "'. Allowed: "
                        + String.join(", ", new java.util.TreeSet<>(allowed)) + ".");
                return;
            }
            fields.put(k.getValue(), t.getValueNode());
        }
        if (!(fields.get("name") instanceof ScalarNode nameNode) || nameNode.getTag().equals(Tag.NULL)
                || nameNode.getValue().isBlank()) {
            run.error(rel, line(m), null, "Each entry needs a non-empty 'name'.");
            return;
        }
        String name = nameNode.getValue();
        int at = line(nameNode);
        switch (dir) {
            case "limits" -> limitEntry(name, fields, at, rel, run);
            case "lists" -> {
                if (run.lists.containsKey(name)) {
                    run.error(rel, at, null, "The list '" + name + "' is already defined.");
                } else if (fields.get("items") instanceof SequenceNode seq) {
                    List<String> items = new ArrayList<>();
                    boolean ok = true;
                    for (Node c : seq.getValue()) {
                        if (c instanceof ScalarNode s && !s.getTag().equals(Tag.NULL)) {
                            items.add(s.getValue());
                        } else {
                            ok = false;
                            run.error(rel, line(c), null, "Every item in list '" + name + "' must be a single value.");
                        }
                    }
                    if (ok) {
                        run.lists.put(name, items);
                    }
                } else {
                    run.error(rel, at, null, "List '" + name + "' needs 'items' as a list.");
                }
            }
            default -> {
                if (run.text.containsKey(name)) {
                    run.error(rel, at, null, "The text '" + name + "' is already defined.");
                } else if (fields.get("text") instanceof ScalarNode s && !s.getTag().equals(Tag.NULL)) {
                    List<String> args = textArgs(name, fields.get("args"), rel, run);
                    if (args != null) {
                        List<String> problems = argProblems(s.getValue(), args);
                        for (String problem : problems) {
                            run.error(rel, at, null, "Text '" + name + "' " + problem);
                        }
                        // An entry with an args problem is not kept, so the earlier source's words win.
                        if (problems.isEmpty()) {
                            run.text.put(name, s.getValue());
                            run.textArgs.put(name, args);
                        }
                    }
                } else {
                    run.error(rel, at, null, "Text '" + name + "' needs 'text' as words.");
                }
            }
        }
    }

    /** The declared args of a text entry, or null (after an ERROR) when {@code args} is not a list of plain words. */
    private static List<String> textArgs(String name, Node node, String rel, Run run) {
        List<String> args = new ArrayList<>();
        if (node == null) {
            return args;
        }
        if (!(node instanceof SequenceNode seq)) {
            run.error(rel, line(node), null, "Text '" + name + "' needs 'args' as a list of names.");
            return null;
        }
        boolean ok = true;
        for (Node c : seq.getValue()) {
            if (c instanceof ScalarNode s && !s.getTag().equals(Tag.NULL) && !s.getValue().isBlank()) {
                if (args.contains(s.getValue())) {
                    run.error(rel, line(c), null, "Text '" + name + "' lists the arg '" + s.getValue() + "' twice.");
                    ok = false;
                } else {
                    args.add(s.getValue());
                }
            } else {
                run.error(rel, line(c), null, "Every arg of text '" + name + "' must be a plain name.");
                ok = false;
            }
        }
        return ok ? args : null;
    }

    /** What is wrong between a text's placeholders and its declared args: undeclared ones, then unused ones. */
    static List<String> argProblems(String words, List<String> args) {
        List<String> out = new ArrayList<>();
        Set<String> used = new java.util.LinkedHashSet<>(TextFormatter.names(words));
        for (String n : used) {
            if (!args.contains(n)) {
                out.add("uses {" + n + "} but 'args' does not list it.");
            }
        }
        for (String a : args) {
            if (!used.contains(a)) {
                out.add("lists the arg '" + a + "' but the words never use {" + a + "}.");
            }
        }
        return out;
    }

    private static void limitEntry(String name, Map<String, Node> f, int at, String rel, Run run) {
        if (run.limits.containsKey(name)) {
            run.error(rel, at, null, "The limit '" + name + "' is already defined.");
            return;
        }
        Object value = number(f.get("value"));
        if (value == null) {
            run.error(rel, at, null, "Limit '" + name + "' needs 'value' as a plain number.");
            return;
        }
        Double min = null;
        Double max = null;
        if (f.containsKey("min")) {
            Object n = number(f.get("min"));
            if (n == null) {
                run.error(rel, at, null, "Limit '" + name + "': 'min' must be a plain number.");
                return;
            }
            min = ((Number) n).doubleValue();
        }
        if (f.containsKey("max")) {
            Object n = number(f.get("max"));
            if (n == null) {
                run.error(rel, at, null, "Limit '" + name + "': 'max' must be a plain number.");
                return;
            }
            max = ((Number) n).doubleValue();
        }
        String conf = null;
        if (f.containsKey("conf")) {
            if (f.get("conf") instanceof ScalarNode s && !s.getTag().equals(Tag.NULL)) {
                conf = s.getValue();
            } else {
                run.error(rel, at, null, "Limit '" + name + "': 'conf' must be a setting name.");
                return;
            }
        }
        boolean display = false;
        if (f.containsKey("display")) {
            if (f.get("display") instanceof ScalarNode s && s.getTag().equals(Tag.BOOL)) {
                display = Boolean.parseBoolean(s.getValue().toLowerCase(java.util.Locale.ROOT));
            } else {
                run.error(rel, at, null, "Limit '" + name + "': 'display' must be true or false.");
                return;
            }
        }
        run.addLimit(name, value, new LimitDef(((Number) value).doubleValue(), conf, display, min, max), rel, at);
    }

    private static Map<String, List<String>> headerLists(Node v, Run run) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (!(v instanceof MappingNode m)) {
            run.error(HEADER_FILE, line(v), null, "'lists' must be a set of 'name: [a, b]' entries.");
            return out;
        }
        for (NodeTuple t : m.getValue()) {
            if (!(t.getKeyNode() instanceof ScalarNode k)) {
                run.error(HEADER_FILE, line(t.getKeyNode()), null, "List names must be plain words.");
                continue;
            }
            List<String> items = new ArrayList<>();
            if (t.getValueNode() instanceof SequenceNode seq) {
                for (Node c : seq.getValue()) {
                    if (c instanceof ScalarNode s && !s.getTag().equals(Tag.NULL)) {
                        items.add(s.getValue());
                    } else {
                        run.error(HEADER_FILE, line(c), null, "Every item in list '" + k.getValue()
                                + "' must be a single value.");
                    }
                }
            } else {
                run.error(HEADER_FILE, line(t.getValueNode()), null, "List '" + k.getValue() + "' must be a list.");
            }
            out.put(k.getValue(), items);
        }
        return out;
    }

    private static Map<String, String> headerText(Node v, Run run) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!(v instanceof MappingNode m)) {
            run.error(HEADER_FILE, line(v), null, "'text' must be a set of 'name: words' entries.");
            return out;
        }
        for (NodeTuple t : m.getValue()) {
            if (t.getKeyNode() instanceof ScalarNode k && t.getValueNode() instanceof ScalarNode s
                    && !s.getTag().equals(Tag.NULL)) {
                out.put(k.getValue(), s.getValue());
            } else {
                run.error(HEADER_FILE, line(t.getValueNode()), null, "Every 'text' entry must be words.");
            }
        }
        return out;
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    /** Reads and composes one file. Returns null (after reporting) when it cannot be used. */
    private static Node readYaml(Path file, String rel, Run run) {
        String text;
        try {
            if (Files.size(file) > 4L * MAX_FILE_CODE_POINTS) {
                run.error(rel, 0, null, tooBig());
                return null;
            }
            byte[] bytes = Files.readAllBytes(file);
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            run.error(rel, 0, null, "This file is not valid UTF-8 text.");
            return null;
        } catch (IOException | RuntimeException e) {
            run.error(rel, 0, null, "This file could not be read.");
            return null;
        }
        if (text.codePointCount(0, text.length()) > MAX_FILE_CODE_POINTS) {
            run.error(rel, 0, null, tooBig());
            return null;
        }
        run.fileText.put(rel, text);
        return composeText(text, rel, run);
    }

    private static String tooBig() {
        return "This file is longer than " + MAX_FILE_CODE_POINTS + " characters, so it was skipped.";
    }

    private static LoaderOptions options() {
        LoaderOptions o = new LoaderOptions();
        o.setAllowDuplicateKeys(false);
        o.setMaxAliasesForCollections(0);
        o.setAllowRecursiveKeys(false);
        o.setNestingDepthLimit(MAX_DEPTH);
        o.setCodePointLimit(MAX_FILE_CODE_POINTS);
        o.setProcessComments(false);
        return o;
    }

    private static Node composeText(String text, String rel, Run run) {
        try {
            Yaml yaml = new Yaml(options());
            // Anchors and aliases are refused outright, scalars included.
            for (Event ev : yaml.parse(new StringReader(text))) {
                if (ev instanceof AliasEvent) {
                    run.error(rel, ev.getStartMark().getLine() + 1, null,
                            "YAML aliases (&name and *name) are not allowed in a rule. Write the value out in full.");
                    return null;
                }
                if (ev instanceof NodeEvent ne && ne.getAnchor() != null) {
                    run.error(rel, ev.getStartMark().getLine() + 1, null,
                            "YAML anchors (&name and *name) are not allowed in a rule. Write the value out in full.");
                    return null;
                }
            }
            Node root = new Yaml(options()).compose(new StringReader(text));
            if (root == null) {
                run.error(rel, 0, null, "This file is empty.");
                return null;
            }
            Node bad = findCustomTag(root, 0);
            if (bad != null) {
                run.error(rel, line(bad), null, "Custom YAML tags such as '" + bad.getTag().getValue()
                        + "' are not allowed in a rule.");
                return null;
            }
            Node dup = findDuplicateKey(root, 0);
            if (dup != null) {
                run.error(rel, line(dup), null, "The key '" + ((ScalarNode) dup).getValue()
                        + "' appears twice in the same set of keys. Remove one of them.");
                return null;
            }
            return root;
        } catch (MarkedYAMLException e) {
            int line = e.getProblemMark() != null ? e.getProblemMark().getLine() + 1
                    : e.getContextMark() != null ? e.getContextMark().getLine() + 1 : 0;
            int col = e.getProblemMark() != null ? e.getProblemMark().getColumn() + 1
                    : e.getContextMark() != null ? e.getContextMark().getColumn() + 1 : 0;
            String problem = e.getProblem() == null ? "the file is not valid YAML" : e.getProblem();
            run.error(rel, line, null, "YAML syntax problem at line " + line + ", column " + col + ": "
                    + problem + ".");
            return null;
        } catch (RuntimeException e) {
            run.error(rel, 0, null, "YAML syntax problem: " + (e.getMessage() == null ? "the file could not be read"
                    : firstLine(e.getMessage())) + ".");
            return null;
        }
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\n');
        String t = i < 0 ? s : s.substring(0, i);
        return t.endsWith(".") ? t.substring(0, t.length() - 1) : t;
    }

    private static int line(Node n) {
        return n.getStartMark() == null ? 0 : n.getStartMark().getLine() + 1;
    }

    /** compose() does not reject repeated keys (only the constructor does), so look for them here. */
    private static Node findDuplicateKey(Node n, int depth) {
        if (depth > MAX_DEPTH + 1) {
            return null;
        }
        if (n instanceof MappingNode m) {
            Set<String> seen = new java.util.HashSet<>();
            for (NodeTuple t : m.getValue()) {
                if (t.getKeyNode() instanceof ScalarNode k && !seen.add(k.getValue())) {
                    return k;
                }
                Node r = findDuplicateKey(t.getValueNode(), depth + 1);
                if (r != null) {
                    return r;
                }
            }
        } else if (n instanceof SequenceNode s) {
            for (Node c : s.getValue()) {
                Node r = findDuplicateKey(c, depth + 1);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    private static Node findCustomTag(Node n, int depth) {
        if (depth > MAX_DEPTH + 1) {
            return null;
        }
        if (!PLAIN_TAGS.contains(n.getTag())) {
            return n;
        }
        if (n instanceof MappingNode m) {
            for (NodeTuple t : m.getValue()) {
                Node r = findCustomTag(t.getKeyNode(), depth + 1);
                if (r == null) {
                    r = findCustomTag(t.getValueNode(), depth + 1);
                }
                if (r != null) {
                    return r;
                }
            }
        } else if (n instanceof SequenceNode s) {
            for (Node c : s.getValue()) {
                Node r = findCustomTag(c, depth + 1);
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ bundle

    private static LoadResult loadBundleInto(InputStream in, Run run) {
        byte[] packed;
        try {
            packed = readCapped(in, MAX_BUNDLE_BYTES);
        } catch (IOException e) {
            run.error("bundle", 0, null, "The rule bundle could not be read.");
            return new LoadResult(emptyBook(), run.diagnostics);
        }
        if (packed == null) {
            run.error("bundle", 0, null, "The rule bundle is larger than 2 MB, so it was not loaded.");
            return new LoadResult(emptyBook(), run.diagnostics);
        }
        byte[] raw;
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(packed))) {
            raw = readCapped(gz, MAX_BUNDLE_UNPACKED_BYTES);
        } catch (IOException e) {
            run.error("bundle", 0, null, "The rule bundle is not a valid gzip file.");
            return new LoadResult(emptyBook(), run.diagnostics);
        }
        if (raw == null) {
            run.error("bundle", 0, null, "The rule bundle unpacks to more than 8 MB, so it was not loaded.");
            return new LoadResult(emptyBook(), run.diagnostics);
        }
        JsonObject head;
        try {
            JsonElement el = JsonParser.parseReader(new InputStreamReader(new ByteArrayInputStream(raw),
                    StandardCharsets.UTF_8));
            if (!el.isJsonObject()) {
                run.error("bundle", 0, null, "The rule bundle must hold one JSON object.");
                return new LoadResult(emptyBook(), run.diagnostics);
            }
            head = el.getAsJsonObject();
        } catch (RuntimeException e) {
            run.error("bundle", 0, null, "The rule bundle is not valid JSON.");
            return new LoadResult(emptyBook(), run.diagnostics);
        }
        String formatProblem = formatProblem(head.get("format"));
        if (formatProblem != null) {
            run.error("bundle", 0, null, formatProblem);
            return new LoadResult(emptyBook(), run.diagnostics);
        }
        run.id = str(head, "id");
        run.version = str(head, "version");
        run.minWatchtower = str(head, "min_watchtower");
        run.maxWatchtower = str(head, "max_watchtower");
        run.limits = toMap(head.get("limits"));
        readLimitMeta(head.get("limitMeta"), run);
        run.lists = toListMap(head.get("lists"));
        run.text = toTextMap(head.get("text"));
        run.textArgs = toListMap(head.get("textArgs"));
        run.checkText("bundle text", true);
        if (run.source != Source.BUILTIN) {
            run.declaredFacts = readDeclaredFacts(head.get("facts"));
        }
        JsonElement rules = head.get("rules");
        if (rules instanceof JsonArray arr) {
            int i = 0;
            for (JsonElement item : arr) {
                i++;
                try {
                    acceptBundleRule(item, i, run);
                } catch (RuntimeException | StackOverflowError ex) {
                    run.error("bundle rule " + i, 0, null,
                            "This rule could not be checked (" + ex.getClass().getSimpleName() + ").");
                }
            }
        } else if (rules != null) {
            run.error("bundle", 0, null, "'rules' in the bundle must be a list.");
        }
        return run.result();
    }

    /**
     * What is wrong with the bundle's {@code format}, or null when this WatchTower reads it: missing means 1, so
     * every bundle published before the field existed still loads. A whole number above {@link #BUNDLE_FORMAT}
     * is a newer bundle; anything else that is not a whole number from 1 up is a bad value, and says so.
     */
    private static String formatProblem(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return BAD_FORMAT;
        }
        java.math.BigDecimal n = el.getAsBigDecimal();
        if (n.stripTrailingZeros().scale() > 0 || n.compareTo(java.math.BigDecimal.ONE) < 0) {
            return BAD_FORMAT;
        }
        return n.compareTo(java.math.BigDecimal.valueOf(BUNDLE_FORMAT)) > 0
                ? "This rulebook needs a newer WatchTower." : null;
    }

    private static final String BAD_FORMAT = "'format' in the bundle must be a whole number, 1 or more.";

    /**
     * The bundle's own {@code facts} list as a catalogue, or null when the bundle has none (an old bundle) so the
     * book falls back to the built-in catalogue. An entry the loader cannot read is left out.
     */
    private static FactCatalogue readDeclaredFacts(JsonElement el) {
        if (!(el instanceof JsonArray arr)) {
            return null;
        }
        List<FactCatalogue.FactDef> defs = new ArrayList<>();
        for (JsonElement item : arr) {
            if (!(item instanceof JsonObject o) || !(o.get("name") instanceof com.google.gson.JsonPrimitive)
                    || !(o.get("type") instanceof com.google.gson.JsonPrimitive)) {
                continue;
            }
            FactType type;
            try {
                type = FactType.valueOf(o.get("type").getAsString());
            } catch (IllegalArgumentException e) {
                continue;
            }
            defs.add(new FactCatalogue.FactDef(o.get("name").getAsString(), type, str(o, "unit"),
                    o.get("drComputable") instanceof com.google.gson.JsonPrimitive p && p.getAsBoolean(),
                    o.get("planned") instanceof com.google.gson.JsonPrimitive p2 && p2.getAsBoolean()));
        }
        return FactCatalogue.of(defs);
    }

    /**
     * The optional {@code limitMeta} block: {@code {name: {conf, min, max, display}}} for limits named in
     * {@code limits}. A bundle without it, or an entry that is not a mapping, gives a bare limit.
     */
    private static void readLimitMeta(JsonElement meta, Run run) {
        if (!(meta instanceof JsonObject all)) {
            return;
        }
        for (Map.Entry<String, JsonElement> e : all.entrySet()) {
            String name = e.getKey();
            if (!(run.limits.get(name) instanceof Number n) || !(e.getValue() instanceof JsonObject m)) {
                continue;
            }
            String conf = m.get("conf") instanceof JsonPrimitive p && p.isString() ? p.getAsString() : null;
            boolean display = m.get("display") instanceof JsonPrimitive p && p.isBoolean() && p.getAsBoolean();
            Double min = m.get("min") instanceof JsonPrimitive p && p.isNumber() ? p.getAsDouble() : null;
            Double max = m.get("max") instanceof JsonPrimitive p && p.isNumber() ? p.getAsDouble() : null;
            LimitDef def = new LimitDef(n.doubleValue(), conf, display, min, max);
            String problem = RulebookSchema.limitRangeProblem(name, def);
            if (problem != null) {
                run.error("bundle", 0, null, problem);
            }
            if (def.hasMeta()) {
                run.metaDefs.put(name, def);
            }
        }
    }

    private static void acceptBundleRule(JsonElement item, int index, Run run) {
        String where = "bundle rule " + index;
        if (!(item instanceof JsonObject o) || !(o.get("file") instanceof JsonPrimitive fp) || !fp.isString()
                || o.get("rule") == null) {
            run.error(where, 0, null, "Each bundle rule needs a 'file' path and a 'rule'.");
            return;
        }
        String file = fp.getAsString();
        Node tree = toNode(o.get("rule"), 0);
        if (tree == null) {
            run.error(file, 0, null, "This rule is nested more than " + MAX_DEPTH + " levels deep. Flatten it.");
            return;
        }
        run.accept(tree, file);
    }

    /** Reads up to {@code cap} bytes; returns null when the stream holds more. */
    private static byte[] readCapped(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > cap) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e instanceof JsonPrimitive p && p.isString() ? p.getAsString() : "";
    }

    private static Map<String, Object> toMap(JsonElement e) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (e instanceof JsonObject o) {
            o.entrySet().forEach(x -> out.put(x.getKey(), plain(x.getValue(), 0)));
        }
        return out;
    }

    private static Object plain(JsonElement e, int depth) {
        if (depth > MAX_DEPTH || e == null || e.isJsonNull()) {
            return null;
        }
        if (e instanceof JsonPrimitive p) {
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                String s = p.getAsString();
                try {
                    return WHOLE_NUMBER.matcher(s).matches() ? (Object) Long.parseLong(s) : (Object) Double.parseDouble(s);
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
            return p.getAsString();
        }
        if (e instanceof JsonArray a) {
            List<Object> l = new ArrayList<>();
            a.forEach(x -> l.add(plain(x, depth + 1)));
            return l;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        e.getAsJsonObject().entrySet().forEach(x -> m.put(x.getKey(), plain(x.getValue(), depth + 1)));
        return m;
    }

    private static Map<String, List<String>> toListMap(JsonElement e) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (e instanceof JsonObject o) {
            o.entrySet().forEach(x -> {
                List<String> l = new ArrayList<>();
                if (x.getValue() instanceof JsonArray a) {
                    a.forEach(i -> {
                        if (i instanceof JsonPrimitive p) {
                            l.add(p.getAsString());
                        }
                    });
                }
                out.put(x.getKey(), l);
            });
        }
        return out;
    }

    private static Map<String, String> toTextMap(JsonElement e) {
        Map<String, String> out = new LinkedHashMap<>();
        if (e instanceof JsonObject o) {
            o.entrySet().forEach(x -> {
                if (x.getValue() instanceof JsonPrimitive p) {
                    out.put(x.getKey(), p.getAsString());
                }
            });
        }
        return out;
    }

    /** JSON back to a SnakeYAML tree. Returns null when the tree is deeper than the cap. */
    private static Node toNode(JsonElement e, int depth) {
        if (depth > MAX_DEPTH) {
            return null;
        }
        if (e == null || e.isJsonNull()) {
            return new ScalarNode(Tag.NULL, "null", null, null, DumperOptions.ScalarStyle.PLAIN);
        }
        if (e instanceof JsonPrimitive p) {
            if (p.isBoolean()) {
                return new ScalarNode(Tag.BOOL, String.valueOf(p.getAsBoolean()), null, null,
                        DumperOptions.ScalarStyle.PLAIN);
            }
            if (p.isNumber()) {
                String s = p.getAsString();
                return new ScalarNode(WHOLE_NUMBER.matcher(s).matches() ? Tag.INT : Tag.FLOAT, s, null, null,
                        DumperOptions.ScalarStyle.PLAIN);
            }
            return new ScalarNode(Tag.STR, p.getAsString(), null, null, DumperOptions.ScalarStyle.DOUBLE_QUOTED);
        }
        if (e instanceof JsonArray a) {
            List<Node> items = new ArrayList<>();
            for (JsonElement x : a) {
                Node n = toNode(x, depth + 1);
                if (n == null) {
                    return null;
                }
                items.add(n);
            }
            return new SequenceNode(Tag.SEQ, items, DumperOptions.FlowStyle.BLOCK);
        }
        List<NodeTuple> tuples = new ArrayList<>();
        for (Map.Entry<String, JsonElement> x : e.getAsJsonObject().entrySet()) {
            Node v = toNode(x.getValue(), depth + 1);
            if (v == null) {
                return null;
            }
            tuples.add(new NodeTuple(
                    new ScalarNode(Tag.STR, x.getKey(), null, null, DumperOptions.ScalarStyle.PLAIN), v));
        }
        return new MappingNode(Tag.MAP, tuples, DumperOptions.FlowStyle.BLOCK);
    }

    /** One converted old-format crash rule: its id, its two priorities and the rule document as YAML text. */
    public record LegacyEntry(String id, int priority, int legacyRank, String yaml) {}

    /**
     * Builds a book from rules converted out of an old-format crash pack. The converter has already
     * checked the pack with the old validator, so the rulebook schema and the file-name check are not
     * applied. A regex that the fast engine refuses becomes a NOTICE and the rule still loads.
     * {@code file} is only the name shown in messages.
     */
    public static LoadResult loadLegacy(String bookId, String file, List<LegacyEntry> entries) {
        Run run = new Run(Source.LOCAL, null);
        run.id = bookId == null ? "legacy" : bookId;
        Set<String> seen = new java.util.HashSet<>();
        for (LegacyEntry e : entries) {
            Node tree = composeText(e.yaml(), file, run);
            if (!(tree instanceof MappingNode map)) {
                continue;
            }
            if (!seen.add(e.id())) {
                run.error(file, 0, e.id(), "The rule id '" + e.id() + "' is used twice. The second copy was skipped.");
                continue;
            }
            Cond.Legacy legacy = new Cond.Legacy();
            Rule rule;
            try {
                rule = Rule.fromLegacyNode(map, run.source, legacy);
            } catch (IllegalArgumentException ex) {
                run.error(file, 0, e.id(), ex.getMessage() == null ? "A test in this rule could not be compiled."
                        : ex.getMessage());
                continue;
            }
            for (String note : legacy.notices) {
                run.diagnostics.add(new Diagnostic(Level.NOTICE, file, 0, rule.id(), note));
            }
            run.rules.add(rule);
        }
        return run.result();
    }

    private static Rulebook emptyBook() {
        return new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), Set.of());
    }

    // ------------------------------------------------------------------ shared checks

    /** State of one load: the rules kept so far, the ids seen and the messages. */
    private static final class Run {
        final Source source;
        final TestHook hook;
        final FactCatalogue facts = FactCatalogue.builtin();
        final List<Diagnostic> diagnostics = new ArrayList<>();
        final List<Rule> rules = new ArrayList<>();
        final Map<String, String> idFile = new HashMap<>();
        String id = "folder";
        String version = "";
        String minWatchtower = "";
        String maxWatchtower = "";
        Map<String, Object> limits = Map.of();
        Map<String, List<String>> lists = Map.of();
        Map<String, String> text = Map.of();
        /** Full definition of each limit that has metadata (conf, display, min or max), by name. */
        final Map<String, LimitDef> metaDefs = new LinkedHashMap<>();
        /** YAML text of each rule file read from a folder, by relative path. */
        final Map<String, String> fileText = new HashMap<>();
        /** Relative paths of the rule files kept in the book, in the order they were kept. */
        final List<String> keptFiles = new ArrayList<>();

        /** Declared args of the text entries that came from {@code text/*.yaml} (or a bundle's {@code textArgs}). */
        Map<String, List<String>> textArgs = new LinkedHashMap<>();
        /** The bundle's own facts[]; null for the built-in bundle and for a bundle that lists none. */
        FactCatalogue declaredFacts;

        /**
         * Checks the {placeholders} in the text. Entries with declared args skip the fact-name check; their
         * args are checked here only when {@code checkArgs} (a bundle), since a folder entry is checked as read.
         */
        void checkText(String where, boolean checkArgs) {
            Set<String> dropped = new java.util.LinkedHashSet<>();
            text.forEach((key, value) -> {
                for (String problem : TextFormatter.problems(value)) {
                    error(where, 0, null, "Text entry '" + key + "': " + problem);
                }
                List<String> declared = textArgs.get(key);
                if (declared != null) {
                    if (checkArgs) {
                        for (String problem : argProblems(value, declared)) {
                            error(where, 0, null, "Text entry '" + key + "' " + problem);
                            dropped.add(key);
                        }
                    }
                    return;
                }
                Set<String> said = new java.util.HashSet<>();
                for (String name : TextFormatter.names(value)) {
                    if (facts.get(name).isEmpty() && said.add(name)) {
                        error(where, 0, null, "Text entry '" + key + "' uses {" + name + "} but no fact has that name.");
                    }
                }
            });
            if (!dropped.isEmpty()) {
                text = new LinkedHashMap<>(text);
                dropped.forEach(text::remove);
                dropped.forEach(textArgs::remove);
            }
        }

        Run(Source source, TestHook hook) {
            this.source = source == null ? Source.LOCAL : source;
            this.hook = hook == null ? TestHook.NONE : hook;
        }

        void error(String file, int line, String ruleId, String msg) {
            diagnostics.add(new Diagnostic(Level.ERROR, file, line, ruleId, msg));
        }

        void accept(Node tree, String file) {
            List<Diagnostic> found = RulebookSchema.check(tree, file, facts);
            diagnostics.addAll(found);
            boolean hasError = found.stream().anyMatch(d -> d.level() == Level.ERROR);
            boolean unknownFact = found.stream().anyMatch(d -> d.level() == Level.WARNING
                    && d.message().startsWith(Diagnostic.UNKNOWN_FACT));
            if (hasError || unknownFact || !(tree instanceof MappingNode map)) {
                return;
            }
            int idLine = idLine(map);
            Rule rule;
            try {
                rule = Rule.fromNode(map, source);
            } catch (IllegalArgumentException e) {
                error(file, idLine, null, e.getMessage() == null ? "A test in this rule could not be compiled."
                        : e.getMessage());
                return;
            }
            String first = idFile.get(rule.id());
            if (first != null) {
                error(file, idLine, rule.id(), "The rule id '" + rule.id() + "' is already used by " + first
                        + ". This second copy was skipped.");
                return;
            }
            String expected = "rules/" + rule.id().replace('.', '/') + ".yaml";
            if (!expected.equals(file)) {
                error(file, idLine, rule.id(), "This rule is called '" + rule.id() + "', so its file must be '"
                        + expected + "', not '" + file + "'.");
                return;
            }
            List<String> failed = hook.failures(rule, map,
                    new Rulebook(id, version, List.of(), limits, lists, text, Set.of(), minWatchtower, maxWatchtower));
            if (!failed.isEmpty()) {
                boolean strict = source != Source.LOCAL;
                for (String f : failed) {
                    diagnostics.add(new Diagnostic(strict ? Level.ERROR : Level.WARNING, file, idLine, rule.id(),
                            "A test in rule " + rule.id() + " did not pass: " + f));
                }
                if (strict) {
                    return;
                }
            }
            idFile.put(rule.id(), file);
            keptFiles.add(file);
            rules.add(rule);
        }

        int idLine(MappingNode map) {
            for (NodeTuple t : map.getValue()) {
                if (t.getKeyNode() instanceof ScalarNode k && "id".equals(k.getValue())) {
                    return line(t.getValueNode());
                }
            }
            return 0;
        }

        /** Adds one limit entry. A value outside its own min/max is an ERROR and the entry is left out. */
        void addLimit(String name, Object number, LimitDef def, String file, int line) {
            if (def.min() != null && def.max() != null && def.min() > def.max()) {
                error(file, line, null, "Limit '" + name + "' has min " + show(def.min()) + " above max "
                        + show(def.max()) + ".");
                return;
            }
            String problem = RulebookSchema.limitRangeProblem(name, def);
            if (problem != null) {
                error(file, line, null, problem);
                return;
            }
            limits.put(name, number);
            if (def.hasMeta()) {
                metaDefs.put(name, def);
            }
        }

        private static String show(double d) {
            return d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.valueOf(d);
        }

        LoadResult result() {
            Set<String> read = new LinkedHashSet<>();
            rules.forEach(r -> read.addAll(r.factsRead()));
            Map<String, LimitDef> defs = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : limits.entrySet()) {
                if (e.getValue() instanceof Number n) {
                    defs.put(e.getKey(), metaDefs.getOrDefault(e.getKey(), LimitDef.plain(n.doubleValue())));
                }
            }
            return new LoadResult(new Rulebook(id, version, rules, limits, lists, text, read,
                    minWatchtower, maxWatchtower, defs, sourcesOf(limits.keySet()), sourcesOf(lists.keySet()),
                    sourcesOf(text.keySet()), textArgs, declaredFacts), diagnostics);
        }

        private Map<String, Source> sourcesOf(Set<String> names) {
            Map<String, Source> out = new LinkedHashMap<>();
            names.forEach(n -> out.put(n, source));
            return out;
        }
    }
}
