package dev.mcstatus.watchtower.core.rulebook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * One rule as the rest of the engine sees it: the header fields plus the compiled test tree, the
 * {@code applies_to} lists, the result and text as written, and a counter of regex time-outs.
 */
public final class Rule {

    private final String id;
    private final Source source;
    private final List<String> replaces;
    private final boolean disabled;
    private final String showsOn;
    private final int priority;
    private final Set<String> factsRead;
    private final Cond when;
    private final List<String> appliesMinecraft;
    private final List<String> appliesLoader;
    private final String appliesWatchtower;
    private final Map<String, Object> resultSpec;
    private final Map<String, Object> textSpec;
    private final String textId;
    private final String dataCopy;
    private final boolean legacy;
    private final int legacyRank;
    private final Map<String, String> meta;
    private final String group;
    private final String window;
    private final List<SeverityCase> severityCases;
    private final List<String> suppressIfRaised;

    /** One {@code severity.cases} entry: the compiled test and the word it gives. */
    record SeverityCase(Cond when, String severity) {}

    Rule(String id, Source source, List<String> replaces, boolean disabled, String showsOn,
         int priority, Set<String> factsRead) {
        this(id, source, replaces, disabled, showsOn, priority, factsRead, null, null, null, null, null, null, null);
    }

    Rule(String id, Source source, List<String> replaces, boolean disabled, String showsOn,
         int priority, Set<String> factsRead, Cond when, List<String> appliesMinecraft,
         List<String> appliesLoader, Map<String, Object> resultSpec, Map<String, Object> textSpec,
         String textId, String dataCopy) {
        this(id, source, replaces, disabled, showsOn, priority, factsRead, when, appliesMinecraft, appliesLoader,
                resultSpec, textSpec, textId, dataCopy, false, 0);
    }

    Rule(String id, Source source, List<String> replaces, boolean disabled, String showsOn,
         int priority, Set<String> factsRead, Cond when, List<String> appliesMinecraft,
         List<String> appliesLoader, Map<String, Object> resultSpec, Map<String, Object> textSpec,
         String textId, String dataCopy, boolean legacy, int legacyRank) {
        this(id, source, replaces, disabled, showsOn, priority, factsRead, when, appliesMinecraft, appliesLoader,
                null, resultSpec, textSpec, textId, dataCopy, legacy, legacyRank);
    }

    Rule(String id, Source source, List<String> replaces, boolean disabled, String showsOn,
         int priority, Set<String> factsRead, Cond when, List<String> appliesMinecraft,
         List<String> appliesLoader, String appliesWatchtower, Map<String, Object> resultSpec,
         Map<String, Object> textSpec, String textId, String dataCopy, boolean legacy, int legacyRank) {
        this(id, source, replaces, disabled, showsOn, priority, factsRead, when, appliesMinecraft, appliesLoader,
                appliesWatchtower, resultSpec, textSpec, textId, dataCopy, legacy, legacyRank, null);
    }

    Rule(String id, Source source, List<String> replaces, boolean disabled, String showsOn,
         int priority, Set<String> factsRead, Cond when, List<String> appliesMinecraft,
         List<String> appliesLoader, String appliesWatchtower, Map<String, Object> resultSpec,
         Map<String, Object> textSpec, String textId, String dataCopy, boolean legacy, int legacyRank,
         Map<String, String> meta) {
        this(id, source, replaces, disabled, showsOn, priority, factsRead, when, appliesMinecraft, appliesLoader,
                appliesWatchtower, resultSpec, textSpec, textId, dataCopy, legacy, legacyRank, meta, "");
    }

    Rule(String id, Source source, List<String> replaces, boolean disabled, String showsOn,
         int priority, Set<String> factsRead, Cond when, List<String> appliesMinecraft,
         List<String> appliesLoader, String appliesWatchtower, Map<String, Object> resultSpec,
         Map<String, Object> textSpec, String textId, String dataCopy, boolean legacy, int legacyRank,
         Map<String, String> meta, String group) {
        this(id, source, replaces, disabled, showsOn, priority, factsRead, when, appliesMinecraft, appliesLoader,
                appliesWatchtower, resultSpec, textSpec, textId, dataCopy, legacy, legacyRank, meta, group, null, null);
    }

    Rule(String id, Source source, List<String> replaces, boolean disabled, String showsOn,
         int priority, Set<String> factsRead, Cond when, List<String> appliesMinecraft,
         List<String> appliesLoader, String appliesWatchtower, Map<String, Object> resultSpec,
         Map<String, Object> textSpec, String textId, String dataCopy, boolean legacy, int legacyRank,
         Map<String, String> meta, String group, String window, List<SeverityCase> severityCases) {
        this(id, source, replaces, disabled, showsOn, priority, factsRead, when, appliesMinecraft, appliesLoader,
                appliesWatchtower, resultSpec, textSpec, textId, dataCopy, legacy, legacyRank, meta, group, window,
                severityCases, null);
    }

    Rule(String id, Source source, List<String> replaces, boolean disabled, String showsOn,
         int priority, Set<String> factsRead, Cond when, List<String> appliesMinecraft,
         List<String> appliesLoader, String appliesWatchtower, Map<String, Object> resultSpec,
         Map<String, Object> textSpec, String textId, String dataCopy, boolean legacy, int legacyRank,
         Map<String, String> meta, String group, String window, List<SeverityCase> severityCases,
         List<String> suppressIfRaised) {
        this.suppressIfRaised = suppressIfRaised == null ? List.of() : List.copyOf(suppressIfRaised);
        this.window = window == null || window.isBlank() ? "live" : window.strip();
        this.severityCases = severityCases == null ? List.of() : List.copyOf(severityCases);
        this.group = group == null ? "" : group.strip();
        this.id = id;
        this.source = source;
        this.replaces = replaces == null ? List.of() : List.copyOf(replaces);
        this.disabled = disabled;
        this.showsOn = showsOn;
        this.priority = priority;
        this.factsRead = factsRead == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(factsRead));
        this.when = when;
        this.appliesMinecraft = appliesMinecraft == null ? List.of() : List.copyOf(appliesMinecraft);
        this.appliesLoader = appliesLoader == null ? List.of() : List.copyOf(appliesLoader);
        this.appliesWatchtower = appliesWatchtower == null ? "" : appliesWatchtower;
        this.resultSpec = resultSpec == null ? Map.of() : resultSpec;
        this.textSpec = textSpec == null ? Map.of() : textSpec;
        this.textId = textId;
        this.dataCopy = dataCopy;
        this.legacy = legacy;
        this.legacyRank = legacyRank;
        this.meta = meta == null ? Map.of() : Map.copyOf(meta);
    }

    /** True when the rule can be true although every fact it reads is missing: it has a {@code present} test. */
    boolean canMatchWhenAbsent() { return when != null && when.hasPresent(); }

    public String id() { return id; }
    public Source source() { return source; }
    public List<String> replaces() { return replaces; }
    /** Rule ids that hold this rule back when any of them is raised in the same round (empty when absent). */
    public List<String> suppressIfRaised() { return suppressIfRaised; }
    public boolean disabled() { return disabled; }
    public String showsOn() { return showsOn; }
    public int priority() { return priority; }
    public Set<String> factsRead() { return factsRead; }
    /** True for a rule converted from an old-format crash pack. A normal rulebook file cannot set this. */
    public boolean legacy() { return legacy; }
    /** For a converted rule: pack priority times 1000 plus rule priority, as the old crash path ranked it. */
    public int legacyRank() { return legacyRank; }
    /** The {@code meta} block as written: primary_mod_id, issue_id, description. Empty when the rule has none. */
    public Map<String, String> meta() { return meta; }
    /** The conf key that switches this rule with its group (for example {@code JOIN_CLINIC_ENABLED}); empty when it has none. */
    public String group() { return group; }
    /** The pass an issue rule runs in: {@code live} (the default when the file says nothing), {@code report} or {@code both}. */
    public String window() { return window; }
    /**
     * The {@code text.title} as written, placeholders not filled; empty when the rule has none. A text id gives
     * a summary only, so it is never a title.
     */
    public String title() {
        Object t = textSpec.get("title");
        return t == null ? "" : String.valueOf(t);
    }
    /** The compiled {@code severity.cases} in file order; empty for a word or {@code {from, fallback}} severity. */
    List<SeverityCase> severityCases() { return severityCases; }

    Cond when() { return when; }
    public List<String> appliesMinecraft() { return appliesMinecraft; }
    public List<String> appliesLoader() { return appliesLoader; }
    /** The WatchTower version the rule is limited to (exact or {@code 2.x}); empty means no limit. */
    String appliesWatchtower() { return appliesWatchtower; }
    /** The result block as written in the rule file (unmodifiable). */
    public Map<String, Object> resultSpec() { return resultSpec; }
    /** The text block as written in the rule file, placeholders not filled (unmodifiable). */
    public Map<String, Object> textSpec() { return textSpec; }
    /** The {@code text_id} as written: the text pack id of the rule's sentence; null when the rule has none. */
    public String textId() { return textId; }
    String dataCopy() { return dataCopy; }

    /**
     * The same rule with no strikes and no pause. A registry takes one of these per load, so a reload starts
     * the rule clean.
     */
    public Rule withFreshTimeouts() {
        return new Rule(id, source, replaces, disabled, showsOn, priority, factsRead, when, appliesMinecraft,
                appliesLoader, appliesWatchtower, resultSpec, textSpec, textId, dataCopy, legacy, legacyRank, meta, group,
                window, severityCases, suppressIfRaised);
    }

    /** Regex time-outs in a row on this loaded rule (its strike count). A new Rule starts at 0. */
    AtomicInteger timeouts() { return RuleStrikes.counter(this); }

    /**
     * Reads a rule document that already passed {@link RulebookSchema#check} and compiles its tests.
     * Throws {@link IllegalArgumentException} with a plain message when a regex cannot be compiled.
     */
    static Rule fromNode(MappingNode root, Source source) {
        return fromNode(root, source, null);
    }

    /**
     * Reads one converted old-format crash rule. The converter has already checked it with the old
     * validator, so the rulebook schema is not applied. Regex notices are added to {@code legacy}.
     */
    static Rule fromLegacyNode(MappingNode root, Source source, Cond.Legacy legacy) {
        return fromNode(root, source, legacy == null ? new Cond.Legacy() : legacy);
    }

    private static Rule fromNode(MappingNode root, Source source, Cond.Legacy legacy) {
        int legacyRank = 0;
        String id = "";
        String showsOn = "";
        int priority = 0;
        boolean disabled = false;
        List<String> replaces = new ArrayList<>();
        List<String> suppressIfRaised = new ArrayList<>();
        Set<String> facts = new LinkedHashSet<>();
        Cond when = null;
        List<String> mc = new ArrayList<>();
        List<String> loaders = new ArrayList<>();
        String watchtower = "";
        Map<String, Object> resultSpec = null;
        Map<String, Object> textSpec = null;
        String textId = null;
        String dataCopy = null;
        Map<String, String> meta = new java.util.LinkedHashMap<>();
        String group = "";
        String window = null;
        List<SeverityCase> cases = new ArrayList<>();
        for (NodeTuple t : root.getValue()) {
            if (!(t.getKeyNode() instanceof ScalarNode k)) {
                continue;
            }
            Node v = t.getValueNode();
            switch (k.getValue()) {
                case "id" -> id = scalar(v);
                case "shows_on" -> showsOn = scalar(v);
                case "priority" -> priority = parseInt(scalar(v));
                case "disabled" -> disabled = "true".equalsIgnoreCase(scalar(v));
                case "replaces" -> {
                    if (v instanceof SequenceNode s) {
                        s.getValue().forEach(n -> replaces.add(scalar(n)));
                    } else {
                        replaces.add(scalar(v));
                    }
                }
                case "suppress_if_raised" -> {
                    if (v instanceof SequenceNode s) {
                        s.getValue().forEach(n -> suppressIfRaised.add(scalar(n)));
                    } else {
                        suppressIfRaised.add(scalar(v));
                    }
                }
                case "when" -> {
                    collectFacts(v, "fact", facts, 0);
                    Cond.collectModFacts(v, facts, 0);
                    when = Cond.parse(v, 0, legacy);
                }
                case "legacy_rank" -> legacyRank = parseInt(scalar(v));
                case "meta" -> {
                    if (v instanceof MappingNode mm) {
                        for (NodeTuple x : mm.getValue()) {
                            if (x.getKeyNode() instanceof ScalarNode mk && x.getValueNode() instanceof ScalarNode mv) {
                                meta.put(mk.getValue(), mv.getValue());
                            }
                        }
                    }
                }
                case "applies_to" -> {
                    if (v instanceof MappingNode am) {
                        for (NodeTuple x : am.getValue()) {
                            if (x.getKeyNode() instanceof ScalarNode wk && "watchtower".equals(wk.getValue())
                                    && x.getValueNode() instanceof ScalarNode ws) {
                                watchtower = ws.getValue().trim();
                            } else if (x.getKeyNode() instanceof ScalarNode xk && x.getValueNode() instanceof SequenceNode xs) {
                                List<String> target = "minecraft".equals(xk.getValue()) ? mc
                                        : "loader".equals(xk.getValue()) ? loaders : null;
                                if (target != null) {
                                    xs.getValue().forEach(i -> target.add(scalar(i)));
                                }
                            }
                        }
                    }
                }
                case "result" -> {
                    collectResultFacts(v, facts);
                    window = resultWindow(v);
                    readSeverityCases(v, facts, legacy, cases);
                    if (plain(v, 0) instanceof Map<?, ?> rm) {
                        resultSpec = castMap(rm);
                    }
                }
                case "text" -> {
                    if (plain(v, 0) instanceof Map<?, ?> tm) {
                        textSpec = castMap(tm);
                    }
                }
                case "text_id" -> textId = scalar(v);
                case "group" -> group = scalar(v);
                case "data" -> {
                    if (v instanceof MappingNode dm) {
                        dm.getValue().stream()
                                .filter(x -> x.getKeyNode() instanceof ScalarNode dk && "copy".equals(dk.getValue()))
                                .forEach(x -> addScalar(x.getValueNode(), facts));
                        for (NodeTuple x : dm.getValue()) {
                            if (x.getKeyNode() instanceof ScalarNode dk && "copy".equals(dk.getValue())) {
                                dataCopy = scalar(x.getValueNode());
                            }
                        }
                    }
                }
                default -> { }
            }
        }
        return new Rule(id, source, replaces, disabled, showsOn, priority, facts, when, mc, loaders,
                watchtower, resultSpec, textSpec, textId, dataCopy, legacy != null, legacy != null ? legacyRank : 0, meta, group,
                window, cases, suppressIfRaised);
    }

    /** {@code result.window} as written, or null when the result has none. */
    private static String resultWindow(Node result) {
        Node w = child(result, "window");
        return w instanceof ScalarNode s ? s.getValue() : null;
    }

    /**
     * Compiles {@code result.severity.cases} in file order. Each case's facts join {@link #factsRead()}, so an
     * unknown one skips the rule the same way an unknown fact in {@code when} does.
     */
    private static void readSeverityCases(Node result, Set<String> facts, Cond.Legacy legacy, List<SeverityCase> out) {
        if (!(child(child(result, "severity"), "cases") instanceof SequenceNode seq)) {
            return;
        }
        for (Node c : seq.getValue()) {
            Node when = child(c, "when");
            if (when == null || !(child(c, "severity") instanceof ScalarNode word)) {
                continue;
            }
            collectFacts(when, "fact", facts, 0);
            Cond.collectModFacts(when, facts, 0);
            out.add(new SeverityCase(Cond.parse(when, 0, legacy), word.getValue()));
        }
    }

    private static Node child(Node n, String key) {
        if (n instanceof MappingNode m) {
            for (NodeTuple t : m.getValue()) {
                if (t.getKeyNode() instanceof ScalarNode k && key.equals(k.getValue())) {
                    return t.getValueNode();
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> m) {
        return Collections.unmodifiableMap((Map<String, Object>) m);
    }

    /** A YAML node as plain Java: Map, List, Long, Double, Boolean or String. Depth is capped. */
    private static Object plain(Node n, int depth) {
        if (depth > MAX_DEPTH) {
            return null;
        }
        if (n instanceof MappingNode m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (NodeTuple t : m.getValue()) {
                out.put(scalar(t.getKeyNode()), plain(t.getValueNode(), depth + 1));
            }
            return out;
        }
        if (n instanceof SequenceNode s) {
            List<Object> out = new ArrayList<>();
            s.getValue().forEach(c -> out.add(plain(c, depth + 1)));
            return out;
        }
        if (n instanceof ScalarNode sc) {
            String v = sc.getValue();
            if (sc.getTag().equals(Tag.INT)) {
                try {
                    return Long.valueOf(v.replace("_", ""));
                } catch (NumberFormatException e) {
                    return v;
                }
            }
            if (sc.getTag().equals(Tag.FLOAT)) {
                try {
                    return Double.valueOf(v.replace("_", ""));
                } catch (NumberFormatException e) {
                    return v;
                }
            }
            if (sc.getTag().equals(Tag.BOOL)) {
                return Boolean.valueOf("true".equalsIgnoreCase(v));
            }
            if (sc.getTag().equals(Tag.NULL)) {
                return null;
            }
            return v;
        }
        return null;
    }

    /** Same cap as the YAML nesting limit, so a deep or recursive tree cannot overflow the stack. */
    private static final int MAX_DEPTH = 30;

    private static void collectFacts(Node n, String key, Set<String> out, int depth) {
        if (depth > MAX_DEPTH) {
            return;
        }
        if (n instanceof MappingNode m) {
            for (NodeTuple t : m.getValue()) {
                if (t.getKeyNode() instanceof ScalarNode k && k.getValue().equals(key)) {
                    addScalar(t.getValueNode(), out);
                }
                collectFacts(t.getValueNode(), key, out, depth + 1);
            }
        } else if (n instanceof SequenceNode s) {
            s.getValue().forEach(c -> collectFacts(c, key, out, depth + 1));
        }
    }

    /** Facts named by fixed result keys only; the free-form result.data is never searched. */
    private static void collectResultFacts(Node n, Set<String> out) {
        if (!(n instanceof MappingNode m)) {
            return;
        }
        for (NodeTuple t : m.getValue()) {
            if (!(t.getKeyNode() instanceof ScalarNode k)) {
                continue;
            }
            Node v = t.getValueNode();
            switch (k.getValue()) {
                case "mod" -> {
                    if (v instanceof MappingNode mm) {
                        for (NodeTuple x : mm.getValue()) {
                            if (x.getKeyNode() instanceof ScalarNode xk
                                    && ("from".equals(xk.getValue()) || "fallback".equals(xk.getValue()))) {
                                addScalar(x.getValueNode(), out);
                            }
                        }
                    }
                }
                case "severity" -> {
                    // fallback here is a severity word, not a fact
                    if (v instanceof MappingNode sm) {
                        for (NodeTuple x : sm.getValue()) {
                            if (x.getKeyNode() instanceof ScalarNode xk && "from".equals(xk.getValue())) {
                                addScalar(x.getValueNode(), out);
                            }
                        }
                    }
                }
                case "key_suffix" -> {
                    if (v instanceof SequenceNode seq) {
                        seq.getValue().forEach(c -> addScalar(c, out));
                    } else {
                        addScalar(v, out);
                    }
                }
                case "fingerprint" -> {
                    // a list only; the schema refuses a bare name, so a scalar never reaches here
                    if (v instanceof SequenceNode seq) {
                        seq.getValue().forEach(c -> addScalar(c, out));
                    }
                }
                default -> { }
            }
        }
    }

    private static void addScalar(Node n, Set<String> out) {
        if (n instanceof ScalarNode s && s.getValue() != null) {
            out.add(s.getValue());
        }
    }

    private static String scalar(Node n) {
        return n instanceof ScalarNode s ? s.getValue() : "";
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
