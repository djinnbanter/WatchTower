package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** JDBC access for incidents: one {@code incidents} row per incident. */
public final class SqliteIncidentDao {

    private static final Logger LOG = Logger.getLogger(SqliteIncidentDao.class.getName());

    /** Equal times fall back to the id, so load and trim agree on one order. */
    private static final String NEWEST_FIRST = " ORDER BY modified_at_ms DESC, incident_id DESC";

    private SqliteIncidentDao() {
    }

    public record Row(String id, JsonObject document, long modifiedAtMs) {
    }

    /**
     * @param newestFirst readable rows
     * @param unreadable ids of rows that did not parse; they stay in the database
     */
    public record Load(List<Row> newestFirst, List<String> unreadable) {
    }

    public static Load load(Connection c) throws SQLException {
        List<Row> rows = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT incident_id, modified_at_ms, payload FROM incidents" + NEWEST_FIRST)) {
            while (rs.next()) {
                String id = rs.getString(1);
                JsonObject doc = parse(rs.getString(3));
                if (doc == null) {
                    unreadable.add(id);
                } else {
                    rows.add(new Row(id, doc, rs.getLong(2)));
                }
            }
        }
        return new Load(rows, unreadable);
    }

    /**
     * Upserts the incident, then trims to the {@code maxFiles} newest rows (all kept when not positive), in one
     * transaction. Restores the connection's auto-commit mode; the writer thread shares this connection.
     *
     * @return ids the trim removed
     */
    public static List<String> save(Connection c, String id, JsonObject document, String payload, long modifiedAtMs,
            int maxFiles) throws SQLException {
        return inTransaction(c, () -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO incidents(incident_id, pinned_at, source, trigger, severity, modified_at_ms, payload)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?)"
                            + " ON CONFLICT(incident_id) DO UPDATE SET pinned_at = excluded.pinned_at,"
                            + " source = excluded.source, trigger = excluded.trigger,"
                            + " severity = excluded.severity, modified_at_ms = excluded.modified_at_ms,"
                            + " payload = excluded.payload")) {
                ps.setString(1, id);
                ps.setString(2, text(document, "pinned_at"));
                ps.setString(3, text(document, "source"));
                ps.setString(4, text(document, "trigger"));
                ps.setString(5, text(document, "severity"));
                ps.setLong(6, modifiedAtMs);
                ps.setString(7, payload);
                ps.executeUpdate();
            }
            return deleteBeyond(c, maxFiles);
        });
    }

    /** @return ids removed */
    public static List<String> trim(Connection c, int maxFiles) throws SQLException {
        return inTransaction(c, () -> deleteBeyond(c, maxFiles));
    }

    private static List<String> deleteBeyond(Connection c, int maxFiles) throws SQLException {
        List<String> removed = new ArrayList<>();
        if (maxFiles <= 0) {
            return removed;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT incident_id FROM incidents" + NEWEST_FIRST + " LIMIT -1 OFFSET ?")) {
            ps.setInt(1, maxFiles);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    removed.add(rs.getString(1));
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM incidents WHERE incident_id = ?")) {
            for (String id : removed) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
        }
        return removed;
    }

    @FunctionalInterface
    private interface Body<T> {
        T run() throws SQLException;
    }

    private static <T> T inTransaction(Connection c, Body<T> body) throws SQLException {
        boolean previous = c.getAutoCommit();
        c.setAutoCommit(false);
        T result;
        try {
            result = body.run();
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
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
        try {
            c.setAutoCommit(previous);
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Could not restore auto-commit after saving an incident", e);
        }
        return result;
    }

    /** A column value for a primitive member; null when absent, JSON null or not a primitive. */
    private static String text(JsonObject document, String key) {
        JsonElement e = document.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    /** Null when the text is missing, not JSON, or not an object. */
    private static JsonObject parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(text);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
