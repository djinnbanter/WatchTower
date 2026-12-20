package dev.mcstatus.watchtower.core.report;

import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.analyze.DiskJumpEvaluator;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.state.StateManager;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Compares a disk sample with the stored baseline and keeps the result in the ops {@code disk_jump} block.
 * The report calls it before it moves the baseline, so a jump since the last report is never lost. The ops scan
 * calls it between reports. A jump the report found stays active until the next report compares: a scan that
 * finds no jump does not clear it.
 */
public final class DiskJumpCheck {

    public static final String FROM_REPORT = "from_report";
    /** A jump found by a report clears itself after this long, so manual-report servers do not hold it for good. */
    public static final Duration REPORT_JUMP_MAX_AGE = Duration.ofHours(24);

    /**
     * One lock for the disk-jump compare and write. The report holds it across compare plus the baseline move
     * ({@link StateManager#updateAfterReport}); the ops scan takes it inside {@link #run}. A scan therefore
     * cannot run between the report's compare and the baseline move.
     */
    public static final Object LOCK = new Object();

    private DiskJumpCheck() {
    }

    public static JsonObject run(
            OpsStore ops,
            Path statePath,
            JsonObject system,
            double jumpPct,
            double jumpGb,
            boolean fromReport,
            Instant now
    ) throws IOException {
        synchronized (LOCK) {
            JsonObject state = StateManager.loadStateObject(statePath);
            JsonObject baseline = state.has("disk_baseline") ? state.getAsJsonObject("disk_baseline") : null;
            JsonObject jump = DiskJumpEvaluator.evaluate(system, baseline, jumpPct, jumpGb, now);
            jump.addProperty("scanned_at", ZonedDateTime.ofInstant(now, ZoneId.systemDefault())
                    .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            if (fromReport) {
                jump.addProperty(FROM_REPORT, true);
            } else if (!jump.get("active").getAsBoolean()
                    && reportJumpStillHolds(ops, system, jumpPct, jumpGb, now)) {
                return jump;
            }
            OpsCacheWriter.applyDiskJump(ops, jump);
            return jump;
        }
    }

    /**
     * True when the report's jump block is active and should stay: it is under {@link #REPORT_JUMP_MAX_AGE} old
     * and the disk is still up by the jump size from the sample the report compared against. Otherwise the
     * admin freed the space, or the block is stale on a server with manual reports, and the scan may clear it.
     */
    private static boolean reportJumpStillHolds(
            OpsStore ops, JsonObject system, double jumpPct, double jumpGb, Instant now
    ) throws IOException {
        var section = ops.readSection(OpsCacheSchema.DISK_JUMP);
        if (section == null || !section.isJsonObject()) {
            return false;
        }
        JsonObject block = section.getAsJsonObject();
        boolean fromReport = block.has("active") && block.get("active").getAsBoolean()
                && block.has(FROM_REPORT) && block.get(FROM_REPORT).getAsBoolean();
        if (!fromReport) {
            return false;
        }
        if (isOlderThanMaxAge(block, now)) {
            return false;
        }
        if (system == null || (!system.has("disk_use_pct") && !system.has("disk_free_gb"))) {
            // No disk sample this scan: keep the report's jump rather than clear it on missing data.
            return true;
        }
        JsonObject preJump = new JsonObject();
        if (block.has("baseline_disk_use_pct")) {
            preJump.add("disk_use_pct", block.get("baseline_disk_use_pct"));
        }
        if (block.has("baseline_disk_free_gb")) {
            preJump.add("disk_free_gb", block.get("baseline_disk_free_gb"));
        }
        JsonObject growth = DiskJumpEvaluator.evaluate(system, preJump, jumpPct, jumpGb, now);
        return growth.get("active").getAsBoolean();
    }

    private static boolean isOlderThanMaxAge(JsonObject block, Instant now) {
        if (!block.has("scanned_at") || block.get("scanned_at").isJsonNull()) {
            return false;
        }
        try {
            Instant at = ZonedDateTime.parse(block.get("scanned_at").getAsString(),
                    DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
            return Duration.between(at, now).compareTo(REPORT_JUMP_MAX_AGE) > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
