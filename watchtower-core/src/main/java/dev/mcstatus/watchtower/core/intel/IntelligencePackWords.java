package dev.mcstatus.watchtower.core.intel;

import com.google.gson.JsonArray;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;

import java.util.List;

public final class IntelligencePackWords {

    private IntelligencePackWords() {}

    public static IssuesLiveRecord apply(
            IssuesLiveRecord row, String typeToken, String enabledKey, List<IntelligencePackSchema.Rule> rules) {
        if (row == null || typeToken == null || typeToken.isBlank() || rules == null || rules.isEmpty()) {
            return row;
        }
        for (IntelligencePackSchema.Rule rule : rules) {
            if (!"issue".equals(rule.kind())) {
                continue;
            }
            if (!typeToken.equals(rule.type())) {
                continue;
            }
            if (enabledKey != null && !enabledKey.isBlank() && !enabledKey.equals(rule.enabledKey())) {
                continue;
            }
            IssuesLiveRecord.Builder builder = row.toBuilder().message(rule.summary()).clearFixSteps();
            for (String step : rule.fixSteps()) {
                builder.addFixStep(step);
            }
            return builder.build();
        }
        return row;
    }

    public static CrashClassifier.Classification replaceCrashHints(
            CrashClassifier.Classification current, List<IntelligencePackSchema.Rule> rules) {
        if (current == null) {
            return null;
        }
        String failureKind = current.failureKind();
        if (failureKind == null || failureKind.isBlank()) {
            return null;
        }
        if (rules == null || rules.isEmpty()) {
            return null;
        }
        for (IntelligencePackSchema.Rule rule : rules) {
            if (!"crash".equals(rule.kind())) {
                continue;
            }
            if (!failureKind.equals(rule.type())) {
                continue;
            }
            JsonArray hints = new JsonArray();
            for (String step : rule.fixSteps()) {
                hints.add(step);
            }
            return new CrashClassifier.Classification(
                    current.category(),
                    current.failureKind(),
                    current.suspectModId(),
                    current.primaryModId(),
                    current.stallModId(),
                    hints,
                    current.details());
        }
        return null;
    }
}
