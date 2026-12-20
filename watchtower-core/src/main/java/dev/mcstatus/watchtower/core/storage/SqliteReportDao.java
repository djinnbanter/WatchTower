package dev.mcstatus.watchtower.core.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** JDBC access for reports: one {@code reports} row per facts/brief pair. */
public final class SqliteReportDao {

    private static final Logger LOG = Logger.getLogger(SqliteReportDao.class.getName());

    private SqliteReportDao() {
    }

    /** @param kind {@code report} or {@code support}; {@code brief} is null when none is stored */
    public record Row(String id, String kind, long modifiedAtMs, String facts, String brief) {
    }

    /** Rows in insertion order, so {@code listEveryFactsFile} keeps a stable order across reopen. */
    public static List<Row> load(Connection c) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT report_id, kind, modified_at_ms, facts, brief FROM reports ORDER BY rowid")) {
            while (rs.next()) {
                rows.add(new Row(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4),
                        rs.getString(5)));
            }
        }
        return rows;
    }

    /** Upserts one row. A null brief keeps the stored brief. {@code created_at} is the id. */
    public static void save(Connection c, String id, String kind, long modifiedAtMs, String facts, String brief)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO reports(report_id, created_at, kind, modified_at_ms, facts, brief)"
                        + " VALUES (?, ?, ?, ?, ?, ?)"
                        + " ON CONFLICT(report_id) DO UPDATE SET kind = excluded.kind,"
                        + " modified_at_ms = excluded.modified_at_ms, facts = excluded.facts,"
                        + " brief = COALESCE(excluded.brief, reports.brief)")) {
            ps.setString(1, id);
            ps.setString(2, id);
            ps.setString(3, kind);
            ps.setLong(4, modifiedAtMs);
            ps.setString(5, facts);
            ps.setString(6, brief);
            ps.executeUpdate();
        }
    }

    /**
     * Deletes the rows in one transaction, restoring the connection auto-commit mode afterwards.
     * The writer thread shares that connection with its own batches.
     */
    public static void delete(Connection c, List<String> ids) throws SQLException {
        boolean previous = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM reports WHERE report_id = ?")) {
                for (String id : ids) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                }
            }
            c.commit();
        } catch (Throwable e) {
            try {
                c.rollback();
            } catch (SQLException suppressed) {
                // Restoring auto-commit now would commit the half-applied set.
                e.addSuppressed(suppressed);
                throw e;
            }
            try {
                c.setAutoCommit(previous);
            } catch (SQLException restore) {
                e.addSuppressed(restore);
            }
            throw e;
        }
        try {
            c.setAutoCommit(previous);
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Could not restore auto-commit after pruning reports", e);
        }
    }
}
