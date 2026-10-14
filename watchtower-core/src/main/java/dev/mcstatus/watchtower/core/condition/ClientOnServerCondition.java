package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackWords;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class ClientOnServerCondition {
    private ClientOnServerCondition() {
    }

    public static List<IssuesLiveRecord> detect(JsonObject cache, boolean enabled) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (!enabled || cache == null) {
            return out;
        }
        Set<String> ignored = ignoredClientModIds(cache);
        for (JsonElement el : clientOnlyEntries(cache)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject e = el.getAsJsonObject();
            String bucket = ConditionRead.str(e, "bucket");
            if (bucket.isBlank()) {
                bucket = ConditionRead.str(e, "side_score");
            }
            if (!"likely_removable".equals(bucket)) {
                continue;
            }
            if (!"high".equalsIgnoreCase(ConditionRead.str(e, "confidence"))) {
                continue;
            }
            String modId = ConditionRead.str(e, "mod_id");
            if (modId.isBlank()) {
                modId = ConditionRead.str(e, "id");
            }
            if (modId.isBlank() || ignored.contains(modId.toLowerCase(Locale.ROOT))) {
                continue;
            }
            String id = "CLIENT_ON_SERVER:" + modId;
            String reason = ConditionRead.str(e, "reason");
            String advice = ConditionRead.str(e, "removal_advice");
            String display = ConditionRead.str(e, "display_name");
            String label = !display.isBlank() ? display : modId;
            String msg = label + " looks client-only and is likely removable from this dedicated server.";
            if (!reason.isBlank()) {
                msg = label + " — " + reason;
            }
            IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                    .id(id)
                    .key(id)
                    .severity("info")
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("client_on_server:" + modId)
                    .addEvidenceRef("ops:mods_light")
                    .addFixStep("Open Mods → Overview (Client filter) and confirm this jar is not needed server-side.");
            if (!advice.isBlank()) {
                b.addFixStep(advice);
            } else {
                b.addFixStep("Remove or quarantine the jar if players do not need it on the server, then restart.");
            }
            IssuesLiveRecord row = b.build();
            row = IntelligencePackWords.apply(
                    row,
                    "CLIENT_ON_SERVER",
                    "CLIENT_ON_SERVER_ISSUES_ENABLED",
                    IntelligencePackCatalog.activeRules());
            out.add(row);
        }
        return out;
    }

    private static JsonArray clientOnlyEntries(JsonObject cache) {
        JsonArray out = new JsonArray();
        if (cache.has("mods_light") && cache.get("mods_light").isJsonObject()) {
            JsonObject light = cache.getAsJsonObject("mods_light");
            if (light.has("client_only_mods") && light.get("client_only_mods").isJsonArray()) {
                return light.getAsJsonArray("client_only_mods");
            }
        }
        if (cache.has(OpsCacheSchema.MODRINTH_SCAN) && cache.get(OpsCacheSchema.MODRINTH_SCAN).isJsonObject()) {
            JsonObject scan = cache.getAsJsonObject(OpsCacheSchema.MODRINTH_SCAN);
            if (scan.has("client_only_mods") && scan.get("client_only_mods").isJsonArray()) {
                return scan.getAsJsonArray("client_only_mods");
            }
            if (scan.has("mods") && scan.get("mods").isJsonArray()) {
                for (JsonElement el : scan.getAsJsonArray("mods")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject m = el.getAsJsonObject();
                    if ("likely_removable".equals(ConditionRead.str(m, "side_score"))) {
                        out.add(m);
                    }
                }
            }
        }
        return out;
    }

    private static Set<String> ignoredClientModIds(JsonObject cache) {
        Set<String> ignored = new HashSet<>();
        JsonObject map = null;
        if (cache.has("mods_light") && cache.get("mods_light").isJsonObject()) {
            JsonObject light = cache.getAsJsonObject("mods_light");
            if (light.has("ignored_client_mods") && light.get("ignored_client_mods").isJsonObject()) {
                map = light.getAsJsonObject("ignored_client_mods");
            }
        }
        if (map == null && cache.has("ignored_client_mods") && cache.get("ignored_client_mods").isJsonObject()) {
            map = cache.getAsJsonObject("ignored_client_mods");
        }
        if (map == null) {
            return ignored;
        }
        for (String key : map.keySet()) {
            JsonElement el = map.get(key);
            if (el != null && !el.isJsonNull() && el.isJsonPrimitive() && el.getAsBoolean()) {
                ignored.add(key.toLowerCase(Locale.ROOT));
            }
        }
        return ignored;
    }
}
