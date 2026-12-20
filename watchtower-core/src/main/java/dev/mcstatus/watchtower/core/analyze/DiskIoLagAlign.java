package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import dev.mcstatus.watchtower.core.findings.AdviceDecision;
import dev.mcstatus.watchtower.core.findings.InsightRules;
import dev.mcstatus.watchtower.core.rulebook.FactCatalogue;
import dev.mcstatus.watchtower.core.rulebook.Facts;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.rulebook.ServerScope;
import dev.mcstatus.watchtower.core.util.Json;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Detects minutes where high MSPT co-occurs with slow disk writes (write latency over the limit). Write speed alone
 * is not a slow minute: fast writes with low latency are normal.
 */
public final class DiskIoLagAlign {

    public static final String INSIGHT_ID = "insight.lag.disk-io";

    private static final int MIN_CO_OCCUR_MINUTES = 5;

    private DiskIoLagAlign() {
    }

    /** The minutes this card is built from. {@code coOccur} counts slow minutes that also show slow disk writes. */
    public record Counts(int coOccur, int highMspt, boolean sawReading) {
    }

    /** The one fact the rule reads, set by {@link #putFacts}. */
    public static Set<String> factNames() {
        return Set.of("insights.disk_io.co_occur_minutes");
    }

    /** Counts the slow minutes and how many of them also show slow disk writes. The await cut keeps today's read. */
    public static Counts count(List<JsonObject> rows, double msptWarn, double writeAwaitWarnMs) {
        double awaitWarn = writeAwaitWarnMs > 0 ? writeAwaitWarnMs : 50.0;

        int coOccur = 0;
        int highMspt = 0;
        boolean sawAwait = false;

        for (JsonObject row : rows) {
            if (row == null || !row.has("mspt_avg") || row.get("mspt_avg").isJsonNull()) {
                continue;
            }
            double mspt = row.get("mspt_avg").getAsDouble();
            if (mspt < msptWarn) {
                continue;
            }
            highMspt++;
            Double awaitMs = Json.numOrNull(row, "disk_write_await_ms_avg");
            boolean elevated = false;
            if (awaitMs != null) {
                sawAwait = true;
                if (awaitMs >= awaitWarn) {
                    elevated = true;
                }
            }
            if (elevated) {
                coOccur++;
            }
        }
        return new Counts(coOccur, highMspt, sawAwait);
    }

    /** Puts the rule's fact in {@code b}. Left out when no minute had a disk reading. */
    public static void putFacts(Facts.Builder b, Counts counts) {
        if (counts != null && counts.sawReading()) {
            b.put("insights.disk_io.co_occur_minutes", counts.coOccur());
        }
    }

    /** Today's answer, frozen: a card at {@code warning} from five co-occurring minutes, else no card. Goes with the Java audit (R15). */
    public static AdviceDecision frozen(Counts counts) {
        if (counts == null || !counts.sawReading() || counts.coOccur() < MIN_CO_OCCUR_MINUTES) {
            return AdviceDecision.none();
        }
        return new AdviceDecision(AdviceDecision.FALLBACK_ID, "card", "", Map.of("severity", "warning"));
    }

    /** The rule's answer for this card, with no server scope (tests only). See {@link #decide(Counts, LimitResolver, JsonObject)}. */
    public static AdviceDecision decide(Counts counts, LimitResolver limits) {
        return decide(counts, limits, null);
    }

    /**
     * The rule's answer for this card, with the frozen answer behind it. {@code meta} is the running server's
     * meta ({@link ServerScope#fromMeta}), so a rule's {@code applies_to} is matched against it. Never throws.
     */
    public static AdviceDecision decide(Counts counts, LimitResolver limits, JsonObject meta) {
        Facts.Builder b = Facts.builder(FactCatalogue.builtin()).scope(ServerScope.fromMeta(meta));
        putFacts(b, counts);
        return InsightRules.decideAll(b.build(), Set.of(INSIGHT_ID), (id, f) -> frozen(counts), limits)
                .get(INSIGHT_ID);
    }

    /** The card for one decision, or null when the decision makes none. */
    public static JsonObject card(Counts counts, AdviceDecision decision) {
        if (!PerformanceInsightEngine.cardExists(decision)) {
            return null;
        }
        String severity = "warning";
        Object sev = decision.data().get("severity");
        if (sev instanceof String w && ("critical".equals(w) || "warning".equals(w) || "info".equals(w))) {
            severity = w;
        }
        String sentence = RulebookText.say("text.insight.disk_summary", RulebookText.values(
                "co", String.format(Locale.US, "%d", counts.coOccur()),
                "high", String.format(Locale.US, "%d", counts.highMspt())));
        JsonObject insight = new JsonObject();
        insight.addProperty("id", INSIGHT_ID);
        insight.addProperty("severity", severity);
        insight.addProperty("title", RulebookText.say("text.insight.disk_title", RulebookText.values()));
        insight.addProperty("summary", sentence);
        // The Desk reads "detail" and "tab"; "summary" stays for older readers (R14 Q3).
        insight.addProperty("detail", sentence);
        insight.addProperty("tab", "performance");
        insight.addProperty("co_occur_minutes", counts.coOccur());
        insight.addProperty("high_mspt_minutes", counts.highMspt());
        return insight;
    }

    /**
     * @return insight object, or null when no alignment. One rule decision; the Insights card and its
     *         correlation row ({@link #toCorrelation}) both come from it.
     */
    public static JsonObject evaluate(
            List<JsonObject> rows,
            double msptWarn,
            double writeAwaitWarnMs,
            LimitResolver limits
    ) {
        return evaluate(rows, msptWarn, writeAwaitWarnMs, limits, null);
    }

    /** Same, with the running server's {@code meta} for the rule's scope. */
    public static JsonObject evaluate(
            List<JsonObject> rows,
            double msptWarn,
            double writeAwaitWarnMs,
            LimitResolver limits,
            JsonObject meta
    ) {
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        Counts counts = count(rows, msptWarn, writeAwaitWarnMs);
        return card(counts, decide(counts, limits, meta));
    }

    public static void appendToInsights(JsonArray insights, JsonObject align) {
        if (insights == null || align == null) {
            return;
        }
        insights.add(align);
    }

    public static JsonObject toCorrelation(JsonObject align) {
        if (align == null) {
            return null;
        }
        JsonObject c = new JsonObject();
        c.addProperty("id", INSIGHT_ID);
        c.addProperty("severity", align.has("severity") ? align.get("severity").getAsString() : "warning");
        c.addProperty("title", align.has("title") ? align.get("title").getAsString()
                : RulebookText.say("text.insight.disk_title", RulebookText.values()));
        c.addProperty("detail", align.has("summary") ? align.get("summary").getAsString() : "");
        return c;
    }

}
