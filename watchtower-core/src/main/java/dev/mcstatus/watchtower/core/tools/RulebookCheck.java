package dev.mcstatus.watchtower.core.tools;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.collect.LogLagLines;
import dev.mcstatus.watchtower.core.rulebook.Diagnostic;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LoadResult;
import dev.mcstatus.watchtower.core.rulebook.RegexClock;
import dev.mcstatus.watchtower.core.rulebook.Rule;
import dev.mcstatus.watchtower.core.rulebook.RuleRunner;
import dev.mcstatus.watchtower.core.rulebook.Rulebook;
import dev.mcstatus.watchtower.core.rulebook.RulebookLoader;
import dev.mcstatus.watchtower.core.rulebook.RunLimits;
import dev.mcstatus.watchtower.core.rulebook.RunResult;
import dev.mcstatus.watchtower.core.rulebook.SafeRegex;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.rulebook.Source;
import dev.mcstatus.watchtower.core.util.Json;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Publish check for a rulebook folder. Run before a bundle is built and signed. It passes (exit 0) only when
 * all of these hold:
 * <ul>
 *   <li>the folder loads with no ERROR (this covers each rule's own {@code tests:}, empty {@code applies_to},
 *       placeholders that name no fact, ids that left {@code shipped-ids.txt}, and the id grammar);</li>
 *   <li>no rule matches a {@code must_not_match} sample of another rule;</li>
 *   <li>no rule matches a {@code must_match} sample of another rule on the same page unless one of the two
 *       names the other under {@code replaces}. On another page this only prints an {@code overlap:} line;</li>
 *   <li>every regex runs on the largest fixture inside the per-regex time limit, counted as work time, in at
 *       least one of three tries (a try the machine was too busy to finish is only a note);</li>
 *   <li>the words of a rule only use facts the rule reads;</li>
 *   <li>when {@code entity-rules.txt} exists, the rules that read an entity fact are exactly the ids on it;</li>
 *   <li>no rule reads a fact marked {@code planned} in the catalogue (nothing sets it yet, so a published rule
 *       could never answer).</li>
 * </ul>
 * Old-format crash packs (top-level {@code schema_version}) are not loaded. Their ids are printed as
 * {@code legacy id: <id>} and never fail the check.
 *
 * <p>Lives in {@code core.tools}, not {@code core.rulebook}, because it reads the disk. Not used at run time.
 */
public final class RulebookCheck {

    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,100}");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z][a-z0-9_.]*)(?::([^{}]*))?\\}");
    private static final RunLimits LIMITS = new RunLimits(Duration.ofMillis(100), Duration.ofSeconds(5), 262_144);
    private static final long MAX_FIXTURE_BYTES = 64L * 1024 * 1024;
    /** A regex is slow only when every one of these timing tries runs out of work time. */
    private static final int TIMING_TRIES = 3;

    private RulebookCheck() {}

    /** Returns 0 when the folder may be published, 1 otherwise. Messages go to standard output. */
    public static int run(Path folder, Path shippedIds, Path largestFixture) {
        return run(folder, shippedIds, largestFixture, System.out);
    }

    /** Same, with the output stream chosen by the caller. */
    public static int run(Path folder, Path shippedIds, Path largestFixture, PrintStream out) {
        return run(folder, shippedIds, largestFixture, out, System::nanoTime, RegexClock.live(), true);
    }

    /**
     * Test seam: same, with one injected clock for everything, so a slow regex can be made to time out on a
     * tiny fixture.
     */
    static int run(Path folder, Path shippedIds, Path largestFixture, PrintStream out, LongSupplier clock) {
        return run(folder, shippedIds, largestFixture, out, clock, true);
    }

    /**
     * Same, saying whether the folder is the built-in book. Only the built-in book must carry the lag-line list;
     * an official or local pack folder need not, because the scanners read the built-in list.
     */
    static int run(Path folder, Path shippedIds, Path largestFixture, PrintStream out, LongSupplier clock,
                   boolean builtinBook) {
        return run(folder, shippedIds, largestFixture, out, clock, RegexClock.single(clock), builtinBook);
    }

    /**
     * Same, with the scan budget on {@code wallClock} and each regex search on {@code regexClock}: its work
     * clock spends the per-regex limit, its wall clock the ceiling of ten times that.
     */
    static int run(Path folder, Path shippedIds, Path largestFixture, PrintStream out, LongSupplier wallClock,
                   RegexClock regexClock, boolean builtinBook) {
        List<String> failures = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        // 1. Load, own tests, ids. The id check also reports every loader ERROR.
        failures.addAll(RulebookIdCheck.problems(folder, shippedIds));
        LoadResult loaded = RulebookLoader.loadFolder(folder, Source.OFFICIAL, p -> !RulebookIdCheck.isOldFormat(p));
        for (Diagnostic d : loaded.diagnostics()) {
            if (d.level() == Diagnostic.Level.WARNING) {
                notes.add("warning: " + where(d) + d.message());
            }
        }
        List<Rule> rules = loaded.book().rules();

        // 2. Old-format files and the raw YAML of the new ones (for tests: and regex:).
        Map<String, Sample> samplesByRule = new LinkedHashMap<>();
        Map<String, Set<String>> regexes = new LinkedHashMap<>();
        scanYaml(folder, notes, samplesByRule, regexes);

        // 3. Words only use facts the rule reads.
        for (Rule r : rules) {
            failures.addAll(placeholderProblems(r));
            failures.addAll(plannedFactProblems(r));
        }

        // 4. Every rule against every other rule's samples.
        crossCheck(folder, loaded.book(), rules, samplesByRule, failures, notes, wallClock, regexClock);

        // 5. Regex timing on the largest fixture.
        timeRegexes(regexes, largestFixture, regexClock, failures, notes);

        // 6. The pinned list of rules that read entity facts.
        failures.addAll(entityRuleProblems(folder, rules));

        // 7. A rule's group is one of the six check switches, and only an issue rule has one.
        failures.addAll(groupProblems(rules));

        // 7b. suppress_if_raised names rules that exist (built-in book) and never forms a loop (MN1 B2).
        failures.addAll(suppressProblems(rules, builtinBook ? Set.of() : builtinRuleIds()));

        // 7c. Crash priority band lockout: family 'mod' may not claim host-reserved priority >= 965.
        failures.addAll(crashPriorityBandProblems(rules));

        // 7d. Crash priority tie guard: new/modified overlapping-scope crashes cannot share an integer priority.
        failures.addAll(crashPriorityTieProblems(rules));

        // 8. The built-in book has a lag-line list, and its items are ones the scanners can read.
        if (builtinBook) {
            failures.addAll(LogLagLines.problems(loaded.book().lists().get(LogLagLines.LIST)));
            // The fatal-line list (LL2 #5) has items the boot-stop check can read.
            failures.addAll(dev.mcstatus.watchtower.core.collect.log.LogFatalCrash.problems(
                    loaded.book().lists().get(dev.mcstatus.watchtower.core.collect.log.LogFatalCrash.LIST)));
            // 8c (missing list). The mod list (LL3 Task 2) is read from the built-in book by the scanners, so only
            // that book must carry it; a pack folder need not.
            if (!loaded.book().lists().containsKey(dev.mcstatus.watchtower.core.collect.log.LogModList.LIST)) {
                failures.add(dev.mcstatus.watchtower.core.collect.log.LogModList.LIST
                        + ": the built-in book has no such list.");
            }
        }
        // 8b. Known log-line problems (list.log.known_issues, LL2 #24) are items the scanners can read.
        failures.addAll(dev.mcstatus.watchtower.core.collect.LogKnownIssues.problems(
                loaded.book().lists().get(dev.mcstatus.watchtower.core.collect.LogKnownIssues.LIST)));

        // 8c. The log mod list (LL3 Task 2): when any book has one, its items give a mod id in group 1.
        List<String> modListItems = loaded.book().lists().get(dev.mcstatus.watchtower.core.collect.log.LogModList.LIST);
        if (modListItems != null) {
            failures.addAll(dev.mcstatus.watchtower.core.collect.log.LogModList.problems(modListItems));
        }

        // 8d. The mod error lists (LL3 Task 11): when the book has them, every item is one the scanners can read.
        List<String> modErrorItems = loaded.book().lists().get(dev.mcstatus.watchtower.core.analyze.ModErrorPatterns.LIST);
        List<String> vanillaItems = loaded.book().lists().get(dev.mcstatus.watchtower.core.analyze.ModErrorPatterns.VANILLA_LIST);
        if (modErrorItems != null || vanillaItems != null) {
            failures.addAll(dev.mcstatus.watchtower.core.analyze.ModErrorPatterns.problems(modErrorItems, vanillaItems));
        }

        // 8e. The silent-fail, tech mod and client class lists (LL3 Task 12): when the book has them, every item is
        // one the scanners can read.
        List<String> silentItems = loaded.book().lists().get(dev.mcstatus.watchtower.core.collect.LogDetectionLists.SILENT_FAILS_LIST);
        if (silentItems != null) {
            failures.addAll(dev.mcstatus.watchtower.core.collect.LogDetectionLists.silentFailProblems(silentItems));
            // Each kind also needs its issue.script rule, which holds the title and the fix steps.
            java.util.Set<String> ruleIds = new java.util.HashSet<>();
            for (Rule r : rules) {
                ruleIds.add(r.id());
            }
            for (String item : silentItems) {
                String[] parts = item == null ? new String[0] : item.trim().split("\\s+");
                if (parts.length > 0 && !parts[0].isEmpty()) {
                    String want = "issue.script." + parts[0].replace('_', '-');
                    if (!ruleIds.contains(want)) {
                        failures.add("list.log.silent_fails: kind " + parts[0] + " has no " + want + " rule");
                    }
                }
            }
        }
        List<String> techItems = loaded.book().lists().get(dev.mcstatus.watchtower.core.collect.LogDetectionLists.TECH_MODS_LIST);
        if (techItems != null) {
            failures.addAll(dev.mcstatus.watchtower.core.collect.LogDetectionLists.techModProblems(techItems));
        }
        List<String> clientItems = loaded.book().lists().get(dev.mcstatus.watchtower.core.collect.LogDetectionLists.CLIENT_CLASS_LIST);
        if (clientItems != null) {
            failures.addAll(dev.mcstatus.watchtower.core.collect.LogDetectionLists.clientClassProblems(clientItems));
        }
        // 8f. The namespace list (MN1 Task 1): every item is a package word and at least one mod id.
        List<String> nsItems = loaded.book().lists().get(dev.mcstatus.watchtower.core.collect.mods.ModResolver.NAMESPACE_LIST);
        if (nsItems != null) {
            failures.addAll(dev.mcstatus.watchtower.core.collect.mods.ModResolver.problems(nsItems));
        } else if (builtinBook) {
            failures.add(dev.mcstatus.watchtower.core.collect.mods.ModResolver.NAMESPACE_LIST
                    + ": the built-in book has no such list.");
        }
        List<String> stopItems = loaded.book().lists().get(dev.mcstatus.watchtower.core.collect.mods.ModResolver.STOP_LIST);
        if (stopItems != null) {
            failures.addAll(dev.mcstatus.watchtower.core.collect.mods.ModResolver.stopProblems(stopItems));
        }
        for (String n : new LinkedHashSet<>(notes)) {
            out.println(n);
        }
        for (String f : new LinkedHashSet<>(failures)) {
            out.println("FAIL: " + f);
        }
        if (failures.isEmpty()) {
            out.println("rulebookCheck: " + rules.size() + " rule" + (rules.size() == 1 ? "" : "s")
                    + " checked, no problems.");
            return 0;
        }
        out.println("rulebookCheck: " + new LinkedHashSet<>(failures).size() + " problem(s).");
        return 1;
    }

    /**
     * Canonical sorted pairwise keys ("prio|minId|maxId") for the 9 legacy crash priority tie groups
     * already present in the rulebook before the tie guard landed. New ties (or new rules joining a legacy
     * priority) fail {@link #crashPriorityTieProblems(List)}.
     */
    private static final Set<String> LEGACY_PRIORITY_TIE_PAIRS = Set.of(
            "995|crash.client.manual-debug|crash.world.data-file-corrupt",
            "985|crash.host.disk-full|crash.host.file-access",
            "985|crash.host.disk-full|crash.host.open-files",
            "985|crash.host.disk-full|crash.world.nbt-too-big",
            "985|crash.host.file-access|crash.host.open-files",
            "985|crash.host.file-access|crash.world.nbt-too-big",
            "985|crash.host.open-files|crash.world.nbt-too-big",
            "970|crash.host.resource|crash.watchdog.followup",
            "960|crash.external.kill|crash.mod.load-mixin",
            "940|crash.mod.load-config|crash.mod.mixin-injection-failed",
            "850|crash.env.lock|crash.mod.duplicate-registry-key",
            "850|crash.env.lock|crash.mod.kotlin-missing-library",
            "850|crash.mod.duplicate-registry-key|crash.mod.kotlin-missing-library",
            "825|crash.mod.carryon-potion|crash.mod.mekanism-cap-cache",
            "65|crash.mod.api-mismatch|crash.mod.random-threads",
            "60|crash.mod.load-failed|crash.world.ticking-block",
            "60|crash.mod.load-failed|crash.world.ticking-entity",
            "60|crash.mod.load-failed|crash.world.ticking-player",
            "60|crash.world.ticking-block|crash.world.ticking-entity",
            "60|crash.world.ticking-block|crash.world.ticking-player",
            "60|crash.world.ticking-entity|crash.world.ticking-player"
    );

    /** Family {@code mod} crash rules may not claim host-reserved priority {@code >= 965}. */
    static List<String> crashPriorityBandProblems(List<Rule> rules) {
        List<String> out = new ArrayList<>();
        for (Rule r : rules) {
            if (!"crashes".equals(r.showsOn())) {
                continue;
            }
            String fam = r.meta().get("family");
            if ("mod".equals(fam) && r.priority() >= 965) {
                out.add(r.id() + ": family 'mod' may not claim host-reserved priority >= 965 (was "
                        + r.priority() + ").");
            }
        }
        return out;
    }

    /** Crash rules with overlapping loader and Minecraft scopes cannot share an integer priority unless legacy-exempt. */
    static List<String> crashPriorityTieProblems(List<Rule> rules) {
        List<String> out = new ArrayList<>();
        Map<Integer, List<Rule>> byPrio = new LinkedHashMap<>();
        for (Rule r : rules) {
            if ("crashes".equals(r.showsOn())) {
                byPrio.computeIfAbsent(r.priority(), k -> new ArrayList<>()).add(r);
            }
        }
        for (Map.Entry<Integer, List<Rule>> e : byPrio.entrySet()) {
            List<Rule> group = e.getValue();
            if (group.size() < 2) {
                continue;
            }
            int prio = e.getKey();
            for (int i = 0; i < group.size(); i++) {
                for (int j = i + 1; j < group.size(); j++) {
                    Rule a = group.get(i);
                    Rule b = group.get(j);
                    if (a.id().equals(b.id())) {
                        continue;
                    }
                    if (scopesOverlap(a, b) && !isLegacyExemptTie(prio, a.id(), b.id())) {
                        out.add("Crash priority tie " + prio + " with overlapping scope: " + a.id()
                                + " vs " + b.id());
                    }
                }
            }
        }
        return out;
    }

    private static boolean isLegacyExemptTie(int prio, String idA, String idB) {
        String first = idA.compareTo(idB) <= 0 ? idA : idB;
        String second = idA.compareTo(idB) <= 0 ? idB : idA;
        return LEGACY_PRIORITY_TIE_PAIRS.contains(prio + "|" + first + "|" + second);
    }

    private static boolean scopesOverlap(Rule a, Rule b) {
        return loadersOverlap(a.appliesLoader(), b.appliesLoader())
                && minecraftOverlap(a.appliesMinecraft(), b.appliesMinecraft());
    }

    private static boolean loadersOverlap(List<String> a, List<String> b) {
        if (a.isEmpty() || b.isEmpty() || a.contains("all loaders") || b.contains("all loaders")) {
            return true;
        }
        for (String la : a) {
            for (String lb : b) {
                if (la.equalsIgnoreCase(lb)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean minecraftOverlap(List<String> a, List<String> b) {
        if (a.isEmpty() || b.isEmpty() || a.contains("all versions") || b.contains("all versions")) {
            return true;
        }
        for (String va : a) {
            for (String vb : b) {
                if (mcMatches(va, vb) || mcMatches(vb, va)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean mcMatches(String spec, String target) {
        if (spec.equals(target)) {
            return true;
        }
        if (spec.endsWith(".x")) {
            String prefix = spec.substring(0, spec.length() - 1);
            String base = prefix.substring(0, prefix.length() - 1);
            return target.startsWith(prefix) || target.equals(base);
        }
        return false;
    }

    /**
     * {@code group} names the watchtower.conf switch that turns a check off. It must be one of the six keys of
     * {@link dev.mcstatus.watchtower.core.ops.DetectorCheckCatalog}: a key nothing reads is not a switch.
     */
    public static List<String> groupProblems(List<Rule> rules) {
        List<String> out = new ArrayList<>();
        for (Rule r : rules) {
            if (r.group().isEmpty()) {
                continue;
            }
            if (!dev.mcstatus.watchtower.core.ops.DetectorCheckCatalog.known(r.group())) {
                out.add(r.id() + ": group " + r.group() + " is not one of the check switches");
            } else if (!"issues".equals(r.showsOn())) {
                out.add(r.id() + ": only an issue rule can have a group");
            }
        }
        return out;
    }

    /**
     * {@code suppress_if_raised} holds a rule back when another rule raised something. Every id it lists must be a
     * rule of the book, and the rules must not hold each other back in a loop (A lists B and B lists A would
     * silence both). A pack folder may list a built-in rule it does not carry, so {@code alsoKnown} holds the ids
     * of the shipped built-in rules; the built-in book passes none. Any other id is a failure.
     */
    static List<String> suppressProblems(List<Rule> rules, Set<String> alsoKnown) {
        List<String> out = new ArrayList<>();
        Map<String, List<String>> graph = new java.util.TreeMap<>();
        Set<String> known = new java.util.HashSet<>(alsoKnown);
        for (Rule r : rules) {
            known.add(r.id());
            if (!r.suppressIfRaised().isEmpty()) {
                graph.put(r.id(), r.suppressIfRaised());
            }
        }
        for (Map.Entry<String, List<String>> e : graph.entrySet()) {
            for (String id : e.getValue()) {
                if (!known.contains(id)) {
                    out.add("Rule " + e.getKey() + " lists '" + id + "' under 'suppress_if_raised', but there is "
                            + "no rule with that id.");
                }
            }
        }
        // Depth-first walk, rules in id order, so the same loop is always named the same way.
        Set<String> done = new java.util.HashSet<>();
        for (String start : graph.keySet()) {
            findLoop(start, graph, new ArrayList<>(), done, out);
        }
        return out;
    }

    /** The ids of the rules the built-in book ships, for a pack folder that suppresses one of them. */
    private static Set<String> builtinRuleIds() {
        Set<String> ids = new java.util.HashSet<>();
        for (Rule r : dev.mcstatus.watchtower.core.rulebook.RulebookService.builtinBook().rules()) {
            ids.add(r.id());
        }
        return ids;
    }

    private static void findLoop(String id, Map<String, List<String>> graph, List<String> path, Set<String> done,
                                 List<String> out) {
        if (done.contains(id)) {
            return;
        }
        int at = path.indexOf(id);
        if (at >= 0) {
            List<String> loop = new ArrayList<>(path.subList(at, path.size()));
            if (loop.size() == 2) {
                out.add("Rules " + loop.get(0) + " and " + loop.get(1) + " list each other under "
                        + "'suppress_if_raised', which would silence both. Remove one of the two.");
            } else {
                out.add("Rules " + String.join(" -> ", loop) + " -> " + id + " form a cycle under "
                        + "'suppress_if_raised', which would silence all of them. Break the cycle.");
            }
            return;
        }
        List<String> next = graph.get(id);
        if (next == null) {
            done.add(id);
            return;
        }
        path.add(id);
        for (String n : next) {
            findLoop(n, graph, path, done, out);
        }
        path.remove(path.size() - 1);
        done.add(id);
    }

    /**
     * A rule that reads an entity fact runs once per entity, so adding or dropping one is a cost decision.
     * {@code entity-rules.txt} pins the set; the check fails when the computed set differs from it.
     * No file, no check.
     */
    private static List<String> entityRuleProblems(Path folder, List<Rule> rules) {
        Path file = folder.resolve("entity-rules.txt");
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        Set<String> listed = new java.util.TreeSet<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String t = line.strip();
                if (!t.isEmpty() && !t.startsWith("#")) {
                    listed.add(t);
                }
            }
        } catch (IOException e) {
            return List.of("entity-rules.txt cannot be read: " + e.getMessage());
        }
        Set<String> entityFacts = dev.mcstatus.watchtower.core.findings.EntityFacts.names();
        Set<String> computed = new java.util.TreeSet<>();
        for (Rule r : rules) {
            for (String f : r.factsRead()) {
                if (entityFacts.contains(f)) {
                    computed.add(r.id());
                    break;
                }
            }
        }
        List<String> out = new ArrayList<>();
        for (String id : computed) {
            if (!listed.contains(id)) {
                out.add("entity-rules.txt: " + id + " reads an entity fact but is not on the list");
            }
        }
        for (String id : listed) {
            if (!computed.contains(id)) {
                out.add("entity-rules.txt: " + id + " is on the list but reads no entity fact");
            }
        }
        return out;
    }

    private static String where(Diagnostic d) {
        String f = d.file() == null || d.file().isEmpty() ? "" : d.file() + ": ";
        return f;
    }

    // ------------------------------------------------------------------ YAML scan

    /** {@code badNamedRules} are the must_not_match_rule entries that are not a {sample, rule} pair. */
    private record Sample(List<String> mustMatch, List<String> mustNotMatch, List<String[]> namedRules,
                          List<String> badNamedRules) {}

    private static void scanYaml(Path folder, List<String> notes, Map<String, Sample> samples,
                                 Map<String, Set<String>> regexes) {
        Path rulesDir = folder.resolve("rules");
        if (!Files.isDirectory(rulesDir)) {
            return;
        }
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(rulesDir)) {
            walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".yaml"))
                    .sorted().forEach(files::add);
        } catch (IOException | RuntimeException e) {
            return;
        }
        for (Path file : files) {
            Object doc;
            try {
                doc = new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(Files.readString(file, StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException | StackOverflowError e) {
                continue;
            }
            if (!(doc instanceof Map<?, ?> top)) {
                continue;
            }
            if (top.containsKey("schema_version")) {
                if (top.get("rules") instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof Map<?, ?> m && m.get("id") instanceof String id) {
                            notes.add("legacy id: " + id);
                        }
                    }
                }
                continue;
            }
            if (top.get("id") instanceof String id) {
                Set<String> mine = new LinkedHashSet<>();
                collectRegexes(top, mine, 0);
                mine.forEach(re -> regexes.computeIfAbsent(re, k -> new LinkedHashSet<>()).add(id));
                List<String> bad = new ArrayList<>();
                samples.put(id, new Sample(testNames(top, "must_match"), testNames(top, "must_not_match"),
                        namedRuleTests(top, bad), bad));
            }
        }
    }

    private static List<String> testNames(Map<?, ?> rule, String key) {
        List<String> out = new ArrayList<>();
        if (rule.get("tests") instanceof List<?> tests) {
            for (Object t : tests) {
                if (t instanceof Map<?, ?> m && m.get(key) instanceof List<?> names) {
                    for (Object n : names) {
                        if (n instanceof String s) {
                            out.add(s);
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * The {sample, rule} pairs of every must_not_match_rule form. An entry that is not such a pair, or a form
     * that is not a list, is added to {@code bad} as a short text, so the check can report it.
     */
    static List<String[]> namedRuleTests(Map<?, ?> rule, List<String> bad) {
        List<String[]> out = new ArrayList<>();
        if (rule.get("tests") instanceof List<?> tests) {
            for (Object t : tests) {
                if (!(t instanceof Map<?, ?> m) || !m.containsKey("must_not_match_rule")) {
                    continue;
                }
                if (!(m.get("must_not_match_rule") instanceof List<?> pairs)) {
                    bad.add(String.valueOf(m.get("must_not_match_rule")));
                    continue;
                }
                for (Object p : pairs) {
                    if (p instanceof Map<?, ?> e && e.get("sample") instanceof String s
                            && e.get("rule") instanceof String r) {
                        out.add(new String[] {s, r});
                    } else {
                        bad.add(String.valueOf(p));
                    }
                }
            }
        }
        return out;
    }

    private static void collectRegexes(Object node, Set<String> out, int depth) {
        if (depth > 40) {
            return;
        }
        if (node instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if ("regex".equals(e.getKey()) && e.getValue() instanceof String s) {
                    out.add(s);
                } else {
                    collectRegexes(e.getValue(), out, depth + 1);
                }
            }
        } else if (node instanceof List<?> l) {
            l.forEach(c -> collectRegexes(c, out, depth + 1));
        }
    }

    // ------------------------------------------------------------------ planned facts

    private static List<String> plannedFactProblems(Rule r) {
        List<String> out = new ArrayList<>();
        FactCatalogue catalogue = FactCatalogue.builtin();
        for (String name : new java.util.TreeSet<>(r.factsRead())) {
            if (catalogue.get(name).map(FactCatalogue.FactDef::planned).orElse(false)) {
                out.add("Rule " + r.id() + " reads " + name + ", which is planned: WatchTower does not collect it "
                        + "yet, so the rule could never answer. Use a fact that has a producer or wait until it does.");
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ placeholders

    private static List<String> placeholderProblems(Rule r) {
        List<String> out = new ArrayList<>();
        Set<String> read = r.factsRead();
        FactCatalogue catalogue = FactCatalogue.builtin();
        Map<String, Object> text = r.textSpec();
        List<String> strings = new ArrayList<>();
        for (String key : List.of("title", "summary", "detail")) {
            if (text.get(key) instanceof String s) {
                strings.add(s);
            }
        }
        if (text.get("fix_steps") instanceof List<?> steps) {
            for (Object s : steps) {
                if (s instanceof String str) {
                    strings.add(str);
                }
            }
        }
        for (String s : strings) {
            java.util.regex.Matcher m = PLACEHOLDER.matcher(s);
            while (m.find()) {
                String name = m.group(1);
                // A name that is no fact at all is already an ERROR from the loader.
                if (catalogue.get(name).isPresent() && !read.contains(name)) {
                    out.add("Rule " + r.id() + " shows {" + name + "} in its words but never reads that fact. "
                            + "Add a test on it or take the placeholder out.");
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ cross check

    private static void crossCheck(Path folder, Rulebook book, List<Rule> rules, Map<String, Sample> samples,
                                   List<String> failures, List<String> notes, LongSupplier clock,
                                   RegexClock regexClock) {
        Map<String, Facts> factsCache = new LinkedHashMap<>();
        for (Rule b : rules) {
            Sample s = samples.get(b.id());
            if (s == null) {
                continue;
            }
            for (String entry : s.badNamedRules()) {
                failures.add("Rule " + b.id() + " has a must_not_match_rule entry that is not { sample: <name>, "
                        + "rule: <id> }: " + (entry.length() > 60 ? entry.substring(0, 60) + "..." : entry));
            }
            for (String[] pair : s.namedRules()) {
                Rule named = rules.stream().filter(r -> r.id().equals(pair[1])).findFirst().orElse(null);
                if (named == null) {
                    failures.add("Rule " + b.id() + " says sample '" + pair[0] + "' must not match rule "
                            + pair[1] + ", but there is no rule with that id.");
                    continue;
                }
                Facts facts = factsFor(folder, pair[0], factsCache);
                if (facts == null) {
                    failures.add("Rule " + b.id() + " names the sample '" + pair[0]
                            + "' in must_not_match_rule, but that sample could not be read.");
                    continue;
                }
                Match m = matches(book, named, facts, clock, regexClock);
                if (m == Match.TIMED_OUT) {
                    failures.add(timedOut(named, pair[0], b));
                } else if (m == Match.STALLED) {
                    notes.add(stalled(named, pair[0], b));
                } else if (m == Match.YES) {
                    failures.add("Rule " + named.id() + " matches the sample '" + pair[0] + "', which rule "
                            + b.id() + " says it must not match. Narrow one of the two rules.");
                }
            }
            for (String name : s.mustNotMatch()) {
                Facts facts = factsFor(folder, name, factsCache);
                if (facts == null) {
                    continue;
                }
                for (Rule a : rules) {
                    if (a == b) {
                        continue;
                    }
                    Match m = matches(book, a, facts, clock, regexClock);
                    if (m == Match.TIMED_OUT) {
                        failures.add(timedOut(a, name, b));
                    } else if (m == Match.STALLED) {
                        notes.add(stalled(a, name, b));
                    } else if (m == Match.YES) {
                        failures.add("Rule " + a.id() + " matches the must_not_match sample '" + name
                                + "' of rule " + b.id() + ". Narrow one of the two rules.");
                    }
                }
            }
            for (String name : s.mustMatch()) {
                Facts facts = factsFor(folder, name, factsCache);
                if (facts == null) {
                    continue;
                }
                for (Rule a : rules) {
                    if (a == b) {
                        continue;
                    }
                    Match m = matches(book, a, facts, clock, regexClock);
                    if (m == Match.TIMED_OUT) {
                        failures.add(timedOut(a, name, b));
                        continue;
                    }
                    if (m == Match.STALLED) {
                        notes.add(stalled(a, name, b));
                        continue;
                    }
                    if (m != Match.YES) {
                        continue;
                    }
                    boolean replaced = a.replaces().contains(b.id()) || b.replaces().contains(a.id())
                            || a.suppressIfRaised().contains(b.id()) || b.suppressIfRaised().contains(a.id());
                    boolean samePage = a.showsOn() != null && a.showsOn().equals(b.showsOn());
                    if (samePage && !replaced) {
                        failures.add("Rule " + a.id() + " matches the must_match sample '" + name + "' of rule "
                                + b.id() + " on the same page (" + a.showsOn() + "), so both would raise the same "
                                + "thing. Narrow one rule, list the other under 'replaces' or under 'suppress_if_raised'.");
                    } else {
                        notes.add("overlap: " + a.id() + " matches a sample of " + b.id());
                    }
                }
            }
        }
    }

    /** STALLED: a search passed its wall ceiling with work time to spare, so the machine was too busy to say. */
    enum Match { YES, NO, TIMED_OUT, STALLED }

    /**
     * Runs one rule alone on one sample. A regex that runs out of time, or stalls, is tried once more before it
     * counts.
     */
    private static Match matches(Rulebook book, Rule rule, Facts facts, LongSupplier clock, RegexClock regexClock) {
        Match first = matchOnce(book, rule, facts, clock, regexClock);
        return first == Match.TIMED_OUT || first == Match.STALLED ? matchOnce(book, rule, facts, clock, regexClock)
                : first;
    }

    static Match matchOnce(Rulebook book, Rule rule, Facts facts, LongSupplier clock,
                                   RegexClock regexClock) {
        // Built outside the try: a failure here is a bug in the check, and must not read as "no match".
        Rulebook one = RuleRunner.aloneBook(book, rule.withFreshTimeouts());
        try {
            RunResult result = RuleRunner.run(one, facts, LIMITS, clock, regexClock);
            boolean ranOutOfTime = result.partial() || result.skipped().stream()
                    .anyMatch(d -> d.message() != null && d.message().contains("(TIMEOUT)"));
            if (ranOutOfTime) {
                return Match.TIMED_OUT;
            }
            boolean stalled = result.skipped().stream()
                    .anyMatch(d -> d.message() != null && d.message().contains("(STALLED)"));
            if (stalled) {
                return Match.STALLED;
            }
            return result.findings().isEmpty() ? Match.NO : Match.YES;
        } catch (RuntimeException e) {
            return Match.NO;
        }
    }

    private static String timedOut(Rule a, String sample, Rule b) {
        return "Rule " + a.id() + " ran past the regex time limit and could not be checked against the sample '"
                + sample + "' of rule " + b.id() + ". Make the regex cheaper to match.";
    }

    private static String stalled(Rule a, String sample, Rule b) {
        return "Rule " + a.id() + " could not be checked against the sample '" + sample + "' of rule " + b.id()
                + ": the machine was too busy.";
    }

    private static Facts factsFor(Path folder, String name, Map<String, Facts> cache) {
        if (cache.containsKey(name)) {
            return cache.get(name);
        }
        Facts facts = null;
        if (SAFE_NAME.matcher(name).matches()) {
            try {
                Path file = folder.resolve("samples").resolve(name + ".json");
                if (Files.isRegularFile(file) && Files.size(file) <= 1024 * 1024) {
                    JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                            .getAsJsonObject();
                    facts = SampleFacts.from(o);
                }
            } catch (IOException | RuntimeException e) {
                facts = null;
            }
        }
        cache.put(name, facts);
        return facts;
    }

    // ------------------------------------------------------------------ regex timing

    private static void timeRegexes(Map<String, Set<String>> regexes, Path fixture, RegexClock clock,
                                    List<String> failures, List<String> notes) {
        String text = null;
        if (fixture != null) {
            try {
                if (Files.size(fixture) <= MAX_FIXTURE_BYTES) {
                    text = new String(Files.readAllBytes(fixture), StandardCharsets.UTF_8);
                } else {
                    failures.add("The fixture " + fixture + " is bigger than 64 MB.");
                }
            } catch (IOException e) {
                failures.add("The fixture " + fixture + " could not be read: " + e.getMessage());
            }
        } else {
            failures.add("No fixture was given to time the regexes on.");
        }
        for (String pattern : regexes.keySet()) {
            String owners = String.join(", ", regexes.get(pattern));
            SafeRegex re;
            try {
                re = SafeRegex.compile(pattern);
            } catch (IllegalArgumentException e) {
                failures.add("Rule " + owners + ": the regex '" + pattern + "' is not accepted: " + e.getMessage());
                continue;
            }
            if (text == null) {
                continue;
            }
            int timeouts = 0;
            boolean finished = false;
            for (int i = 0; i < TIMING_TRIES && !finished; i++) {
                SafeRegex.MatchOutcome o = re.find(text, LIMITS.perRegex(), clock, LIMITS.perRegex().multipliedBy(10));
                if (o == SafeRegex.MatchOutcome.TIMEOUT) {
                    timeouts++;
                } else if (o != SafeRegex.MatchOutcome.STALLED) {
                    finished = true;
                }
            }
            if (timeouts == TIMING_TRIES) {
                failures.add("Rule " + owners + ": the regex '" + pattern + "' ran past the " + LIMITS.perRegex().toMillis()
                        + " ms time limit on the largest fixture. Make it cheaper to match.");
            } else if (!finished) {
                notes.add("could not time " + pattern + ": the machine was too busy (rule " + owners + ").");
            }
        }
    }

    public static void main(String[] args) {
        boolean builtin = args.length == 4 && "--builtin".equals(args[3]);
        if (args.length != 3 && !builtin) {
            System.err.println("Usage: RulebookCheck <rulebook folder> <shipped-ids.txt> <largest fixture> [--builtin]");
            System.exit(2);
            return;
        }
        System.exit(run(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), System.out, System::nanoTime,
                RegexClock.live(), builtin));
    }

    /** Builds facts from a sample file's JSON, like the rule tests do. */
    private static final class SampleFacts {
        private SampleFacts() {}

        static Facts from(JsonObject o) {
            Facts.Builder b = Facts.builder(FactCatalogue.builtin());
            JsonObject facts = o.has("facts") ? o.getAsJsonObject("facts") : null;
            if (facts != null) {
                for (Map.Entry<String, com.google.gson.JsonElement> e : facts.entrySet()) {
                    b.put(e.getKey(), value(e.getValue(), 0));
                }
            }
            if (o.has("scope")) {
                JsonObject sc = o.getAsJsonObject("scope");
                b.scope(new ServerScope(Json.str(sc, "minecraft", ""), Json.str(sc, "loader", ""), "", Json.str(sc, "watchtower", "")));
            }
            return b.build();
        }

        private static Object value(com.google.gson.JsonElement e, int depth) {
            if (depth > 10) {
                throw new IllegalArgumentException("nested too deeply");
            }
            if (e instanceof com.google.gson.JsonPrimitive p) {
                if (p.isBoolean()) {
                    return p.getAsBoolean();
                }
                if (p.isNumber()) {
                    double d = p.getAsDouble();
                    return d == Math.rint(d) && Math.abs(d) < 1e15 ? (Object) (long) d : (Object) d;
                }
                return p.getAsString();
            }
            if (e instanceof com.google.gson.JsonArray a) {
                List<Object> l = new ArrayList<>();
                a.forEach(x -> l.add(value(x, depth + 1)));
                return l;
            }
            throw new IllegalArgumentException("unsupported value");
        }
    }
}
