package dev.mcstatus.watchtower.core.findings;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.util.List;

/**
 * What {@link FactSupply#build} reads: the server scope, one JSON object per non-crash kind (any may be null,
 * which means that kind is not run), and the crash facts, which the crash path has already built per crash.
 * {@code issueEntities} holds one producer per entity (dimension, join group, mod, jar, script key, external
 * kill); each makes one extra issue bag on top of the server bag. It is read only when the issue kind runs.
 * {@code limits} is what a producer reads a limit from, for a fact that depends on one (the stale-backup hours, the
 * disk-fill warning edge). Null means the built-in book, with no conf.
 */
public record FactInputs(ServerScope scope, JsonObject opsCache, JsonObject analysis, JsonObject overviewMeta,
                         List<Facts> crash, List<FactProducer> issueEntities, LimitResolver limits) {

    public FactInputs {
        scope = scope == null ? ServerScope.empty() : scope;
        crash = crash == null ? List.of() : List.copyOf(crash);
        issueEntities = issueEntities == null ? List.of() : List.copyOf(issueEntities);
    }

    /** No limit resolver: the built-in book's limits. */
    public FactInputs(ServerScope scope, JsonObject opsCache, JsonObject analysis, JsonObject overviewMeta,
                      List<Facts> crash, List<FactProducer> issueEntities) {
        this(scope, opsCache, analysis, overviewMeta, crash, issueEntities, null);
    }

    /** No entity bags: the server bag only. */
    public FactInputs(ServerScope scope, JsonObject opsCache, JsonObject analysis, JsonObject overviewMeta,
                      List<Facts> crash) {
        this(scope, opsCache, analysis, overviewMeta, crash, List.of());
    }
}
