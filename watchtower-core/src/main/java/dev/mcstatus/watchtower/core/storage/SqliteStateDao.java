package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/** JDBC access for the state document: one {@code state_sections} row per top-level key. */
public final class SqliteStateDao {

    private static final Logger LOG = Logger.getLogger(SqliteStateDao.class.getName());

    /** The store's own row. State keys are plain names, so a leading {@code #} cannot clash with one. */
    public static final String KEY_ORDER = "#key_order";

    private SqliteStateDao() {
    }

    /** @param unreadable names of rows that did not parse; they stay in the database */
    public record Load(JsonObject document, List<String> unreadable) {
    }

    public static Load load(Connection c) throws SQLException {
        List<String> unreadable = new ArrayList<>();
        Map<String, JsonElement> values = new HashMap<>();
        List<String> order = null;
        boolean sawOrderRow = false;
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT section, payload FROM state_sections ORDER BY section")) {
            while (rs.next()) {
                String section = rs.getString(1);
                JsonElement parsed = parse(rs.getString(2));
                if (KEY_ORDER.equals(section)) {
                    sawOrderRow = true;
                    order = parseOrder(parsed);
                } else if (parsed == null) {
                    unreadable.add(section);
                } else {
                    values.put(section, parsed);
                }
            }
        }
        if (order == null && sawOrderRow) {
            LOG.warning("WatchTower could not read the saved key order for the state record,"
                    + " so keys are in database order.");
        }
        JsonObject doc = new JsonObject();
        if (order != null) {
            for (String key : order) {
                JsonElement v = values.remove(key);
                if (v != null) {
                    doc.add(key, v);
                }
            }
        }
        values.keySet().stream().sorted().forEach(key -> doc.add(key, values.get(key)));
        return new Load(doc, unreadable);
    }

    /**
     * Applies the change in one transaction, restoring the connection's auto-commit mode afterwards.
     * The writer thread shares this connection with its own batches.
     *
     * @param after the full new document; its member order becomes the stored key order
     */
    public static void apply(Connection c, List<String> upserts, List<String> deletes, JsonObject after,
            boolean orderChanged, String nowIso) throws SQLException {
        boolean previous = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM state_sections WHERE section = ?")) {
                for (String key : deletes) {
                    ps.setString(1, key);
                    ps.executeUpdate();
                }
            }
            for (String key : upserts) {
                put(c, key, after.get(key).toString(), nowIso);
            }
            if (orderChanged) {
                JsonArray names = new JsonArray();
                after.keySet().forEach(names::add);
                put(c, KEY_ORDER, names.toString(), nowIso);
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
            restoreAutoCommit(c, previous, e);
            throw e;
        }
        try {
            c.setAutoCommit(previous);
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Could not restore auto-commit after saving state", e);
        }
    }

    public static boolean hasRows(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM state_sections")) {
            return rs.next() && rs.getLong(1) > 0;
        }
    }

    private static void put(Connection c, String section, String payload, String nowIso) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO state_sections(section, updated_at, payload) VALUES (?, ?, ?)"
                        + " ON CONFLICT(section) DO UPDATE SET updated_at = excluded.updated_at, payload = excluded.payload")) {
            ps.setString(1, section);
            ps.setString(2, nowIso);
            ps.setString(3, payload);
            ps.executeUpdate();
        }
    }

    private static void restoreAutoCommit(Connection c, boolean previous, Throwable original) {
        try {
            c.setAutoCommit(previous);
        } catch (SQLException e) {
            original.addSuppressed(e);
        }
    }

    /** Null when the text is missing or not JSON; an empty string would otherwise parse as JSON null. */
    private static JsonElement parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return JsonParser.parseString(text);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<String> parseOrder(JsonElement parsed) {
        if (parsed == null || !parsed.isJsonArray()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (JsonElement e : parsed.getAsJsonArray()) {
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
                return null;
            }
            out.add(e.getAsString());
        }
        return out;
    }
}
