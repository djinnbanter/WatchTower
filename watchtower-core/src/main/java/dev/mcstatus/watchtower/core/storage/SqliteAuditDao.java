package dev.mcstatus.watchtower.core.storage;

import com.google.gson.Gson;
import dev.mcstatus.watchtower.core.audit.AuditEvent;
import dev.mcstatus.watchtower.core.audit.AuditLog;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** JDBC access for the audit log: one {@code audit_log} row per entry, oldest first by {@code id}. */
public final class SqliteAuditDao {

    private static final Logger LOG = Logger.getLogger(SqliteAuditDao.class.getName());

    /** The serializer {@link AuditLog} uses, so {@code payload} is the file line without its newline. */
    private static final Gson GSON = new Gson();

    private SqliteAuditDao() {
    }

    public static String payload(AuditEvent event) {
        return GSON.toJson(event);
    }

    /** Oldest first. Rows whose payload does not parse are left out and stay in the database. */
    public static List<AuditEvent> load(Connection c) throws SQLException {
        List<AuditEvent> out = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT payload FROM audit_log ORDER BY id")) {
            while (rs.next()) {
                AuditEvent row = parseOrNull(rs.getString(1));
                if (row != null) {
                    out.add(row);
                }
            }
        }
        return out;
    }

    /**
     * Inserts {@code events} in order, then deletes rows older than {@code retentionDays} (when {@code > 0})
     * before {@code now}, then all but the newest {@code maxEntries} by {@code id}, in one transaction.
     */
    public static void insertAndCap(Connection c, List<AuditEvent> events, Instant now) throws SQLException {
        insertAndCap(c, events, now, AuditLog.RETENTION_DAYS, AuditLog.MAX_ENTRIES);
    }

    public static void insertAndCap(
            Connection c, List<AuditEvent> events, Instant now, int retentionDays, int maxEntries) throws SQLException {
        boolean previous = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            if (events != null && !events.isEmpty()) {
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO audit_log"
                        + "(at, event, actor, actor_id, role, target, detail, ip, result, payload)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (AuditEvent e : events) {
                        // Both columns are NOT NULL; the payload keeps the event exactly as appended.
                        ps.setString(1, e.at() != null ? e.at() : "");
                        ps.setString(2, e.event() != null ? e.event() : "");
                        ps.setString(3, e.actor());
                        ps.setString(4, e.actorId());
                        ps.setString(5, e.role());
                        ps.setString(6, e.target());
                        ps.setString(7, e.detail());
                        ps.setString(8, e.ip());
                        ps.setString(9, e.result());
                        ps.setString(10, payload(e));
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            if (retentionDays > 0) {
                String cutoff = now.minus(retentionDays, ChronoUnit.DAYS).toString();
                // ISO-8601 UTC text sorts by time. An empty at is kept, as AuditLog keeps a row it cannot date.
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM audit_log WHERE at <> '' AND at < ?")) {
                    ps.setString(1, cutoff);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM audit_log WHERE id NOT IN"
                    + " (SELECT id FROM audit_log ORDER BY id DESC LIMIT ?)")) {
                ps.setInt(1, Math.max(1, maxEntries));
                ps.executeUpdate();
            }
            c.commit();
        } catch (Throwable e) {
            try {
                c.rollback();
            } catch (SQLException suppressed) {
                // Restoring auto-commit now would commit the half-applied batch.
                e.addSuppressed(suppressed);
                throw e;
            }
            restoreAutoCommit(c, previous, e);
            throw e;
        }
        try {
            c.setAutoCommit(previous);
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Could not restore auto-commit after saving the audit log", e);
        }
    }

    private static void restoreAutoCommit(Connection c, boolean previous, Throwable original) {
        try {
            c.setAutoCommit(previous);
        } catch (SQLException e) {
            original.addSuppressed(e);
        }
    }

    private static AuditEvent parseOrNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            AuditEvent row = GSON.fromJson(text, AuditEvent.class);
            // Same rule as AuditLog.read, which drops a line without an event name.
            return row != null && row.event() != null ? row : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
