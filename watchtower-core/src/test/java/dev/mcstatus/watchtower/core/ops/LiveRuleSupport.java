package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.findings.Findings;
import dev.mcstatus.watchtower.core.rulebook.RuleFindingsSink;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import java.util.ArrayList;
import java.util.List;

/** Test helper: runs the built-in issue rules on an ops cache, the way the live scan does, and returns the rule rows. */
public final class LiveRuleSupport {

    public static final String NOW = "2026-11-09T12:00:00Z";

    private LiveRuleSupport() {
    }

    /** The built-in rulebook with the limits of this conf text, for example {@code BACKUP_STALE_HOURS=48}. */
    public static RulebookService withConf(String confText) {
        RulebookService service = RulebookService.builtin();
        service.useConf(WatchtowerConf.parse(confText));
        return service;
    }

    public static List<IssuesLiveRecord> raise(JsonObject cache) {
        return raise(cache, true, RulebookService.builtin());
    }

    /** The rule rows after one more live pass over a ledger the earlier passes left. */
    public static List<IssuesLiveRecord> raise(JsonObject cache, List<IssuesLiveRecord> ledger) {
        return pass(cache, new ArrayList<>(ledger), true, RulebookService.builtin(), NOW);
    }

    /** One more pass over a ledger, with this service (for example one made by {@link #withConf}). */
    public static List<IssuesLiveRecord> raise(JsonObject cache, List<IssuesLiveRecord> ledger, RulebookService service) {
        return pass(cache, new ArrayList<>(ledger), true, service, NOW);
    }

    /** One more pass at the given scan time, with this service. */
    public static List<IssuesLiveRecord> raise(JsonObject cache, List<IssuesLiveRecord> ledger, RulebookService service,
            String now) {
        return pass(cache, new ArrayList<>(ledger), true, service, now);
    }

    /** The built-in book without the rules that read an entity fact (mod rows, for now), so only the server bag is built. */
    public static RulebookService builtinWithoutEntityRules() {
        var book = RulebookService.builtin().current();
        java.util.Set<String> entityFacts = dev.mcstatus.watchtower.core.findings.EntityFacts.names();
        List<dev.mcstatus.watchtower.core.rulebook.Rule> kept = book.rules().stream()
                .filter(r -> r.factsRead().stream().noneMatch(entityFacts::contains)).toList();
        return new RulebookService(new dev.mcstatus.watchtower.core.rulebook.Rulebook(book.id(), book.version(), kept,
                book.limits(), book.lists(), book.text(), book.factsRead(), book.minWatchtower(), book.maxWatchtower(),
                book.limitDefs(), book.limitSources(), book.listSources(), book.textSources(), book.textArgs(),
                book.declaredFacts()));
    }

    /** How many fact bags one pass builds: the server bag, plus one per entity when a rule reads an entity fact. */
    public static int bagCount(JsonObject cache, RulebookService service) {
        Findings findings = new Findings(service, System::nanoTime);
        RuleFindingsSink.PassInputs inputs = new RuleFindingsSink.PassInputs(
                DetectorSettings.allOn(), true,
                service.limitResolver().value("limit.disk.fill_warn_days"), service.limitResolver());
        return OpsCacheWriter.suppliedFacts(cache, new ArrayList<>(), findings, new ServerScope("1.21.1", "neoforge"),
                inputs, null).issueBags().size();
    }

    /** One more pass at the given scan time, with the client-on-server check switched on or off. */
    public static List<IssuesLiveRecord> raise(JsonObject cache, List<IssuesLiveRecord> ledger, RulebookService service,
            String now, boolean clientOnServer) {
        DetectorSettings detectors = new DetectorSettings(clientOnServer, true, true, true, true, true);
        Findings findings = new Findings(service, System::nanoTime);
        RuleFindingsSink.PassInputs inputs = new RuleFindingsSink.PassInputs(
                detectors, true, service.limitResolver().value("limit.disk.fill_warn_days"), service.limitResolver());
        return OpsCacheWriter.applyRulePass(cache, new ArrayList<>(ledger), findings,
                new ServerScope("1.21.1", "neoforge"), now, inputs).stream().filter(r -> !r.ruleId().isBlank()).toList();
    }


    /** One more pass with these detector switches (a switched-off check raises no row). */
    public static List<IssuesLiveRecord> raise(JsonObject cache, List<IssuesLiveRecord> ledger, DetectorSettings detectors) {
        RulebookService service = RulebookService.builtin();
        Findings findings = new Findings(service, System::nanoTime);
        RuleFindingsSink.PassInputs inputs = new RuleFindingsSink.PassInputs(
                detectors, true, service.limitResolver().value("limit.disk.fill_warn_days"), service.limitResolver());
        return OpsCacheWriter.applyRulePass(cache, new ArrayList<>(ledger), findings,
                new ServerScope("1.21.1", "neoforge"), NOW, inputs).stream().filter(r -> !r.ruleId().isBlank()).toList();
    }

    /** Same, at the given scan time. */
    public static List<IssuesLiveRecord> raise(JsonObject cache, List<IssuesLiveRecord> ledger, String now) {
        return pass(cache, new ArrayList<>(ledger), true, RulebookService.builtin(), now);
    }

    public static List<IssuesLiveRecord> raise(JsonObject cache, boolean backupTracking, RulebookService service) {
        return pass(cache, new ArrayList<>(), backupTracking, service, NOW);
    }

    private static List<IssuesLiveRecord> pass(JsonObject cache, List<IssuesLiveRecord> ledger,
            boolean backupTracking, RulebookService service, String now) {
        Findings findings = new Findings(service, System::nanoTime);
        RuleFindingsSink.PassInputs inputs = new RuleFindingsSink.PassInputs(
                DetectorSettings.allOn(), backupTracking, service.limitResolver().value("limit.disk.fill_warn_days"),
                service.limitResolver());
        return OpsCacheWriter.applyRulePass(cache, ledger, findings, new ServerScope("1.21.1", "neoforge"),
                now, inputs).stream().filter(r -> !r.ruleId().isBlank()).toList();
    }

    /** The whole ledger after the rule pass: the rows the Java evaluators left, plus the rule rows (the golden recorder). */
    public static List<IssuesLiveRecord> withRules(JsonObject cache, List<IssuesLiveRecord> merged, String now) {
        RulebookService service = RulebookService.builtin();
        Findings findings = new Findings(service, System::nanoTime);
        RuleFindingsSink.PassInputs inputs = new RuleFindingsSink.PassInputs(
                DetectorSettings.allOn(), true, service.limitResolver().value("limit.disk.fill_warn_days"),
                service.limitResolver());
        return OpsCacheWriter.applyRulePass(cache, new ArrayList<>(merged), findings,
                new ServerScope("1.21.1", "neoforge"), now, inputs);
    }

    public static IssuesLiveRecord one(List<IssuesLiveRecord> rows, String id) {
        List<IssuesLiveRecord> hit = rows.stream().filter(r -> id.equals(r.id())).toList();
        if (hit.size() != 1) {
            throw new AssertionError("expected one row " + id + " in " + rows.stream().map(IssuesLiveRecord::id).toList());
        }
        return hit.getFirst();
    }

    public static boolean has(List<IssuesLiveRecord> rows, String id) {
        return rows.stream().anyMatch(r -> id.equals(r.id()));
    }

    public static JsonObject cache(String json) {
        return com.google.gson.JsonParser.parseString(json).getAsJsonObject();
    }
}
