package dev.mcstatus.watchtower.core.report;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.ReportArtifactFinder;

/** Watchtower report file naming helpers. */
public final class ReportNames {

    private ReportNames() {
    }

    public static String factsName(String id) {
        return WatchtowerFiles.FACTS_PREFIX + id + ".json";
    }

    public static String briefName(String id) {
        return WatchtowerFiles.BRIEF_PREFIX + id + ".txt";
    }

    /** Null when the name is not a facts file name. */
    public static String idFromFactsName(String factsName) {
        if (factsName == null
                || !factsName.startsWith(WatchtowerFiles.FACTS_PREFIX)
                || !factsName.endsWith(".json")) {
            return null;
        }
        return factsName.substring(
                WatchtowerFiles.FACTS_PREFIX.length(), factsName.length() - ".json".length());
    }

    public static boolean supportArtifact(String fileName) {
        return ReportArtifactFinder.isSupportArtifact(fileName);
    }
}
