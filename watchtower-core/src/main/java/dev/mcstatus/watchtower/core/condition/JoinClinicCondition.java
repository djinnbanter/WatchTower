package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.collect.JoinRejectionSignatures;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackWords;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.util.ArrayList;
import java.util.List;

public final class JoinClinicCondition {
    private JoinClinicCondition() {
    }

    public static List<IssuesLiveRecord> detect(JsonObject cache, boolean enabled) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (!enabled || cache == null) {
            return out;
        }
        if (!cache.has(OpsCacheSchema.JOIN_CLINIC) || !cache.get(OpsCacheSchema.JOIN_CLINIC).isJsonObject()) {
            return out;
        }
        JsonObject block = cache.getAsJsonObject(OpsCacheSchema.JOIN_CLINIC);
        if (!block.has(OpsCacheSchema.JOIN_CLINIC_ENTRIES)
                || !block.get(OpsCacheSchema.JOIN_CLINIC_ENTRIES).isJsonArray()) {
            return out;
        }
        for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.JOIN_CLINIC_ENTRIES)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            String key = ConditionRead.str(e, "key");
            if (key.isBlank()) {
                continue;
            }
            int missingCount = arraySize(e, "missing");
            int extraCount = arraySize(e, "extra");
            int wrongCount = arraySize(e, "wrong_version");
            if (missingCount == 0 && extraCount == 0 && wrongCount == 0) {
                continue;
            }
            String severity = (missingCount > 0 || wrongCount > 0) ? "warning" : "info";
            String player = ConditionRead.str(e, "player");
            String kind = ConditionRead.str(e, "kind");
            String kindLabel = switch (kind) {
                case "mismatched_channel" -> "mismatched channels";
                case "missing_mod" -> "missing mods";
                case "wrong_version" -> "wrong mod versions";
                case "registry" -> "registry mismatch";
                default -> "pack sync mismatch";
            };
            List<String> named = new ArrayList<>();
            named.addAll(modIdsFromArray(e, "missing"));
            named.addAll(modIdsFromArray(e, "wrong_version"));
            if (named.isEmpty()) {
                named.addAll(modIdsFromArray(e, "extra"));
            }
            String namePart = named.isEmpty()
                    ? kindLabel
                    : String.join(", ", named.subList(0, Math.min(4, named.size())));
            String msg = !player.isBlank()
                    ? player + " can't join — " + namePart + " (" + kindLabel + ")"
                    : "Join rejected — " + namePart + " (" + kindLabel + ")";
            String id = "JOIN_SYNC:" + key;
            IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                    .id(id)
                    .key(id)
                    .severity(severity)
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("join_sync:" + key)
                    .addEvidenceRef("ops:join_clinic");
            for (String step : JoinRejectionSignatures.fixStepsFor(kind)) {
                b.addFixStep(step);
            }
            b.addFixStep("Open Session → Join clinic and Copy fix for a player-safe list.");
            IssuesLiveRecord row = b.build();
            row = IntelligencePackWords.apply(
                    row, kind, "JOIN_CLINIC_ENABLED", IntelligencePackCatalog.activeRules());
            out.add(row);
            if (out.size() >= 30) {
                break;
            }
        }
        return out;
    }

    private static int arraySize(JsonObject o, String k) {
        if (o != null && o.has(k) && o.get(k).isJsonArray()) {
            return o.getAsJsonArray(k).size();
        }
        return 0;
    }

    private static List<String> modIdsFromArray(JsonObject o, String k) {
        List<String> out = new ArrayList<>();
        if (o == null || !o.has(k) || !o.get(k).isJsonArray()) {
            return out;
        }
        for (JsonElement el : o.getAsJsonArray(k)) {
            if (!el.isJsonObject()) {
                continue;
            }
            String id = ConditionRead.str(el.getAsJsonObject(), "mod_id");
            if (!id.isBlank()) {
                out.add(id);
            }
        }
        return out;
    }
}
