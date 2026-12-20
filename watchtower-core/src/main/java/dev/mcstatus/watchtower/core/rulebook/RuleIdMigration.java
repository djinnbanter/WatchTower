package dev.mcstatus.watchtower.core.rulebook;

import dev.mcstatus.watchtower.core.status.StatusStamp;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.issues.IssueIdMoves;
import dev.mcstatus.watchtower.core.ops.issues.IssueKeys;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.report.AckRecords;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.util.Json;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Carries saved history across a rule rename: crash reviews, reviewed crash groups, issue acknowledgements,
 * mutes kept in the state file and the issue history. The map comes from the {@code replaces} lines of the
 * merged rulebook. It reaches the stores only through {@link StateStore} and {@link OpsStore}, so it works the
 * same in both storage engines. {@code watchtower.conf} is never rewritten.
 */
public final class RuleIdMigration {

    private static final Logger LOG = Logger.getLogger(RuleIdMigration.class.getName());

    static final String MIGRATIONS = "rulebook_migrations";
    private static final String ACK_CRASHES = "acknowledged_crashes";
    private static final String ACK_GROUPS = "acknowledged_groups";
    private static final String ACK_ISSUES = "acknowledged_issues";
    private static final String SUPPRESSED = "suppressed_issues";
    private static final String ISSUE_PREFIX = "issue:";

    private RuleIdMigration() {}

    /** One old id and the id it became. */
    private record Pair(String oldId, String newId) {
        String label() {
            return oldId + "->" + newId;
        }
    }

    /**
     * Old id to new id, from every {@code replaces} line in the book. A rule never replaces itself, and an old id
     * that is still a rule in the book (not marked {@code disabled}) is no rename: its saved history stays where it is.
     */
    public static Map<String, String> fromReplaces(Rulebook merged) {
        Set<String> live = new LinkedHashSet<>();
        if (merged != null) {
            for (Rule r : merged.rules()) {
                if (!r.disabled()) {
                    live.add(r.id());
                }
            }
        }
        return fromReplaces(merged, live);
    }

    /** Same, with the ids that are still rules given by the caller (several sources in one book). */
    public static Map<String, String> fromReplaces(Rulebook book, Set<String> liveIds) {
        Map<String, String> out = new LinkedHashMap<>();
        if (book == null) {
            return out;
        }
        for (Rule r : book.rules()) {
            for (String old : r.replaces()) {
                if (old != null && !old.isBlank() && !old.equals(r.id()) && !liveIds.contains(old.trim())) {
                    out.putIfAbsent(old.trim(), r.id());
                }
            }
        }
        return out;
    }

    /** The limit that says how long an alias keeps working after the book that renamed it (ruling D14). */
    public static final String ALIAS_KEEP_DAYS = "limit.rulebook.alias_keep_days";

    private static final Pattern DATE_VERSION =
            Pattern.compile("(\\d{4})\\.(\\d{2})\\.(\\d{2})");

    /**
     * True when the {@code replaces} lines of {@code book} no longer rename (ruling D14). They stop on the day that
     * is {@link #ALIAS_KEEP_DAYS} after the book's version date, written {@code 2026.11.25}. The limit comes from
     * {@code book}, else from {@code fallback} (the built-in book). A book whose version is not a date, or with no
     * such limit anywhere, keeps its aliases.
     */
    public static boolean aliasesExpired(Rulebook book, Rulebook fallback, LocalDate today) {
        if (book == null || today == null) {
            return false;
        }
        LocalDate date = bookDate(book.version());
        Long keep = keepDays(book);
        if (keep == null) {
            keep = keepDays(fallback);
        }
        return date != null && keep != null && !today.isBefore(date.plusDays(keep));
    }

    /** The date in a {@code yyyy.MM.dd} version, or null when the version is not a date. */
    static LocalDate bookDate(String version) {
        if (version == null) {
            return null;
        }
        Matcher m = DATE_VERSION.matcher(version.strip());
        if (!m.matches()) {
            return null;
        }
        try {
            return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)));
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static Long keepDays(Rulebook book) {
        if (book == null || book.limits() == null) {
            return null;
        }
        Object v = book.limits().get(ALIAS_KEEP_DAYS);
        return v instanceof Number n && n.doubleValue() >= 0 ? (long) Math.floor(n.doubleValue()) : null;
    }

    /**
     * Reads {@code rulebook/id-map.tsv}: {@code old<TAB>new} per line. Blank lines, lines starting with
     * {@code #} and lines without two columns are skipped. A repeated old string keeps its first row.
     */
    public static Map<String, String> readIdMap(InputStream tsv) {
        Map<String, String> out = new LinkedHashMap<>();
        if (tsv == null) {
            return out;
        }
        try (BufferedReader in = new BufferedReader(new InputStreamReader(tsv, StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("﻿")) {
                    line = line.substring(1);
                }
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] cols = line.split("\t", -1);
                if (cols.length < 2 || cols[0].isBlank() || cols[1].isBlank()) {
                    continue;
                }
                out.putIfAbsent(cols[0].strip(), cols[1].strip());
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "The id map could not be read.", e);
        }
        return out;
    }

    /**
     * Renames old ids in saved history. One ops save and one state write per call, and none when nothing
     * changed. Pairs already listed in {@code rulebook_migrations} are skipped, so a second call does nothing.
     * Ops is saved first and the pair list last: if the state write fails, the next call finds the ops rows
     * already moved and redoes only the state part. A failure is logged and reported as an empty change.
     */
    public static MigrationReport apply(Map<String, String> oldToNew, StateStore state,
                                        IssueSuppressionStore suppressions, OpsStore ops) {
        return apply(oldToNew, state, suppressions, ops, change -> {
            JsonObject doc = state.read();
            if (change.test(doc)) {
                state.write(doc);
            }
        });
    }

    /**
     * One state read-modify-write under the lock every other state writer holds. The caller owns the lock and the
     * disk (rulebook code never touches either, ruling D28): read the state document, let {@code change} edit it,
     * and write it back when {@code change} returns true, all inside the lock.
     *
     * <p>{@code apply} calls {@code update} at most once, with a non-null {@code change}. {@code update} must call
     * {@code change} exactly once, with the non-null state document it just read (an empty object when the store
     * holds none), and write only when {@code change} returned true.
     */
    @FunctionalInterface
    public interface LockedStateUpdate {
        void update(java.util.function.Predicate<JsonObject> change) throws IOException;
    }

    /**
     * As {@link #apply(Map, StateStore, IssueSuppressionStore, OpsStore)}, safe beside live writers (rulings D23,
     * D28). After the ops save, the state document is read again and written through {@code lockedState}, which
     * holds the state lock on JSON and SQLite alike. That lock is never held over the ops save: a sequenced ops
     * save takes the ops lock and then the state lock, and the migration keeps that order.
     */
    public static MigrationReport apply(Map<String, String> oldToNew, StateStore state,
                                        IssueSuppressionStore suppressions, OpsStore ops,
                                        LockedStateUpdate lockedState) {
        if (oldToNew == null || oldToNew.isEmpty()) {
            return report(0, 0, 0, 0, 0, List.of(), Set.of());
        }
        List<String> confNames = confNames(oldToNew, suppressions);
        try {
            JsonObject doc = state.read();
            JsonObject done = doc.has(MIGRATIONS) && doc.get(MIGRATIONS).isJsonObject()
                    ? doc.getAsJsonObject(MIGRATIONS) : new JsonObject();
            Map<String, Pair> pending = new HashMap<>();
            for (Map.Entry<String, String> e : oldToNew.entrySet()) {
                Pair p = new Pair(e.getKey().trim(), e.getValue().trim());
                if (p.oldId().isEmpty() || p.newId().isEmpty() || p.oldId().equals(p.newId())
                        || done.has(p.label())) {
                    continue;
                }
                pending.putIfAbsent(p.oldId().toLowerCase(Locale.ROOT), p);
            }
            if (pending.isEmpty()) {
                return report(0, 0, 0, 0, 0, confNames, Set.of());
            }

            Set<String> applied = new LinkedHashSet<>();
            int[] liveCount = {0};
            StatusStamp.save(ops, save -> {
                int moved = rewriteIssuesLive(save.document(), pending, applied);
                liveCount[0] = moved;
                if (moved == 0) {
                    save.skipWrite();
                } else if (save.sequenced()) {
                    save.bumpSeq();
                }
            });

            // Read the state again after the ops save, under the state lock: a write that landed in between (an
            // ack, a log offset, the ops counter the save just bumped) is kept, not overwritten by a stale copy.
            int[] counts = new int[4];
            lockedState.update(fresh -> {
                JsonObject freshDone = fresh.has(MIGRATIONS) && fresh.get(MIGRATIONS).isJsonObject()
                        ? fresh.getAsJsonObject(MIGRATIONS) : new JsonObject();
                counts[0] = rewriteCrashReviews(fresh, pending, applied);
                counts[1] = rewriteGroups(fresh, pending, applied);
                counts[2] = rewriteIssueAcks(fresh, pending, applied);
                counts[3] = rewriteSuppressions(fresh, pending, applied);
                if (applied.isEmpty()) {
                    return false;
                }
                String now = Instant.now().toString();
                for (String label : applied) {
                    freshDone.addProperty(label, now);
                }
                fresh.add(MIGRATIONS, freshDone);
                return true;
            });
            return report(counts[0], counts[1], counts[2], counts[3], liveCount[0], confNames, applied);
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Saved history could not be moved to the new rule ids.", e);
            return new MigrationReport(0, 0, 0, 0, 0, confNames, Set.of(), true);
        }
    }

    private static MigrationReport report(int a, int b, int c, int d, int e, List<String> conf, Set<String> pairs) {
        return new MigrationReport(a, b, c, d, e, conf, pairs);
    }

    /** Old ids that watchtower.conf still mutes, over the whole map. */
    private static List<String> confNames(Map<String, String> oldToNew, IssueSuppressionStore suppressions) {
        List<String> out = new ArrayList<>();
        if (suppressions == null) {
            return out;
        }
        for (String old : oldToNew.keySet()) {
            if (suppressions.confMutes(old)) {
                out.add(old);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ places

    private static int rewriteCrashReviews(JsonObject doc, Map<String, Pair> pending, Set<String> applied) {
        if (!doc.has(ACK_CRASHES) || !doc.get(ACK_CRASHES).isJsonObject()) {
            return 0;
        }
        int n = 0;
        for (Map.Entry<String, JsonElement> e : doc.getAsJsonObject(ACK_CRASHES).entrySet()) {
            if (!e.getValue().isJsonObject()) {
                continue;
            }
            JsonObject rec = e.getValue().getAsJsonObject();
            String current = Json.str(rec, "rule_id", null);
            Pair p = current == null ? null : pending.get(current.trim().toLowerCase(Locale.ROOT));
            if (p != null) {
                rec.addProperty("rule_id", p.newId());
                applied.add(p.label());
                n++;
            }
        }
        return n;
    }

    /** A reviewed group's key starts with the rule id; only that first {@code |} segment is rewritten. */
    private static int rewriteGroups(JsonObject doc, Map<String, Pair> pending, Set<String> applied) {
        if (!doc.has(ACK_GROUPS) || !doc.get(ACK_GROUPS).isJsonObject()) {
            return 0;
        }
        int[] n = {0};
        doc.add(ACK_GROUPS, rekey(doc.getAsJsonObject(ACK_GROUPS), key -> {
            int bar = key.indexOf('|');
            String head = bar < 0 ? key : key.substring(0, bar);
            Pair p = pending.get(head.trim().toLowerCase(Locale.ROOT));
            if (p == null) {
                return key;
            }
            applied.add(p.label());
            n[0]++;
            return p.newId() + (bar < 0 ? "" : key.substring(bar));
        }));
        return n[0];
    }

    /** Keys are the bare id or {@code issue:<id>}; the prefix is kept as written. */
    private static int rewriteIssueAcks(JsonObject doc, Map<String, Pair> pending, Set<String> applied) {
        if (!doc.has(ACK_ISSUES) || !doc.get(ACK_ISSUES).isJsonObject()) {
            return 0;
        }
        int[] n = {0};
        doc.add(ACK_ISSUES, rekey(doc.getAsJsonObject(ACK_ISSUES), key -> {
            String bare = IssuesLiveStore.canonicalIssueKey(key);
            Pair p = pending.get(bare.toLowerCase(Locale.ROOT));
            if (p == null || IssueIdMoves.owns(bare)) {
                return key;
            }
            applied.add(p.label());
            n[0]++;
            String prefix = key.trim().regionMatches(true, 0, ISSUE_PREFIX, 0, ISSUE_PREFIX.length())
                    ? key.trim().substring(0, ISSUE_PREFIX.length()) : "";
            return prefix + p.newId();
        }));
        return n[0];
    }

    private static int rewriteSuppressions(JsonObject doc, Map<String, Pair> pending, Set<String> applied) {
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
            Pair p = pending.get(IssuesLiveStore.canonicalIssueKey(id).toLowerCase(Locale.ROOT));
            if (p != null && !IssueIdMoves.owns(IssuesLiveStore.canonicalIssueKey(id))) {
                entry.addProperty("id", p.newId());
                applied.add(p.label());
                renamed++;
                id = p.newId();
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

    /**
     * R11: an old issue row that the issue id carry owns. That carry also stamps the rule fields and the new
     * fingerprint, so a plain rename here would leave a reviewed row to reopen. It is left alone.
     */
    private static boolean leftForIssueIdCarry(JsonObject row) {
        String ruleId = Json.str(row, "rule_id", null);
        if (ruleId != null && !ruleId.isBlank()) {
            return false;
        }
        for (String field : List.of(IssuesLiveSchema.KEY, IssuesLiveSchema.ID)) {
            String v = Json.str(row, field, null);
            if (v != null && (IssueIdMoves.live(IssuesLiveStore.canonicalIssueKey(v)).isPresent()
                    || IssueIdMoves.report(IssuesLiveStore.canonicalIssueKey(v)).isPresent())) {
                return true;
            }
        }
        return false;
    }

    /** Moves issue history rows to the new id. Everything else on the row, first_seen included, is kept. */
    private static int rewriteIssuesLive(JsonObject cache, Map<String, Pair> pending, Set<String> applied) {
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
            if (target(row, pending) == null || leftForIssueIdCarry(row)) {
                kept.putIfAbsent(rowKey(row), row);
            } else {
                moved.add(row);
            }
        }
        if (moved.isEmpty()) {
            return 0;
        }
        JsonArray out = new JsonArray();
        Set<JsonObject> dropped = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (JsonObject row : moved) {
            Pair p = target(row, pending);
            String oldKey = Json.str(row, IssuesLiveSchema.KEY, null);
            String oldId = Json.str(row, IssuesLiveSchema.ID, null);
            if (oldKey != null && pending.containsKey(IssuesLiveStore.canonicalIssueKey(oldKey).toLowerCase(Locale.ROOT))) {
                row.addProperty(IssuesLiveSchema.KEY, p.newId());
            }
            if (oldId != null && pending.containsKey(IssuesLiveStore.canonicalIssueKey(oldId).toLowerCase(Locale.ROOT))) {
                row.addProperty(IssuesLiveSchema.ID, p.newId());
            }
            applied.add(p.label());
            stampReportWindow(row, oldKey != null ? oldKey : oldId, p.newId());
            JsonObject other = kept.get(rowKey(row));
            if (other != null) {
                keepEarlierFirstSeen(other, row);
                dropped.add(row);
            } else {
                kept.put(rowKey(row), row);
            }
        }
        for (JsonElement el : rows) {
            if (!(el.isJsonObject() && dropped.contains(el.getAsJsonObject()))) {
                out.add(el);
            }
        }
        cache.add(IssuesLiveSchema.ISSUES_LIVE, out);
        return moved.size();
    }

    /**
     * A renamed row with no window whose old key only had a report def keeps being a report row, so the lifecycle
     * still reads it as it did ({@code MOD_RUNTIME_CREATE} was a {@code MOD_*} report key that cleared after hold-down).
     */
    private static void stampReportWindow(JsonObject row, String oldKey, String newId) {
        String window = Json.str(row, IssuesLiveSchema.WINDOW, null);
        if ((window == null || window.isBlank()) && oldKey != null
                && IssueKeys.find(IssuesLiveStore.canonicalIssueKey(oldKey), IssueKeys.LIVE).isEmpty()
                && IssueKeys.find(IssuesLiveStore.canonicalIssueKey(oldKey), IssueKeys.REPORT).isPresent()) {
            row.addProperty(IssuesLiveSchema.WINDOW, IssueKeys.REPORT);
            return;
        }
        // A live-window row moved onto an id that only has a report def would never close: the live pass has no
        // def for it. It moves to the report window with the id.
        if (IssueKeys.LIVE.equals(window) && newId != null
                && IssueKeys.find(IssuesLiveStore.canonicalIssueKey(newId), IssueKeys.LIVE).isEmpty()
                && IssueKeys.find(IssuesLiveStore.canonicalIssueKey(newId), IssueKeys.REPORT).isPresent()) {
            row.addProperty(IssuesLiveSchema.WINDOW, IssueKeys.REPORT);
        }
    }

    private static Pair target(JsonObject row, Map<String, Pair> pending) {
        for (String field : List.of(IssuesLiveSchema.KEY, IssuesLiveSchema.ID)) {
            String v = Json.str(row, field, null);
            if (v != null) {
                Pair p = pending.get(IssuesLiveStore.canonicalIssueKey(v).toLowerCase(Locale.ROOT));
                if (p != null) {
                    return p;
                }
            }
        }
        return null;
    }

    static String rowKey(JsonObject row) {
        String k = Json.str(row, IssuesLiveSchema.KEY, null);
        if (k == null || k.isBlank()) {
            k = Json.str(row, IssuesLiveSchema.ID, null);
        }
        String w = Json.str(row, IssuesLiveSchema.WINDOW, null);
        return (k == null ? "" : IssuesLiveStore.canonicalIssueKey(k).toUpperCase(Locale.ROOT))
                + "|" + (w == null ? "" : w.trim());
    }

    static void keepEarlierFirstSeen(JsonObject keep, JsonObject other) {
        String a = Json.str(keep, IssuesLiveSchema.FIRST_SEEN, null);
        String b = Json.str(other, IssuesLiveSchema.FIRST_SEEN, null);
        if (b != null && !b.isBlank() && (a == null || a.isBlank() || b.compareTo(a) < 0)) {
            keep.addProperty(IssuesLiveSchema.FIRST_SEEN, b);
        }
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Copies the object with some keys renamed, in the same order. When a renamed key meets one that already
     * exists, the record with the earlier ack time stays. The time is {@code acked_at}, or {@code ackedAt} on an older file.
     */
    static JsonObject rekey(JsonObject src, java.util.function.UnaryOperator<String> rename) {
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> e : src.entrySet()) {
            String key = rename.apply(e.getKey());
            if (out.has(key)) {
                out.add(key, earlier(out.get(key), e.getValue()));
            } else {
                out.add(key, e.getValue());
            }
        }
        return out;
    }

    private static JsonElement earlier(JsonElement a, JsonElement b) {
        Instant ta = ackedAt(a);
        Instant tb = ackedAt(b);
        if (ta == null) {
            return tb == null ? a : b;
        }
        if (tb == null) {
            return a;
        }
        return tb.isBefore(ta) ? b : a;
    }

    private static Instant ackedAt(JsonElement el) {
        if (el == null || !el.isJsonObject()) {
            return null;
        }
        String s = AckRecords.readTime(el.getAsJsonObject());
        if (s == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

}
