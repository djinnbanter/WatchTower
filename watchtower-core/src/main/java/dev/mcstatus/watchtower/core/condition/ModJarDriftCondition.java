package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackWords;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.util.ArrayList;
import java.util.List;

public final class ModJarDriftCondition {
    private ModJarDriftCondition() {
    }

    public static List<IssuesLiveRecord> detect(JsonObject cache) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (cache == null || !cache.has(OpsCacheSchema.MODS_INVENTORY)
                || !cache.get(OpsCacheSchema.MODS_INVENTORY).isJsonObject()) {
            return out;
        }
        JsonObject inv = cache.getAsJsonObject(OpsCacheSchema.MODS_INVENTORY);
        if (!inv.has("diff") || !inv.get("diff").isJsonObject()) {
            return out;
        }
        JsonObject diff = inv.getAsJsonObject("diff");
        if (!diff.has("drift") || !diff.get("drift").isJsonArray()) {
            return out;
        }
        for (JsonElement el : diff.getAsJsonArray("drift")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject d = el.getAsJsonObject();
            String jar = ConditionRead.str(d, "jar");
            if (jar.isBlank()) {
                continue;
            }
            String id = "MOD_JAR_DRIFT:" + jar;
            String msg = "`" + jar + "` changed without a version bump — verify this was intentional.";
            IssuesLiveRecord row = IssuesLiveRecord.builder()
                    .id(id)
                    .key(id)
                    .severity("warning")
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("mod_drift:" + jar)
                    .addEvidenceRef("ops:mods_inventory")
                    .addFixStep("Open Mods → Changes and confirm the jar swap was intentional.")
                    .addFixStep("If unexpected, restore the jar from a known-good backup and re-check.")
                    .build();
            row = IntelligencePackWords.apply(row, "MOD_JAR_DRIFT", null, IntelligencePackCatalog.activeRules());
            out.add(row);
        }
        return out;
    }
}
