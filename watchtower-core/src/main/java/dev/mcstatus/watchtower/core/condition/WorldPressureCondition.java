package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.util.ArrayList;
import java.util.List;

public final class WorldPressureCondition {
    private WorldPressureCondition() {
    }

    public static List<IssuesLiveRecord> detect(JsonObject cache, boolean enabled) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (!enabled || cache == null) {
            return out;
        }
        if (!cache.has(OpsCacheSchema.WORLD_PRESSURE) || !cache.get(OpsCacheSchema.WORLD_PRESSURE).isJsonObject()) {
            return out;
        }
        JsonObject block = cache.getAsJsonObject(OpsCacheSchema.WORLD_PRESSURE);
        if (!block.has(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)
                || !block.get(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS).isJsonArray()) {
            return out;
        }
        for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.WORLD_PRESSURE_CLASSIFIERS)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject c = el.getAsJsonObject();
            String kind = ConditionRead.str(c, "kind");
            String dimension = ConditionRead.str(c, "dimension");
            if (kind.isBlank() || dimension.isBlank()) {
                continue;
            }
            String id = "WORLD_PRESSURE:" + kind + ":" + dimension;
            String headline = ConditionRead.str(c, "headline");
            String detail = ConditionRead.str(c, "detail");
            String msg;
            if (headline.isBlank()) {
                msg = detail.isBlank() ? "World pressure in " + dimension : detail;
            } else if (detail.isBlank()) {
                msg = headline;
            } else {
                msg = headline + " — " + detail;
            }
            IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                    .id(id)
                    .key(id)
                    .severity(ConditionRead.str(c, "severity").isBlank() ? "warning" : ConditionRead.str(c, "severity"))
                    .message(msg)
                    .source(IssuesLiveSchema.SOURCE_OPS)
                    .evidenceFingerprint("world_pressure:" + kind + ":" + dimension)
                    .addEvidenceRef("ops:world_pressure");
            if (c.has("next_steps") && c.get("next_steps").isJsonArray()) {
                for (JsonElement step : c.getAsJsonArray("next_steps")) {
                    if (step.isJsonPrimitive()) {
                        b.addFixStep(step.getAsString());
                    }
                }
            }
            out.add(b.build());
            if (out.size() >= 30) {
                break;
            }
        }
        return applyPack(out, IntelligencePackCatalog.activeRules());
    }

    public static List<IssuesLiveRecord> applyPack(
            List<IssuesLiveRecord> rows,
            List<IntelligencePackSchema.Rule> rules) {
        if (rows.isEmpty() || rules == null || rules.isEmpty()) {
            return rows;
        }
        List<IssuesLiveRecord> applied = new ArrayList<>();
        for (IssuesLiveRecord row : rows) {
            IntelligencePackSchema.Rule match = match(row, rules);
            if (match == null) {
                applied.add(row);
                continue;
            }
            IssuesLiveRecord.Builder builder = row.toBuilder().message(match.summary()).clearFixSteps();
            for (String step : match.fixSteps()) {
                builder.addFixStep(step);
            }
            applied.add(builder.build());
        }
        return applied;
    }

    private static IntelligencePackSchema.Rule match(
            IssuesLiveRecord row,
            List<IntelligencePackSchema.Rule> rules) {
        String key = row.key();
        String prefix = "WORLD_PRESSURE:";
        if (key == null || !key.startsWith(prefix)) {
            return null;
        }
        String rest = key.substring(prefix.length());
        int colon = rest.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String kind = rest.substring(0, colon);
        for (IntelligencePackSchema.Rule rule : rules) {
            if ("issue".equals(rule.kind())
                    && "WORLD_PRESSURE_ENABLED".equals(rule.enabledKey())
                    && kind.equals(rule.type())) {
                return rule;
            }
        }
        return null;
    }
}
