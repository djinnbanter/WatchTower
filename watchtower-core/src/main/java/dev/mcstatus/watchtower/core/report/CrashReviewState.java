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
import java.util.HashMap;
import java.util.Map;

public final class CrashReviewState {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private CrashReviewState() {
    }

    public static void acknowledgeCrash(
            Path statePath,
            String crashFile,
            Instant when,
            String by,
            String category,
            String plainEnglish) throws IOException {
        acknowledgeCrash(statePath, crashFile, when, by, null, category, plainEnglish);
    }

    /** Like the six-argument form, and the record keeps the id of the rule that matched the crash. */
    public static void acknowledgeCrash(
            Path statePath,
            String crashFile,
            Instant when,
            String by,
            String ruleId,
            String category,
            String plainEnglish) throws IOException {
        if (crashFile == null || crashFile.isBlank()) {
            return;
        }
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            JsonObject acks = state.has("acknowledged_crashes")
                    ? state.getAsJsonObject("acknowledged_crashes")
                    : new JsonObject();
            JsonObject record = buildAckRecord(when, by, ruleId, category, plainEnglish);
            storeAckKeys(acks, crashFile, record);
            state.add("acknowledged_crashes", acks);
        });
    }

    public static void unacknowledgeCrash(Path statePath, String crashFile) throws IOException {
        if (crashFile == null || crashFile.isBlank()) {
            return;
        }
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            if (!state.has("acknowledged_crashes")) {
                e.skipWrite();
                return;
            }
            JsonObject acks = state.getAsJsonObject("acknowledged_crashes");
            int before = acks.size();
            removeAckKeys(acks, crashFile);
            if (acks.size() == before) {
                e.skipWrite();
                return;
            }
            state.add("acknowledged_crashes", acks);
        });
    }

    public static JsonObject getAcknowledgedCrashes(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        if (!state.has("acknowledged_crashes")) {
            return new JsonObject();
        }
        return state.getAsJsonObject("acknowledged_crashes").deepCopy();
    }

    /**
     * Acknowledge many crash files in one write. Source of truth remains per-file acks.
     */
    public static int acknowledgeAllCrashes(
            Path statePath,
            Collection<String> crashFiles,
            Instant when,
            String by) throws IOException {
        if (crashFiles == null || crashFiles.isEmpty()) {
            return 0;
        }
        int[] added = new int[1];
        Instant at = when != null ? when : Instant.now();
        StateManager.batch(statePath, e -> {
            added[0] = 0;
            JsonObject state = e.document();
            JsonObject acks = state.has("acknowledged_crashes")
                    ? state.getAsJsonObject("acknowledged_crashes")
                    : new JsonObject();
            for (String crashFile : crashFiles) {
                if (crashFile == null || crashFile.isBlank()) {
                    continue;
                }
                if (isCrashAcked(acks, crashFile)) {
                    continue;
                }
                storeAckKeys(acks, crashFile, buildAckRecord(at, by, null, null, null));
                added[0]++;
            }
            if (added[0] > 0) {
                state.add("acknowledged_crashes", acks);
            } else {
                e.skipWrite();
            }
        });
        return added[0];
    }

    public static void recordAcknowledgedGroup(
            Path statePath,
            String fingerprint,
            Instant when,
            String by,
            int memberCount) throws IOException {
        if (fingerprint == null || fingerprint.isBlank()) {
            return;
        }
        Instant at = when != null ? when : Instant.now();
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            JsonObject groups = state.has("acknowledged_groups")
                    ? state.getAsJsonObject("acknowledged_groups")
                    : new JsonObject();
            JsonObject record = new JsonObject();
            AckRecords.putTime(record, at.atZone(ZoneId.systemDefault()).format(ISO));
            record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
            record.addProperty("member_count", memberCount);
            groups.add(fingerprint, record);
            state.add("acknowledged_groups", groups);
        });
    }

    /** The reviewed crash groups with who and when, or an empty object. */
    public static JsonObject getAcknowledgedGroups(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        if (!state.has("acknowledged_groups") || !state.get("acknowledged_groups").isJsonObject()) {
            return new JsonObject();
        }
        return state.getAsJsonObject("acknowledged_groups").deepCopy();
    }

    public static JsonObject getInboxDismissals(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        if (!state.has("inbox_dismissals")) {
            return new JsonObject();
        }
        return state.getAsJsonObject("inbox_dismissals").deepCopy();
    }

    public static void dismissInboxItem(Path statePath, String itemId, Instant when, String by)
            throws IOException {
        dismissInboxItem(statePath, itemId, when, by, "", "", "");
    }

    public static void dismissInboxItem(
            Path statePath,
            String itemId,
            Instant when,
            String by,
            String title,
            String body,
            String latestVersion) throws IOException {
        if (itemId == null || itemId.isBlank()) {
            return;
        }
        Instant at = when != null ? when : Instant.now();
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            JsonObject dismissals = state.has("inbox_dismissals")
                    ? state.getAsJsonObject("inbox_dismissals")
                    : new JsonObject();
            JsonObject record = new JsonObject();
            record.addProperty("dismissedAt", at.atZone(ZoneId.systemDefault()).format(ISO));
            record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
            record.addProperty("title", title != null ? title : "");
            record.addProperty("body", body != null ? body : "");
            record.addProperty("latest_version", latestVersion != null ? latestVersion : "");
            dismissals.add(itemId, record);
            state.add("inbox_dismissals", dismissals);
        });
    }

    public static void clearInboxItem(Path statePath, String itemId) throws IOException {
        if (itemId == null || itemId.isBlank()) {
            return;
        }
        StateManager.batch(statePath, e -> {
            JsonObject state = e.document();
            if (!state.has("inbox_dismissals") || !state.get("inbox_dismissals").isJsonObject()) {
                e.skipWrite();
                return;
            }
            JsonObject dismissals = state.getAsJsonObject("inbox_dismissals");
            if (!dismissals.has(itemId)) {
                e.skipWrite();
                return;
            }
            dismissals.remove(itemId);
            state.add("inbox_dismissals", dismissals);
        });
    }

    /** A dismissal covers the item until 30 days pass or the stored title, body, or latest version differs. */
    public static boolean dismissalHolds(
            JsonObject record, Instant now, String title, String body, String latestVersion) {
        if (record == null || now == null || !record.has("dismissedAt")) {
            return false;
        }
        Instant at;
        try {
            at = java.time.OffsetDateTime.parse(record.get("dismissedAt").getAsString()).toInstant();
        } catch (RuntimeException e) {
            return false;
        }
        if (now.isAfter(at.plus(java.time.Duration.ofDays(30)))) {
            return false;
        }
        return sameText(record, "title", title)
                && sameText(record, "body", body)
                && sameText(record, "latest_version", latestVersion);
    }

    private static boolean sameText(JsonObject record, String field, String current) {
        String stored = record.has(field) && !record.get(field).isJsonNull()
                ? record.get(field).getAsString() : "";
        String live = current != null ? current : "";
        return stored.equals(live);
    }

    public static Map<String, Long> getCrashMtimeIndex(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        Map<String, Long> index = new HashMap<>();
        if (!state.has("crash_mtime_index")) {
            return index;
        }
        JsonObject obj = state.getAsJsonObject("crash_mtime_index");
        for (String key : obj.keySet()) {
            index.put(key, obj.get(key).getAsLong());
        }
        return index;
    }

    public static Map<String, String> getCrashFingerprintIndex(Path statePath) throws IOException {
        JsonObject state = StorageHandles.stateStore(statePath).read();
        Map<String, String> index = new HashMap<>();
        if (!state.has("crash_fp_index") || !state.get("crash_fp_index").isJsonObject()) {
            return index;
        }
        JsonObject obj = state.getAsJsonObject("crash_fp_index");
        for (String key : obj.keySet()) {
            if (obj.get(key).isJsonPrimitive()) {
                index.put(key, obj.get(key).getAsString());
            }
        }
        return index;
    }

    public static void updateCrashMtimeIndex(Path statePath, Map<String, Long> index) throws IOException {
        StateManager.batch(statePath, e -> e.updateCrashMtimeIndex(index));
    }

    public static void updateCrashFingerprintIndex(Path statePath, Map<String, String> index) throws IOException {
        StateManager.batch(statePath, e -> e.updateCrashFingerprintIndex(index));
    }

    public static boolean isCrashAcked(JsonObject acks, String crashFile) {
        if (crashFile == null || crashFile.isBlank()) {
            return false;
        }
        String bare = bareKey(crashFile);
        return acks.has(bare) || acks.has("crash-reports/" + bare) || acks.has(crashFile);
    }

    private static JsonObject buildAckRecord(Instant when, String by, String ruleId, String category,
                                             String plainEnglish) {
        return ackRecord(by, when.atZone(ZoneId.systemDefault()).format(ISO), ruleId, category, plainEnglish);
    }

    /**
     * One saved crash review. {@code rule_id} is the rule that matched the crash when it was reviewed, so a
     * later rule rename can move the review to the new id. It is left out when unknown.
     */
    public static JsonObject ackRecord(String by, String atIso, String ruleId, String category,
                                       String plainEnglish) {
        JsonObject record = new JsonObject();
        AckRecords.putTime(record, atIso);
        record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
        if (ruleId != null && !ruleId.isBlank()) {
            record.addProperty("rule_id", ruleId.trim());
        }
        if (category != null && !category.isBlank()) {
            record.addProperty("category", category);
        }
        if (plainEnglish != null && !plainEnglish.isBlank()) {
            record.addProperty("plain_english", plainEnglish);
        }
        return record;
    }

    private static void storeAckKeys(JsonObject acks, String crashFile, JsonObject record) {
        String bare = bareKey(crashFile);
        acks.add(bare, record.deepCopy());
        acks.add("crash-reports/" + bare, record.deepCopy());
    }

    private static void removeAckKeys(JsonObject acks, String crashFile) {
        String bare = bareKey(crashFile);
        acks.remove(bare);
        acks.remove("crash-reports/" + bare);
        acks.remove(crashFile);
    }

    private static String bareKey(String crashFile) {
        if (crashFile.startsWith("crash-reports/")) {
            return crashFile.substring("crash-reports/".length());
        }
        return crashFile;
    }
}
