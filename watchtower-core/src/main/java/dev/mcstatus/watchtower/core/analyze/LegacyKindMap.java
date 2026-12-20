package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonObject;

/**
 * Read-time map for crash rows stored by older versions. Stored files are never rewritten.
 * The DR twin is {@code web/dr-viewer/analyze/legacyKindMap.js}; both read
 * {@code samples/rulebook-conformance/legacy-kind-map.json} in their tests.
 */
public final class LegacyKindMap {

    private LegacyKindMap() {
    }

    /**
     * @param moreSpecific true when the row names a rule: a non-blank {@code rule_id}, or on a row saved
     *                     in older versions a non-blank {@code matched_rule_id}
     */
    public static String mapStoredKind(String failureKind, boolean moreSpecific) {
        if ("oom".equals(failureKind)) {
            return CrashClassifier.FK_HOST_RESOURCE;
        }
        if ("mod_load".equals(failureKind)) {
            return moreSpecific ? CrashClassifier.FK_UNKNOWN : CrashClassifier.FK_MOD_LOAD_DEPENDENCY;
        }
        return failureKind;
    }

    /** The row's stored kind after the read map, or null when the row has no readable kind. */
    public static String mappedKind(JsonObject row) {
        if (row == null || !row.has("failure_kind") || !row.get("failure_kind").isJsonPrimitive()) {
            return null;
        }
        return mapStoredKind(row.get("failure_kind").getAsString(), hasRuleId(row));
    }

    /** {@code rule_id}, else the key rows saved by older versions hold the rule under, {@code matched_rule_id}. */
    private static boolean hasRuleId(JsonObject row) {
        return nonBlank(row, "rule_id") || nonBlank(row, "matched_rule_id");
    }

    private static boolean nonBlank(JsonObject row, String key) {
        return row.has(key) && row.get(key).isJsonPrimitive() && !row.get(key).getAsString().isBlank();
    }

    /** Returns the same row when nothing maps, else a shallow copy with the mapped kind. Never mutates the input. */
    public static JsonObject mapRow(JsonObject row) {
        if (row == null || !row.has("failure_kind") || !row.get("failure_kind").isJsonPrimitive()) {
            return row;
        }
        String stored = row.get("failure_kind").getAsString();
        String mapped = mappedKind(row);
        if (mapped == null || mapped.equals(stored)) {
            return row;
        }
        JsonObject copy = row.deepCopy();
        copy.addProperty("failure_kind", mapped);
        return copy;
    }
}
