package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Checks one rule document (a SnakeYAML node tree) against the rule schema.
 * Never throws on bad input: every problem comes back as a {@link Diagnostic}.
 */
public final class RulebookSchema {

    /** Words a rule file may not contain. */
    public static final Set<String> BANNED_TOKENS = Set.of(
            "exec", "jexl", "http", "https", "shell", "script", "eval", "file_write", "classpath",
            "process", "runtime", "invoke");

    /** Banned words that never read as plain English; these are refused inside text values too. */
    private static final Set<String> BANNED_IN_TEXT = Set.of("exec", "jexl", "eval", "file_write", "classpath");

    static final Set<String> RULE_KEYS = Set.of(
            "id", "shows_on", "applies_to", "priority", "when", "result", "text", "text_id", "data",
            "tests", "disabled", "replaces", "suppress_if_raised", "group", "legacy_rank", "meta");
    /** Plain facts a built-in crash rule carries that the result block cannot hold. */
    static final Set<String> META_KEYS = Set.of("primary_mod_id", "issue_id", "description", "family", "blame", "category");
    /** Where a crash kind sits on the Crashes screen. A rule names one in meta.family. */
    static final Set<String> CRASH_FAMILIES = Set.of("mod", "hang", "host", "killed", "other");
    /** Closed dynamic category opt-in values for meta.category. */
    static final Set<String> CRASH_CATEGORIES = Set.of("host_resource", "mod", "loader", "unknown");
    /** Spike extras. Reserved: they give "not supported yet" (call C3). */
    static final Set<String> RESERVED_KEYS = Set.of("for_each", "params", "sustained", "variants", "let");
    private static final Set<String> RESERVED_LEAF_KEYS = Set.of("icontains", "flags", "capture");

    private static final Set<String> AREAS = Set.of("crash", "issue", "insight", "advice", "spark");
    private static final Set<String> SHOWS_ON = Set.of("crashes", "issues", "insights", "advice");
    private static final Set<String> LOADERS = Set.of("all loaders", "neoforge", "fabric", "forge", "quilt");
    private static final Set<String> SEVERITIES = Set.of("critical", "warning", "info");
    private static final Set<String> CONFIDENCE = Set.of("high", "medium", "low");
    private static final Set<String> APPLIES_KEYS = Set.of("minecraft", "loader", "watchtower");
    private static final Set<String> TEXT_KEYS = Set.of("title", "summary", "detail", "fix_steps");
    private static final Set<String> TEST_KEYS = Set.of("must_match", "must_not_match", "must_not_match_rule");
    private static final Set<String> FROM_KEYS = Set.of("from", "fallback");
    private static final Set<String> CASES_KEYS = Set.of("cases", "else");
    private static final Set<String> CASE_KEYS = Set.of("when", "severity");
    /** The passes an issue rule runs in: the live scan, the report seam, or both. */
    private static final Set<String> WINDOWS = Set.of("live", "report", "both");
    private static final Set<String> LINKS = Set.of("live", "logs", "backups", "session", "crashes", "mods",
            "mods.changes", "mods.client", "insights.world", "insights.configs", "none");
    private static final Set<String> COMBINATORS = Set.of("all", "any", "not");
    private static final Set<String> OPERATORS = Set.of("equals", "not_equals", "contains", "starts_with",
            "at_least", "at_most", "above", "below", "between", "in", "regex", "present");
    private static final Set<String> LEAF_KEYS;
    static {
        Set<String> s = new TreeSet<>(OPERATORS);
        s.addAll(Set.of("fact", "mod.installed", "mod", "version_below"));
        LEAF_KEYS = Set.copyOf(s);
    }
    private static final Map<String, Set<String>> RESULT_KEYS = Map.of(
            "crashes", Set.of("type", "mod", "confidence", "override"),
            "issues", Set.of("severity", "resolve_after_scans", "key_suffix", "fingerprint", "window", "link"),
            "insights", Set.of("severity", "card"),
            "advice", Set.of("verdict", "severity", "data"));

    private static final Pattern ID_SEGMENT = Pattern.compile("[a-z][a-z0-9-]*");
    /** The grammar the matcher in RuleRunner.appliesTo understands: an exact version, or a prefix ending in .x. */
    private static final Pattern WT_VERSION = Pattern.compile("\\d+(?:\\.\\d+)*(?:\\.x|-[0-9A-Za-z.]+)?");
    private static final Pattern MC_VERSION = Pattern.compile("\\d+\\.(?:\\d+|x)(?:\\.(?:\\d+|x))?");
    private static final int MAX_DEPTH = 30;
    private static final int MAX_REGEX = 500;

    private RulebookSchema() {}

    /*
     * Shape of the limits, lists and text files (read by RulebookLoader from rulebook/limits/*.yaml,
     * lists/*.yaml and text/*.yaml). Each file is a YAML list of entries, or one entry on its own:
     *
     *   limits:  - name: limit.band.disk_pct.danger   # required, unique across the book
     *              value: 85                          # required, plain number
     *              conf: DISK_DANGER_PCT              # optional, the watchtower.conf key
     *              display: true                      # optional, default false
     *              min: 1                             # optional bound; value and conf must stay inside
     *              max: 99                            # optional bound
     *   lists:   - name: list.mods.library
     *              items: [a, b]                      # whole list is replaced by name when merged
     *   text:    - name: crash.mod.runtime.title
     *              text: "Words with {fact} placeholders"
     *
     * A number-only limit in the rulebook.yaml header still loads (no conf, display false, no bounds).
     * A book value outside its own min/max is an ERROR.
     */

    /** Plain-English problem when the limit's value is outside its own min/max, else null. */
    static String limitRangeProblem(String name, LimitDef def) {
        if (!def.outOfRange()) {
            return null;
        }
        return "Limit '" + name + "' is " + plain(def.value()) + ", which is outside its own range "
                + (def.min() == null ? "(no minimum)" : "from " + plain(def.min())) + " "
                + (def.max() == null ? "(no maximum)" : "to " + plain(def.max())) + ".";
    }

    private static String plain(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.valueOf(d);
    }

    public static boolean isValidRuleId(String id) {
        if (id == null) {
            return false;
        }
        String[] parts = id.split("\\.", -1);
        if (parts.length != 3 || !AREAS.contains(parts[0])) {
            return false;
        }
        for (String p : parts) {
            if (!ID_SEGMENT.matcher(p).matches()) {
                return false;
            }
        }
        return true;
    }

    public static List<Diagnostic> check(Node yamlRoot, String file, FactCatalogue facts) {
        Ctx c = new Ctx(file, facts == null ? FactCatalogue.builtin() : facts);
        try {
            c.checkRule(yamlRoot);
        } catch (RuntimeException e) {
            c.error(yamlRoot, "This rule could not be checked (" + e.getClass().getSimpleName() + ").");
        }
        return List.copyOf(c.out);
    }

    // ------------------------------------------------------------------

    private static final class Ctx {
        final String file;
        final FactCatalogue facts;
        final List<Diagnostic> out = new ArrayList<>();
        String ruleId;
        /** Unknown fact names already reported from the tests, so the text check does not repeat them. */
        final Set<String> flaggedUnknown = new java.util.HashSet<>();

        Ctx(String file, FactCatalogue facts) {
            this.file = file == null ? "" : file;
            this.facts = facts;
        }

        void add(Level level, Node at, String msg) {
            int line = at == null || at.getStartMark() == null ? 0 : at.getStartMark().getLine() + 1;
            out.add(new Diagnostic(level, file, line, ruleId, msg));
        }

        void error(Node at, String msg) {
            add(Level.ERROR, at, msg);
        }

        // ---- top level ----

        void checkRule(Node root) {
            if (!(root instanceof MappingNode map)) {
                error(root, "A rule file must be a set of keys such as id, shows_on and when.");
                return;
            }
            Map<String, Node> top = entries(map, RULE_KEYS, RESERVED_KEYS, "a rule");
            Node idNode = top.get("id");
            if (idNode instanceof ScalarNode s && s.getValue() != null && !s.getValue().isBlank()) {
                ruleId = s.getValue();
            }
            // A disabled rule only has to say which rule it switches off.
            boolean full = !(top.get("disabled") instanceof ScalarNode ds && "true".equalsIgnoreCase(ds.getValue()));

            if (idNode == null) {
                missing(map, "id");
            } else {
                String v = expectString(idNode, "id");
                if (v != null && !isValidRuleId(v)) {
                    error(idNode, "'" + v + "' is not a valid rule id. Use area.group.name in lower case, "
                            + "for example issue.disk.high. The area is crash, issue, insight, advice or spark.");
                } else if (v != null && v.startsWith("issue.rulebook.")) {
                    error(idNode, "Rule ids that start with issue.rulebook. are kept for WatchTower's own notices. "
                            + "Pick another group name.");
                }
            }
            if (top.containsKey("disabled")) {
                expectBool(top.get("disabled"), "disabled");
            }
            String showsOn = null;
            if (top.get("shows_on") == null) {
                if (full) {
                    missing(map, "shows_on");
                }
            } else {
                Node n = top.get("shows_on");
                String v = expectString(n, "shows_on");
                if (v != null && !SHOWS_ON.contains(v)) {
                    error(n, "shows_on must be crashes, issues, insights or advice, not '" + v + "'."
                            + suggest(v, SHOWS_ON));
                } else {
                    showsOn = v;
                }
            }
            if (top.containsKey("applies_to") || full) {
                checkAppliesTo(map, top.get("applies_to"));
            }
            if (top.containsKey("priority") || full) {
                if (top.get("priority") == null) {
                    missing(map, "priority");
                } else {
                    Long v = expectInt(top.get("priority"), "priority");
                    if (v != null && (v < 0 || v > 1000)) {
                        error(top.get("priority"), "priority must be a whole number from 0 to 1000, not " + v + ".");
                    }
                }
            }
            if (top.containsKey("when") || full) {
                if (top.get("when") == null) {
                    missing(map, "when");
                } else {
                    checkWhen(top.get("when"), 0);
                }
            }
            if (top.containsKey("result") || full) {
                if (top.get("result") == null) {
                    missing(map, "result");
                } else {
                    checkResult(top.get("result"), showsOn);
                }
            }
            if (top.containsKey("text") || top.containsKey("text_id") || full) {
                checkText(map, top.get("text"), top.get("text_id"));
            }
            if (top.containsKey("data")) {
                checkData(top.get("data"));
            }
            if (top.containsKey("tests")) {
                checkTests(top.get("tests"));
            }
            if (top.containsKey("replaces")) {
                Node r = top.get("replaces");
                if (r instanceof SequenceNode seq) {
                    seq.getValue().forEach(c -> expectString(c, "replaces"));
                } else {
                    expectString(r, "replaces");
                }
            }
            if (top.containsKey("suppress_if_raised")) {
                checkSuppressIfRaised(top.get("suppress_if_raised"), ruleId, showsOn);
            }
            if (top.containsKey("group")) {
                expectString(top.get("group"), "group");
            }
            if (top.containsKey("legacy_rank")) {
                expectInt(top.get("legacy_rank"), "legacy_rank");
            }
            if (top.containsKey("meta")) {
                checkMeta(top.get("meta"));
            }
        }

        void checkMeta(Node n) {
            if (!(n instanceof MappingNode m)) {
                error(n, "meta must be a set of keys.");
                return;
            }
            Map<String, Node> meta = entries(m, META_KEYS, Set.of(), "meta");
            meta.forEach((k, v) -> expectString(v, k));
            Node family = meta.get("family");
            if (family instanceof ScalarNode fs && !CRASH_FAMILIES.contains(fs.getValue())) {
                error(family, "family must be one of mod, hang, host, killed or other.");
            }
            Node category = meta.get("category");
            if (category instanceof ScalarNode cs && !CRASH_CATEGORIES.contains(cs.getValue())) {
                error(category, "category must be one of host_resource, mod, loader or unknown.");
            }
        }

        void missing(Node at, String key) {
            error(at, "This rule needs a '" + key + "' key.");
        }

        // ---- applies_to ----

        void checkAppliesTo(MappingNode rule, Node n) {
            if (n == null) {
                missing(rule, "applies_to");
                return;
            }
            String emptyMsg = "applies_to is empty. Say which Minecraft versions and loaders this rule is for, "
                    + "for example minecraft: [\"all versions\"] and loader: [\"all loaders\"].";
            if (!(n instanceof MappingNode m) || m.getValue().isEmpty()) {
                error(n, emptyMsg);
                return;
            }
            Map<String, Node> a = entries(m, APPLIES_KEYS, Set.of(), "applies_to");
            boolean anyEmptyList = false;
            boolean anyFullList = false;
            for (String k : List.of("minecraft", "loader")) {
                if (a.get(k) instanceof SequenceNode s) {
                    if (s.getValue().isEmpty()) {
                        anyEmptyList = true;
                    } else {
                        anyFullList = true;
                    }
                }
            }
            if (anyEmptyList && !anyFullList) {
                error(n, emptyMsg);
                return;
            }
            appliesList(m, a.get("minecraft"), "minecraft", true);
            appliesList(m, a.get("loader"), "loader", false);
            if (a.get("watchtower") != null) {
                String w = expectString(a.get("watchtower"), "applies_to.watchtower");
                if (w != null && !WT_VERSION.matcher(w.strip()).matches()) {
                    error(a.get("watchtower"), "applies_to.watchtower '" + w + "' is not a version this rule can match. "
                            + "Give one exact version such as \"2.0.1\", or a prefix such as \"2.x\". "
                            + "Ranges like \">=2.0\" are not supported.");
                }
            }
        }

        void appliesList(MappingNode parent, Node n, String key, boolean versions) {
            String tag = versions ? "all versions" : "all loaders";
            if (n == null) {
                missing(parent, "applies_to." + key);
                return;
            }
            if (!(n instanceof SequenceNode seq)) {
                error(n, "applies_to." + key + " must be a list, for example [\"" + tag + "\"].");
                return;
            }
            if (seq.getValue().isEmpty()) {
                error(n, "applies_to." + key + " is empty. Use \"" + tag + "\" if the rule fits everything.");
                return;
            }
            for (Node item : seq.getValue()) {
                String v = expectString(item, "applies_to." + key);
                if (v == null) {
                    continue;
                }
                if (versions) {
                    if (!v.equals("all versions") && !MC_VERSION.matcher(v).matches()) {
                        error(item, "'" + v + "' is not a Minecraft version. Use a quoted version such as \"1.21.1\" "
                                + "or \"1.21.x\", or \"all versions\".");
                    }
                } else if (!LOADERS.contains(v)) {
                    error(item, "'" + v + "' is not a loader name. Use all loaders, neoforge, fabric, forge or quilt."
                            + suggest(v, LOADERS));
                }
            }
        }

        // ---- when ----

        void checkWhen(Node n, int depth) {
            if (depth > MAX_DEPTH) {
                error(n, "This test is nested more than " + MAX_DEPTH + " levels deep. Flatten it.");
                return;
            }
            if (!(n instanceof MappingNode m)) {
                error(n, "A test must be a set of keys such as { fact: x, equals: y }, or all, any or not.");
                return;
            }
            boolean hasComb = false;
            for (NodeTuple t : m.getValue()) {
                if (t.getKeyNode() instanceof ScalarNode k && COMBINATORS.contains(k.getValue())) {
                    hasComb = true;
                }
            }
            if (hasComb) {
                if (m.getValue().size() != 1) {
                    error(n, "all, any and not must stand alone in their own test.");
                    return;
                }
                NodeTuple t = m.getValue().get(0);
                String k = ((ScalarNode) t.getKeyNode()).getValue();
                Node v = t.getValueNode();
                if (k.equals("not")) {
                    checkWhen(v, depth + 1);
                } else if (v instanceof SequenceNode seq && !seq.getValue().isEmpty()) {
                    seq.getValue().forEach(c -> checkWhen(c, depth + 1));
                } else {
                    error(v, "'" + k + "' needs a list with at least one test.");
                }
                return;
            }
            Map<String, Node> leaf = entries(m, LEAF_KEYS, RESERVED_LEAF_KEYS, "a test");
            if (leaf.containsKey("mod.installed")) {
                if (leaf.size() != 1) {
                    error(n, "mod.installed must stand alone in its test.");
                }
                Node v = leaf.get("mod.installed");
                if (v instanceof SequenceNode seq) {
                    seq.getValue().forEach(c -> expectString(c, "mod.installed"));
                } else {
                    expectString(v, "mod.installed");
                }
                return;
            }
            if (leaf.containsKey("mod") || leaf.containsKey("version_below")) {
                if (!leaf.containsKey("mod") || !leaf.containsKey("version_below") || leaf.size() != 2) {
                    error(n, "A mod version test needs exactly mod and version_below, "
                            + "for example { mod: create, version_below: \"6.0\" }.");
                    return;
                }
                expectString(leaf.get("mod"), "mod");
                expectString(leaf.get("version_below"), "version_below");
                return;
            }
            Node factNode = leaf.get("fact");
            if (factNode == null) {
                error(n, "A test needs a 'fact' key, or all, any, not or mod.installed.");
                return;
            }
            String factName = expectString(factNode, "fact");
            FactCatalogue.FactDef def = null;
            if (factName != null) {
                def = facts.get(factName).orElse(null);
                if (def == null) {
                    unknownFact(factNode, factName);
                }
            }
            List<String> ops = new ArrayList<>();
            for (String k : leaf.keySet()) {
                if (OPERATORS.contains(k)) {
                    ops.add(k);
                }
            }
            if (ops.size() != 1) {
                error(n, ops.isEmpty()
                        ? "A test on a fact needs one operator, such as equals, contains, at_least or present."
                        : "A test on a fact takes one operator, not " + ops.size() + ". Use all or any to combine tests.");
                return;
            }
            checkOperator(ops.get(0), leaf.get(ops.get(0)), def);
        }

        void checkOperator(String op, Node v, FactCatalogue.FactDef def) {
            FactType type = def == null ? null : def.type();
            switch (op) {
                case "present" -> expectBool(v, "present");
                case "equals", "not_equals" -> {
                    if (v instanceof MappingNode) {
                        checkRef(v);
                    } else {
                        checkLiteral(v, type, op);
                    }
                }
                case "between" -> {
                    typeAllows(v, op, type, FactType.NUMBER, FactType.VERSION);
                    if (v instanceof SequenceNode seq && seq.getValue().size() == 2) {
                        for (Node c : seq.getValue()) {
                            if (c instanceof MappingNode) {
                                checkRef(c);
                            } else {
                                numberOrVersion(c, type, op);
                            }
                        }
                    } else {
                        error(v, "between needs two values, low and high: [low, high].");
                    }
                }
                case "at_least", "at_most", "above", "below" -> {
                    typeAllows(v, op, type, FactType.NUMBER, FactType.VERSION);
                    if (v instanceof MappingNode) {
                        checkRef(v);
                    } else {
                        numberOrVersion(v, type, op);
                    }
                }
                case "contains" -> {
                    typeAllows(v, op, type, FactType.TEXT, FactType.LIST);
                    textOperand(v, op);
                }
                case "starts_with" -> {
                    typeAllows(v, op, type, FactType.TEXT);
                    textOperand(v, op);
                }
                case "in" -> {
                    typeAllows(v, op, type, FactType.TEXT);
                    if (v instanceof MappingNode) {
                        checkRef(v);
                    } else if (v instanceof SequenceNode seq) {
                        seq.getValue().forEach(c -> expectString(c, op));
                    } else {
                        error(v, "in needs a list of values or { list: name }.");
                    }
                }
                case "regex" -> {
                    typeAllows(v, op, type, FactType.TEXT, FactType.LIST);
                    String p = expectString(v, "regex");
                    if (p != null) {
                        if (p.isEmpty()) {
                            error(v, "The regex pattern is empty.");
                        } else if (p.length() > MAX_REGEX) {
                            error(v, "The regex pattern is " + p.length() + " characters. The limit is " + MAX_REGEX + ".");
                        }
                    }
                }
                default -> { }
            }
        }

        void typeAllows(Node at, String op, FactType actual, FactType... allowed) {
            if (actual == null) {
                return;
            }
            for (FactType t : allowed) {
                if (t == actual) {
                    return;
                }
            }
            error(at, op + " does not work on a " + actual.name().toLowerCase(Locale.ROOT).replace('_', '/')
                    + " fact.");
        }

        void textOperand(Node v, String op) {
            if (v instanceof MappingNode) {
                checkRef(v);
            } else {
                expectString(v, op);
            }
        }

        void numberOrVersion(Node v, FactType type, String op) {
            if (type == FactType.VERSION && v instanceof ScalarNode bare
                    && (bare.getTag().equals(Tag.INT) || bare.getTag().equals(Tag.FLOAT))) {
                error(v, "write versions in quotes, for example \"1.21\"");
                return;
            }
            if (type == FactType.VERSION || (type == null && v instanceof ScalarNode s && s.getTag().equals(Tag.STR))) {
                expectString(v, op);
            } else {
                expectNumber(v, op);
            }
        }

        void checkLiteral(Node v, FactType type, String op) {
            if (!(v instanceof ScalarNode s)) {
                error(v, op + " needs a single value or a { limit: name } reference.");
                return;
            }
            if (type == FactType.YES_NO) {
                expectBool(v, op);
            } else if (type == FactType.NUMBER) {
                expectNumber(v, op);
            } else if (type != null) {
                expectString(v, op);
            } else if (s.getTag().equals(Tag.NULL)) {
                error(v, op + " has an empty value.");
            }
        }

        /** { limit: x }, { limit: x, times: n } or { list: x }. */
        void checkRef(Node v) {
            MappingNode m = (MappingNode) v;
            Map<String, Node> r = entries(m, Set.of("limit", "times", "list"), Set.of(), "a value reference");
            if (r.containsKey("times")) {
                if (!r.containsKey("limit")) {
                    error(m, "times works only together with limit, for example { limit: x, times: 0.5 }.");
                } else {
                    Double d = expectNumber(r.get("times"), "times");
                    if (d != null && !(d > 0)) {
                        error(r.get("times"), "times must be a number above 0.");
                    }
                }
            }
            if (r.containsKey("limit") && r.containsKey("list")) {
                error(m, "A reference is either limit or list, not both.");
            } else if (!r.containsKey("limit") && !r.containsKey("list") && !r.containsKey("times")) {
                error(m, "A reference needs limit or list.");
            }
            if (r.containsKey("limit")) {
                expectString(r.get("limit"), "limit");
            }
            if (r.containsKey("list")) {
                expectString(r.get("list"), "list");
            }
        }

        // ---- result ----

        void checkResult(Node n, String showsOn) {
            if (!(n instanceof MappingNode m)) {
                error(n, "result must be a set of keys for this page.");
                return;
            }
            Set<String> allowed;
            if (showsOn == null) {
                allowed = new TreeSet<>();
                RESULT_KEYS.values().forEach(allowed::addAll);
            } else {
                allowed = RESULT_KEYS.get(showsOn);
            }
            Map<String, Node> r = entries(m, allowed, Set.of(), "the result of " + (showsOn == null ? "a rule" : showsOn));
            if (r.containsKey("severity")) {
                checkSeverity(r.get("severity"), "issues".equals(showsOn), "issues".equals(showsOn) || "insights".equals(showsOn));
            }
            if (r.containsKey("confidence")) {
                String c = expectString(r.get("confidence"), "confidence");
                if (c != null && !CONFIDENCE.contains(c)) {
                    error(r.get("confidence"), "confidence must be high, medium or low, not '" + c + "'.");
                }
            }
            if (r.containsKey("mod")) {
                checkFromFallback(r.get("mod"), true);
            }
            if (r.containsKey("link")) {
                String l = expectString(r.get("link"), "link");
                if (l != null && !LINKS.contains(l)) {
                    error(r.get("link"), "link must be one of " + String.join(", ", new java.util.TreeSet<>(LINKS)) + ", not '" + l + "'." + suggest(l, LINKS));
                }
            }
            if (r.containsKey("window")) {
                String w = expectString(r.get("window"), "window");
                if (w != null && !WINDOWS.contains(w)) {
                    error(r.get("window"), "window must be live, report or both, not '" + w + "'." + suggest(w, WINDOWS));
                }
            }
            for (String k : List.of("type", "card", "verdict")) {
                if (r.containsKey(k)) {
                    expectString(r.get(k), k);
                }
            }
            if (r.containsKey("override")) {
                expectBool(r.get("override"), "override");
            }
            if (r.containsKey("resolve_after_scans")) {
                Long v = expectInt(r.get("resolve_after_scans"), "resolve_after_scans");
                if (v != null && v < 1) {
                    error(r.get("resolve_after_scans"), "resolve_after_scans must be 1 or more.");
                }
            }
            if (r.containsKey("key_suffix")) {
                Node k = r.get("key_suffix");
                if (k instanceof SequenceNode seq) {
                    seq.getValue().forEach(c -> factRef(c, "key_suffix"));
                } else {
                    factRef(k, "key_suffix");
                }
            }
            if (r.containsKey("fingerprint")) {
                Node k = r.get("fingerprint");
                if (k instanceof SequenceNode seq) {
                    seq.getValue().forEach(c -> factRef(c, "fingerprint"));
                } else {
                    error(k, "fingerprint must be a list of fact names, like [external_kill.subtype].");
                }
            }
            if (r.containsKey("data")) {
                if (r.get("data") instanceof MappingNode dm) {
                    bannedKeys(dm, 0);
                } else {
                    error(r.get("data"), "The result data must be a set of keys.");
                }
            }
        }

        void checkSeverity(Node n, boolean issues, boolean allowFrom) {
            if (n instanceof SequenceNode) {
                error(n, "Severity lists are not supported yet. Use one word, or { from: fact, fallback: word }.");
            } else if (n instanceof MappingNode m) {
                if (hasKey(m, "cases")) {
                    checkCases(m);
                } else if (allowFrom) {
                    checkFromFallback(n, false);
                } else {
                    error(n, "severity must be one word: critical, warning or info.");
                }
            } else {
                String v = expectString(n, "severity");
                if (v == null) {
                    return;
                }
                if (v.equals("none") && !issues) {
                    return;
                }
                if (!SEVERITIES.contains(v)) {
                    error(n, "severity must be critical, warning or info, not '" + v + "'." + suggest(v, SEVERITIES));
                }
            }
        }

        /** { cases: [ { when: ..., severity: word }, ... ], else: word }. The first case that matches wins. */
        void checkCases(MappingNode m) {
            Map<String, Node> r = entries(m, CASES_KEYS, Set.of(), "severity cases");
            Node cases = r.get("cases");
            if (!(cases instanceof SequenceNode seq) || seq.getValue().isEmpty()) {
                error(cases == null ? m : cases, "cases must be a list of { when: test, severity: word }.");
            } else {
                for (Node c : seq.getValue()) {
                    if (!(c instanceof MappingNode cm)) {
                        error(c, "Each case needs { when: test, severity: word }.");
                        continue;
                    }
                    Map<String, Node> one = entries(cm, CASE_KEYS, Set.of(), "a severity case");
                    if (one.get("when") == null) {
                        error(cm, "This case needs a 'when' test.");
                    } else {
                        checkWhen(one.get("when"), 0);
                    }
                    if (one.get("severity") == null) {
                        error(cm, "This case needs a 'severity' word.");
                    } else {
                        severityWord(one.get("severity"), "severity");
                    }
                }
            }
            if (r.get("else") == null) {
                error(m, "Severity cases need an 'else' word. Say what to use when no case matches.");
            } else {
                severityWord(r.get("else"), "else");
            }
        }

        private void severityWord(Node n, String what) {
            String w = expectString(n, what);
            if (w != null && !SEVERITIES.contains(w)) {
                error(n, what + " must be critical, warning or info, not '" + w + "'." + suggest(w, SEVERITIES));
            }
        }

        private static boolean hasKey(MappingNode m, String key) {
            for (NodeTuple t : m.getValue()) {
                if (t.getKeyNode() instanceof ScalarNode k && key.equals(k.getValue())) {
                    return true;
                }
            }
            return false;
        }

        /** { from: fact, fallback: ... }. For a crash mod the fallback is a fact; for a severity it is a word. */
        void checkFromFallback(Node n, boolean fallbackIsFact) {
            if (!(n instanceof MappingNode m)) {
                error(n, "This needs { from: fact, fallback: " + (fallbackIsFact ? "fact" : "word") + " }.");
                return;
            }
            Map<String, Node> r = entries(m, FROM_KEYS, Set.of(), "from/fallback");
            if (!r.containsKey("from")) {
                error(m, "This needs a 'from' fact.");
            } else {
                factRef(r.get("from"), "from");
            }
            if (!r.containsKey("fallback")) {
                error(m, "This needs a 'fallback'. Say what to use when the fact is absent.");
            } else if (fallbackIsFact) {
                factRef(r.get("fallback"), "fallback");
            } else {
                String w = expectString(r.get("fallback"), "fallback");
                if (w != null && !SEVERITIES.contains(w)) {
                    error(r.get("fallback"), "fallback must be critical, warning or info, not '" + w + "'.");
                }
            }
        }

        void factRef(Node n, String what) {
            String name = expectString(n, what);
            if (name != null && facts.get(name).isEmpty()) {
                unknownFact(n, name);
            }
        }

        void unknownFact(Node at, String name) {
            flaggedUnknown.add(name);
            add(Level.WARNING, at, Diagnostic.UNKNOWN_FACT + name + " (this rule is skipped on this WatchTower)."
                    + suggest(name, facts.names()));
        }

        // ---- text, data, tests ----

        void checkText(MappingNode rule, Node text, Node textId) {
            if (textId != null) {
                expectString(textId, "text_id");
            }
            if (text == null) {
                if (textId == null) {
                    missing(rule, "text");
                }
                return;
            }
            if (!(text instanceof MappingNode m)) {
                error(text, "text must have a summary, for example text: { summary: \"...\" }.");
                return;
            }
            Map<String, Node> t = entries(m, TEXT_KEYS, Set.of(), "text");
            if (!t.containsKey("summary") && textId == null) {
                error(m, "text needs a 'summary'.");
            }
            for (String k : List.of("summary", "title", "detail")) {
                if (t.containsKey(k)) {
                    expectString(t.get(k), "text." + k);
                }
            }
            if (t.containsKey("fix_steps")) {
                if (t.get("fix_steps") instanceof SequenceNode seq) {
                    seq.getValue().forEach(c -> expectString(c, "text.fix_steps"));
                } else {
                    error(t.get("fix_steps"), "fix_steps must be a list of sentences.");
                }
            }
            bannedWords(text, 0);
            for (String k : List.of("summary", "title", "detail")) {
                if (t.containsKey(k)) {
                    placeholders(t.get(k));
                }
            }
            if (t.get("fix_steps") instanceof SequenceNode seq) {
                seq.getValue().forEach(this::placeholders);
            }
        }

        /** An unknown placeholder format is an error, not something to find out at run time. */
        void placeholders(Node n) {
            if (n instanceof ScalarNode s && s.getValue() != null) {
                for (String problem : TextFormatter.problems(s.getValue())) {
                    error(s, problem);
                }
                Set<String> said = new java.util.HashSet<>();
                for (String name : TextFormatter.names(s.getValue())) {
                    if (facts.get(name).isEmpty() && !flaggedUnknown.contains(name) && said.add(name)) {
                        error(s, "The text uses {" + name + "} but no fact has that name."
                                + suggest(name, facts.names()));
                    }
                }
            }
        }

        void checkData(Node n) {
            if (!(n instanceof MappingNode m)) {
                error(n, "data must be { copy: fact }.");
                return;
            }
            Map<String, Node> d = entries(m, Set.of("copy"), Set.of(), "data");
            if (d.containsKey("copy")) {
                factRef(d.get("copy"), "data.copy");
            }
        }

        void checkTests(Node n) {
            if (!(n instanceof SequenceNode seq)) {
                error(n, "tests must be a list.");
                return;
            }
            for (Node item : seq.getValue()) {
                if (!(item instanceof MappingNode m)) {
                    error(item, "Each test must have must_match or must_not_match.");
                    continue;
                }
                Map<String, Node> t = entries(m, TEST_KEYS, Set.of(), "a test");
                for (Node list : t.values()) {
                    if (list == t.get("must_not_match_rule")) {
                        checkNamedRules(list);
                    } else if (list instanceof SequenceNode s) {
                        s.getValue().forEach(c -> expectString(c, "tests"));
                    } else {
                        error(list, "Give a list of sample names.");
                    }
                }
            }
        }

        /** must_not_match_rule: a list of { sample: name, rule: rule id }. */
        void checkNamedRules(Node n) {
            if (!(n instanceof SequenceNode seq)) {
                error(n, "Give a list of { sample, rule } pairs.");
                return;
            }
            for (Node item : seq.getValue()) {
                if (!(item instanceof MappingNode m)) {
                    error(item, "Each entry must be { sample: <name>, rule: <rule id> }.");
                    continue;
                }
                Map<String, Node> e = entries(m, Set.of("sample", "rule"), Set.of(), "a must_not_match_rule entry");
                for (String key : List.of("sample", "rule")) {
                    if (e.containsKey(key)) {
                        expectString(e.get(key), key);
                    } else {
                        error(m, "Each entry needs a " + key + ".");
                    }
                }
            }
        }

        // ---- banned words ----

        /** Words that are code, not prose, may not appear in text values. */
        void bannedWords(Node n, int depth) {
            if (depth > MAX_DEPTH) {
                error(n, "This text is nested more than " + MAX_DEPTH + " levels deep. Flatten it.");
                return;
            }
            if (n instanceof MappingNode m) {
                m.getValue().forEach(t -> bannedWords(t.getValueNode(), depth + 1));
            } else if (n instanceof SequenceNode s) {
                s.getValue().forEach(c -> bannedWords(c, depth + 1));
            } else if (n instanceof ScalarNode s && s.getValue() != null) {
                String lower = s.getValue().toLowerCase(Locale.ROOT);
                for (String tok : new TreeSet<>(BANNED_IN_TEXT)) {
                    if (Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(tok) + "(?![a-z0-9_])").matcher(lower).find()) {
                        error(s, "The word '" + tok + "' is not allowed in a rule.");
                        return;
                    }
                }
                if (BANNED_IN_TEXT.contains(lower.trim())) {
                    error(s, "The word '" + lower.trim() + "' is not allowed in a rule.");
                }
            }
        }

        /** Free-form maps have no fixed key set, so check their keys for banned words directly. */
        void bannedKeys(MappingNode m, int depth) {
            if (depth > MAX_DEPTH) {
                error(m, "This data is nested more than " + MAX_DEPTH + " levels deep. Flatten it.");
                return;
            }
            for (NodeTuple t : m.getValue()) {
                if (t.getKeyNode() instanceof ScalarNode k && k.getValue() != null
                        && BANNED_TOKENS.contains(k.getValue().toLowerCase(Locale.ROOT))) {
                    error(k, "The key '" + k.getValue() + "' is not allowed in a rule.");
                }
                if (t.getValueNode() instanceof MappingNode child) {
                    bannedKeys(child, depth + 1);
                }
            }
        }

        // ---- shared helpers ----

        /**
         * Reads the keys of a mapping. Reports reserved keys ("not supported yet"), banned words,
         * and unknown keys with a suggestion. Returns key to value node (first wins).
         */
        Map<String, Node> entries(MappingNode m, Set<String> allowed, Set<String> reserved, String where) {
            Map<String, Node> result = new LinkedHashMap<>();
            for (NodeTuple t : m.getValue()) {
                if (!(t.getKeyNode() instanceof ScalarNode k)) {
                    error(t.getKeyNode(), "Keys in " + where + " must be plain words.");
                    continue;
                }
                String key = k.getValue();
                if (BANNED_TOKENS.contains(key.toLowerCase(Locale.ROOT))) {
                    error(k, "The key '" + key + "' is not allowed in a rule.");
                    continue;
                }
                if (reserved.contains(key)) {
                    error(k, "'" + key + "' is not supported yet. Remove it from " + where + ".");
                    continue;
                }
                if (!allowed.contains(key)) {
                    String s = suggest(key, allowed);
                    error(k, "Unknown key '" + key + "' in " + where + "."
                            + (s.isEmpty() ? " Allowed keys: " + String.join(", ", new TreeSet<>(allowed)) + "." : s));
                    continue;
                }
                result.putIfAbsent(key, t.getValueNode());
            }
            return result;
        }

        /** suppress_if_raised: rule ids, none of them this rule, allowed on issues rules only. */
        private void checkSuppressIfRaised(Node n, String selfId, String showsOn) {
            if (showsOn != null && !"issues".equals(showsOn)) {
                error(n, "suppress_if_raised only works on rules that show on issues.");
            }
            List<Node> items = n instanceof SequenceNode seq ? seq.getValue() : List.of(n);
            for (Node c : items) {
                String v = expectString(c, "suppress_if_raised");
                if (v == null) {
                    continue;
                }
                if (!isValidRuleId(v)) {
                    error(c, "'" + v + "' is not a valid rule id. Use area.group.name in lower case, "
                            + "for example issue.disk.high.");
                } else if (v.equals(selfId)) {
                    error(c, "A rule cannot list its own id in suppress_if_raised.");
                }
            }
        }

        String expectString(Node n, String what) {
            if (!(n instanceof ScalarNode s)) {
                error(n, what + " must be a single word or sentence.");
                return null;
            }
            if (!s.getTag().equals(Tag.STR)) {
                if (s.getTag().equals(Tag.NULL)) {
                    error(n, what + " is empty.");
                } else {
                    error(n, "'" + s.getValue() + "' reads as " + describe(s.getTag()) + ". Put it in quotes.");
                }
                return null;
            }
            return s.getValue();
        }

        Double expectNumber(Node n, String what) {
            if (n instanceof ScalarNode s && (s.getTag().equals(Tag.INT) || s.getTag().equals(Tag.FLOAT))
                    && s.getScalarStyle() == DumperOptions.ScalarStyle.PLAIN) {
                try {
                    double d = Double.parseDouble(s.getValue().replace("_", ""));
                    if (Double.isFinite(d)) {
                        return d;
                    }
                } catch (NumberFormatException ignored) {
                    // reported below
                }
            }
            error(n, what + " needs a finite number.");
            return null;
        }

        Long expectInt(Node n, String what) {
            if (n instanceof ScalarNode s && s.getTag().equals(Tag.INT)) {
                try {
                    return Long.decode(s.getValue().replace("_", ""));
                } catch (NumberFormatException ignored) {
                    // reported below
                }
            }
            error(n, what + " must be a whole number.");
            return null;
        }

        void expectBool(Node n, String what) {
            if (!(n instanceof ScalarNode s) || !s.getTag().equals(Tag.BOOL)
                    || !("true".equals(s.getValue()) || "false".equals(s.getValue()))) {
                error(n, what + " must be true or false.");
            }
        }

        static String describe(Tag t) {
            if (t.equals(Tag.FLOAT)) {
                return "a decimal number";
            }
            if (t.equals(Tag.INT)) {
                return "a whole number";
            }
            if (t.equals(Tag.BOOL)) {
                return "true or false";
            }
            return "something other than text";
        }
    }

    // ---- suggestions ----

    /** " Did you mean 'x'?" for the closest allowed word within 2 edits, or "". */
    static String suggest(String word, Set<String> allowed) {
        String best = null;
        int bestD = 3;
        for (String a : new TreeSet<>(allowed)) {
            int d = levenshtein(word, a);
            if (d < bestD) {
                bestD = d;
                best = a;
            }
        }
        return best == null ? "" : " Did you mean '" + best + "'?";
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }
}
