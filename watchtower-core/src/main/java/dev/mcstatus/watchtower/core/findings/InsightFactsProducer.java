package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.analyze.PerformanceInsightEngine;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Facts for insight rules, read from the performance analysis. The list-card facts (sticky episodes, busy and quiet
 * hours, idle slow minutes, busy over idle MSPT) are worked out by {@link PerformanceInsightEngine}, which also
 * builds the cards, so the rules and the cards read the same numbers.
 */
public final class InsightFactsProducer implements FactProducer {

    public static final Map<String, String> TABLE = Map.of(
            "insights.sufficient_data", "sufficient_data",
            "insights.generated_at", "generated_at");

    @Override
    public Set<String> produces() {
        Set<String> all = new LinkedHashSet<>(TABLE.keySet());
        all.addAll(PerformanceInsightEngine.factNames());
        return all;
    }

    @Override
    public void produce(FactInputs in, Facts.Builder out) {
        TableFacts.fill(TABLE, in.analysis(), out);
        PerformanceInsightEngine.putCardFacts(in.analysis(), out);
    }
}
