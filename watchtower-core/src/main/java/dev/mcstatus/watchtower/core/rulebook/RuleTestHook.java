package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.mcstatus.watchtower.core.util.Json;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

/**
 * Runs the {@code tests:} of one rule through {@link RuleRunner}. A test names sample files:
 * {@code must_match} samples must give a finding from this rule, {@code must_not_match} samples must
 * not. A sample is a JSON object {@code { "scope": { "minecraft": "1.21.1", "loader": "neoforge" },
 * "facts": { "fact.name": value } }}; the scope is optional. Reading the sample text is left to the
 * caller, so this class never touches the disk.
 */
final class RuleTestHook implements RulebookLoader.TestHook {

    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,100}");
    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), 262_144);

    private final Function<String, String> samples;
    private final RunLimits limits;
    private final java.util.function.LongSupplier clock;
    private final RegexClock regexClock;

    private RuleTestHook(Function<String, String> samples, RunLimits limits,
                         java.util.function.LongSupplier clock, RegexClock regexClock) {
        this.samples = samples;
        this.limits = limits;
        this.clock = clock;
        this.regexClock = regexClock;
    }

    /**
     * A hook that gets sample text by name (null when there is none). The scan budget reads
     * {@code System.nanoTime} and the regex searches use {@link RegexClock#live()}.
     */
    static RuleTestHook reading(Function<String, String> samples) {
        return new RuleTestHook(samples, LIMITS, System::nanoTime, RegexClock.live());
    }

    /** Same, with its own limits and one clock for everything (tests use this to make a regex time out). */
    static RuleTestHook reading(Function<String, String> samples, RunLimits limits,
                                java.util.function.LongSupplier clock) {
        return new RuleTestHook(samples, limits, clock, RegexClock.single(clock));
    }

    @Override
    public List<String> failures(Rule rule, MappingNode ruleRoot) {
        return failures(rule, ruleRoot, new Rulebook("", "", List.of(), Map.of(), Map.of(), Map.of(), java.util.Set.of()));
    }

    @Override
    public List<String> failures(Rule rule, MappingNode ruleRoot, Rulebook context) {
        List<String> out = new ArrayList<>();
        if (rule.disabled()) {
            return out;
        }
        Node tests = null;
        for (NodeTuple t : ruleRoot.getValue()) {
            if (t.getKeyNode() instanceof ScalarNode k && "tests".equals(k.getValue())) {
                tests = t.getValueNode();
            }
        }
        if (!(tests instanceof SequenceNode seq)) {
            return out;
        }
        // The rule's own test runs start clean, and its live strikes and pause are put back afterwards, so
        // load-time tests never leave a pause behind or lift one.
        RuleStrikes.State live = RuleStrikes.snapshot(rule);
        RuleStrikes.reset(rule);
        try {
            runTests(out, seq, rule, context);
        } finally {
            RuleStrikes.restore(rule, live);
        }
        return out;
    }

    private void runTests(List<String> out, SequenceNode seq, Rule rule, Rulebook context) {
        for (Node item : seq.getValue()) {
            if (!(item instanceof MappingNode m)) {
                continue;
            }
            for (NodeTuple t : m.getValue()) {
                if (!(t.getKeyNode() instanceof ScalarNode k) || !(t.getValueNode() instanceof SequenceNode names)) {
                    continue;
                }
                if ("must_not_match_rule".equals(k.getValue())) {
                    checkNamedRules(out, names, context);
                    continue;
                }
                boolean wantMatch = "must_match".equals(k.getValue());
                if (!wantMatch && !"must_not_match".equals(k.getValue())) {
                    continue;
                }
                for (Node nameNode : names.getValue()) {
                    String name = nameNode instanceof ScalarNode s ? s.getValue() : "";
                    String problem = check(context, rule, name, wantMatch);
                    if (problem != null) {
                        out.add(k.getValue() + " " + name + " " + problem);
                    }
                }
            }
        }
    }

    /**
     * {@code must_not_match_rule}: each entry names a sample and another rule; that one rule, run alone on the
     * sample, must give no finding. The loader hands over no other rules while it loads, so an empty context
     * skips the form and the rulebook check, which holds every rule, does it.
     */
    private void checkNamedRules(List<String> out, SequenceNode entries, Rulebook context) {
        if (context.rules().isEmpty()) {
            return;
        }
        for (Node item : entries.getValue()) {
            String sample = "";
            String ruleId = "";
            if (item instanceof MappingNode m) {
                for (NodeTuple t : m.getValue()) {
                    if (t.getKeyNode() instanceof ScalarNode k && t.getValueNode() instanceof ScalarNode v) {
                        if ("sample".equals(k.getValue())) {
                            sample = v.getValue();
                        } else if ("rule".equals(k.getValue())) {
                            ruleId = v.getValue();
                        }
                    }
                }
            }
            if (sample.isEmpty() || ruleId.isEmpty()) {
                out.add("must_not_match_rule has an entry that is not { sample: <name>, rule: <id> }");
                continue;
            }
            String label = "must_not_match_rule " + sample + " " + ruleId + " ";
            Rule named = null;
            for (Rule r : context.rules()) {
                if (r.id().equals(ruleId)) {
                    named = r;
                }
            }
            if (named == null) {
                out.add(label + "names a rule that does not exist");
                continue;
            }
            String problem = check(context, named.withFreshTimeouts(), sample, false);
            if (problem != null) {
                out.add(label + problem);
            }
        }
    }

    /** Null when the sample behaves as the test says, else a plain-English description of what happened. */
    private String check(Rulebook context, Rule rule, String name, boolean wantMatch) {
        if (!SAFE_NAME.matcher(name).matches()) {
            return "is not a usable sample name";
        }
        String text = samples.apply(name);
        if (text == null) {
            return "has no sample file (looked for samples/" + name + ".json)";
        }
        Facts facts;
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            facts = factsFrom(o.getAsJsonObject("facts"), o.has("scope") ? o.getAsJsonObject("scope") : null);
        } catch (RuntimeException e) {
            return "has a sample file that could not be read (" + firstLine(e.getMessage()) + ")";
        }
        RunResult r = RuleRunner.runAlone(context, rule, facts, limits, clock, regexClock);
        boolean found = !r.findings().isEmpty();
        if (wantMatch && !found) {
            return "gave no finding" + (r.skipped().isEmpty() ? "" : " (" + r.skipped().get(0).message() + ")");
        }
        if (!wantMatch && found) {
            return "gave a finding";
        }
        return null;
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "unknown problem";
        }
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    /**
     * Builds facts from the JSON of a sample or conformance case. Numbers become Long when whole, else
     * Double. Throws {@link IllegalArgumentException} for an unknown fact or a wrong value type.
     */
    static Facts factsFrom(JsonObject facts, JsonObject scope) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        if (facts != null) {
            for (Map.Entry<String, JsonElement> e : facts.entrySet()) {
                b.put(e.getKey(), value(e.getValue(), 0));
            }
        }
        if (scope != null) {
            b.scope(new ServerScope(Json.str(scope, "minecraft", ""), Json.str(scope, "loader", ""), "", Json.str(scope, "watchtower", "")));
        }
        return b.build();
    }

    private static Object value(JsonElement e, int depth) {
        if (depth > 10) {
            throw new IllegalArgumentException("a fact value is nested too deeply");
        }
        if (e instanceof JsonPrimitive p) {
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                double d = p.getAsDouble();
                return d == Math.rint(d) && Math.abs(d) < 1e15 ? (Object) (long) d : (Object) d;
            }
            return p.getAsString();
        }
        if (e instanceof JsonArray a) {
            List<Object> l = new ArrayList<>();
            a.forEach(x -> l.add(value(x, depth + 1)));
            return l;
        }
        throw new IllegalArgumentException("a fact value must be text, a number, true/false or a list");
    }
}
