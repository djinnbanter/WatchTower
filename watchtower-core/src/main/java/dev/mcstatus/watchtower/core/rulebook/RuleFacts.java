package dev.mcstatus.watchtower.core.rulebook;

import com.google.gson.JsonObject;

import dev.mcstatus.watchtower.core.findings.AdviceFactsProducer;
import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.findings.FactProducer;
import dev.mcstatus.watchtower.core.findings.InsightFactsProducer;
import dev.mcstatus.watchtower.core.findings.IssueFactsProducer;

import java.util.Map;

/**
 * Facts for the issue, insight and advice runs. Each builder hands the JSON object it is given to the matching
 * fact producer and puts only catalogue facts. A path that is absent, or holds the wrong kind of value, puts
 * nothing, so a rule that reads that fact is skipped. The catalogue given here is the one the producers type-check against.
 */
public final class RuleFacts {

    /** Fact name to JSON path (dots walk into objects). {@code issues.open_count} is counted, not read. */
    static final Map<String, String> ISSUE_TABLE = IssueFactsProducer.TABLE;

    static final Map<String, String> INSIGHT_TABLE = InsightFactsProducer.TABLE;

    static final Map<String, String> ADVICE_TABLE = AdviceFactsProducer.TABLE;

    private RuleFacts() {
    }

    public static Facts forIssues(JsonObject opsCache, FactCatalogue catalogue) {
        return build(new IssueFactsProducer(), new FactInputs(null, opsCache, null, null, null), catalogue);
    }

    public static Facts forInsights(JsonObject analysis, FactCatalogue catalogue) {
        return build(new InsightFactsProducer(), new FactInputs(null, null, analysis, null, null), catalogue);
    }

    public static Facts forAdvice(JsonObject overviewMeta, FactCatalogue catalogue) {
        return build(new AdviceFactsProducer(), new FactInputs(null, null, null, overviewMeta, null), catalogue);
    }

    private static Facts build(FactProducer producer, FactInputs in, FactCatalogue catalogue) {
        Facts.Builder b = Facts.builder(catalogue);
        producer.produce(in, b);
        return b.build();
    }
}
