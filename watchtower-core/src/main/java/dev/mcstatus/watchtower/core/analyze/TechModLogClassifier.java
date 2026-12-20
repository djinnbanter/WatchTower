package dev.mcstatus.watchtower.core.analyze;

import dev.mcstatus.watchtower.core.collect.LogDetectionLists;

import java.util.Locale;

/**
 * Classifies log lines from common tech mods for richer hints. The KubeJS and AE2 line shapes are the rulebook list
 * {@code list.log.tech_mod_errors}; this class holds no pattern. Create goes through
 * {@link ModErrorCategory#isCreateContraptionError}.
 */
public final class TechModLogClassifier {

    public enum TechCategory {
        KUBEJS_SCRIPT,
        CREATE_CONTRAPTION,
        AE2_GRID,
        NONE
    }

    public record Hit(TechCategory category, String modId, String sampleLine) {
    }

    private TechModLogClassifier() {
    }

    public static Hit classify(String line) {
        if (line == null || line.isBlank()) {
            return new Hit(TechCategory.NONE, null, null);
        }
        String lower = line.toLowerCase(Locale.ROOT);
        if (listed("kubejs_script", line, lower)) {
            return new Hit(TechCategory.KUBEJS_SCRIPT, "kubejs", line);
        }
        if (ModErrorCategory.isCreateContraptionError(line)) {
            return new Hit(TechCategory.CREATE_CONTRAPTION, "create", line);
        }
        if (listed("ae2_grid", line, lower)) {
            return new Hit(TechCategory.AE2_GRID, "ae2", line);
        }
        return new Hit(TechCategory.NONE, null, null);
    }

    /** True when an item of the category matches the line and one of its keywords is in the lower-cased line. */
    private static boolean listed(String category, String line, String lower) {
        for (LogDetectionLists.TechMod item : LogDetectionLists.techMods()) {
            if (!item.category().equals(category) || !item.trigger().matcher(line).find()) {
                continue;
            }
            for (String keyword : item.keywords()) {
                if (lower.contains(keyword)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static String categoryId(TechCategory category) {
        return switch (category) {
            case KUBEJS_SCRIPT -> "kubejs_script";
            case CREATE_CONTRAPTION -> "create_contraption";
            case AE2_GRID -> "ae2_grid";
            case NONE -> null;
        };
    }
}
