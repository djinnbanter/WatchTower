package dev.mcstatus.watchtower.core.intel;

import com.google.gson.JsonArray;
import dev.mcstatus.watchtower.core.analyze.CrashClassifier;

import java.util.List;

public final class IntelligencePackWords {

    private IntelligencePackWords() {}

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
