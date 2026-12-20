package dev.mcstatus.watchtower.core.analyze;

import java.util.Set;

/**
 * A step that adds to the facts document after the build, before the freeze. It names the dotted key paths it
 * owns, such as {@code optional.lag_incidents}. {@link FactsAssembly} refuses to start when two contributors own
 * the same path, and the writer refuses a write outside the owned paths.
 */
public interface FactsContributor {

    /** Short name used in error messages. */
    String name();

    /** Dotted key paths this contributor writes, at the level it writes them. */
    Set<String> ownedPaths();

    void contribute(FactsDocument.Writer out);
}
