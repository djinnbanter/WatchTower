package dev.mcstatus.watchtower.core.findings;

import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the {@link FactSet} for one {@link Findings#evaluate} call. The scope is always set, and the server
 * facts are on every kind. A kind whose input is null gets no facts, so it is not run. Crash facts come built.
 * The issue kind gets the server bag first, then one bag per entity producer in {@link FactInputs}.
 */
public final class FactSupply {

    private static final FactProducer SCOPE = new ScopeFactsProducer();
    private static final FactProducer ISSUES = new IssueFactsProducer();
    private static final FactProducer INSIGHTS = new InsightFactsProducer();
    private static final FactProducer ADVICE = new AdviceFactsProducer();

    private FactSupply() {
    }

    public static FactSet build(FactInputs in) {
        List<Facts> bags = issueBags(in);
        return new FactSet(in.scope(), in.crash(), bags,
                kind(in, in.analysis() != null, INSIGHTS),
                kind(in, in.overviewMeta() != null, ADVICE), !bags.isEmpty());
    }

    private static List<Facts> issueBags(FactInputs in) {
        Facts server = kind(in, in.opsCache() != null, ISSUES);
        if (server == null) {
            return List.of();
        }
        List<Facts> bags = new ArrayList<>();
        bags.add(server);
        for (FactProducer entity : in.issueEntities()) {
            bags.add(entityBag(in, server, entity));
        }
        return bags;
    }

    /** One entity bag: a copy of the server bag (built once), then the entity's own facts, which win on a clash. */
    private static Facts entityBag(FactInputs in, Facts server, FactProducer entity) {
        Facts.Builder b = server.toBuilder(FactCatalogue.builtin());
        entity.produce(in, b);
        return b.build();
    }

    private static Facts kind(FactInputs in, boolean present, FactProducer producer) {
        if (!present) {
            return null;
        }
        Facts.Builder b = Facts.builder(FactCatalogue.builtin());
        SCOPE.produce(in, b);
        producer.produce(in, b);
        return b.build();
    }
}
