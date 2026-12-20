package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the facts document in four steps: the inputs are already gathered, the builder turns them into a
 * document, each contributor adds the keys it owns, and the document is frozen. Nothing writes to the document
 * after {@link #assemble}.
 *
 * <p>Keys the builder writes are the builder's: a contributor that claims one of {@link #BUILDER_PATHS} fails at
 * startup. The engine stamps in {@code meta.engine*} and {@code meta.source_paths} and the incident keys can also
 * arrive in the staging document, so those stay with their contributors, which replace the value in place.
 */
public final class FactsAssembly {

    /** Keys the build writes itself. No contributor may own these or a parent of them. */
    static final Set<String> BUILDER_PATHS = Set.of(
            "system", "events", "minecraft", "issues", "thresholds", "meta.collection_warnings",
            "optional.config_health",
            "optional.crash_summaries", "optional.crash_rule_hits", "optional.crash_rule_warnings",
            "optional.known_pattern_hits", "optional.mod_forensics", "optional.jvm_health",
            "optional.config_launch_audit", "optional.memory_diagnostics", "optional.fml_issues",
            "optional.java_mismatch", "optional.security_flags", "optional.suppressed_issues",
            "optional.active_suppressions", "optional.connector_warnings", "optional.mod_recommendations",
            "optional.mods", "optional.modrinth_updates", "optional.update_briefing");

    private final List<FactsContributor> contributors;

    /** @throws IllegalStateException when two contributors own the same path or one path sits inside another */
    public FactsAssembly(List<FactsContributor> contributors) {
        this.contributors = List.copyOf(contributors);
        Map<String, Set<String>> owned = new LinkedHashMap<>();
        for (FactsContributor c : this.contributors) {
            owned.put(c.name(), c.ownedPaths());
        }
        Map<String, Set<String>> withBuilder = new LinkedHashMap<>(owned);
        withBuilder.put("the facts builder", BUILDER_PATHS);
        verifyOwnership(withBuilder);
    }

    /** Fails when two names claim the same path, or a path inside a path another name claims. */
    public static void verifyOwnership(Map<String, Set<String>> ownedByName) {
        List<String[]> claims = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : ownedByName.entrySet()) {
            for (String path : e.getValue()) {
                claims.add(new String[] {e.getKey(), path});
            }
        }
        for (int i = 0; i < claims.size(); i++) {
            for (int j = i + 1; j < claims.size(); j++) {
                String[] a = claims.get(i);
                String[] b = claims.get(j);
                if (overlaps(a[1], b[1])) {
                    throw new IllegalStateException("Facts key owned twice: " + a[0] + " owns " + a[1] + " and "
                            + b[0] + " owns " + b[1]);
                }
            }
        }
    }

    private static boolean overlaps(String a, String b) {
        return a.equals(b) || a.startsWith(b + ".") || b.startsWith(a + ".");
    }

    public FactsDocument assemble(GatheredInputs inputs) {
        JsonObject built = FactsBuilder.build(inputs);
        FactsDocument doc = new FactsDocument(built);
        for (FactsContributor c : contributors) {
            c.contribute(doc.writerFor(c.name(), c.ownedPaths()));
        }
        doc.freeze();
        return doc;
    }
}
