package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

import java.time.Instant;
import java.util.List;

/**
 * Everything one report run starts from. {@code opsCache} is the stored ops cache document, or null when there is
 * none; with no ops cache the issue rules are not run.
 */
public record ReportInputs(JsonObject staging, Instant now, LimitResolver limits,
                           List<FactsContributor> contributors, JsonObject opsCache) {

    public ReportInputs {
        contributors = contributors == null ? List.of() : List.copyOf(contributors);
    }
}
