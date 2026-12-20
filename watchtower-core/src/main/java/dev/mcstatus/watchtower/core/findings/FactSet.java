package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.util.List;

/**
 * The facts one {@link Findings#evaluate} call reads: one {@link Facts} per kind, one per crash for the crash
 * pass, and a list of issue bags. The first issue bag is the server bag; each later bag is one entity (a
 * dimension, join group, mod, jar, script key or external kill). A kind with no facts is not run.
 * {@link FactSupply#build} makes it; the scope is never null.
 */
public record FactSet(ServerScope scope, List<Facts> crash, List<Facts> issueBags, Facts insights, Facts advice,
                      boolean entitySplit) {

    public FactSet(ServerScope scope, List<Facts> crash, List<Facts> issueBags, Facts insights, Facts advice) {
        this(scope, crash, issueBags, insights, advice, false);
    }

    public FactSet {
        scope = scope == null ? ServerScope.empty() : scope;
        crash = crash == null ? List.of() : List.copyOf(crash);
        issueBags = issueBags == null ? List.of() : List.copyOf(issueBags);
    }

    /** The server issue bag (the first one), or null when the issue kind is not run. */
    public Facts issues() {
        return issueBags.isEmpty() ? null : issueBags.get(0);
    }

    public static FactSet crashes(ServerScope scope, List<Facts> crashes) {
        return new FactSet(scope, crashes, List.of(), null, null);
    }

    /** One server bag. A null bag means the issue kind is not run. */
    public static FactSet issues(ServerScope scope, Facts facts) {
        return new FactSet(scope, List.of(), facts == null ? List.of() : List.of(facts), null, null);
    }

    public static FactSet issues(ServerScope scope, List<Facts> bags) {
        return new FactSet(scope, List.of(), bags, null, null);
    }

    /** The server bag, then one bag per entity. Rules that read entity facts run on the entity bags only. */
    public static FactSet issues(ServerScope scope, Facts server, List<Facts> entities) {
        java.util.ArrayList<Facts> bags = new java.util.ArrayList<>();
        if (server != null) {
            bags.add(server);
            bags.addAll(entities == null ? List.of() : entities);
        }
        return new FactSet(scope, List.of(), bags, null, null, true);
    }

    public static FactSet insights(ServerScope scope, Facts facts) {
        return new FactSet(scope, List.of(), List.of(), facts, null);
    }

    public static FactSet advice(ServerScope scope, Facts facts) {
        return new FactSet(scope, List.of(), List.of(), null, facts);
    }
}
