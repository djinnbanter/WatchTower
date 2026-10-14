package dev.mcstatus.watchtower.core.condition;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.intel.IntelligencePackCatalog;
import dev.mcstatus.watchtower.core.intel.IntelligencePackWords;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;

import java.util.ArrayList;
import java.util.List;

public final class SoftHangCondition {
    private SoftHangCondition() {
    }

    public static List<IssuesLiveRecord> detect(JsonObject cache) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (cache == null || !cache.has(OpsCacheSchema.SOFT_HANG) || !cache.get(OpsCacheSchema.SOFT_HANG).isJsonObject()) {
            return out;
        }
        JsonObject soft = cache.getAsJsonObject(OpsCacheSchema.SOFT_HANG);
        if (!ConditionRead.bool(soft, OpsCacheSchema.SOFT_HANG_ACTIVE)) {
            return out;
        }
        String phase = ConditionRead.str(soft, OpsCacheSchema.SOFT_HANG_PHASE);
        if (phase.isBlank()) {
            phase = "unknown";
        }
        long stall = soft.has(OpsCacheSchema.SOFT_HANG_STALL_SECONDS)
                && soft.get(OpsCacheSchema.SOFT_HANG_STALL_SECONDS).isJsonPrimitive()
                ? soft.get(OpsCacheSchema.SOFT_HANG_STALL_SECONDS).getAsLong()
                : 0L;
        String dumpPath = ConditionRead.str(soft, OpsCacheSchema.SOFT_HANG_DUMP_PATH);
        String summary = ConditionRead.str(soft, OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE_SUMMARY);
        StringBuilder msg = new StringBuilder("Server tick frozen");
        if (stall > 0) {
            msg.append(" for ").append(stall).append("s");
        }
        msg.append(" (phase: ").append(phase).append(")");
        if (!summary.isBlank()) {
            msg.append(" — ").append(summary);
        } else if (!dumpPath.isBlank()) {
            msg.append(" — hang dump saved");
        }
        String cause = ConditionRead.str(soft, OpsCacheSchema.SOFT_HANG_LIKELY_CAUSE);
        String firstStep = switch (cause) {
            case "saving" -> "Check whether a world save or disk I/O is stuck.";
            case "world_gen" -> "Check pregen / chunk loading / worldgen mods.";
            case "entity_tick" -> "Check dense entity farms, mob caps, or entity-heavy mods.";
            case "network" -> "Check connection handling / proxy / network mods.";
            case "deadlock" ->
                    "Capture a Support pack; a careful restart may be needed — WatchTower will not restart for you.";
            default -> "Check whether a world save or pregen is stuck.";
        };
        IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                .id("SOFT_HANG")
                .key("SOFT_HANG")
                .severity("critical")
                .message(msg.toString())
                .source(IssuesLiveSchema.SOURCE_OPS)
                .evidenceFingerprint("soft_hang:" + ConditionRead.str(soft, OpsCacheSchema.SOFT_HANG_STARTED_AT))
                .addEvidenceRef("ops:soft_hang")
                .addFixStep(firstStep);
        String suspect = ConditionRead.str(soft, OpsCacheSchema.SOFT_HANG_SUSPECT_MOD);
        if (!suspect.isBlank()) {
            b.addFixStep("Hang dump hint points at " + suspect + " — treat as a lead, not proof.");
        }
        if (!dumpPath.isBlank()) {
            b.addFixStep("Open the hang dump under watchtower/hangs/.");
        } else {
            b.addFixStep("If hang dumps are enabled, open the file under watchtower/hangs/.");
        }
        b.addFixStep("Build a Support pack for Discord or a bug report.");
        b.addFixStep("WatchTower will not restart the server for you.");
        IssuesLiveRecord row = b.build();
        row = IntelligencePackWords.apply(row, "SOFT_HANG", null, IntelligencePackCatalog.activeRules());
        out.add(row);
        return out;
    }
}
