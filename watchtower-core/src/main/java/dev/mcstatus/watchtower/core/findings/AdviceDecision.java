package dev.mcstatus.watchtower.core.findings;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the advice rules decided for one family (gc, ram, disk, properties): the winning rule, its verdict
 * word, its action word and its data. The advisor objects keep their own JSON fields byte for byte; callers
 * read this object, and nothing here is written onto a page.
 *
 * <p>{@code ruleId} is {@link #FALLBACK_ID} when no rule answered and today's Java answer was used instead.
 * A word that is not set reads as an empty string, never null.
 *
 * <p>{@code textId} is the winning rule's {@code text_id}: the text pack id of the sentence the advisor says for
 * this answer (R15b spec 5.8). It is empty on a fallback answer and when the rule names none; the advisor then
 * says today's sentence.
 */
public record AdviceDecision(String ruleId, String verdict, String action, Map<String, Object> data,
                             String textId) {

    /** The rule id of a decision that came from the fallback, not from a rule. */
    public static final String FALLBACK_ID = "fallback";

    public AdviceDecision {
        ruleId = ruleId == null ? FALLBACK_ID : ruleId;
        verdict = verdict == null ? "" : verdict;
        action = action == null ? "" : action;
        data = data == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(data));
        textId = textId == null ? "" : textId.trim();
    }

    /** A decision with no sentence id of its own. */
    public AdviceDecision(String ruleId, String verdict, String action, Map<String, Object> data) {
        this(ruleId, verdict, action, data, "");
    }

    /** A decision with no verdict, action or data. Used only when even the fallback gives nothing. */
    public static AdviceDecision none() {
        return new AdviceDecision(FALLBACK_ID, "", "", Map.of());
    }

    /**
     * The report seam's "no row" for {@code ruleId}: a rule with that id ran and did not fire, or the admin switched
     * it off. No verdict, action or data, so no severity; the rule id is set, so {@link #fromFallback()} is false.
     */
    public static AdviceDecision noRow(String ruleId) {
        return new AdviceDecision(ruleId == null || ruleId.isBlank() ? FALLBACK_ID : ruleId, "", "", Map.of());
    }

    public boolean fromFallback() {
        return FALLBACK_ID.equals(ruleId);
    }

    /** The severity word in {@code data}, or an empty string. A report row has one; "no row" has none. */
    public String severity() {
        return data.get("severity") instanceof String s ? s : "";
    }
}
