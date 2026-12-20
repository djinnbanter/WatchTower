package dev.mcstatus.watchtower.core.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.ops.OpsCacheReader;
import dev.mcstatus.watchtower.core.ops.OpsDiff;
import dev.mcstatus.watchtower.core.ops.OpsDiff.OpsChangeSet;
import dev.mcstatus.watchtower.core.ops.OpsDiff.Placement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/** JDBC access for the ops document: {@code issues_live}, {@code ops_sections} and {@code ops.*} rows of {@code meta}. */
public final class SqliteOpsDao {

    private static final Logger LOG = Logger.getLogger(SqliteOpsDao.class.getName());

    public static final String META_PREFIX = "ops.";
    public static final String KEY_ORDER = "ops.key_order";

    private SqliteOpsDao() {
    }

    /** @param unreadable names of rows that did not parse; they stay in the database */
    public record OpsLoad(JsonObject document, List<String> unreadable) {
    }

    public static OpsLoad load(Connection c) throws SQLException {
        List<String> unreadable = new ArrayList<>();
        Map<String, JsonElement> values = new LinkedHashMap<>();
        boolean any = false;

        JsonArray issues = new JsonArray();
        boolean hasIssueRows = false;
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT issue_key, payload FROM issues_live ORDER BY position")) {
            while (rs.next()) {
                hasIssueRows = true;
                JsonElement parsed = parse(rs.getString(2));
                if (parsed == null) {
                    unreadable.add("issues_live (" + rs.getString(1) + ")");
                } else {
                    issues.add(parsed);
                }
            }
        }
        if (hasIssueRows) {
            values.put(OpsDiff.ISSUES_LIVE_KEY, issues);
            any = true;
        }

        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT section, payload FROM ops_sections ORDER BY section")) {
            while (rs.next()) {
                any = true;
                JsonElement parsed = parse(rs.getString(2));
                if (parsed == null) {
                    unreadable.add(rs.getString(1));
                } else {
                    values.put(rs.getString(1), parsed);
                }
            }
        }

        List<String> order = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT key, value FROM meta WHERE key LIKE 'ops.%' ESCAPE '\\' ORDER BY key")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    any = true;
                    String key = rs.getString(1);
                    JsonElement parsed = parse(rs.getString(2));
                    if (KEY_ORDER.equals(key)) {
                        order = parseOrder(parsed);
                        if (order == null) {
                            unreadable.add(KEY_ORDER.substring(META_PREFIX.length()));
                        }
                    } else if (parsed == null) {
                        unreadable.add(key.substring(META_PREFIX.length()));
                    } else {
                        values.put(key.substring(META_PREFIX.length()), parsed);
                    }
                }
            }
        }

        if (!any) {
            return new OpsLoad(OpsCacheReader.empty(), unreadable);
        }
        if (!values.containsKey(OpsDiff.ISSUES_LIVE_KEY) && order != null && order.contains(OpsDiff.ISSUES_LIVE_KEY)) {
            values.put(OpsDiff.ISSUES_LIVE_KEY, new JsonArray());
        }

        JsonObject doc = new JsonObject();
        if (order != null) {
            for (String key : order) {
                JsonElement v = values.get(key);
                if (v != null) {
                    doc.add(key, v);
                }
            }
        }
        for (Map.Entry<String, JsonElement> e : values.entrySet()) {
            if (!doc.has(e.getKey())) {
                doc.add(e.getKey(), e.getValue());
            }
        }
        return new OpsLoad(doc, unreadable);
    }

    /**
     * Applies the change set in one transaction, restoring the connection's auto-commit mode afterwards.
     * The writer thread shares this connection with its own batches.
     *
     * @param after the full new document; unused today, kept so callers pass what they saved
     */
    public static void apply(Connection c, OpsChangeSet changes, JsonObject after, String nowIso) throws SQLException {
        boolean previous = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            for (String key : changes.deletes()) {
                removeEverywhere(c, key);
            }
            for (Map.Entry<String, JsonElement> e : changes.upserts().entrySet()) {
                removeEverywhere(c, e.getKey());
                insert(c, e.getKey(), e.getValue(), nowIso);
            }
            if (changes.keyOrder() != null) {
                putMeta(c, KEY_ORDER, OpsDiff.COMPACT.toJson(toArray(changes.keyOrder())));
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
            LOG.log(Level.WARNING, "Could not restore auto-commit after saving ops data", e);
        }
    }

    private static void restoreAutoCommit(Connection c, boolean previous, Throwable original) {
        try {
            c.setAutoCommit(previous);
        } catch (SQLException e) {
            original.addSuppressed(e);
        }
    }

    /** Builds a database from a whole document by the same rules a save uses. */
    public static void writeDocument(Connection c, JsonObject doc, String nowIso) throws SQLException {
        apply(c, OpsDiff.between(new JsonObject(), doc), doc, nowIso);
    }

    public static boolean hasOpsRows(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT (SELECT COUNT(*) FROM issues_live) + (SELECT COUNT(*) FROM ops_sections)"
                        + " + (SELECT COUNT(*) FROM meta WHERE key LIKE 'ops.%' ESCAPE '\\')")) {
            return rs.next() && rs.getLong(1) > 0;
        }
    }

    private static void removeEverywhere(Connection c, String key) throws SQLException {
        if (OpsDiff.ISSUES_LIVE_KEY.equals(key)) {
            try (Statement st = c.createStatement()) {
                st.executeUpdate("DELETE FROM issues_live");
            }
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM ops_sections WHERE section = ?")) {
            ps.setString(1, key);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM meta WHERE key = ?")) {
            ps.setString(1, META_PREFIX + key);
            ps.executeUpdate();
        }
    }

    private static void insert(Connection c, String key, JsonElement value, String nowIso) throws SQLException {
        Placement placement = OpsDiff.placementOf(key, value);
        switch (placement) {
            case ISSUES_TABLE -> insertIssues(c, value.getAsJsonArray());
            case SECTION -> {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO ops_sections(section, updated_at, payload) VALUES (?, ?, ?)")) {
                    ps.setString(1, key);
                    ps.setString(2, nowIso);
                    ps.setString(3, OpsDiff.COMPACT.toJson(value));
                    ps.executeUpdate();
                }
            }
            case META -> putMeta(c, META_PREFIX + key, OpsDiff.COMPACT.toJson(value));
        }
    }

    private static void insertIssues(Connection c, JsonArray array) throws SQLException {
        Set<String> used = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO issues_live(issue_key, position, payload) VALUES (?, ?, ?)")) {
            for (int i = 0; i < array.size(); i++) {
                JsonElement element = array.get(i);
                String key = elementKey(element);
                if (key == null || used.contains(key)) {
                    key = "#" + i;
                }
                while (!used.add(key)) {
                    key += "'";
                }
                ps.setString(1, key);
                ps.setInt(2, i);
                ps.setString(3, OpsDiff.COMPACT.toJson(element));
                ps.executeUpdate();
            }
        }
    }

    private static String elementKey(JsonElement element) {
        if (!element.isJsonObject()) {
            return null;
        }
        JsonElement k = element.getAsJsonObject().get("key");
        return k != null && k.isJsonPrimitive() && k.getAsJsonPrimitive().isString() ? k.getAsString() : null;
    }

    private static void putMeta(Connection c, String key, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO meta(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    private static JsonArray toArray(List<String> keys) {
        JsonArray array = new JsonArray();
        keys.forEach(array::add);
        return array;
    }

    private static JsonElement parse(String text) {
        if (text == null) {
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
