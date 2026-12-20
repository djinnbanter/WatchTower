package dev.mcstatus.watchtower.core.rulebook;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One loaded set of rules plus its limits, lists and text. Immutable. {@code textArgs} holds the declared
 * placeholder names of the text entries that declare them (none for header text and old bundles).
 */
public record Rulebook(String id, String version, List<Rule> rules, Map<String, Object> limits,
                       Map<String, List<String>> lists, Map<String, String> text, Set<String> factsRead,
                       String minWatchtower, String maxWatchtower,
                       Map<String, LimitDef> limitDefs, Map<String, Source> limitSources,
                       Map<String, Source> listSources, Map<String, Source> textSources,
                       Map<String, List<String>> textArgs, FactCatalogue declaredFacts) {

    /** Same as the full form with no declared fact catalogue (older callers have no {@code declaredFacts}). */
    public Rulebook(String id, String version, List<Rule> rules, Map<String, Object> limits,
                    Map<String, List<String>> lists, Map<String, String> text, Set<String> factsRead,
                    String minWatchtower, String maxWatchtower,
                    Map<String, LimitDef> limitDefs, Map<String, Source> limitSources,
                    Map<String, Source> listSources, Map<String, Source> textSources,
                    Map<String, List<String>> textArgs) {
        this(id, version, rules, limits, lists, text, factsRead, minWatchtower, maxWatchtower,
                limitDefs, limitSources, listSources, textSources, textArgs, null);
    }

    /** Same as the full form with no declared text args (older callers have no {@code textArgs}). */
    public Rulebook(String id, String version, List<Rule> rules, Map<String, Object> limits,
                    Map<String, List<String>> lists, Map<String, String> text, Set<String> factsRead,
                    String minWatchtower, String maxWatchtower,
                    Map<String, LimitDef> limitDefs, Map<String, Source> limitSources,
                    Map<String, Source> listSources, Map<String, Source> textSources) {
        this(id, version, rules, limits, lists, text, factsRead, minWatchtower, maxWatchtower,
                limitDefs, limitSources, listSources, textSources, null);
    }

    /**
     * The facts a rule in this book may read. A book loaded from a bundle declares its own list; a book that
     * declares none (the built-in book, a local folder, a hand-made one) uses the built-in catalogue, which is
     * compiled from the same facts.json the built-in bundle was written from.
     */
    public FactCatalogue facts() {
        return declaredFacts != null ? declaredFacts : FactCatalogue.builtin();
    }

    /** Same as the full form with no WatchTower version bounds. */
    public Rulebook(String id, String version, List<Rule> rules, Map<String, Object> limits,
                    Map<String, List<String>> lists, Map<String, String> text, Set<String> factsRead) {
        this(id, version, rules, limits, lists, text, factsRead, "", "");
    }

    /**
     * Same as the full form with no limit metadata: every number in {@code limits} becomes a bare
     * {@link LimitDef} and every entry counts as built-in.
     */
    public Rulebook(String id, String version, List<Rule> rules, Map<String, Object> limits,
                    Map<String, List<String>> lists, Map<String, String> text, Set<String> factsRead,
                    String minWatchtower, String maxWatchtower) {
        this(id, version, rules, limits, lists, text, factsRead, minWatchtower, maxWatchtower,
                null, null, null, null);
    }

    public Rulebook {
        rules = rules == null ? List.of() : List.copyOf(rules);
        limits = limits == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(limits));
        limitDefs = limitDefs == null ? derivedDefs(limits) : Collections.unmodifiableMap(new LinkedHashMap<>(limitDefs));
        limitSources = sourcesFor(limitSources, limits.keySet());
        if (lists == null) {
            lists = Map.of();
        } else {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            lists.forEach((k, v) -> copy.put(k, List.copyOf(v)));
            lists = Collections.unmodifiableMap(copy);
        }
        listSources = sourcesFor(listSources, lists.keySet());
        text = text == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(text));
        textSources = sourcesFor(textSources, text.keySet());
        if (textArgs == null) {
            textArgs = Map.of();
        } else {
            Map<String, List<String>> argCopy = new LinkedHashMap<>();
            textArgs.forEach((k, v) -> {
                if (v != null) {
                    argCopy.put(k, List.copyOf(v));
                }
            });
            textArgs = Collections.unmodifiableMap(argCopy);
        }
        factsRead = factsRead == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(factsRead));
        minWatchtower = minWatchtower == null ? "" : minWatchtower;
        maxWatchtower = maxWatchtower == null ? "" : maxWatchtower;
    }

    /** A bare {@link LimitDef} for every limit whose value is a number; other values are skipped. */
    private static Map<String, LimitDef> derivedDefs(Map<String, Object> limits) {
        Map<String, LimitDef> out = new LinkedHashMap<>();
        limits.forEach((k, v) -> {
            if (v instanceof Number n) {
                out.put(k, LimitDef.plain(n.doubleValue()));
            }
        });
        return Collections.unmodifiableMap(out);
    }

    /** The given source map with a BUILTIN entry for every name it does not cover. */
    private static Map<String, Source> sourcesFor(Map<String, Source> given, Set<String> names) {
        Map<String, Source> out = new LinkedHashMap<>();
        for (String n : names) {
            Source s = given == null ? null : given.get(n);
            out.put(n, s == null ? Source.BUILTIN : s);
        }
        return Collections.unmodifiableMap(out);
    }
}
