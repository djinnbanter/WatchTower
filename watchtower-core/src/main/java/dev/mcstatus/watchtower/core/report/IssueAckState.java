package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;

public final class IssueAckState {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private IssueAckState() {
    }

    public static JsonObject getAcknowledgedIssues(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
        if (!state.has("acknowledged_issues")) {
            return new JsonObject();
        }
        return state.getAsJsonObject("acknowledged_issues").deepCopy();
    }

    /**
     * Acknowledge a stable issue key (e.g. {@code issue:DISK_HIGH}, {@code lag:…}, {@code mod:create}).
     */
    public static void acknowledgeIssue(Path statePath, String issueId, Instant when, String by)
            throws IOException {
        if (issueId == null || issueId.isBlank()) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject acks = state.has("acknowledged_issues")
                    ? state.getAsJsonObject("acknowledged_issues")
                    : new JsonObject();
            JsonObject record = new JsonObject();
            Instant at = when != null ? when : Instant.now();
            record.addProperty("ackedAt", at.atZone(ZoneId.systemDefault()).format(ISO));
            record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
            acks.add(issueId.trim(), record);
            state.add("acknowledged_issues", acks);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static void unacknowledgeIssue(Path statePath, String issueId) throws IOException {
        if (issueId == null || issueId.isBlank()) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            if (!state.has("acknowledged_issues")) {
                return;
            }
            JsonObject acks = state.getAsJsonObject("acknowledged_issues");
            acks.remove(issueId.trim());
            state.add("acknowledged_issues", acks);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    /**
     * Acknowledge many issue keys in one write. Returns how many newly acked.
     */
    public static int acknowledgeAllIssues(
            Path statePath,
            Collection<String> issueIds,
            Instant when,
            String by) throws IOException {
        if (issueIds == null || issueIds.isEmpty()) {
            return 0;
        }
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject acks = state.has("acknowledged_issues")
                    ? state.getAsJsonObject("acknowledged_issues")
                    : new JsonObject();
            Instant at = when != null ? when : Instant.now();
            String who = by != null && !by.isBlank() ? by : "dashboard";
            int n = 0;
            for (String issueId : issueIds) {
                if (issueId == null || issueId.isBlank()) {
                    continue;
                }
                String key = issueId.trim();
                if (acks.has(key)) {
                    continue;
                }
                JsonObject record = new JsonObject();
                record.addProperty("ackedAt", at.atZone(ZoneId.systemDefault()).format(ISO));
                record.addProperty("by", who);
                acks.add(key, record);
                n++;
            }
            if (n > 0) {
                state.add("acknowledged_issues", acks);
                StateFile.writeUnlocked(statePath, state);
            }
            return n;
        }
    }
}
