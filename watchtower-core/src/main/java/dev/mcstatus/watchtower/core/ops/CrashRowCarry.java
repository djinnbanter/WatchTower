package dev.mcstatus.watchtower.core.ops;

import com.google.gson.JsonObject;

/** Which keys of a saved crash row belong to the rule that matched, so a different rule must not inherit them. */
public final class CrashRowCarry {

    private CrashRowCarry() {
    }

    /** The keys that name the mod of a crash row. */
    public static final java.util.List<String> MOD_KEYS = java.util.List.of("primary_mod_id", "suspect_mod_id", "stall_mod_id");

    /**
     * True when the prior row's mod may not be borrowed. A file that was read whole in this scan and proves no mod has
     * none. When only its head was read, the mod a report named from the whole file still stands.
     *
     * @param ownerRead {@link dev.mcstatus.watchtower.core.collect.CrashMtimeScanner.CrashEntry#ownerRead()}
     */
    public static boolean blocksModCarry(String key, String ownerRead, JsonObject prior) {
        if (!MOD_KEYS.contains(key) || ownerRead == null) {
            return false;
        }
        return dev.mcstatus.watchtower.core.collect.CrashMtimeScanner.CrashEntry.OWNER_WHOLE.equals(ownerRead)
                || !OpsCacheSchema.SOURCE_REPORT.equals(
                dev.mcstatus.watchtower.core.util.Json.str(prior, OpsCacheSchema.ENTRY_SOURCE, null));
    }

    /** True when the prior row's value may not be borrowed for a row whose owner was read as ownerRead says. */
    public static boolean blocks(String key, JsonObject row, JsonObject prior, String ownerRead) {
        return blocksCarry(key, row, prior) || blocksKindCarry(key, ownerRead) || blocksModCarry(key, ownerRead, prior);
    }

    /** The keys that say what kind of crash a row is. Titles and sentences are worded from them. */
    private static final java.util.Set<String> KIND_KEYS =
            java.util.Set.of("failure_kind", "rule_id", "rule_summary", "category", "summary");

    /**
     * True when the prior row's kind and summary may not be borrowed: the file was read whole in this scan, so neither a
     * report nor an older scan read more.
     */
    public static boolean blocksKindCarry(String key, String ownerRead) {
        return KIND_KEYS.contains(key)
                && dev.mcstatus.watchtower.core.collect.CrashMtimeScanner.CrashEntry.OWNER_WHOLE.equals(ownerRead);
    }

    /** True when the prior row's sentence or ticking object may not be borrowed for this row. */
    public static boolean blocksCarry(String key, JsonObject row, JsonObject prior) {
        if (!key.equals("rule_summary") && !key.equals("ticking")) {
            return false;
        }
        if (!row.has("rule_id") || row.get("rule_id").isJsonNull()
                || !prior.has("rule_id") || prior.get("rule_id").isJsonNull()) {
            return true;
        }
        return !row.get("rule_id").getAsString().equals(prior.get("rule_id").getAsString());
    }
}
