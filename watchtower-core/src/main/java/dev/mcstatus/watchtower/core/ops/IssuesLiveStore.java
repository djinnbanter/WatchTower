package dev.mcstatus.watchtower.core.ops;

import dev.mcstatus.watchtower.core.status.SeverityOrder;
import dev.mcstatus.watchtower.core.ops.issues.IssueLifecycle;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure merge helpers for the continuous issue ledger ({@code issues_live}).
 * Never deletes open/reviewed rows solely because a short pass missed them.
 */
public final class IssuesLiveStore {

    private IssuesLiveStore() {
    }

    public static List<IssuesLiveRecord> readAll(JsonObject cache) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        if (cache == null || !cache.has(IssuesLiveSchema.ISSUES_LIVE)
                || !cache.get(IssuesLiveSchema.ISSUES_LIVE).isJsonArray()) {
            return out;
        }
        for (JsonElement el : cache.getAsJsonArray(IssuesLiveSchema.ISSUES_LIVE)) {
            if (!el.isJsonObject()) {
                continue;
            }
            IssuesLiveRecord r = IssuesLiveRecord.fromJson(el.getAsJsonObject());
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    public static void writeAll(JsonObject cache, List<IssuesLiveRecord> records, String updatedAtIso) {
        JsonArray arr = new JsonArray();
        for (IssuesLiveRecord r : records) {
            arr.add(r.toJson());
        }
        cache.add(IssuesLiveSchema.ISSUES_LIVE, arr);
        if (updatedAtIso != null && !updatedAtIso.isBlank()) {
            cache.addProperty(IssuesLiveSchema.ISSUES_LIVE_UPDATED_AT, updatedAtIso);
        }
    }

    public static List<IssuesLiveRecord> activeOnly(List<IssuesLiveRecord> records) {
        List<IssuesLiveRecord> out = new ArrayList<>();
        for (IssuesLiveRecord r : records) {
            if (IssueLifecycle.isOpen(r)) {
                out.add(r);
            }
        }
        return out;
    }

    /** This rule raises info only, so a reviewed row that an older scan saved as a warning takes the new word. */
    private static final String ALWAYS_INFO = "issue.mod.client-on-server";

    /**
     * Upsert detection evidence. Preserves first_seen; may reopen reviewed on fingerprint/severity change.
     */
    public static List<IssuesLiveRecord> upsert(List<IssuesLiveRecord> existing, IssuesLiveRecord incoming, String nowIso) {
        Map<String, IssuesLiveRecord> byKey = indexByKey(existing);
        String nk = slot(incoming);
        IssuesLiveRecord prev = byKey.get(nk);
        if (prev == null) {
            IssuesLiveRecord created = incoming.toBuilder()
                    .status(IssuesLiveSchema.STATUS_OPEN)
                    .firstSeen(blankTo(incoming.firstSeen(), nowIso))
                    .lastSeen(blankTo(incoming.lastSeen(), nowIso))
                    .lastEvidenceAt(blankTo(incoming.lastEvidenceAt(), nowIso))
                    .resolvedAt(null)
                    .build();
            byKey.put(nk, created);
            return new ArrayList<>(byKey.values());
        }

        String status = prev.status();
        if (IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(status)) {
            // Suppressed: refresh evidence timestamps only; do not reopen.
            byKey.put(nk, prev.toBuilder()
                    .clearPasses(0)
                    .clearSince(null)
                    .lastSeen(nowIso)
                    .lastEvidenceAt(nowIso)
                    .message(prefer(incoming.message(), prev.message()))
                    .severity(prefer(incoming.severity(), prev.severity()))
                    .source(prefer(incoming.source(), prev.source()))
                    .build());
            return new ArrayList<>(byKey.values());
        }

        boolean fingerprintChanged = !safeFp(incoming.evidenceFingerprint()).equals(safeFp(prev.evidenceFingerprint()))
                && !safeFp(incoming.evidenceFingerprint()).isEmpty();
        boolean severityUp = severityRank(incoming.severity()) > severityRank(prev.severity());
        boolean wasResolved = IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(status);
        boolean wasReviewed = IssuesLiveSchema.STATUS_REVIEWED.equalsIgnoreCase(status);

        // The words were made by another jar or rulebook: take the new ones, whatever the status.
        boolean wordsOlder = !incoming.textVersion().isBlank() && !incoming.textVersion().equals(prev.textVersion());

        if (wasReviewed && !fingerprintChanged && !severityUp) {
            IssuesLiveRecord.Builder same = prev.toBuilder()
                    .clearPasses(0)
                    .clearSince(null)
                    .lastSeen(nowIso)
                    .lastEvidenceAt(nowIso)
                    .message(prefer(incoming.message(), prev.message()));
            if (!incoming.evidenceRefs().isEmpty()) {
                same.clearEvidenceRefs();
                incoming.evidenceRefs().forEach(same::addEvidenceRef);
            }
            if (wordsOlder) {
                takeWords(same, incoming);
            }
            if (ALWAYS_INFO.equals(incoming.ruleId())) {
                same.severity(prefer(incoming.severity(), prev.severity()));
            }
            byKey.put(nk, same.build());
            return new ArrayList<>(byKey.values());
        }

        String nextStatus = status;
        if (wasResolved || (wasReviewed && (fingerprintChanged || severityUp))) {
            nextStatus = IssuesLiveSchema.STATUS_OPEN;
        }
        if (IssueLifecycle.isOpenStatus(status) || IssueLifecycle.isOpenStatus(nextStatus)) {
            nextStatus = IssuesLiveSchema.STATUS_OPEN;
        }

        IssuesLiveRecord.Builder b = prev.toBuilder()
                .status(nextStatus)
                .clearPasses(0)
                .clearSince(null)
                .lastSeen(nowIso)
                .lastEvidenceAt(nowIso)
                .message(prefer(incoming.message(), prev.message()))
                .severity(prefer(incoming.severity(), prev.severity()))
                .source(prefer(incoming.source(), prev.source()))
                .resolvedAt(IssueLifecycle.isOpenStatus(nextStatus) ? null : prev.resolvedAt());
        if (IssueLifecycle.isOpenStatus(nextStatus)) {
            b.resolvedReason(null).supersededBy(null);
        }
        if (wasResolved) {
            // A second or later episode: the issue was clear and is back. A first episode writes no count
            // (absent means once), so rows saved before this change keep their exact shape.
            b.occurrences(Math.max(1, prev.occurrences()) + 1);
        }
        if (!safeFp(incoming.evidenceFingerprint()).isEmpty()) {
            b.evidenceFingerprint(incoming.evidenceFingerprint());
        }
        if (!incoming.evidenceRefs().isEmpty()) {
            b.clearEvidenceRefs();
            incoming.evidenceRefs().forEach(b::addEvidenceRef);
        }
        if (!incoming.fixSteps().isEmpty()) {
            b.clearFixSteps();
            incoming.fixSteps().forEach(b::addFixStep);
            b.enrichedAt(nowIso);
        }
        if (wordsOlder) {
            b.textVersion(incoming.textVersion());
        }
        if (!incoming.players().isEmpty()) {
            b.clearPlayers();
            incoming.players().forEach(b::addPlayer);
        }
        byKey.put(nk, b.build());
        return new ArrayList<>(byKey.values());
    }

    /** Steps and stamp of a newer detection, onto a row that keeps its status. */
    private static void takeWords(IssuesLiveRecord.Builder b, IssuesLiveRecord incoming) {
        if (!incoming.fixSteps().isEmpty()) {
            b.clearFixSteps();
            incoming.fixSteps().forEach(b::addFixStep);
        }
        b.textVersion(incoming.textVersion());
    }

    /** Mark condition cleared on the rows with no window (every row written before R44). */
    public static List<IssuesLiveRecord> resolve(List<IssuesLiveRecord> existing, String key, String nowIso) {
        return resolve(existing, key, null, nowIso);
    }

    /** Mark condition cleared — resolve open rows of one (key, window); do not delete. */
    public static List<IssuesLiveRecord> resolve(
            List<IssuesLiveRecord> existing, String key, String window, String nowIso
    ) {
        if (key == null || key.isBlank()) {
            return existing;
        }
        String nk = key.trim().toUpperCase(Locale.ROOT);
        String wk = windowOf(window);
        List<IssuesLiveRecord> out = new ArrayList<>();
        for (IssuesLiveRecord r : existing) {
            if (!r.normalizedKey().equals(nk) || !windowOf(r.window()).equals(wk)) {
                out.add(r);
                continue;
            }
            if (IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(r.status())) {
                out.add(r);
                continue;
            }
            out.add(r.toBuilder()
                    .status(IssuesLiveSchema.STATUS_RESOLVED)
                    .resolvedAt(nowIso)
                    .lastSeen(nowIso)
                    .build());
        }
        return out;
    }

    public static List<IssuesLiveRecord> markReviewed(List<IssuesLiveRecord> existing, String key, String nowIso) {
        return markReviewed(existing, key, nowIso, null, null, null);
    }

    public static List<IssuesLiveRecord> markReviewed(
            List<IssuesLiveRecord> existing,
            String key,
            String nowIso,
            String title,
            String severity,
            String evidenceQuote) {
        return setStatus(existing, canonicalIssueKey(key), IssuesLiveSchema.STATUS_REVIEWED,
                nowIso, title, severity, evidenceQuote);
    }

    public static List<IssuesLiveRecord> markSuppressed(List<IssuesLiveRecord> existing, String key, String nowIso) {
        return setStatus(existing, canonicalIssueKey(key), IssuesLiveSchema.STATUS_SUPPRESSED,
                nowIso, null, null, null);
    }

    /**
     * Acks and mutes are keyed by bare id, so markReviewed, markSuppressed and unsuppress reach every window
     * of a key. Dashboard ack keys are often {@code issue:DISK_HIGH}; ledger rows use bare condition ids.
     */
    public static String canonicalIssueKey(String key) {
        if (key == null) {
            return "";
        }
        String k = key.trim();
        if (k.regionMatches(true, 0, "issue:", 0, 6)) {
            k = k.substring(6).trim();
        }
        return k;
    }

    public static List<IssuesLiveRecord> unsuppress(List<IssuesLiveRecord> existing, String key, String nowIso) {
        if (key == null || key.isBlank()) {
            return existing;
        }
        String nk = key.trim().toUpperCase(Locale.ROOT);
        List<IssuesLiveRecord> out = new ArrayList<>();
        for (IssuesLiveRecord r : existing) {
            if (!r.normalizedKey().equals(nk)) {
                out.add(r);
                continue;
            }
            out.add(r.toBuilder()
                    .status(IssuesLiveSchema.STATUS_OPEN)
                    .lastSeen(nowIso)
                    .resolvedAt(null)
                    .suppressedBy("")
                    .build());
        }
        return out;
    }

    /**
     * Enrich from catch-up/report without resetting ack/suppress.
     */
    public static List<IssuesLiveRecord> enrich(List<IssuesLiveRecord> existing, IssuesLiveRecord incoming, String nowIso) {
        Map<String, IssuesLiveRecord> byKey = indexByKey(existing);
        String nk = slot(incoming);
        IssuesLiveRecord prev = byKey.get(nk);
        if (prev == null) {
            return upsert(existing, incoming.toBuilder().source(IssuesLiveSchema.SOURCE_CATCHUP).build(), nowIso);
        }
        // The report pass may see the same issue at a lower severity. Keep the higher one, so a lowered row is
        // not read as "severity rose" by the next live pass, which would reopen a reviewed row (RC A6).
        String severity = severityRank(incoming.severity()) >= severityRank(prev.severity())
                ? prefer(incoming.severity(), prev.severity()) : prev.severity();
        IssuesLiveRecord.Builder b = prev.toBuilder()
                .message(prefer(incoming.message(), prev.message()))
                .severity(severity)
                .enrichedAt(nowIso)
                .lastSeen(nowIso);
        if (!incoming.fixSteps().isEmpty()) {
            b.clearFixSteps();
            incoming.fixSteps().forEach(b::addFixStep);
        }
        if (!incoming.players().isEmpty()) {
            b.clearPlayers();
            incoming.players().forEach(b::addPlayer);
        }
        if (!incoming.evidenceRefs().isEmpty()) {
            b.clearEvidenceRefs();
            incoming.evidenceRefs().forEach(b::addEvidenceRef);
        }
        byKey.put(nk, b.build());
        return new ArrayList<>(byKey.values());
    }

    /**
     * Apply a detection pass: upsert all seen keys; resolve open keys not in {@code seenKeys}
     * only when {@code resolveMissing} is true. Default for continuous passes: resolveMissing=false
     * (missed pass must not drop opens — caller resolves explicitly when evidence clears).
     */
    public static List<IssuesLiveRecord> applyPass(
            List<IssuesLiveRecord> existing,
            List<IssuesLiveRecord> detected,
            Set<String> seenKeys,
            boolean resolveMissing,
            String nowIso
    ) {
        List<IssuesLiveRecord> cur = existing;
        for (IssuesLiveRecord d : detected) {
            cur = upsert(cur, d, nowIso);
        }
        if (!resolveMissing || seenKeys == null) {
            return cur;
        }
        for (IssuesLiveRecord r : List.copyOf(cur)) {
            if (!IssueLifecycle.isOpen(r)) {
                continue;
            }
            // "KEY|window" covers one window; a bare "KEY" covers the rows with no window.
            boolean seen = seenKeys.contains(slot(r)) || (windowOf(r.window()).isEmpty() && seenKeys.contains(r.normalizedKey()));
            if (!seen) {
                cur = resolve(cur, r.key(), r.window(), nowIso);
            }
        }
        return cur;
    }

    private static List<IssuesLiveRecord> setStatus(
            List<IssuesLiveRecord> existing, String key, String status, String nowIso,
            String title, String severity, String evidenceQuote
    ) {
        if (key == null || key.isBlank()) {
            return existing;
        }
        String nk = key.trim().toUpperCase(Locale.ROOT);
        List<IssuesLiveRecord> out = new ArrayList<>();
        boolean found = false;
        for (IssuesLiveRecord r : existing) {
            if (!r.normalizedKey().equals(nk)) {
                out.add(r);
                continue;
            }
            found = true;
            IssuesLiveRecord.Builder b = r.toBuilder().status(status).lastSeen(nowIso);
            if ((r.message() == null || r.message().isBlank()) && title != null && !title.isBlank()) {
                b.message(title.trim());
            }
            if (r.evidenceRefs().isEmpty() && evidenceQuote != null && !evidenceQuote.isBlank()) {
                b.addEvidenceRef(evidenceQuote.trim());
            }
            out.add(b.build());
        }
        if (!found) {
            IssuesLiveRecord.Builder b = IssuesLiveRecord.builder()
                    .id(key.trim())
                    .key(key.trim())
                    .status(status)
                    .firstSeen(nowIso)
                    .lastSeen(nowIso)
                    .lastEvidenceAt(nowIso)
                    .message(title != null && !title.isBlank() ? title.trim() : "");
            if (severity != null && !severity.isBlank()) {
                b.severity(severity.trim());
            }
            if (evidenceQuote != null && !evidenceQuote.isBlank()) {
                b.addEvidenceRef(evidenceQuote.trim());
            }
            out.add(b.build());
        }
        return out;
    }

    private static Map<String, IssuesLiveRecord> indexByKey(List<IssuesLiveRecord> existing) {
        Map<String, IssuesLiveRecord> map = new LinkedHashMap<>();
        if (existing == null) {
            return map;
        }
        for (IssuesLiveRecord r : existing) {
            map.put(slot(r), r);
        }
        return map;
    }

    /** Rows are told apart by (key, window). A row with no window is today's row. */
    private static String slot(IssuesLiveRecord r) {
        return r.normalizedKey() + "|" + windowOf(r.window());
    }

    private static String windowOf(String window) {
        return window == null ? "" : window.trim();
    }

    private static String blankTo(String v, String fallback) {
        return v == null || v.isBlank() ? fallback : v;
    }

    private static String prefer(String incoming, String prev) {
        return incoming != null && !incoming.isBlank() ? incoming : prev;
    }

    private static String safeFp(String fp) {
        return fp == null ? "" : fp.trim();
    }

    private static int severityRank(String sev) {
        return SeverityOrder.rank(sev);
    }

    /** Convenience: ISO-8601 now. */
    public static String nowIso() {
        return Instant.now().toString();
    }
}
