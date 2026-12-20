package dev.mcstatus.watchtower.core.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** JDBC access for snapshots: one {@code system_snapshots} row per name. */
public final class SqliteSnapshotDao {

    private SqliteSnapshotDao() {
    }

    /** @param updatedAt ISO-8601 instant text, the document's {@code polled_at} or the commit time */
    public record Row(String name, String updatedAt, String payload) {
    }

    public static List<Row> load(Connection c) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT name, updated_at, payload FROM system_snapshots")) {
            while (rs.next()) {
                rows.add(new Row(rs.getString(1), rs.getString(2), rs.getString(3)));
            }
        }
        return rows;
    }

    public static void save(Connection c, String name, String updatedAt, String payload) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO system_snapshots(name, updated_at, payload) VALUES (?, ?, ?)"
                        + " ON CONFLICT(name) DO UPDATE SET updated_at = excluded.updated_at,"
                        + " payload = excluded.payload")) {
            ps.setString(1, name);
            ps.setString(2, updatedAt);
            ps.setString(3, payload);
            ps.executeUpdate();
        }
    }
}
