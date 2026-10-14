package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.WatchtowerPathLocks;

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
        if (crashFile == null || crashFile.isBlank()) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject acks = state.has("acknowledged_crashes")
                    ? state.getAsJsonObject("acknowledged_crashes")
                    : new JsonObject();
            JsonObject record = buildAckRecord(when, by, category, plainEnglish);
            storeAckKeys(acks, crashFile, record);
            state.add("acknowledged_crashes", acks);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static void unacknowledgeCrash(Path statePath, String crashFile) throws IOException {
        if (crashFile == null || crashFile.isBlank()) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            if (!state.has("acknowledged_crashes")) {
                return;
            }
            JsonObject acks = state.getAsJsonObject("acknowledged_crashes");
            removeAckKeys(acks, crashFile);
            state.add("acknowledged_crashes", acks);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static JsonObject getAcknowledgedCrashes(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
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
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject acks = state.has("acknowledged_crashes")
                    ? state.getAsJsonObject("acknowledged_crashes")
                    : new JsonObject();
            int n = 0;
            Instant at = when != null ? when : Instant.now();
            for (String crashFile : crashFiles) {
                if (crashFile == null || crashFile.isBlank()) {
                    continue;
                }
                if (isCrashAcked(acks, crashFile)) {
                    continue;
                }
                storeAckKeys(acks, crashFile, buildAckRecord(at, by, null, null));
                n++;
            }
            if (n > 0) {
                state.add("acknowledged_crashes", acks);
                StateFile.writeUnlocked(statePath, state);
            }
            return n;
        }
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
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject groups = state.has("acknowledged_groups")
                    ? state.getAsJsonObject("acknowledged_groups")
                    : new JsonObject();
            JsonObject record = new JsonObject();
            Instant at = when != null ? when : Instant.now();
            record.addProperty("ackedAt", at.atZone(ZoneId.systemDefault()).format(ISO));
            record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
            record.addProperty("member_count", memberCount);
            groups.add(fingerprint, record);
            state.add("acknowledged_groups", groups);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static JsonObject getInboxDismissals(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
        if (!state.has("inbox_dismissals")) {
            return new JsonObject();
        }
        return state.getAsJsonObject("inbox_dismissals").deepCopy();
    }

    public static void dismissInboxItem(Path statePath, String itemId, Instant when, String by)
            throws IOException {
        if (itemId == null || itemId.isBlank()) {
            return;
        }
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject dismissals = state.has("inbox_dismissals")
                    ? state.getAsJsonObject("inbox_dismissals")
                    : new JsonObject();
            JsonObject record = new JsonObject();
            Instant at = when != null ? when : Instant.now();
            record.addProperty("dismissedAt", at.atZone(ZoneId.systemDefault()).format(ISO));
            record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
            dismissals.add(itemId, record);
            state.add("inbox_dismissals", dismissals);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static Map<String, Long> getCrashMtimeIndex(Path statePath) throws IOException {
        JsonObject state = StateFile.load(statePath);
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
        JsonObject state = StateFile.load(statePath);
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
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject obj = new JsonObject();
            for (Map.Entry<String, Long> e : index.entrySet()) {
                obj.addProperty(e.getKey(), e.getValue());
            }
            state.add("crash_mtime_index", obj);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static void updateCrashFingerprintIndex(Path statePath, Map<String, String> index) throws IOException {
        synchronized (WatchtowerPathLocks.lockFor(statePath)) {
            JsonObject state = StateFile.load(statePath);
            JsonObject obj = new JsonObject();
            for (Map.Entry<String, String> e : index.entrySet()) {
                if (e.getValue() != null) {
                    obj.addProperty(e.getKey(), e.getValue());
                }
            }
            state.add("crash_fp_index", obj);
            StateFile.writeUnlocked(statePath, state);
        }
    }

    public static boolean isCrashAcked(JsonObject acks, String crashFile) {
        if (crashFile == null || crashFile.isBlank()) {
            return false;
        }
        String bare = bareKey(crashFile);
        return acks.has(bare) || acks.has("crash-reports/" + bare) || acks.has(crashFile);
    }

    private static JsonObject buildAckRecord(Instant when, String by, String category, String plainEnglish) {
        JsonObject record = new JsonObject();
        record.addProperty("ackedAt", when.atZone(ZoneId.systemDefault()).format(ISO));
        record.addProperty("by", by != null && !by.isBlank() ? by : "dashboard");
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
