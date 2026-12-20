package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.status.StatusStamp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.util.Json;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.OpsCacheSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeyMoves;
import dev.mcstatus.watchtower.core.report.StateStore;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The one-time carry for the R44 key moves: join-clinic rows went from one per player to one per kind and mod
 * set, and mod issue ids lost their rank. Acknowledgements and mutes kept in the state file move from the old
 * keys to the new key (many old keys can land on one new key). Mod rows in the issue history are renamed;
 * a reviewed or muted join row is renamed too, while an open old join row is left for the lifecycle, which
 * closes it as superseded when the grouped row appears. A marker in {@code rulebook_migrations} makes it run
 * once per server, in either storage engine. {@code watchtower.conf} is never rewritten: the suppression store
 * reads an old conf id as muting the new key it moved to.
 */
public final class IssueKeyMigration {

    private static final Logger LOG = Logger.getLogger(IssueKeyMigration.class.getName());

    /** Marker name inside {@code rulebook_migrations}. */
    public static final String MARKER = "issue-keys-r44";

    private static final String MIGRATIONS = "rulebook_migrations";
    private static final String ACK_ISSUES = "acknowledged_issues";
    private static final String SUPPRESSED = "suppressed_issues";
    private static final String ISSUE_PREFIX = "issue:";

    private IssueKeyMigration() {}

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
                int peek = rewriteModPeek(save.document());
                if (moved == 0 && peek == 0) {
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
            LOG.log(Level.WARNING, "Saved history could not be moved to the new issue keys.", e);
            return new MigrationReport(0, 0, 0, 0, 0, List.of(), Set.of(), true);
        }
    }

    private static Optional<String> target(String key) {
        return key == null ? Optional.empty() : IssueKeyMoves.legacyTarget(IssuesLiveStore.canonicalIssueKey(key));
    }

    private static int rewriteIssueAcks(JsonObject doc) {
        if (!doc.has(ACK_ISSUES) || !doc.get(ACK_ISSUES).isJsonObject()) {
            return 0;
        }
        int[] n = {0};
        doc.add(ACK_ISSUES, RuleIdMigration.rekey(doc.getAsJsonObject(ACK_ISSUES), key -> {
            Optional<String> t = target(key);
            if (t.isEmpty()) {
                return key;
            }
            n[0]++;
            String prefix = key.trim().regionMatches(true, 0, ISSUE_PREFIX, 0, ISSUE_PREFIX.length())
                    ? key.trim().substring(0, ISSUE_PREFIX.length()) : "";
            return prefix + t.get();
        }));
        return n[0];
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
            Optional<String> t = target(id);
            if (t.isPresent()) {
                entry.addProperty("id", t.get());
                renamed++;
                id = t.get();
            }
            if (seen.add(id.trim().toLowerCase(Locale.ROOT))) {
                out.add(entry);
            }
        }
        if (renamed > 0) {
            doc.add(SUPPRESSED, out);
        }
        return renamed;
    }

    /** The new key a history row moves to: any mod row, or a join row that is reviewed or muted. */
    private static Optional<String> rowTarget(JsonObject row) {
        for (String field : List.of(IssuesLiveSchema.KEY, IssuesLiveSchema.ID)) {
            String v = Json.str(row, field, null);
            if (v == null) {
                continue;
            }
            Optional<String> t = target(v);
            if (t.isEmpty()) {
                continue;
            }
            if (IssueKeyMoves.isLegacyJoinKey(IssuesLiveStore.canonicalIssueKey(v))) {
                String status = Json.str(row, IssuesLiveSchema.STATUS, null);
                boolean held = IssuesLiveSchema.STATUS_REVIEWED.equalsIgnoreCase(status)
                        || IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(status);
                if (!held) {
                    return Optional.empty();
                }
            }
            return t;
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

    /** The fingerprint the detectors send for a key: {@code mod:<id>} or {@code join_sync:<kind>|<hash>}. */
    private static String fingerprintOf(String newKey) {
        if (newKey.regionMatches(true, 0, IssueKeyMoves.JOIN_PREFIX, 0, IssueKeyMoves.JOIN_PREFIX.length())) {
            return "join_sync:" + newKey.substring(IssueKeyMoves.JOIN_PREFIX.length());
        }
        return "mod:" + newKey;
    }

    /**
     * The mod issue peek keeps its ranked ids until a log scan with new data rebuilds it. Renamed here in the same
     * save, so a live pass before that scan raises no ranked row next to the renamed one, and the Desk reads the
     * peek against the renamed acknowledgements.
     */
    private static int rewriteModPeek(JsonObject cache) {
        if (!cache.has(OpsCacheSchema.MOD_ISSUES) || !cache.get(OpsCacheSchema.MOD_ISSUES).isJsonObject()) {
            return 0;
        }
        JsonObject block = cache.getAsJsonObject(OpsCacheSchema.MOD_ISSUES);
        if (!block.has(OpsCacheSchema.MOD_ISSUES_ENTRIES) || !block.get(OpsCacheSchema.MOD_ISSUES_ENTRIES).isJsonArray()) {
            return 0;
        }
        int n = 0;
        for (JsonElement el : block.getAsJsonArray(OpsCacheSchema.MOD_ISSUES_ENTRIES)) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject entry = el.getAsJsonObject();
            String id = Json.str(entry, "id", null);
            String next = IssueKeyMoves.peekModId(id, Json.str(entry, "mod_id", null));
            if (id != null && !id.equals(next)) {
                entry.addProperty("id", next);
                n++;
            }
        }
        return n;
    }

    private static int rewriteIssuesLive(JsonObject cache) {
        if (!cache.has(IssuesLiveSchema.ISSUES_LIVE) || !cache.get(IssuesLiveSchema.ISSUES_LIVE).isJsonArray()) {
            return 0;
        }
        JsonArray rows = cache.getAsJsonArray(IssuesLiveSchema.ISSUES_LIVE);
        List<JsonObject> moved = new ArrayList<>();
        Map<String, JsonObject> kept = new HashMap<>();
        for (JsonElement el : rows) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject row = el.getAsJsonObject();
            if (rowTarget(row).isEmpty()) {
                kept.putIfAbsent(RuleIdMigration.rowKey(row), row);
            } else {
                moved.add(row);
            }
        }
        if (moved.isEmpty()) {
            return 0;
        }
        Set<JsonObject> dropped = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (JsonObject row : moved) {
            String newKey = rowTarget(row).orElseThrow();
            if (target(Json.str(row, IssuesLiveSchema.KEY, null)).isPresent()) {
                row.addProperty(IssuesLiveSchema.KEY, newKey);
            }
            if (target(Json.str(row, IssuesLiveSchema.ID, null)).isPresent()) {
                row.addProperty(IssuesLiveSchema.ID, newKey);
            }
            // The detectors now send the fingerprint of the new key. Left on the old form, the next detection
            // would read as changed evidence and reopen a reviewed row.
            row.addProperty(IssuesLiveSchema.EVIDENCE_FINGERPRINT, fingerprintOf(newKey));
            JsonObject other = kept.get(RuleIdMigration.rowKey(row));
            if (other != null) {
                if (strength(row) > strength(other)) {
                    // The stronger row speaks for the merge, so a reviewed or muted state is never lost.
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
        return moved.size();
    }
}
