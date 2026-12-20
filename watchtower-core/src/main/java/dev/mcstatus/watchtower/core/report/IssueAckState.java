package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Map;

public final class IssueAckState {

    public record AckMeta(String title, String severity, String evidence) {
        public static AckMeta empty() {
            return new AckMeta(null, null, null);
        }
    }

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private IssueAckState() {
    }

    public static JsonObject getAcknowledgedIssues(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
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
        acknowledgeIssue(statePath, issueId, when, by, null, null, null);
    }

    /**
     * Acknowledge a stable issue key, keeping optional display metadata so reviewed history stays readable after
     * the condition clears from live ops-cache.
     */
    public static void acknowledgeIssue(
            Path statePath,
            String issueId,
            Instant when,
            String by,
            String title,
            String severity,
            String evidence) throws IOException {
        if (issueId == null || issueId.isBlank()) {
            return;
        }
        Instant at = when != null ? when : Instant.now();
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            JsonObject acks = state.has("acknowledged_issues")
                    ? state.getAsJsonObject("acknowledged_issues")
                    : new JsonObject();
            JsonObject record = buildAckRecord(at, by, title, severity, evidence);
            acks.add(issueId.trim(), record);
            state.add("acknowledged_issues", acks);
        });
    }

    private static JsonObject buildAckRecord(
            Instant at, String by, String title, String severity, String evidence) {
        JsonObject record = new JsonObject();
        AckRecords.putTime(record, at.atZone(ZoneId.systemDefault()).format(ISO));
        record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
        if (title != null && !title.isBlank()) {
            record.addProperty("title", title.trim());
        }
        if (severity != null && !severity.isBlank()) {
            record.addProperty("severity", severity.trim());
        }
        if (evidence != null && !evidence.isBlank()) {
            record.addProperty("evidence", evidence.trim());
        }
        return record;
    }

    public static void unacknowledgeIssue(Path statePath, String issueId) throws IOException {
        if (issueId == null || issueId.isBlank()) {
            return;
        }
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            if (!state.has("acknowledged_issues")) {
                e.skipWrite();
                return;
            }
            JsonObject acks = state.getAsJsonObject("acknowledged_issues");
            if (acks.remove(issueId.trim()) == null) {
                e.skipWrite();
                return;
            }
            state.add("acknowledged_issues", acks);
        });
    }

    /**
     * Drops the acks of reviews that ended with their rows, in one write. {@code endedKeys} are upper-case bare
     * ids; an ack matches in either form the routes accept ({@code issue:ID} or {@code ID}), in any case.
     */
    public static int unacknowledgeEnded(Path statePath, java.util.Set<String> endedKeys) throws IOException {
        if (endedKeys == null || endedKeys.isEmpty()) {
            return 0;
        }
        int[] dropped = new int[1];
        StateManager.batch(statePath, e -> {
            dropped[0] = 0;
            JsonObject state = e.document();
            if (!state.has("acknowledged_issues")) {
                e.skipWrite();
                return;
            }
            JsonObject acks = state.getAsJsonObject("acknowledged_issues");
            java.util.List<String> drop = new java.util.ArrayList<>();
            for (String ackKey : acks.keySet()) {
                String bare = ackKey.trim();
                if (bare.regionMatches(true, 0, "issue:", 0, 6)) {
                    bare = bare.substring(6).trim();
                }
                if (endedKeys.contains(bare.toUpperCase(java.util.Locale.ROOT))) {
                    drop.add(ackKey);
                }
            }
            if (drop.isEmpty()) {
                e.skipWrite();
                return;
            }
            drop.forEach(acks::remove);
            state.add("acknowledged_issues", acks);
            dropped[0] = drop.size();
        });
        return dropped[0];
    }

    /**
     * Acknowledge many issue keys in one write. Returns how many newly acked.
     */
    public static int acknowledgeAllIssues(
            Path statePath,
            Collection<String> issueIds,
            Instant when,
            String by) throws IOException {
        return acknowledgeAllIssues(statePath, issueIds, when, by, Map.of());
    }

    /**
     * Acknowledge many issue keys in one write, with optional retained metadata per key. Returns how many newly acked.
     */
    public static int acknowledgeAllIssues(
            Path statePath,
            Collection<String> issueIds,
            Instant when,
            String by,
            Map<String, AckMeta> metaById) throws IOException {
        if (issueIds == null || issueIds.isEmpty()) {
            return 0;
        }
        Instant at = when != null ? when : Instant.now();
        String who = by != null && !by.isBlank() ? by : "dashboard";
        int[] added = new int[1];
        StateManager.batch(statePath, e -> {
            added[0] = 0;
            JsonObject state = e.document();
            JsonObject acks = state.has("acknowledged_issues")
                    ? state.getAsJsonObject("acknowledged_issues")
                    : new JsonObject();
            int n = 0;
            for (String issueId : issueIds) {
                if (issueId == null || issueId.isBlank()) {
                    continue;
                }
                String key = issueId.trim();
                if (acks.has(key)) {
                    continue;
                }
                AckMeta meta = metaById != null ? metaById.getOrDefault(key, metaById.get(issueId)) : null;
                JsonObject record = buildAckRecord(
                        at,
                        who,
                        meta != null ? meta.title() : null,
                        meta != null ? meta.severity() : null,
                        meta != null ? meta.evidence() : null);
                acks.add(key, record);
                n++;
            }
            if (n > 0) {
                state.add("acknowledged_issues", acks);
            } else {
                e.skipWrite();
            }
            added[0] = n;
        });
        return added[0];
    }
}
