package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared hint builder for live peek and full-report recommendations.
 */
public final class ModHintEngine {

    private ModHintEngine() {
    }

    public static JsonObject buildHintBundle(
            String modId, String topCategory, String sampleLine, LimitResolver limits) {
        TechModLogClassifier.Hit techHit = sampleLine != null
                ? TechModLogClassifier.classify(sampleLine)
                : new TechModLogClassifier.Hit(TechModLogClassifier.TechCategory.NONE, null, null);
        if (techHit.category() != TechModLogClassifier.TechCategory.NONE) {
            return techCardToBundle(techHit, limits);
        }
        return categoryBundle(modId, topCategory);
    }

    public static List<String> buildHintStrings(
            String modId, String topCategory, String sampleLine, LimitResolver limits) {
        JsonObject bundle = buildHintBundle(modId, topCategory, sampleLine, limits);
        List<String> hints = new ArrayList<>();
        if (bundle.has("hints")) {
            for (var el : bundle.getAsJsonArray("hints")) {
                hints.add(el.getAsString());
            }
        }
        return hints;
    }

    public static JsonObject categoryBundle(String modId, String topCategory) {
        JsonObject out = new JsonObject();
        JsonArray hints = new JsonArray();
        ModErrorCategory category = ModErrorCategory.LOGGER_ERROR;
        for (ModErrorCategory c : ModErrorCategory.values()) {
            if (c.id().equals(topCategory)) {
                category = c;
            }
        }
        ModLogCause.issueSteps(modId, category, null, false).forEach(hints::add);
        out.add("hints", hints);
        return out;
    }

    private static JsonObject techCardToBundle(TechModLogClassifier.Hit hit, LimitResolver limits) {
        TechModHints.HintCard card = switch (hit.category()) {
            case KUBEJS_SCRIPT -> TechModHints.kubejsScript(limits);
            case CREATE_CONTRAPTION -> TechModHints.createContraption(limits);
            case AE2_GRID -> TechModHints.ae2Grid(limits);
            case NONE -> null;
        };
        if (card == null) {
            return new JsonObject();
        }
        JsonObject out = TechModHints.toJson(card);
        JsonArray hints = new JsonArray();
        card.fixSteps().forEach(hints::add);
        out.add("hints", hints);
        if (hit.sampleLine() != null) {
            out.addProperty("sample_line", hit.sampleLine());
        }
        return out;
    }
}
