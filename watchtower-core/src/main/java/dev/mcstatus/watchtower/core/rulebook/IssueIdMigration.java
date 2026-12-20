package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.status.StatusStamp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeys;
import dev.mcstatus.watchtower.core.report.StateStore;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The one-time carry for the R11 id moves: an old issue id ({@code DISK_HIGH}, {@code MOD-create},
 * {@code WORLD_PRESSURE:item_storm:minecraft:overworld}) becomes the key of the built-in rule that replaces it.
 * Runs after {@link IssueKeyMigration}, so a join row is already grouped and a mod id already unranked.
 *
 * <p>A live row is renamed and becomes a built-in rule row: {@code rule_id}, {@code rule_source: builtin},
 * window {@code live}, and the fingerprint the rule sends ({@link IssueIdMoves#fingerprint}). Without the
 * fingerprint a reviewed row would reopen on the first pass (the R44 final-review bug). A report-window row is only
 * renamed: the rule pass does not own the report window, so a rule stamp there would stop the row from ever
 * clearing. Acknowledgements and mutes in the state file follow; an id that splits by window ({@code DISK_HIGH},
 * {@code TICK_LAG}) leaves a copy for each half. A marker in {@code rulebook_migrations} makes it run once per
 * server, in either storage engine. {@code watchtower.conf} is never rewritten: the suppression store reads an
 * old conf id as muting the new key.
 */
public final class IssueIdMigration {

    private static final Logger LOG = Logger.getLogger(IssueIdMigration.class.getName());

    /** Marker name inside {@code rulebook_migrations}. */
    public static final String MARKER = "issue-ids-r11";

    private static final String MIGRATIONS = "rulebook_migrations";
    private static final String ACK_ISSUES = "acknowledged_issues";
    private static final String SUPPRESSED = "suppressed_issues";
    private static final String ISSUE_PREFIX = "issue:";

    private IssueIdMigration() {}

    /**
     * Ops is saved first and the state (with the marker) last: if the state write fails the next boot finds the
     * ops rows already moved and redoes only the state part. A failure is logged and reported as failed.
     */
    public static MigrationReport apply(StateStore state, OpsStore ops) {
        try {
            JsonObject doc = state.read();
            JsonObject done = doc.has(MIGRATIONS) && doc.get(MIGRATIONS).isJsonObject()
                    ? doc.getAsJsonObject(MIGRATIONS) : new JsonObject();
            if (done.has(MARKER)) {
                return new MigrationReport(0, 0, 0, 0, 0, List.of(), Set.of());
            }
            int[] live = {0};
            StatusStamp.save(ops, save -> {
                int moved = rewriteIssuesLive(save.document());
                live[0] = moved;
                if (moved == 0) {
                    save.skipWrite();
                } else if (save.sequenced()) {
                    save.bumpSeq();
                }
            });
            int acks = rewriteIssueAcks(doc);
            int mutes = rewriteSuppressions(doc);
            done.addProperty(MARKER, Instant.now().toString());
            doc.add(MIGRATIONS, done);
            state.write(doc);
            return new MigrationReport(0, 0, acks, mutes, live[0], List.of(), Set.of(MARKER));
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Saved history could not be moved to the new issue ids.", e);
            return new MigrationReport(0, 0, 0, 0, 0, List.of(), Set.of(), true);
        }
    }

    // ------------------------------------------------------------------ state

    /** The new keys for a stored id (live first), with its {@code issue:} prefix kept. */
    private static List<String> targets(String key) {
        if (key == null) {
            return List.of();
        }
        String bare = IssuesLiveStore.canonicalIssueKey(key);
        String prefix = key.trim().regionMatches(true, 0, ISSUE_PREFIX, 0, ISSUE_PREFIX.length())
                ? key.trim().substring(0, ISSUE_PREFIX.length()) : "";
        List<String> out = new ArrayList<>();
        for (String t : IssueIdMoves.newKeys(bare)) {
            out.add(prefix + t);
        }
        return out;
    }

    private static int rewriteIssueAcks(JsonObject doc) {
        if (!doc.has(ACK_ISSUES) || !doc.get(ACK_ISSUES).isJsonObject()) {
            return 0;
        }
        JsonObject src = doc.getAsJsonObject(ACK_ISSUES);
        JsonObject out = new JsonObject();
        List<Map.Entry<String, JsonElement>> moving = new ArrayList<>();
        for (Map.Entry<String, JsonElement> en : src.entrySet()) {
            if (targets(en.getKey()).isEmpty()) {
                out.add(en.getKey(), en.getValue());
            } else {
                moving.add(en);
            }
        }
        if (moving.isEmpty()) {
            return 0;
        }
        for (Map.Entry<String, JsonElement> en : moving) {
            for (String t : targets(en.getKey())) {
                if (!out.has(t)) {
                    JsonElement copy = en.getValue().deepCopy();
                    if (copy.isJsonObject()) {
                        copy.getAsJsonObject().addProperty(IssuesLiveRecord.LEGACY_KEY,
                                IssuesLiveStore.canonicalIssueKey(en.getKey()));
                    }
                    out.add(t, copy);
                }
            }
        }
        doc.add(ACK_ISSUES, out);
        return moving.size();
    }

    private static int rewriteSuppressions(JsonObject doc) {
        if (!doc.has(SUPPRESSED) || !doc.get(SUPPRESSED).isJsonArray()) {
            return 0;
        }
        int renamed = 0;
        JsonArray out = new JsonArray();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonElement el : doc.getAsJsonArray(SUPPRESSED)) {
            if (!el.isJsonObject() || Json.str(el.getAsJsonObject(), "id", null) == null) {
                out.add(el);
                continue;
            }
            JsonObject entry = el.getAsJsonObject();
            String id = Json.str(entry, "id", null);
            List<String> t = targets(id);
            if (t.isEmpty()) {
                if (seen.add(id.trim().toLowerCase(Locale.ROOT))) {
                    out.add(entry);
                }
                continue;
            }
            renamed++;
            for (String next : t) {
                if (seen.add(next.trim().toLowerCase(Locale.ROOT))) {
                    JsonObject copy = entry.deepCopy();
                    copy.addProperty("id", next);
                    copy.addProperty(IssuesLiveRecord.LEGACY_KEY, IssuesLiveStore.canonicalIssueKey(id));
                    out.add(copy);
                }
            }
        }
        if (renamed > 0) {
            doc.add(SUPPRESSED, out);
        }
        return renamed;
    }

    // ------------------------------------------------------------------ issue history

    /**
     * Which window a history row is in. The row's own {@code window} wins. With none, a row that came from the
     * report catch-up is a report row. Otherwise the old key's lifecycle def says: a key with a live def is a live
     * row, as the lifecycle's own adoption reads it.
     */
    private static boolean isReport(JsonObject row, String oldKey) {
        String window = Json.str(row, IssuesLiveSchema.WINDOW, null);
        if (window != null && !window.isBlank()) {
            return IssueKeys.REPORT.equalsIgnoreCase(window.trim());
        }
        if (IssuesLiveSchema.SOURCE_CATCHUP.equalsIgnoreCase(Json.str(row, IssuesLiveSchema.SOURCE, null))) {
            return true;
        }
        return IssueKeys.find(oldKey, IssueKeys.LIVE).isEmpty();
    }

    /** What a row moves to, with the old id it matched on. */
    private static final String JAR_DRIFT = "issue.mod.jar-drift";

    private record Found(IssueIdMoves.Move move, String oldKey) {}

    /** What a row moves to, or empty when it is not an old row (a rule row, or an id with no move). */
    private static Optional<Found> moveOf(JsonObject row) {
        String ruleId = Json.str(row, IssuesLiveRecord.RULE_ID, null);
        if (ruleId != null && !ruleId.isBlank()) {
            return Optional.empty();
        }
        for (String field : List.of(IssuesLiveSchema.KEY, IssuesLiveSchema.ID)) {
            String v = Json.str(row, field, null);
            if (v == null || v.isBlank()) {
                continue;
            }
            String old = IssuesLiveStore.canonicalIssueKey(v);
            Optional<IssueIdMoves.Move> m = isReport(row, old) ? IssueIdMoves.report(old)
                    : IssueIdMoves.live(old, Json.str(row, IssuesLiveSchema.SEVERITY, null));
            if (m.isPresent()) {
                return Optional.of(new Found(m.get(), old));
            }
        }
        return Optional.empty();
    }

    /** suppressed beats reviewed beats open beats resolved. */
    private static int strength(JsonObject row) {
        String status = Json.str(row, IssuesLiveSchema.STATUS, null);
        if (IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(status)) {
            return 3;
        }
        if (IssuesLiveSchema.STATUS_REVIEWED.equalsIgnoreCase(status)) {
            return 2;
        }
        return IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(status) ? 0 : 1;
    }

    private static int rewriteIssuesLive(JsonObject cache) {
        if (!cache.has(IssuesLiveSchema.ISSUES_LIVE) || !cache.get(IssuesLiveSchema.ISSUES_LIVE).isJsonArray()) {
            return 0;
        }
        JsonArray rows = cache.getAsJsonArray(IssuesLiveSchema.ISSUES_LIVE);
        Map<JsonObject, Found> moved = new IdentityHashMap<>();
        List<JsonObject> order = new ArrayList<>();
        Map<String, JsonObject> kept = new HashMap<>();
        for (JsonElement el : rows) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            Optional<Found> m = moveOf(row);
            if (m.isEmpty()) {
                kept.putIfAbsent(RuleIdMigration.rowKey(row), row);
            } else {
                moved.put(row, m.get());
                order.add(row);
            }
        }
        if (order.isEmpty()) {
            return 0;
        }
        Set<JsonObject> dropped = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<String, Set<String>> jarsPerKey = new HashMap<>();
        for (JsonObject row : order) {
            Found f = moved.get(row);
            if (JAR_DRIFT.equals(f.move().ruleId())) {
                jarsPerKey.computeIfAbsent(f.move().key(), k -> new LinkedHashSet<>()).add(f.oldKey());
            }
        }
        for (JsonObject row : order) {
            IssueIdMoves.Move move = moved.get(row).move();
            String oldKey = moved.get(row).oldKey();
            Set<String> sharing = jarsPerKey.get(move.key());
            if (JAR_DRIFT.equals(move.ruleId()) && sharing != null && sharing.size() > 1) {
                // Two old jar keys clean up to one key. Tag each, the way the producer does, so they stay two rows.
                String jar = oldKey.substring(oldKey.indexOf(':') + 1);
                move = new IssueIdMoves.Move(move.key() + "." + IssueIdMoves.clashHash(jar), move.ruleId());
            }
            boolean report = isReport(row, oldKey);
            String oldFingerprint = Json.str(row, IssuesLiveSchema.EVIDENCE_FINGERPRINT, null);
            row.addProperty(IssuesLiveSchema.KEY, move.key());
            row.addProperty(IssuesLiveSchema.ID, move.key());
            row.addProperty(IssuesLiveRecord.LEGACY_KEY, oldKey);
            if (report) {
                row.addProperty(IssuesLiveSchema.WINDOW, IssueKeys.REPORT);
            } else {
                // A live row becomes a built-in rule row, with the fingerprint that rule will send.
                row.addProperty(IssuesLiveRecord.RULE_ID, move.ruleId());
                row.addProperty(IssuesLiveRecord.RULE_SOURCE, IssueKeys.BUILTIN_SOURCE);
                row.addProperty(IssuesLiveSchema.WINDOW, IssueKeys.LIVE);
                row.addProperty(IssuesLiveSchema.EVIDENCE_FINGERPRINT, IssueIdMoves.fingerprint(move, oldFingerprint));
            }
            JsonObject other = kept.get(RuleIdMigration.rowKey(row));
            if (other != null) {
                if (strength(row) > strength(other)) {
                    JsonObject weaker = other.deepCopy();
                    List.copyOf(other.keySet()).forEach(other::remove);
                    row.entrySet().forEach(en -> other.add(en.getKey(), en.getValue()));
                    RuleIdMigration.keepEarlierFirstSeen(other, weaker);
                } else {
                    RuleIdMigration.keepEarlierFirstSeen(other, row);
                }
                dropped.add(row);
            } else {
                kept.put(RuleIdMigration.rowKey(row), row);
            }
        }
        JsonArray out = new JsonArray();
        for (JsonElement el : rows) {
            if (!(el.isJsonObject() && dropped.contains(el.getAsJsonObject()))) {
                out.add(el);
            }
        }
        cache.add(IssuesLiveSchema.ISSUES_LIVE, out);
        return order.size();
    }
}
