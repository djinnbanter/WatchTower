package dev.mcstatus.watchtower.core.ops;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Key-by-key comparison of two ops documents; decides which rows a save rewrites. */
public final class OpsDiff {

    /** Compact Gson with nulls dropped; two values differ when this text differs, as the file text would. */
    public static final Gson COMPACT = new GsonBuilder().create();

    public static final String ISSUES_LIVE_KEY = "issues_live";

    private OpsDiff() {}

    public enum Placement {
        ISSUES_TABLE,
        SECTION,
        META
    }

    /**
     * @param keyOrder full ordered key list of the new document, or null when the order did not change
     */
    public record OpsChangeSet(LinkedHashMap<String, JsonElement> upserts, Set<String> deletes, List<String> keyOrder) {
        public boolean isEmpty() {
            return upserts.isEmpty() && deletes.isEmpty() && keyOrder == null;
        }
    }

    public static Placement placementOf(String key, JsonElement value) {
        if (ISSUES_LIVE_KEY.equals(key) && value.isJsonArray()) {
            return Placement.ISSUES_TABLE;
        }
        if (value.isJsonPrimitive()) {
            return Placement.META;
        }
        return Placement.SECTION;
    }

    /** Both documents must already be normalised (no null members). */
    public static OpsChangeSet between(JsonObject before, JsonObject after) {
        LinkedHashMap<String, JsonElement> upserts = new LinkedHashMap<>();
        Set<String> deletes = new LinkedHashSet<>();
        for (Map.Entry<String, JsonElement> entry : after.entrySet()) {
            JsonElement old = before.get(entry.getKey());
            if (old == null || !COMPACT.toJson(old).equals(COMPACT.toJson(entry.getValue()))) {
                upserts.put(entry.getKey(), entry.getValue());
            }
        }
        for (String key : before.keySet()) {
            if (!after.has(key)) {
                deletes.add(key);
            }
        }
        List<String> beforeKeys = new ArrayList<>(before.keySet());
        List<String> afterKeys = new ArrayList<>(after.keySet());
        return new OpsChangeSet(upserts, deletes, beforeKeys.equals(afterKeys) ? null : afterKeys);
    }
}
