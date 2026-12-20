package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.brief.BriefWriter;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.findings.FactInputs;
import dev.mcstatus.watchtower.core.findings.FactSet;
import dev.mcstatus.watchtower.core.findings.FactSupply;
import dev.mcstatus.watchtower.core.findings.FindingSet;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.RuleRunner;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The one report sequence: gather, build, contribute, freeze, supply facts, evaluate. The mod and the CLI both
 * run it, so the same server folder gives the same findings from either entry point.
 *
 * <p>Crash facts stay inside {@link FactsBuilder}, and insights are not part of a report, so only the issue and
 * advice kinds get facts here.
 */
public final class ReportPipeline {

    /**
     * The frozen facts document and the findings evaluated from it. {@code findingsError} is empty unless the
     * findings step failed; then it names the exception class and its message, for a log or a stderr line.
     */
    public record ReportResult(FactsDocument facts, FindingSet findings, FindingsState findingsState,
                               String findingsError) {
        public ReportResult {
            findingsError = findingsError == null ? "" : findingsError;
        }

        public ReportResult(FactsDocument facts, FindingSet findings, FindingsState findingsState) {
            this(facts, findings, findingsState, "");
        }

        public ReportResult(FactsDocument facts, FindingSet findings) {
            this(facts, findings, FindingsState.CHECKED, "");
        }
    }

    private final Findings findings;
    private final Function<FactInputs, FactSet> factSupply;

    public ReportPipeline(Findings findings) {
        this(findings, FactSupply::build);
    }

    public ReportPipeline(Findings findings, Function<FactInputs, FactSet> factSupply) {
        this.findings = findings;
        this.factSupply = factSupply;
    }

    public ReportResult run(ReportInputs in) {
        GatheredInputs gathered = FactsGather.gather(in.staging(), in.now(), in.limits(), findings.service());
        // The one status step runs last, so the block, health.status and the safe-restart card agree.
        List<FactsContributor> steps = new ArrayList<>(in.contributors());
        steps.add(FactsStatusStep.forReport(in.opsCache(), in.limits(), in.now()));
        FactsDocument facts = new FactsAssembly(steps).assemble(gathered);
        JsonObject doc = facts.json();
        try {
            JsonObject meta = doc.has("meta") && doc.get("meta").isJsonObject() ? doc.getAsJsonObject("meta") : null;
            ServerScope scope = meta == null ? ServerScope.empty() : ServerScope.fromMeta(meta);
            FactInputs factInputs = new FactInputs(scope, issueFactRoot(in.opsCache()), null, adviceMeta(doc), null);
            // The ops-cache pass reads live facts, so it runs the live scan's windows; report rules run in the seam.
            FindingSet set = findings.evaluate(factSupply.apply(factInputs), RuleRunner.LIVE_WINDOWS);
            boolean noOps = !OpsCacheSchema.hasScanData(in.opsCache());
            return new ReportResult(facts, set, noOps ? FindingsState.ISSUES_NOT_CHECKED : FindingsState.CHECKED);
        } catch (RuntimeException e) {
            // The facts and the brief do not depend on the findings, so the report survives a broken findings step.
            String cause = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            return new ReportResult(facts, new FindingSet(null, null, null, null, null, null), FindingsState.FAILED,
                    cause);
        }
    }

    /** The ops cache as the live scan reads it for issue facts: rule-made rows and notices left out. */
    private static JsonObject issueFactRoot(JsonObject opsCache) {
        return opsCache == null ? null
                : RuleFindingsSink.javaOnlyFactRoot(opsCache, IssuesLiveStore.readAll(opsCache));
    }

    /** The restart advisor's answer is the only thing the advice rules read from the facts document. */
    private static JsonObject adviceMeta(JsonObject doc) {
        JsonObject out = new JsonObject();
        JsonElement optional = doc.get("optional");
        if (optional != null && optional.isJsonObject()) {
            JsonElement safe = optional.getAsJsonObject().get("safe_restart");
            if (safe != null && safe.isJsonObject()) {
                out.add("safe_restart", safe.deepCopy());
            }
        }
        return out;
    }

    public static JsonObject buildFacts(JsonObject staging, LimitResolver limits) {
        return FactsBuilder.buildFacts(staging, limits);
    }

    public static JsonObject buildFacts(JsonObject staging, java.time.Instant now, LimitResolver limits) {
        return FactsBuilder.buildFacts(staging, now, limits);
    }

    public static String writeBrief(JsonObject facts) {
        return BriefWriter.writeBrief(facts);
    }
}
