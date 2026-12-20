package dev.mcstatus.watchtower.core.analyze;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.brief.BriefFormatters;
import dev.mcstatus.watchtower.core.collect.snapshot.CollectionWarnings;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.rulebook.LimitResolver;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.status.Status;
import dev.mcstatus.watchtower.core.status.StatusInputs;
import dev.mcstatus.watchtower.core.status.StatusLimits;
import dev.mcstatus.watchtower.core.status.StatusProjection;
import dev.mcstatus.watchtower.core.status.StatusStamp;
import dev.mcstatus.watchtower.core.util.Json;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The one place a report's status is worked out. It runs after the build, works out one {@link Status}, and then
 * writes every answer from it: the {@code status} block, {@code health.status}, {@code health.status_note} and the
 * safe-restart card. The brief and the tl;dr read {@code health}, so they say what the block says.
 *
 * <p>With an ops cache the answer is the stamp's, with the report's own unreviewed crash count if that is higher.
 * Without one (or in disaster-recovery mode), this report's own collection is the only live source, so its issues
 * and its unreviewed crashes feed the same projection and no performance claim is made.
 */
public final class FactsStatusStep implements FactsContributor {

    private static final Logger LOG = Logger.getLogger(FactsStatusStep.class.getName());

    private final JsonObject ops;
    private final LimitResolver limits;
    private final Instant now;
    private final boolean writeBlock;

    private FactsStatusStep(JsonObject ops, LimitResolver limits, Instant now, boolean writeBlock) {
        this.ops = OpsCacheSchema.hasScanData(ops) ? ops : null;
        this.limits = limits;
        this.now = now;
        this.writeBlock = writeBlock;
    }

    /** The step a report runs: it also writes the {@code status} block. */
    public static FactsStatusStep forReport(JsonObject opsCache, LimitResolver limits, Instant now) {
        return new FactsStatusStep(opsCache, limits, now, true);
    }

    /** The step for facts built on their own (no ops cache, no block): health and safe restart only. */
    public static FactsStatusStep standalone(LimitResolver limits, Instant now) {
        return new FactsStatusStep(null, limits, now, false);
    }

    @Override
    public String name() {
        return "status";
    }

    @Override
    public Set<String> ownedPaths() {
        Set<String> paths = new LinkedHashSet<>();
        if (writeBlock) {
            paths.add("status");
        }
        paths.add("health");
        paths.add("optional.safe_restart");
        return paths;
    }

    @Override
    public void contribute(FactsDocument.Writer out) {
        JsonObject facts = out.read();
        Status status = status(ops, facts, StatusLimits.of(limits), now);
        JsonObject block = status.toJson();
        if (writeBlock) {
            out.set("status", block);
        }
        out.set("health", health(facts, status));

        JsonObject optional = FactsBuilder.obj(facts, "optional");
        JsonObject meta = FactsBuilder.obj(facts, "meta");
        JsonObject metaCopy = meta != null ? meta.deepCopy() : new JsonObject();
        int warningsBefore = metaCopy.has("collection_warnings") && metaCopy.get("collection_warnings").isJsonArray()
                ? metaCopy.getAsJsonArray("collection_warnings").size() : 0;
        JsonObject card = safeRestart(optional, FactsBuilder.obj(facts, "system"), FactsBuilder.obj(facts, "minecraft"),
                FactsBuilder.obj(facts, "thresholds"), metaCopy, block, now, limits,
                call -> SafeRestartAdvisor.evaluate(call, limits));
        if (card != null) {
            out.set("optional.safe_restart", card);
        }
        // The builder owns the warning list; the step only appends what its own card raised.
        if (metaCopy.has("collection_warnings") && metaCopy.get("collection_warnings").isJsonArray()) {
            JsonArray all = metaCopy.getAsJsonArray("collection_warnings");
            for (int i = warningsBefore; i < all.size(); i++) {
                out.addCollectionWarning(all.get(i).getAsString());
            }
        }
    }

    /**
     * The status of a report. With an ops cache it is the stamp's answer, except that the unreviewed crash count is
     * the higher of the cache's and this report's own crash summaries: a cache left by an older run must not hide
     * a crash the report can see. In disaster-recovery mode the cache is not read at all (the server is down, so
     * nothing live fed it) and the report's own inputs are used. Without a cache the report's open issues and
     * unreviewed crashes feed the same projection. On that path the word rests on crashes alone: with no rollup
     * there is no performance data, so the block's grade says nothing about speed. One rule on both paths: open
     * issues count and name the worst severity, they do not change the word.
     */
    static Status status(JsonObject ops, JsonObject facts, StatusLimits statusLimits, Instant now) {
        JsonObject optional = FactsBuilder.obj(facts, "optional");
        int reported = FactsBuilder.countUnreviewedCrashSummaries(optional);
        boolean dr = Json.bool(FactsBuilder.obj(facts, "meta"), "disaster_recovery", false);
        if (ops != null && !dr) {
            StatusInputs in = StatusInputs.from(ops, facts, statusLimits, now);
            if (reported <= in.unreviewedCrashes()) {
                return StatusProjection.of(in);
            }
            // The cache group count belongs to the cache's own count, so it is dropped when the report is higher.
            return StatusProjection.of(new StatusInputs(in.openIssues(), reported, null, in.rollupEmpty(),
                    in.lowTpsMinutes24h(), in.msptP95h24(), statusLimits, now));
        }
        List<JsonObject> open = new ArrayList<>();
        // A historical row never opens an issue, so it does not count here.
        for (JsonElement el : FactsBuilder.withoutHistorical(FactsBuilder.array(facts, "issues"))) {
            if (el.isJsonObject()) {
                open.add(el.getAsJsonObject());
            }
        }
        return StatusProjection.of(new StatusInputs(open, reported, null, false, 0, null, statusLimits, now));
    }

    /** The builder's health block with the status and its note put in front, in the order readers have always seen. */
    private static JsonObject health(JsonObject facts, Status status) {
        JsonObject old = FactsBuilder.obj(facts, "health");
        JsonObject out = new JsonObject();
        out.addProperty("status", status.status());
        String current = old != null ? Json.str(old, "current_status", null) : null;
        if (current != null) {
            out.addProperty("current_status", current);
        }
        JsonArray issues = FactsBuilder.array(facts, "issues");
        out.addProperty("status_note",
                BriefFormatters.buildStatusNote(status.status(), current != null ? current : status.status(), issues));
        if (old != null) {
            for (String key : old.keySet()) {
                if (!out.has(key)) {
                    out.add(key, old.get(key));
                }
            }
        }
        return out;
    }

    /**
     * Builds the safe-restart card. The advisor call is a parameter so a test can make it fail. A failure leaves the
     * card out and adds a collection warning to {@code meta}; it returns null then.
     */
    static JsonObject safeRestart(JsonObject optional, JsonObject system, JsonObject mc, JsonObject thresholds,
                                  JsonObject meta, JsonObject statusBlock, Instant now, LimitResolver limits,
                                  Function<JsonObject, JsonObject> advisor) {
        try {
            JsonObject lastBackup = FactsBuilder.obj(optional, "last_backup");
            Double warnDays = lastBackup != null ? Json.numOrNull(lastBackup, "warn_days") : null;
            if (warnDays == null) {
                warnDays = Json.numOrNull(thresholds, "backup_warn_days");
            }
            Double diskWarn = Json.numOrNull(thresholds, "disk_warn_pct");
            Double lookback = Json.numOrNull(meta, "lookback_hours");
            if (lookback == null) {
                lookback = Json.numOrNull(thresholds, "lookback_hours");
            }
            SafeRestartInputs.Settings settings = new SafeRestartInputs.Settings(
                    warnDays != null ? warnDays.intValue() : 7,
                    diskWarn != null ? diskWarn : 85.0,
                    lookback != null ? lookback : 24.0,
                    Json.bool(meta, "backup_tracking_enabled", true));

            int players = (int) Json.num(mc, "players_online_now", -1);
            if (players < 0) {
                JsonObject dir = FactsBuilder.obj(optional, "player_directory");
                players = dir != null ? (int) Json.num(dir, "online_count", 0) : 0;
            }
            Double diskFree = Json.numOrNull(system, "disk_free_gb");

            JsonObject crashes = new JsonObject();
            String latestAt = FactsBuilder.firstUnreviewedCrashTime(optional);
            if (latestAt != null) {
                crashes.addProperty("latest_at", latestAt);
                crashes.addProperty("latest_unreviewed_at", latestAt);
            }
            JsonObject input = SafeRestartInputs.from(new SafeRestartInputs.Parts(
                    settings, optional, null, null, players, Json.numOrNull(system, "disk_use_pct"),
                    DiskNudgeEvaluator.evaluateDisk(diskFree, lastBackup), statusBlock, null, crashes, null, now));
            return advisor.apply(input);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "safe restart advice failed", e);
            CollectionWarnings.add(meta, RulebookText.say("text.brief.facts.safe_restart_failed", RulebookText.values()));
            return null;
        }
    }
}
