package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.SilentFailSignatures;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackWords;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.util.ArrayList;
import java.util.List;

public final class SilentFailCondition {
    private SilentFailCondition() {
    }

    public static List<IssuesLiveRecord> detect(JsonObject cache, boolean enabled) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (!enabled || cache == null) {
            return out;
        }
        if (!cache.has(OpsCacheSchema.SILENT_FAILS) || !cache.get(OpsCacheSchema.SILENT_FAILS).isJsonObject()) {
            return out;
        }
        JsonObject block = cache.getAsJsonObject(OpsCacheSchema.SILENT_FAILS);
        if (!block.has(OpsCacheSchema.SILENT_FAILS_ENTRIES)
                || !block.get(OpsCacheSchema.SILENT_FAILS_ENTRIES).isJsonArray()) {
            return out;
        }
        for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.SILENT_FAILS_ENTRIES)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            String key = ConditionRead.str(e, "key");
            if (key.isBlank()) {
                String kind = ConditionRead.str(e, "kind");
                String path = ConditionRead.str(e, "path");
                if (!kind.isBlank() && !path.isBlank()) {
                    key = kind + "|" + path + (e.has("line") ? ":" + e.get("line").getAsInt() : "");
                }
            }
            if (key.isBlank()) {
                continue;
            }
            String id = "SILENT_FAIL:" + key;
            String path = ConditionRead.str(e, "path");
            String title = ConditionRead.str(e, "title");
            if (title.isBlank()) {
                title = "Silent script/datapack failure";
            }
            String msg;
            if (path.isBlank()) {
                msg = title;
            } else {
                String pathRef = path;
                if (e.has("line") && !e.get("line").isJsonNull()) {
                    try {
                        pathRef = path + ":" + e.get("line").getAsInt();
                    } catch (Exception ignored) {
                        // keep path only
                    }
                }
                msg = title + " — `" + pathRef + "`";
            }
            IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                    .id(id)
                    .key(id)
                    .severity(ConditionRead.str(e, "severity").isBlank() ? "warning" : ConditionRead.str(e, "severity"))
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("silent_fail:" + key)
                    .addEvidenceRef("ops:silent_fails");
            String kind = ConditionRead.str(e, "kind");
            for (String step : SilentFailSignatures.fixStepsFor(kind)) {
                b.addFixStep(step);
            }
            IssuesLiveRecord row = b.build();
            row = IntelligencePackWords.apply(
                    row, kind, "SILENT_FAIL_DETECT_ENABLED", IntelligencePackCatalog.activeRules());
            out.add(row);
            if (out.size() >= 30) {
                break;
            }
        }
        return out;
    }
}
