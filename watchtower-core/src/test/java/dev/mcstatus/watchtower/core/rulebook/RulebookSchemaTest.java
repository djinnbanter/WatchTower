package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.*;

import dev.mcstatus.watchtower.core.rulebook.Diagnostic.Level;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;

class RulebookSchemaTest {

    private static final FactCatalogue FACTS = FactCatalogue.builtin();

    private static Node compose(String yaml) {
        return new Yaml().compose(new StringReader(yaml));
    }

    private static List<Diagnostic> check(String yaml) {
        return RulebookSchema.check(compose(yaml), "rules/test.yaml", FACTS);
    }

    private static List<Diagnostic> errors(List<Diagnostic> all) {
        return all.stream().filter(d -> d.level() == Level.ERROR).toList();
    }

    /** A rule that passes the check; tests replace one part of it. */
    private static String rule(String idLine, String appliesTo, String priority, String result, String text) {
        return idLine + "\n"
                + "shows_on: issues\n"
                + "applies_to: " + appliesTo + "\n"
                + "priority: " + priority + "\n"
                + "when: { fact: mc.tps.overworld.mspt, above: 50 }\n"
                + "result: " + result + "\n"
                + "text: " + text + "\n";
    }

    private static final String GOOD_ID = "id: issue.lag.mspt-high";
    private static final String GOOD_APPLIES = "{ minecraft: [\"all versions\"], loader: [\"all loaders\"] }";
    private static final String GOOD_RESULT = "{ severity: warning }";
    private static final String GOOD_TEXT = "{ summary: Tick lag detected }";

    private static String good() {
        return rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT, GOOD_TEXT);
    }

    @Test
    void bareNumberAsVersionOperandIsRefused() {
        // server.minecraft_version is not in the catalogue; system.java_version is a VERSION fact too.
        for (String op : new String[] {"at_least", "at_most", "above", "below"}) {
            List<Diagnostic> found = errors(check(good().replace("{ fact: mc.tps.overworld.mspt, above: 50 }",
                    "{ fact: system.java_version, " + op + ": 1.21 }")));
            assertEquals(1, found.size(), op + " " + found);
            assertEquals("write versions in quotes, for example \"1.21\"", found.get(0).message());
        }
        List<Diagnostic> between = errors(check(good().replace("{ fact: mc.tps.overworld.mspt, above: 50 }",
                "{ fact: system.java_version, between: [17, \"21\"] }")));
        assertEquals(1, between.size(), between.toString());
        assertEquals("write versions in quotes, for example \"1.21\"", between.get(0).message());
        assertEquals(List.of(), errors(check(good().replace("{ fact: mc.tps.overworld.mspt, above: 50 }",
                "{ fact: system.java_version, at_least: \"1.21\" }"))));
    }

    @Test
    void isValidRuleIdRejectsBadIds() {
        assertFalse(RulebookSchema.isValidRuleId("DISK_HIGH"));
        assertFalse(RulebookSchema.isValidRuleId("spark.source.create.present"));
        assertFalse(RulebookSchema.isValidRuleId("issue.disk.high.extra"));
        assertFalse(RulebookSchema.isValidRuleId("Crash.Disk.High"));
        assertFalse(RulebookSchema.isValidRuleId(null));
        assertFalse(RulebookSchema.isValidRuleId("crash.disk"));
        assertFalse(RulebookSchema.isValidRuleId("crash..high"));
    }

    @Test
    void isValidRuleIdAcceptsGoodIds() {
        assertTrue(RulebookSchema.isValidRuleId("issue.disk.high"));
        assertTrue(RulebookSchema.isValidRuleId("crash.create.contraption-null-axis"));
        assertTrue(RulebookSchema.isValidRuleId("spark.compare.simulation-distance"));
    }

    @Test
    void goodRuleHasNoErrors() {
        assertEquals(List.of(), check(good()));
    }

    @Test
    void emptyAppliesToIsOneError() {
        for (String empty : List.of("{}", "{ minecraft: [], loader: [] }", "[]")) {
            List<Diagnostic> d = errors(check(rule(GOOD_ID, empty, "50", GOOD_RESULT, GOOD_TEXT)));
            assertEquals(1, d.size(), empty + " -> " + d);
            assertTrue(d.get(0).message().contains("applies_to is empty"), d.get(0).message());
        }
    }

    @Test
    void allVersionsTagWithNamedLoaderIsFine() {
        String a = "{ minecraft: [\"all versions\"], loader: [neoforge] }";
        assertEquals(List.of(), errors(check(rule(GOOD_ID, a, "50", GOOD_RESULT, GOOD_TEXT))));
    }

    @Test
    void unquotedVersionIsAnError() {
        String a = "{ minecraft: [1.21], loader: [neoforge] }";
        List<Diagnostic> d = errors(check(rule(GOOD_ID, a, "50", GOOD_RESULT, GOOD_TEXT)));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("Put it in quotes"), d.get(0).message());
    }

    @Test
    void unknownLoaderAndVersionAreErrors() {
        String a = "{ minecraft: [\"1.21.1\", \"banana\"], loader: [bukkit] }";
        assertEquals(2, errors(check(rule(GOOD_ID, a, "50", GOOD_RESULT, GOOD_TEXT))).size());
    }

    @Test
    void unknownKeyGetsDidYouMean() {
        String yaml = good().replace("shows_on:", "shwos_on:");
        List<Diagnostic> d = errors(check(yaml));
        assertTrue(d.stream().anyMatch(x -> x.message().contains("Did you mean 'shows_on'")), d.toString());
    }

    @Test
    void metaCarriesThePlainFactsOfABuiltInCrashRule() {
        String meta = "meta:\n  primary_mod_id: create\n  issue_id: MOD_RUNTIME_CREATE\n  description: A note\n";
        assertEquals(List.of(), errors(check(good() + meta)));
    }

    @Test
    void metaRefusesAKeyItDoesNotKnow() {
        List<Diagnostic> d = errors(check(good() + "meta:\n  primary_mod: create\n"));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("primary_mod"), d.toString());
    }

    @Test
    void metaValuesMustBeText() {
        List<Diagnostic> d = errors(check(good() + "meta:\n  issue_id: [a, b]\n"));
        assertEquals(1, d.size(), d.toString());
    }

    @Test
    void crashFamilyMustBeKnown() {
        assertEquals(List.of(), errors(check(good() + "meta:\n  family: hang\n")));
        List<Diagnostic> d = errors(check(good() + "meta:\n  family: panic\n"));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("family"), d.toString());
    }

    @Test
    void crashFamilyIsOnePerKind() throws Exception {
        java.util.Map<String, String> seen = new java.util.TreeMap<>();
        try (java.io.InputStream in = RulebookSchemaTest.class.getResourceAsStream("/rulebook/builtin.json.gz")) {
            Rulebook book = RulebookLoader.loadBundle(in, Source.BUILTIN).book();
            for (Rule r : book.rules()) {
                if (!"crashes".equals(r.showsOn()) || r.disabled() || r.legacy()) {
                    continue;
                }
                Object type = r.resultSpec().get("type");
                if (type == null) {
                    continue;
                }
                String family = r.meta().get("family");
                assertNotNull(family, r.id() + " has a crash kind but no meta.family");
                String before = seen.put(String.valueOf(type), family);
                assertTrue(before == null || before.equals(family), type + " is in two families: " + before + ", " + family);
            }
        }
        assertTrue(seen.size() >= 15, seen.toString());
    }

    @Test
    void farOffKeyListsAllowedKeysInstead() {
        List<Diagnostic> d = errors(check(good() + "zzzzzzzzzz: 1\n"));
        assertEquals(1, d.size());
        assertFalse(d.get(0).message().contains("Did you mean"));
        assertTrue(d.get(0).message().contains("Allowed keys"));
    }

    @Test
    void priorityOutOfRangeIsAnError() {
        assertEquals(1, errors(check(rule(GOOD_ID, GOOD_APPLIES, "1001", GOOD_RESULT, GOOD_TEXT))).size());
        assertEquals(1, errors(check(rule(GOOD_ID, GOOD_APPLIES, "-1", GOOD_RESULT, GOOD_TEXT))).size());
        assertEquals(0, errors(check(rule(GOOD_ID, GOOD_APPLIES, "1000", GOOD_RESULT, GOOD_TEXT))).size());
        assertEquals(0, errors(check(rule(GOOD_ID, GOOD_APPLIES, "0", GOOD_RESULT, GOOD_TEXT))).size());
    }

    @Test
    void textContainingExecIsAnError() {
        List<Diagnostic> d = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT,
                "{ summary: \"Please exec this now\" }")));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("exec"));
    }

    @Test
    void unknownTextFormatIsAnError() {
        List<Diagnostic> d = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT,
                "{ summary: \"Ticks take {mc.tps.overworld.mspt:percent} ms\" }")));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("percent"), d.get(0).message());
    }

    @Test
    void unknownFormatInFixStepIsAnError() {
        List<Diagnostic> d = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT,
                "{ summary: Ok, fix_steps: [\"Free {system.disk_free_gb:gigs}\"] }")));
        assertEquals(1, d.size(), d.toString());
    }

    @Test
    void placeholderNamingNoFactIsAnError() {
        List<Diagnostic> d = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT,
                "{ summary: \"Lag on {no.such.fact}\" }")));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("no.such.fact"), d.get(0).message());
        assertEquals("rules/test.yaml", d.get(0).file());
        assertTrue(d.get(0).line() > 0);
    }

    @Test
    void placeholderNamingNoFactInFixStepIsAnError() {
        assertEquals(1, errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT,
                "{ summary: Ok, fix_steps: [\"Check {no.such.fact}\"] }"))).size());
    }

    @Test
    void placeholderNamingCatalogueFactOutsideWhenIsClean() {
        assertEquals(List.of(), check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT,
                "{ summary: \"Swap {system.swap_used_mb:bytes}\" }")));
    }

    @Test
    void unknownFactAlreadyFlaggedInWhenIsNotReportedTwice() {
        List<Diagnostic> d = check(good().replace("{ fact: mc.tps.overworld.mspt, above: 50 }",
                "{ fact: no.such.fact, above: 50 }").replace("{ summary: Tick lag detected }", "{ summary: \"Lag {no.such.fact}\" }"));
        assertEquals(List.of(), errors(d));
    }

    @Test
    void knownTextFormatsAreFine() {
        assertEquals(List.of(), errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT,
                "{ summary: \"{mc.tps.overworld.mspt:1dp} ms, {crash.group.count:plural:crash:crashes}\" }"))));
    }

    @Test
    void ordinaryWordsLikeRuntimeAndProcessAreFineInText() {
        assertEquals(List.of(), check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT,
                "{ summary: \"Restart the process after the Java runtime updates\" }")));
    }

    @Test
    void bannedKeyIsAnError() {
        List<Diagnostic> d = errors(check(good() + "exec: ls\n"));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("exec"));
    }

    @Test
    void reservedKeysSayNotSupportedYet() {
        for (String key : List.of("sustained", "for_each", "params", "variants", "let")) {
            List<Diagnostic> d = errors(check(good() + key + ": 3\n"));
            assertEquals(1, d.size(), key + " -> " + d);
            assertTrue(d.get(0).message().contains("not supported yet"), d.get(0).message());
            assertTrue(d.get(0).message().contains(key));
        }
    }

    @Test
    void issueSeverityFromFactWithFallbackIsFine() {
        String r = "{ severity: { from: join.entry.mod_id, fallback: warning } }";
        assertEquals(List.of(), errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", r, GOOD_TEXT))));
    }

    @Test
    void issueSeverityFromWithoutFallbackIsAnError() {
        String r = "{ severity: { from: join.entry.mod_id } }";
        List<Diagnostic> d = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", r, GOOD_TEXT)));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("fallback"));
    }

    @Test
    void badSeverityWordIsAnError() {
        List<Diagnostic> d = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", "{ severity: urgent }", GOOD_TEXT)));
        assertEquals(1, d.size(), d.toString());
        assertTrue(d.get(0).message().contains("urgent"));
    }

    @Test
    void severityListIsNotSupportedYet() {
        String r = "{ severity: [ { value: warning } ] }";
        List<Diagnostic> d = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", r, GOOD_TEXT)));
        assertEquals(1, d.size());
        assertTrue(d.get(0).message().contains("not supported yet"));
    }

    @Test
    void unknownFactIsAWarningWithTheSharedPrefix() {
        String yaml = good().replace("mc.tps.overworld.mspt", "mc.tps.overwrold.mspt");
        List<Diagnostic> all = check(yaml);
        assertEquals(List.of(), errors(all));
        Diagnostic w = all.stream().filter(x -> x.level() == Level.WARNING).findFirst().orElseThrow();
        assertTrue(w.message().startsWith(Diagnostic.UNKNOWN_FACT + "mc.tps.overwrold.mspt"), w.message());
        assertEquals(FactCatalogue.UNKNOWN_FACT, Diagnostic.UNKNOWN_FACT);
    }

    @Test
    void limitTimesRules() {
        String ok = good().replace("above: 50", "above: { limit: tick.mspt_warn, times: 0.5 }");
        assertEquals(List.of(), errors(check(ok)));
        for (String bad : List.of("{ limit: x, times: 0 }", "{ limit: x, times: -2 }", "{ limit: x, times: .inf }",
                "{ limit: x, times: abc }", "{ list: x, times: 2 }", "{ times: 2 }")) {
            assertEquals(1, errors(check(good().replace("above: 50", "above: " + bad))).size(), bad);
        }
    }

    @Test
    void operatorMustFitTheFactType() {
        // crash.text.combined is TEXT: at_least makes no sense
        String yaml = good().replace("fact: mc.tps.overworld.mspt, above: 50",
                "fact: crash.text.combined, at_least: 3");
        assertEquals(1, errors(check(yaml)).size());
        String rx = good().replace("fact: mc.tps.overworld.mspt, above: 50",
                "fact: crash.text.combined, regex: \"outofmemory\"");
        assertEquals(List.of(), check(rx));
        String longRx = good().replace("fact: mc.tps.overworld.mspt, above: 50",
                "fact: crash.text.combined, regex: \"" + "a".repeat(501) + "\"");
        assertEquals(1, errors(check(longRx)).size());
    }

    @Test
    void combinatorsAndModTestsParse() {
        String when = "when:\n  all:\n    - { fact: crash.text.combined, contains: oom }\n"
                + "    - any:\n        - { mod.installed: create }\n        - { mod: create, version_below: \"6.0\" }\n"
                + "    - not: { fact: crash.is_oom, present: false }\n";
        String yaml = good().replace("when: { fact: mc.tps.overworld.mspt, above: 50 }\n", when);
        assertEquals(List.of(), check(yaml));
    }

    @Test
    void diagnosticsCarryFileLineAndRuleId() {
        String yaml = good().replace("priority: 50", "priority: 5000");
        Diagnostic d = errors(check(yaml)).get(0);
        assertEquals("rules/test.yaml", d.file());
        assertEquals(4, d.line());
        assertEquals("issue.lag.mspt-high", d.ruleId());
    }

    @Test
    void checkNeverThrowsOnOddRoots() {
        assertEquals(1, RulebookSchema.check(compose("- a\n- b\n"), "x.yaml", FACTS).size());
        assertEquals(1, RulebookSchema.check(compose("just text"), "x.yaml", FACTS).size());
        assertEquals(1, RulebookSchema.check(null, "x.yaml", FACTS).size());
    }

    @Test
    void disabledRuleNeedsOnlyItsId() {
        assertEquals(List.of(), check("id: issue.lag.mspt-high\ndisabled: true\n"));
    }

    @Test
    void legacyKeyIsNotAllowedAndExemptsNothing() {
        String yaml = rule("id: my-old-rule", GOOD_APPLIES, "5000", GOOD_RESULT, GOOD_TEXT) + "legacy: true\n";
        List<Diagnostic> d = errors(check(yaml));
        assertTrue(d.stream().anyMatch(x -> x.message().contains("Unknown key 'legacy'")), d.toString());
        assertTrue(d.stream().anyMatch(x -> x.message().contains("not a valid rule id")), d.toString());
        assertTrue(d.stream().anyMatch(x -> x.message().contains("priority must be")), d.toString());
    }

    // ---- Rule ----

    @Test
    void ruleAccessorsArePublic() throws Exception {
        for (String name : List.of("id", "source", "replaces", "disabled", "showsOn", "priority", "factsRead")) {
            Method m = Rule.class.getMethod(name);
            assertTrue(Modifier.isPublic(m.getModifiers()), name);
        }
        assertTrue(Modifier.isPublic(Rule.class.getModifiers()));
        assertTrue(Modifier.isFinal(Rule.class.getModifiers()));
    }

    @Test
    void parsedRuleReportsReplacesAndDefaults() {
        String yaml = good() + "replaces: [a.b.c]\n";
        Rule r = Rule.fromNode((MappingNode) compose(yaml), Source.OFFICIAL);
        assertEquals(List.of("a.b.c"), r.replaces());
        assertFalse(r.disabled());
        assertEquals("issue.lag.mspt-high", r.id());
        assertEquals("issues", r.showsOn());
        assertEquals(50, r.priority());
        assertEquals(Source.OFFICIAL, r.source());
        assertEquals(Set.of("mc.tps.overworld.mspt"), r.factsRead());
        assertThrows(UnsupportedOperationException.class, () -> r.replaces().add("x"));
        assertThrows(UnsupportedOperationException.class, () -> r.factsRead().add("x"));
    }

    @Test
    void ruleWithoutReplacesHasEmptyList() {
        Rule r = Rule.fromNode((MappingNode) compose(good()), Source.LOCAL);
        assertEquals(List.of(), r.replaces());
    }

    @Test
    void levenshteinBasics() {
        assertEquals(0, RulebookSchema.levenshtein("abc", "abc"));
        assertEquals(2, RulebookSchema.levenshtein("shwos_on", "shows_on"));
        assertEquals(3, RulebookSchema.levenshtein("kitten", "sitting"));
    }

    // ---- review fixes (task 4) ----

    private static Node deepChain(int depth, boolean sequences) {
        Node n = new org.yaml.snakeyaml.nodes.ScalarNode(org.yaml.snakeyaml.nodes.Tag.STR, "leaf", null, null,
                org.yaml.snakeyaml.DumperOptions.ScalarStyle.PLAIN);
        for (int i = 0; i < depth; i++) {
            if (sequences) {
                n = new org.yaml.snakeyaml.nodes.SequenceNode(org.yaml.snakeyaml.nodes.Tag.SEQ,
                        new java.util.ArrayList<>(List.of(n)), org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK);
            } else {
                n = new MappingNode(org.yaml.snakeyaml.nodes.Tag.MAP, new java.util.ArrayList<>(List.of(
                        new org.yaml.snakeyaml.nodes.NodeTuple(new org.yaml.snakeyaml.nodes.ScalarNode(
                                org.yaml.snakeyaml.nodes.Tag.STR, "k", null, null,
                                org.yaml.snakeyaml.DumperOptions.ScalarStyle.PLAIN), n))),
                        org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK);
            }
        }
        return n;
    }

    @Test
    void windowWordsChecked() {
        for (String word : new String[] {"live", "report", "both"}) {
            assertEquals(List.of(), errors(check(good().replace(GOOD_RESULT, "{ severity: warning, window: " + word + " }"))),
                    word);
        }
        List<Diagnostic> later = errors(check(good().replace(GOOD_RESULT, "{ severity: warning, window: later }")));
        assertEquals(1, later.size(), later.toString());
        assertTrue(later.get(0).message().contains("window must be live, report or both"), later.get(0).message());
        String adviceWithWindow = good().replace("shows_on: issues", "shows_on: advice")
                .replace(GOOD_RESULT, "{ verdict: ok, window: live }");
        List<Diagnostic> advice = errors(check(adviceWithWindow));
        assertEquals(1, advice.size(), advice.toString());
        assertTrue(advice.get(0).message().contains("Unknown key 'window' in the result of advice."),
                "window is for issue rules only: " + advice.get(0).message());
        String insightWithWindow = good().replace("shows_on: issues", "shows_on: insights")
                .replace(GOOD_RESULT, "{ severity: warning, window: live }");
        List<Diagnostic> insight = errors(check(insightWithWindow));
        assertEquals(1, insight.size(), insight.toString());
        assertTrue(insight.get(0).message().contains("Unknown key 'window' in the result of insights."),
                "window is for issue rules only: " + insight.get(0).message());
    }

    @Test
    void issueLinkMustBeKnown() {
        for (String word : new String[] {"live", "logs", "backups", "session", "crashes", "mods", "mods.changes",
                "mods.client", "insights.world", "insights.configs", "none"}) {
            assertEquals(List.of(), errors(check(good().replace(GOOD_RESULT, "{ severity: warning, link: " + word + " }"))),
                    word);
        }
        List<Diagnostic> bad = errors(check(good().replace(GOOD_RESULT, "{ severity: warning, link: nowhere }")));
        assertEquals(1, bad.size(), bad.toString());
        assertTrue(bad.get(0).message().contains("link must be one of"), bad.get(0).message());
        assertTrue(bad.get(0).message().contains("'nowhere'"), bad.get(0).message());
        String insight = good().replace("shows_on: issues", "shows_on: insights")
                .replace(GOOD_RESULT, "{ severity: warning, link: live }");
        List<Diagnostic> other = errors(check(insight));
        assertEquals(1, other.size(), other.toString());
        assertTrue(other.get(0).message().contains("Unknown key 'link' in the result of insights."), other.get(0).message());
    }

    private static final String CASES_OK = "{ severity: { cases: [ { when: { fact: mc.tps.overworld.mspt, at_most: 3 },"
            + " severity: warning } ], else: info } }";

    @Test
    void severityCasesNeedElse() {
        assertEquals(List.of(), errors(check(good().replace(GOOD_RESULT, CASES_OK))));
        List<Diagnostic> noElse = errors(check(good().replace(GOOD_RESULT,
                "{ severity: { cases: [ { when: { fact: mc.tps.overworld.mspt, at_most: 3 }, severity: warning } ] } }")));
        assertEquals(1, noElse.size(), "a cases list with no else is refused: " + noElse);
        assertEquals("Severity cases need an 'else' word. Say what to use when no case matches.",
                noElse.get(0).message());
        List<Diagnostic> badWord = errors(check(good().replace(GOOD_RESULT,
                "{ severity: { cases: [ { when: { fact: mc.tps.overworld.mspt, at_most: 3 }, severity: bad } ], else: info } }")));
        assertEquals(1, badWord.size(), "a case severity word 'bad' is refused: " + badWord);
        assertEquals("severity must be critical, warning or info, not 'bad'.", badWord.get(0).message());
        List<Diagnostic> badElse = errors(check(good().replace(GOOD_RESULT,
                "{ severity: { cases: [ { when: { fact: mc.tps.overworld.mspt, at_most: 3 }, severity: warning } ], else: bad } }")));
        assertEquals(1, badElse.size(), "an else word 'bad' is refused: " + badElse);
        assertEquals("else must be critical, warning or info, not 'bad'.", badElse.get(0).message());
    }

    private static MappingNode advice() {
        return (MappingNode) compose(good().replace("shows_on: issues", "shows_on: advice")
                .replace("result: { severity: warning }", "result: { verdict: ok, data: { a: b } }"));
    }

    private static MappingNode child(MappingNode m, String key) {
        for (org.yaml.snakeyaml.nodes.NodeTuple t : m.getValue()) {
            if (t.getKeyNode() instanceof org.yaml.snakeyaml.nodes.ScalarNode k && k.getValue().equals(key)) {
                return (MappingNode) t.getValueNode();
            }
        }
        throw new AssertionError(key);
    }

    @Test
    void deepResultDataDoesNotOverflowTheStack() {
        MappingNode root = advice();
        MappingNode data = child(child(root, "result"), "data");
        data.getValue().set(0, new org.yaml.snakeyaml.nodes.NodeTuple(data.getValue().get(0).getKeyNode(),
                deepChain(5000, false)));
        List<Diagnostic> d = errors(RulebookSchema.check(root, "rules/test.yaml", FACTS));
        assertTrue(d.stream().anyMatch(x -> x.message().contains("nested")), d.toString());
    }

    @Test
    void recursiveResultDataDoesNotOverflowTheStack() {
        MappingNode root = advice();
        MappingNode data = child(child(root, "result"), "data");
        data.getValue().add(new org.yaml.snakeyaml.nodes.NodeTuple(data.getValue().get(0).getKeyNode(), data));
        List<Diagnostic> d = errors(RulebookSchema.check(root, "rules/test.yaml", FACTS));
        assertTrue(d.stream().anyMatch(x -> x.message().contains("nested")), d.toString());
    }

    @Test
    void deepTextDoesNotOverflowTheStack() {
        MappingNode root = (MappingNode) compose(good().replace("text: { summary: Tick lag detected }",
                "text: { summary: Tick lag detected, fix_steps: [a] }"));
        MappingNode text = child(root, "text");
        org.yaml.snakeyaml.nodes.SequenceNode steps = null;
        for (org.yaml.snakeyaml.nodes.NodeTuple t : text.getValue()) {
            if (t.getValueNode() instanceof org.yaml.snakeyaml.nodes.SequenceNode s) {
                steps = s;
            }
        }
        steps.getValue().set(0, deepChain(5000, true));
        List<Diagnostic> d = errors(RulebookSchema.check(root, "rules/test.yaml", FACTS));
        assertTrue(d.stream().anyMatch(x -> x.message().contains("nested")), d.toString());
    }

    @Test
    void deepWhenDoesNotOverflowRuleParsing() {
        MappingNode root = (MappingNode) compose(good());
        MappingNode when = child(root, "when");
        when.getValue().add(new org.yaml.snakeyaml.nodes.NodeTuple(when.getValue().get(0).getKeyNode(), when));
        assertDoesNotThrow(() -> Rule.fromNode(root, Source.LOCAL));
    }

    @Test
    void factsReadCoversFixedResultKeysAndDataCopyButNotFreeFormData() {
        String yaml = """
                id: advice.lag.mspt-high
                shows_on: advice
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: mc.tps.overworld.mspt, above: 50 }
                result:
                  verdict: ok
                  mod: { from: crash.text.combined, fallback: mc.tps.overworld.mspt }
                  severity: { from: crash.text.combined, fallback: warning }
                  key_suffix: [crash.text.combined]
                  data: { from: not.a.fact, nested: { from: also.not.a.fact } }
                data: { copy: crash.text.combined }
                text: { summary: x }
                """;
        Rule r = Rule.fromNode((MappingNode) compose(yaml), Source.LOCAL);
        assertEquals(Set.of("mc.tps.overworld.mspt", "crash.text.combined"), r.factsRead());
        MappingNode root = (MappingNode) compose(yaml.replace("key_suffix: [crash.text.combined]",
                "key_suffix: mc.tps.overworld.mspt"));
        assertTrue(Rule.fromNode(root, Source.LOCAL).factsRead().contains("mc.tps.overworld.mspt"));
    }

    @Test
    void factsReadPicksUpFallbackKeySuffixAndCopyOnTheirOwn() {
        String yaml = """
                id: advice.lag.mspt-high
                shows_on: advice
                applies_to: { minecraft: ["all versions"], loader: ["all loaders"] }
                priority: 50
                when: { fact: mc.tps.overworld.mspt, above: 50 }
                result:
                  verdict: ok
                  mod: { from: crash.text.combined, fallback: crash.root_exception }
                  key_suffix: [crash.exception]
                  data: { from: ignored.fact }
                data: { copy: crash.suspect_mod_id }
                text: { summary: x }
                """;
        Rule r = Rule.fromNode((MappingNode) compose(yaml), Source.LOCAL);
        assertEquals(Set.of("mc.tps.overworld.mspt", "crash.text.combined", "crash.root_exception",
                "crash.exception", "crash.suspect_mod_id"), r.factsRead());
    }

    @Test
    void textValueRuntimePasses() {
        List<Diagnostic> d = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT, "{ summary: Runtime }")));
        assertEquals(List.of(), d);
        List<Diagnostic> bad = errors(check(rule(GOOD_ID, GOOD_APPLIES, "50", GOOD_RESULT, "{ summary: exec }")));
        assertEquals(1, bad.size());
    }

    @Test
    void unknownFactCarriesADidYouMean() {
        String yaml = good().replace("mc.tps.overworld.mspt", "mc.tps.overwrold.mspt");
        Diagnostic w = check(yaml).stream().filter(x -> x.level() == Level.WARNING).findFirst().orElseThrow();
        assertTrue(w.message().contains("Did you mean 'mc.tps.overworld.mspt'"), w.message());
    }

    private static List<Diagnostic> withWatchtower(String value) {
        return errors(check(rule("id: issue.test.wt", "{ minecraft: [\"all versions\"], loader: [\"all loaders\"], "
                + "watchtower: " + value + " }", "50", "{ severity: warning }", "{ title: T, summary: S }")));
    }

    @Test
    void appliesToWatchtowerAcceptsAnExactVersionOrADotXPrefix() {
        for (String ok : List.of("\"2.0.1\"", "\"2.x\"", "\"2.0.x\"", "\"1.2.0-beta.2\"")) {
            assertEquals(List.of(), withWatchtower(ok), ok);
        }
    }

    @Test
    void appliesToWatchtowerRejectsRangesAndBlanks() {
        for (String bad : List.of("\">=2.0\"", "\"2.0+\"", "\"\"", "\"latest\"")) {
            List<Diagnostic> e = withWatchtower(bad);
            assertEquals(1, e.size(), bad + " " + e);
            assertTrue(e.get(0).message().contains("\"2.0.1\"") && e.get(0).message().contains("\"2.x\""),
                    e.get(0).message());
        }
    }
}
