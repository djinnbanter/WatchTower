package dev.mcstatus.watchtower.core.condition;

import dev.mcstatus.watchtower.core.ops.IssuesLiveRecord;
import dev.mcstatus.watchtower.core.ops.IssuesLiveSchema;
import dev.mcstatus.watchtower.core.ops.IssuesLiveStore;
import dev.mcstatus.watchtower.core.ops.OpsCacheWriter;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStores;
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
        IssueSuppressionStore.load(statePath, confCsv, confRegex).suppress(issueId, by);
        markLedger(ops, issueId, true);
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
        suppress(opsCachePath == null ? null : OpsStores.at(opsCachePath, statePath),
                statePath, confCsv, confRegex, issueId, by);
    }

    public static boolean unsuppress(
            OpsStore ops,
            Path statePath,
            String confCsv,
            String confRegex,
            String issueId
    ) throws IOException {
        boolean removed = IssueSuppressionStore.load(statePath, confCsv, confRegex).unsuppress(issueId);
        markLedger(ops, issueId, false);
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
        return unsuppress(opsCachePath == null ? null : OpsStores.at(opsCachePath, statePath),
                statePath, confCsv, confRegex, issueId);
    }

    public static List<IssuesLiveRecord> applyToLedger(
            List<IssuesLiveRecord> rows,
            IssueSuppressionStore store,
            String nowIso
    ) {
        if (store == null || rows == null || rows.isEmpty()) {
            return rows;
        }
        String now = nowIso != null ? nowIso : Instant.now().toString();
        List<IssuesLiveRecord> cur = rows;
        for (IssuesLiveRecord row : rows) {
            if (IssuesLiveSchema.STATUS_RESOLVED.equalsIgnoreCase(row.status())) {
                continue;
            }
            if (store.isSuppressed(row.normalizedKey()) || store.isSuppressed(row.id())) {
                cur = IssuesLiveStore.markSuppressed(cur, row.normalizedKey(), now);
            }
        }
        return cur;
    }

    private static void markLedger(OpsStore ops, String issueId, boolean suppress)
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
        String now = Instant.now().toString();
        List<IssuesLiveRecord> next = suppress
                ? IssuesLiveStore.markSuppressed(existing, key, now)
                : IssuesLiveStore.unsuppress(existing, key, now);
        OpsCacheWriter.applyIssuesLive(ops, next);
    }
}
