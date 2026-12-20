package dev.mcstatus.watchtower.core.condition;

import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

public final class ConditionSuppress {
    private ConditionSuppress() {
    }

    public static void suppress(
            OpsStore ops,
            Path statePath,
            String confCsv,
            String confRegex,
            String issueId,
            String by
    ) throws IOException {
        suppress(ops, statePath, confCsv, confRegex, issueId, by, Instant.now());
    }

    public static void suppress(
            OpsStore ops,
            Path statePath,
            String confCsv,
            String confRegex,
            String issueId,
            String by,
            Instant now
    ) throws IOException {
        IssueSuppressionStore.load(statePath, confCsv, confRegex).suppress(issueId, by);
        markLedger(ops, issueId, true, now);
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static void suppress(
            Path statePath,
            Path opsCachePath,
            String confCsv,
            String confRegex,
            String issueId,
            String by
    ) throws IOException {
        suppress(opsCachePath == null ? null : StorageHandles.opsStore(opsCachePath, statePath),
                statePath, confCsv, confRegex, issueId, by);
    }

    public static boolean unsuppress(
            OpsStore ops,
            Path statePath,
            String confCsv,
            String confRegex,
            String issueId
    ) throws IOException {
        return unsuppress(ops, statePath, confCsv, confRegex, issueId, Instant.now());
    }

    public static boolean unsuppress(
            OpsStore ops,
            Path statePath,
            String confCsv,
            String confRegex,
            String issueId,
            Instant now
    ) throws IOException {
        boolean removed = IssueSuppressionStore.load(statePath, confCsv, confRegex).unsuppress(issueId);
        markLedger(ops, issueId, false, now);
        return removed;
    }

    /** @deprecated Path form kept for existing tests; use the {@link OpsStore} form. */
    @Deprecated
    public static boolean unsuppress(
            Path statePath,
            Path opsCachePath,
            String confCsv,
            String confRegex,
            String issueId
    ) throws IOException {
        return unsuppress(opsCachePath == null ? null : StorageHandles.opsStore(opsCachePath, statePath),
                statePath, confCsv, confRegex, issueId);
    }

    /**
     * Mutes the rows the store names and records who did it, from the store as it is now: conf first, then
     * state. Display only; the mute itself is always read from the store.
     */
    public static List<IssuesLiveRecord> applyToLedger(
            List<IssuesLiveRecord> rows,
            IssueSuppressionStore store,
            String nowIso
    ) {
        if (store == null || rows == null || rows.isEmpty()) {
            return rows;
        }
        String now = nowIso != null ? nowIso : Instant.now().toString();
        List<IssuesLiveRecord> out = new java.util.ArrayList<>(rows.size());
        for (IssuesLiveRecord row : rows) {
            if (IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(row.status())) {
                out.add(row);
                continue;
            }
            String by = store.mutedBy(row.normalizedKey(), row.legacyKey());
            if (by.isEmpty()) {
                by = store.mutedBy(row.id(), row.legacyKey());
            }
            if (by.isEmpty()) {
                out.add(row);
            } else if (IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(row.status())) {
                out.add(by.equals(row.suppressedBy()) ? row : row.toBuilder().suppressedBy(by).build());
            } else {
                out.add(row.toBuilder().status(IssuesLiveSchema.STATUS_SUPPRESSED).lastSeen(now).suppressedBy(by).build());
            }
        }
        return out;
    }

    /**
     * Run before the detectors. A suppressed row that nobody mutes any more (its key left the conf list) goes back
     * to open, so the same pass either raises it again or starts its hold-down. A row the admin muted in
     * state.json stays muted, and a row already marked admin is left alone.
     */
    public static List<IssuesLiveRecord> liftStaleMutes(
            List<IssuesLiveRecord> rows,
            IssueSuppressionStore store,
            String nowIso
    ) {
        if (store == null || rows == null || rows.isEmpty() || store.stateReadFailed()) {
            // A failed state read leaves the admin's mutes unknown, not absent: lift nothing this pass.
            return rows;
        }
        List<IssuesLiveRecord> out = new java.util.ArrayList<>(rows.size());
        for (IssuesLiveRecord row : rows) {
            boolean lift = IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(row.status())
                    && !IssueSuppressionStore.BY_ADMIN.equals(row.suppressedBy())
                    && store.mutedBy(row.normalizedKey(), row.legacyKey()).isEmpty()
                    && store.mutedBy(row.id(), row.legacyKey()).isEmpty();
            out.add(lift
                    ? row.toBuilder().status(IssuesLiveSchema.STATUS_OPEN).suppressedBy("")
                            .clearPasses(0).clearSince(null).resolvedAt(null).build()
                    : row);
        }
        return out;
    }

    private static void markLedger(OpsStore ops, String issueId, boolean suppress, Instant nowInstant)
            throws IOException {
        if (ops == null || issueId == null || issueId.isBlank()) {
            return;
        }
        String key = IssuesLiveStore.canonicalIssueKey(issueId).toUpperCase(Locale.ROOT);
        if (key.isBlank()) {
            return;
        }
        List<IssuesLiveRecord> existing = IssuesLiveStore.readAll(ops.readDocument());
        boolean found = false;
        for (IssuesLiveRecord row : existing) {
            if (row.normalizedKey().equals(key)) {
                found = true;
                break;
            }
        }
        if (!found) {
            return;
        }
        String now = nowInstant.toString();
        List<IssuesLiveRecord> next = suppress
                ? markAdmin(existing, key, now)
                : IssuesLiveStore.unsuppress(existing, key, now);
        OpsCacheWriter.applyIssuesLive(ops, next);
    }

    private static List<IssuesLiveRecord> markAdmin(List<IssuesLiveRecord> existing, String key, String now) {
        List<IssuesLiveRecord> marked = IssuesLiveStore.markSuppressed(existing, key, now);
        List<IssuesLiveRecord> out = new java.util.ArrayList<>(marked.size());
        for (IssuesLiveRecord r : marked) {
            out.add(r.normalizedKey().equals(key) && IssuesLiveSchema.STATUS_SUPPRESSED.equalsIgnoreCase(r.status())
                    ? r.toBuilder().suppressedBy(IssueSuppressionStore.BY_ADMIN).build()
                    : r);
        }
        return out;
    }
}
