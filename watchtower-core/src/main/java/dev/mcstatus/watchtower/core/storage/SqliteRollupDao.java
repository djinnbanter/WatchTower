package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonObject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** JDBC access for {@code rollups}. */
public final class SqliteRollupDao {

    private static final Set<String> INTEGER_METRICS =
            Set.of("players_max", "entities_max", "chunks_max", "unattended_chunks_max");
    private static final Set<String> BOOLEAN_FLAGS = Set.of("low_tps_flag", "world_save_pulse");

    private SqliteRollupDao() {
    }

    public static void insert(Connection c, JsonObject row) throws SQLException {
        if (!row.has("ts")) {
            throw new IllegalArgumentException("rollup row missing ts");
        }
        long minuteEpoch = Instant.parse(row.get("ts").getAsString()).getEpochSecond();
        List<String> columns = SqliteSchema.rollupColumns();
        StringBuilder sql = new StringBuilder("INSERT INTO rollups (minute_epoch");
        for (String col : columns) {
            sql.append(", ").append(col);
        }
        sql.append(") VALUES (?");
        sql.append(", ?".repeat(columns.size()));
        sql.append(") ON CONFLICT(minute_epoch) DO UPDATE SET ");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            String col = columns.get(i);
            sql.append(col).append(" = excluded.").append(col);
        }
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            ps.setLong(1, minuteEpoch);
            int idx = 2;
            for (String col : columns) {
                bindColumn(ps, idx++, col, row);
            }
            ps.executeUpdate();
        }
    }

    private static final int DELETE_BATCH = 5_000;

    public static void deleteOlderThan(Connection c, long beforeMinuteEpoch) throws SQLException {
        while (true) {
            List<Long> minutes = new ArrayList<>(DELETE_BATCH);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT minute_epoch FROM rollups WHERE minute_epoch < ? ORDER BY minute_epoch LIMIT ?")) {
                ps.setLong(1, beforeMinuteEpoch);
                ps.setInt(2, DELETE_BATCH);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        minutes.add(rs.getLong(1));
                    }
                }
            }
            if (minutes.isEmpty()) {
                break;
            }
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM rollups WHERE minute_epoch = ?")) {
                for (long minute : minutes) {
                    ps.setLong(1, minute);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            if (minutes.size() < DELETE_BATCH) {
                break;
            }
        }
    }

    public static List<JsonObject> rowsForHours(Connection c, int hours, long nowSec) throws SQLException {
        long fromSec = nowSec - (long) hours * 3600L;
        return rowsBetween(c, fromSec, nowSec);
    }

    public static List<JsonObject> rowsBetween(Connection c, long fromSec, long toSec) throws SQLException {
        List<JsonObject> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT * FROM rollups WHERE minute_epoch >= ? AND minute_epoch <= ? ORDER BY minute_epoch")) {
            ps.setLong(1, fromSec);
            ps.setLong(2, toSec);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rowFromResultSet(rs));
                }
            }
        }
        return out;
    }

    public static boolean hasAnyRow(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM rollups LIMIT 1");
                ResultSet rs = ps.executeQuery()) {
            return rs.next();
        }
    }

    private static void bindColumn(PreparedStatement ps, int idx, String col, JsonObject row) throws SQLException {
        if (!row.has(col) || row.get(col).isJsonNull()) {
            ps.setNull(idx, java.sql.Types.NULL);
            return;
        }
        if (BOOLEAN_FLAGS.contains(col)) {
            ps.setInt(idx, row.get(col).getAsBoolean() ? 1 : 0);
            return;
        }
        if (INTEGER_METRICS.contains(col)) {
            ps.setLong(idx, row.get(col).getAsLong());
            return;
        }
        ps.setDouble(idx, row.get(col).getAsDouble());
    }

    private static JsonObject rowFromResultSet(ResultSet rs) throws SQLException {
        JsonObject row = new JsonObject();
        long minuteEpoch = rs.getLong("minute_epoch");
        row.addProperty("ts", Instant.ofEpochSecond(minuteEpoch).toString());
        ResultSetMetaData meta = rs.getMetaData();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            String col = meta.getColumnName(i);
            if ("minute_epoch".equals(col) || "extra".equals(col)) {
                continue;
            }
            Object value = rs.getObject(i);
            if (value == null) {
                continue;
            }
            if (BOOLEAN_FLAGS.contains(col)) {
                row.addProperty(col, rs.getInt(i) != 0);
            } else if (INTEGER_METRICS.contains(col)) {
                if ("players_max".equals(col)) {
                    row.addProperty(col, rs.getInt(i));
                } else {
                    row.addProperty(col, rs.getLong(i));
                }
            } else {
                row.addProperty(col, rs.getDouble(i));
            }
        }
        return row;
    }
}
