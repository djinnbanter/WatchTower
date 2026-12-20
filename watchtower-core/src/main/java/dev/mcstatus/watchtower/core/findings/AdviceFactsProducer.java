package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.Map;
import java.util.Set;

/** Facts for advice rules, read from the overview meta. */
public final class AdviceFactsProducer implements FactProducer {

    public static final Map<String, String> TABLE = Map.of(
            "safe_restart.verdict", "safe_restart.verdict");

    @Override
    public Set<String> produces() {
        return TABLE.keySet();
    }

    @Override
    public void produce(FactInputs in, Facts.Builder out) {
        TableFacts.fill(TABLE, in.overviewMeta(), out);
    }
}
