package dev.mcstatus.watchtower.neoforge;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.report.ReportNames;
import dev.mcstatus.watchtower.core.report.ReportRef;
import dev.mcstatus.watchtower.core.report.ReportStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the /watchtower commands read from the record stores. Kept apart from the command wiring so tests can load it
 * without Minecraft classes. A remembered path only supplies a file name; health reports are read through the store,
 * and Support artifacts stay files until 30a.
 */
final class WatchtowerCommandText {

    record BriefText(String text, String label) {
    }

    private WatchtowerCommandText() {
    }

    /**
     * The brief to print. A remembered health brief is read through the store; a Support brief is never printed here,
     * so that case and a missing one fall back to the newest health report. Null when there is no brief at all.
     */
    static BriefText resolveBrief(Path reportDir, String lastBriefPath) throws IOException {
        ReportStore store = StorageHandles.reportStore(reportDir);
        if (lastBriefPath != null && !lastBriefPath.isBlank()) {
            Path p = Path.of(lastBriefPath);
            String name = p.getFileName() != null ? p.getFileName().toString() : "";
            String id = idFromBriefName(name);
            if (id != null && !ReportNames.supportArtifact(name)) {
                String text = store.brief(id);
                if (text != null) {
                    return new BriefText(text, lastBriefPath);
                }
            }
        }
        List<ReportRef> listed = store.listReports();
        if (listed.isEmpty()) {
            return null;
        }
        ReportRef ref = listed.get(0);
        String text = store.brief(ref.id());
        return text == null ? null : new BriefText(text, reportDir.resolve(ref.briefName()).toString());
    }

    static String briefReadFailure(Exception e) {
        return "Failed to read brief: " + e.getMessage();
    }

    /** At most 24 lines, then a pointer line when there are more. */
    static List<String> briefMessages(BriefText brief) {
        List<String> lines = brief.text().lines().toList();
        int max = Math.min(lines.size(), 24);
        List<String> out = new ArrayList<>(lines.subList(0, max));
        if (lines.size() > max) {
            out.add("... (" + brief.label() + ")");
        }
        return out;
    }

    /** " | Snapshot Ns ago", or empty when no snapshot has been saved. */
    static String snapshotSuffix(Path watchtowerRoot, long nowMs) {
        return snapshotSuffix(snapshotSavedAtMs(watchtowerRoot), nowMs);
    }

    /** The saved time of the last snapshot, or -1 when none was saved or the read failed. */
    static long snapshotSavedAtMs(Path watchtowerRoot) {
        try {
            return StorageHandles.snapshotStore(watchtowerRoot).savedAtMs("snapshot");
        } catch (Exception e) {
            return -1L;
        }
    }

    static String snapshotSuffix(long savedAtMs, long nowMs) {
        return savedAtMs >= 0 ? String.format(Locale.ROOT, " | Snapshot %ds ago", (nowMs - savedAtMs) / 1000) : "";
    }

    /** " | Trend samples N", or empty when the state holds nothing. */
    static String trendSuffix(Path statePath) {
        return trendSuffix(trendSamples(statePath));
    }

    /** The trend sample count, or -1 when the state holds nothing or the read failed. */
    static int trendSamples(Path statePath) {
        try {
            JsonObject stateDoc = StorageHandles.stateView(statePath).read();
            if (stateDoc.size() == 0) {
                return -1;
            }
            if (stateDoc.has("tps_samples") && stateDoc.get("tps_samples").isJsonArray()) {
                return stateDoc.getAsJsonArray("tps_samples").size();
            }
            return 0;
        } catch (Exception e) {
            return -1;
        }
    }

    static String trendSuffix(int samples) {
        return samples >= 0 ? String.format(Locale.ROOT, " | Trend samples %d", samples) : "";
    }

    private static String idFromBriefName(String briefName) {
        String template = ReportNames.briefName("");
        int idStart = template.length() - ".txt".length();
        if (!briefName.startsWith(template.substring(0, idStart)) || !briefName.endsWith(".txt")
                || briefName.length() < template.length()) {
            return null;
        }
        return briefName.substring(idStart, briefName.length() - ".txt".length());
    }
}
