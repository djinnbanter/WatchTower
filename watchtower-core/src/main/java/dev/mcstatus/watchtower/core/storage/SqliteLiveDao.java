package dev.mcstatus.watchtower.core.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** JDBC access for {@code live_points} and a small {@code meta} helper. */
public final class SqliteLiveDao {

    private static final String UPSERT =
            "INSERT INTO live_points(series, epoch_sec, value) VALUES (?,?,?)"
                    + " ON CONFLICT(series, epoch_sec) DO UPDATE SET value = excluded.value";

    private SqliteLiveDao() {
    }

    public record LivePointRow(long epochSec, double value) {
    }

    public static void upsert(Connection c, int series, long epochSec, double value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(UPSERT)) {
            ps.setInt(1, series);
            ps.setLong(2, epochSec);
            ps.setDouble(3, value);
            ps.executeUpdate();
        }
    }

    private static final int DELETE_BATCH = 5_000;

    public static int countPoints(Connection c, int series) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM live_points WHERE series = ?")) {
            ps.setInt(1, series);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    public static List<Integer> distinctSeries(Connection c) throws SQLException {
        List<Integer> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT DISTINCT series FROM live_points ORDER BY series");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getInt(1));
            }
        }
        return out;
    }

    /** Up to {@code limit} rows with {@code epoch_sec >= fromSec}, oldest first. */
    public static List<LivePointRow> pointsFrom(Connection c, int series, long fromSec, int limit)
            throws SQLException {
        List<LivePointRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT epoch_sec, value FROM live_points"
                        + " WHERE series = ? AND epoch_sec >= ? ORDER BY epoch_sec LIMIT ?")) {
            ps.setInt(1, series);
            ps.setLong(2, fromSec);
            ps.setInt(3, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new LivePointRow(rs.getLong(1), rs.getDouble(2)));
                }
            }
        }
        return out;
    }

    /** Deletes rows with {@code fromSec <= epoch_sec < toSecExclusive} in one statement. */
    public static void deletePointsInRange(Connection c, int series, long fromSec, long toSecExclusive)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM live_points WHERE series = ? AND epoch_sec >= ? AND epoch_sec < ?")) {
            ps.setInt(1, series);
            ps.setLong(2, fromSec);
            ps.setLong(3, toSecExclusive);
            ps.executeUpdate();
        }
    }

    public static List<LivePointRow> allPointsForSeries(Connection c, int series) throws SQLException {
        return points(c, series, 0, Long.MAX_VALUE);
    }

    public static void deleteAllPointsForSeries(Connection c, int series) throws SQLException {
        while (true) {
            List<Long> epochs = new ArrayList<>(DELETE_BATCH);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT epoch_sec FROM live_points WHERE series = ? ORDER BY epoch_sec LIMIT ?")) {
                ps.setInt(1, series);
                ps.setInt(2, DELETE_BATCH);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        epochs.add(rs.getLong(1));
                    }
                }
            }
            if (epochs.isEmpty()) {
                break;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM live_points WHERE series = ? AND epoch_sec = ?")) {
                for (long epoch : epochs) {
                    ps.setInt(1, series);
                    ps.setLong(2, epoch);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            if (epochs.size() < DELETE_BATCH) {
                break;
            }
        }
    }

    public static void insertPoints(Connection c, int series, List<LivePointRow> rows, int from, int to)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(UPSERT)) {
            for (int i = from; i < to; i++) {
                LivePointRow row = rows.get(i);
                ps.setInt(1, series);
                ps.setLong(2, row.epochSec());
                ps.setDouble(3, row.value());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public static void deletePointsOlderThan(Connection c, int series, long beforeEpochSec) throws SQLException {
        while (true) {
            List<Long> epochs = new ArrayList<>(DELETE_BATCH);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT epoch_sec FROM live_points WHERE series = ? AND epoch_sec < ?"
                            + " ORDER BY epoch_sec LIMIT ?")) {
                ps.setInt(1, series);
                ps.setLong(2, beforeEpochSec);
                ps.setInt(3, DELETE_BATCH);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        epochs.add(rs.getLong(1));
                    }
                }
            }
            if (epochs.isEmpty()) {
                break;
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM live_points WHERE series = ? AND epoch_sec = ?")) {
                for (long epoch : epochs) {
                    ps.setInt(1, series);
                    ps.setLong(2, epoch);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            if (epochs.size() < DELETE_BATCH) {
                break;
            }
        }
    }

    public static List<LivePointRow> points(Connection c, int series, long fromSec, long toSec)
            throws SQLException {
        List<LivePointRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT epoch_sec, value FROM live_points"
                        + " WHERE series = ? AND epoch_sec >= ? AND epoch_sec <= ?"
                        + " ORDER BY epoch_sec")) {
            ps.setInt(1, series);
            ps.setLong(2, fromSec);
            ps.setLong(3, toSec);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new LivePointRow(rs.getLong(1), rs.getDouble(2)));
                }
            }
        }
        return out;
    }

    /** One clock-aligned bucket summed in SQL (B1): start second, sum, count and peak of the stored values. */
    public record BucketRow(long startSec, double sum, long count, double max) {
    }

    /**
     * Sums a series into buckets of {@code widthSec} on the clock ({@code epoch_sec / width * width}). The range is a
     * clustered primary-key scan, so the cost follows the rows stored, not the width.
     */
    public static List<BucketRow> buckets(Connection c, int series, long fromSec, long toSec, int widthSec)
            throws SQLException {
        List<BucketRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT (epoch_sec / ?) * ? AS b, SUM(value), COUNT(*), MAX(value) FROM live_points"
                        + " WHERE series = ? AND epoch_sec >= ? AND epoch_sec <= ?"
                        + " GROUP BY b ORDER BY b")) {
            ps.setInt(1, widthSec);
            ps.setInt(2, widthSec);
            ps.setInt(3, series);
            ps.setLong(4, fromSec);
            ps.setLong(5, toSec);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new BucketRow(rs.getLong(1), rs.getDouble(2), rs.getLong(3), rs.getDouble(4)));
                }
            }
        }
        return out;
    }

    /**
     * Reads a series for a chart. A range holding at most {@code target} rows comes back whole. A larger
     * range is sampled: one index seek per time bucket returns the first row of the bucket, plus the last
     * row of the range, so the cost follows the chart size and not the number of stored rows.
     */
    public static List<LivePointRow> sampled(Connection c, int series, long fromSec, long toSec, int target)
            throws SQLException {
        if (target < 1) {
            throw new IllegalArgumentException("target must be at least 1");
        }
        List<LivePointRow> whole = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT epoch_sec, value FROM live_points"
                        + " WHERE series = ? AND epoch_sec >= ? AND epoch_sec <= ?"
                        + " ORDER BY epoch_sec LIMIT ?")) {
            ps.setInt(1, series);
            ps.setLong(2, fromSec);
            ps.setLong(3, toSec);
            ps.setInt(4, target + 1);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    whole.add(new LivePointRow(rs.getLong(1), rs.getDouble(2)));
                }
            }
        }
        if (whole.size() <= target) {
            return whole;
        }
        long span = toSec - fromSec + 1;
        long width = (span + target - 1) / target;
        List<LivePointRow> out = new ArrayList<>(target + 1);
        // One statement: a counter table of bucket starts, and per bucket one index seek for its first row.
        try (PreparedStatement firsts = c.prepareStatement(
                "WITH RECURSIVE b(t) AS (SELECT ? UNION ALL SELECT t + ? FROM b WHERE t + ? <= ?),"
                        + " f(e) AS MATERIALIZED (SELECT (SELECT MIN(epoch_sec) FROM live_points"
                        + " WHERE series = ? AND epoch_sec >= b.t AND epoch_sec <= MIN(b.t + ? - 1, ?)) FROM b)"
                        + " SELECT e, (SELECT value FROM live_points WHERE series = ? AND epoch_sec = e)"
                        + " FROM f WHERE e IS NOT NULL ORDER BY e")) {
            firsts.setLong(1, fromSec);
            firsts.setLong(2, width);
            firsts.setLong(3, width);
            firsts.setLong(4, toSec);
            firsts.setInt(5, series);
            firsts.setLong(6, width);
            firsts.setLong(7, toSec);
            firsts.setInt(8, series);
            try (ResultSet rs = firsts.executeQuery()) {
                while (rs.next()) {
                    out.add(new LivePointRow(rs.getLong(1), rs.getDouble(2)));
                }
            }
        }
        try (PreparedStatement last = c.prepareStatement(
                "SELECT epoch_sec, value FROM live_points"
                        + " WHERE series = ? AND epoch_sec >= ? AND epoch_sec <= ?"
                        + " ORDER BY epoch_sec DESC LIMIT 1")) {
            last.setInt(1, series);
            last.setLong(2, fromSec);
            last.setLong(3, toSec);
            try (ResultSet rs = last.executeQuery()) {
                if (rs.next()) {
                    long t = rs.getLong(1);
                    if (out.isEmpty() || out.get(out.size() - 1).epochSec() != t) {
                        out.add(new LivePointRow(t, rs.getDouble(2)));
                    }
                }
            }
        }
        return out;
    }

    public static void putMetaIfAbsent(Connection c, String key, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT OR IGNORE INTO meta(key, value) VALUES (?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    public static void putMeta(Connection c, String key, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO meta(key, value) VALUES (?, ?)"
                        + " ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    public static String getMeta(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT value FROM meta WHERE key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }
}
