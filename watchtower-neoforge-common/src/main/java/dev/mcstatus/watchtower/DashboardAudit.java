package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.auth.SessionManager;
import dev.mcstatus.watchtower.core.storage.StorageStoppedException;

import java.io.IOException;

/** Records dashboard audit rows; no-ops until auth services are initialized. */
public final class DashboardAudit {
    private DashboardAudit() {
    }

    public static void record(String event, SessionManager.SessionState session,
                              String target, String detail, String ip) {
        if (session == null) {
            return;
        }
        append(AuditEvent.of(
                event, session.username(), session.accountId(), session.role(),
                target, detail, ip, AuditEvent.OK));
    }

    /** A row for an action typed at the console or by a player, which has no dashboard session. */
    public static void recordCommand(String event, String actor, String target, String detail) {
        append(commandEvent(event, actor, target, detail));
    }

    /**
     * The row for a typed command. It stores no role: the console and a player at the console are not a dashboard
     * account, so the row must not claim OWNER. The actor is stripped of control characters and cut to 64.
     */
    static AuditEvent commandEvent(String event, String actor, String target, String detail) {
        return AuditEvent.of(event, FailedLoginAudit.clean(actor), null, null, target, detail, "command", AuditEvent.OK);
    }

    public static void recordDenied(SessionManager.SessionState session, String target, String ip) {
        if (session == null) {
            return;
        }
        append(AuditEvent.of(
                "write_denied", session.username(), session.accountId(), session.role(),
                target, null, ip, AuditEvent.DENIED));
    }

    /** The most audit rows kept in memory while no store takes them. */
    static final int PENDING_LIMIT = 500;

    /** One lock for the pending list and the store write, so each waiting row is written once and in time order. */
    private static final Object LOCK = new Object();
    private static final java.util.ArrayDeque<AuditEvent> PENDING = new java.util.ArrayDeque<>();
    private static boolean warned;
    private static boolean overflowWarned;
    private static int dropped;

    /**
     * Appends to the bound store and never throws, so an audit write cannot break the action it describes. A store
     * handed over to memory between the lookup and the append refuses the row; one more lookup normally reaches the
     * memory store that replaced it (Ruling 46). When the storage is closed, not set up, or fails to write, the row
     * waits in a bounded list in memory (one warning is logged) and goes to the store, oldest first, with the next
     * row that gets through. Waiting rows and the new row are written under one lock, so no row is written twice.
     */
    static void append(AuditEvent event) {
        synchronized (LOCK) {
            boolean closed = false;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    dev.mcstatus.watchtower.core.audit.AuditStore store = DashboardAuthServices.auditStore();
                    flushPending(store);
                    store.append(event);
                    return;
                } catch (StorageStoppedException stopped) {
                    // look the store up again: the switch binds the memory store right after the old one starts refusing.
                    // Two refusals in a row still mean the world is closed, not "not ready".
                    closed = true;
                } catch (IOException failed) {
                    break;
                } catch (IllegalStateException closedOrNotReady) {
                    closed = dev.mcstatus.watchtower.core.storage.StorageStoppedState.isStopped(closedOrNotReady);
                    break;
                }
            }
            keep(event, closed);
        }
    }

    private static void flushPending(dev.mcstatus.watchtower.core.audit.AuditStore store) throws IOException {
        AuditEvent next;
        while ((next = PENDING.peekFirst()) != null) {
            store.append(next);
            PENDING.pollFirst();
        }
        if (dropped > 0) {
            warn(dropped + " audit rows were dropped while the storage was away (over " + PENDING_LIMIT + " waiting).");
            dropped = 0;
            overflowWarned = false;
        }
        warned = false;
    }

    private static void keep(AuditEvent event, boolean closed) {
        if (PENDING.size() >= PENDING_LIMIT) {
            PENDING.pollFirst();
            dropped++;
            if (!overflowWarned) {
                overflowWarned = true;
                warn("More than " + PENDING_LIMIT + " audit rows are waiting; the oldest is dropped. "
                        + "The count is logged when the storage is back.");
            }
        }
        PENDING.addLast(event);
        if (!warned) {
            warned = true;
            warn(closed
                    ? "WatchTower storage is closed; audit rows are kept in memory until it is back."
                    : "WatchTower storage is not ready; audit rows are kept in memory until it is back.");
        }
    }

    /** Rows that could not reach a store yet, oldest first. */
    static java.util.List<AuditEvent> pendingRows() {
        synchronized (LOCK) {
            return java.util.List.copyOf(PENDING);
        }
    }

    static void clearPendingForTest() {
        synchronized (LOCK) {
            PENDING.clear();
            warned = false;
            overflowWarned = false;
            dropped = 0;
        }
    }

    /** Where the one-line warnings go; tests replace it. */
    static volatile java.util.function.Consumer<String> warnSink = message -> {
        try {
            dev.mcstatus.watchtower.runtime.ModRuntime.logger().warn(message);
        } catch (RuntimeException noLogger) {
            // no logger bound: the rows are still kept
        }
    };

    private static void warn(String message) {
        warnSink.accept(message);
    }


    /** A failed credential check by a signed-in session, written as the existing login_failed row. */
    public static void recordFailed(SessionManager.SessionState session, String detail, String ip) {
        if (session == null) {
            return;
        }
        append(AuditEvent.of(
                "login_failed", session.username(), session.accountId(), session.role(),
                null, detail, ip, AuditEvent.FAILED));
    }

    /** One row for a burst of failed password sign-ins from one address; the existing {@code login_failed} label. */
    static void recordFailedPasswordBurst(String username, String ip, int count) {
        append(AuditEvent.of(
                "login_failed", username, null, null, null, "password, count=" + count, ip, AuditEvent.FAILED));
    }

    public static void recordAnonymous(String event, String username, String target, String ip, String result) {
        append(AuditEvent.of(
                event, username, null, null, target, null, ip, result));
    }
}
