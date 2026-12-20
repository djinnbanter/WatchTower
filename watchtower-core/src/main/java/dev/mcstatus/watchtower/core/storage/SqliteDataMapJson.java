package dev.mcstatus.watchtower.core.storage;


import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Prints the database layout as JSON on stdout: every table and column the schema code makes, with type, key flag and
 * the schema version that added it. Run by tools/gen-sqlite-data-map.mjs through :watchtower-core:printSqliteDataMap.
 * The layout is read from {@link SqliteSchema} (a scratch in-memory file), never typed out here. The driver jar path
 * comes from -Dwatchtower.dataMap.driverJar.
 */
public final class SqliteDataMapJson {

    private SqliteDataMapJson() {
    }

    public static JsonObject toJson(Driver driver) throws SQLException {
        checkSteps(driver, SqliteMigrations.STEPS);
        int target = SqliteMigrations.targetVersion(SqliteMigrations.STEPS);
        Map<String, List<String>> columns = SqliteSchema.columns(driver);
        JsonObject out = new JsonObject();
        out.addProperty("schemaVersion", target);
        JsonArray tables = new JsonArray();
        try (Connection real = open(driver); Connection stub = open(driver)) {
            SqliteSchema.createVersion1(real);
            SqliteSchema.createVersion2Tables(real);
            try (Statement s = stub.createStatement()) {
                for (String table : columns.keySet()) {
                    s.execute("CREATE TABLE " + table + " (stub_only INTEGER)");
                }
            }
            for (String table : columns.keySet()) {
                JsonObject t = new JsonObject();
                t.addProperty("name", table);
                t.addProperty("addedIn", SqliteSchema.VERSION_2_TABLES.contains(table) ? 2 : 1);
                JsonArray cols = new JsonArray();
                try (Statement s = real.createStatement();
                     ResultSet rs = s.executeQuery("PRAGMA table_info(" + table + ")")) {
                    while (rs.next()) {
                        String name = rs.getString("name");
                        JsonObject c = new JsonObject();
                        c.addProperty("name", name);
                        c.addProperty("type", rs.getString("type"));
                        c.addProperty("pk", rs.getInt("pk") > 0);
                        c.addProperty("notNull", rs.getInt("notnull") == 1);
                        c.addProperty("addedIn", columnAddedIn(stub, table, name, target));
                        cols.add(c);
                    }
                }
                t.add("columns", cols);
                tables.add(t);
            }
        }
        out.add("tables", tables);
        return out;
    }

    /**
     * Guard: runs each migration step on a scratch file made by {@link SqliteSchema#createVersion1} and fails when a
     * step adds a table the schema does not list, or a column whose derived added-in version is not that step's
     * version. A future ALTER step that the map would show as "added in v1" therefore stops the generator.
     */
    static void checkSteps(Driver driver, List<SqliteMigrations.Step> steps) throws SQLException {
        int target = SqliteMigrations.targetVersion(steps);
        Map<String, List<String>> known = SqliteSchema.columns(driver);
        try (Connection base = open(driver); Connection stub = open(driver)) {
            SqliteSchema.createVersion1(base);
            try (Statement s = stub.createStatement()) {
                for (String table : known.keySet()) {
                    s.execute("CREATE TABLE " + table + " (stub_only INTEGER)");
                }
            }
            for (SqliteMigrations.Step step : steps) {
                Map<String, List<String>> before = snapshot(base);
                step.run().run(base);
                for (Map.Entry<String, List<String>> now : snapshot(base).entrySet()) {
                    String table = now.getKey();
                    if (!known.containsKey(table)) {
                        throw new IllegalStateException("migration step " + step.toVersion() + " makes table " + table
                                + ", which the schema column list does not know");
                    }
                    List<String> had = before.get(table);
                    for (String column : now.getValue()) {
                        if (had != null && had.contains(column)) {
                            continue;
                        }
                        int derived = had == null
                                ? (SqliteSchema.VERSION_2_TABLES.contains(table) ? 2 : 1)
                                : columnAddedIn(stub, table, column, target);
                        if (derived != step.toVersion()) {
                            throw new IllegalStateException("migration step " + step.toVersion() + " adds " + table + "."
                                    + column + " but the data map would say version " + derived);
                        }
                    }
                }
            }
        }
    }

    private static Map<String, List<String>> snapshot(Connection c) throws SQLException {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        List<String> tables = new java.util.ArrayList<>();
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\'")) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        }
        for (String table : tables) {
            List<String> cols = new java.util.ArrayList<>();
            try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA table_info(" + table + ")")) {
                while (rs.next()) {
                    cols.add(rs.getString("name"));
                }
            }
            out.put(table, cols);
        }
        return out;
    }

    /** Lowest version at which the schema code holds a file to this column (the stub file never has it). */
    private static int columnAddedIn(Connection stub, String table, String column, int target) throws SQLException {
        Map<String, List<String>> one = Map.of(table, List.of(column));
        for (int v = 1; v <= target; v++) {
            if (SqliteSchema.firstMissingColumn(stub, one, v) != null) {
                return v;
            }
        }
        return target;
    }

    private static Connection open(Driver driver) throws SQLException {
        Connection c = driver.connect("jdbc:sqlite::memory:", new Properties());
        if (c == null) {
            throw new SQLException("the SQLite driver did not accept the in-memory path");
        }
        return c;
    }

    public static void main(String[] args) throws Exception {
        String jar = System.getProperty("watchtower.dataMap.driverJar");
        if (jar == null) {
            throw new IllegalStateException("set -Dwatchtower.dataMap.driverJar");
        }
        URLClassLoader loader = new URLClassLoader(new URL[] {new File(jar).toURI().toURL()}, SqliteDataMapJson.class.getClassLoader());
        Driver driver = (Driver) Class.forName("org.sqlite.JDBC", true, loader).getDeclaredConstructor().newInstance();
        PrintStream ps = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        ps.println(new GsonBuilder().create().toJson(toJson(driver)));
    }
}
