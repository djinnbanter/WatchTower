package dev.mcstatus.watchtower.core.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.sql.Driver;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SqliteDataMapJsonTest {

    private static int columnVersion(JsonObject json, String table, String column) {
        for (var t : json.getAsJsonArray("tables")) {
            if (!t.getAsJsonObject().get("name").getAsString().equals(table)) {
                continue;
            }
            JsonArray cols = t.getAsJsonObject().getAsJsonArray("columns");
            for (var c : cols) {
                if (c.getAsJsonObject().get("name").getAsString().equals(column)) {
                    return c.getAsJsonObject().get("addedIn").getAsInt();
                }
            }
        }
        throw new AssertionError(table + "." + column + " not in the map");
    }

    @Test
    void versionsComeFromTheSchemaCode() throws Exception {
        Driver driver = SqliteTestSupport.loadRealDriver();
        JsonObject json = SqliteDataMapJson.toJson(driver);
        assertEquals(SqliteMigrations.targetVersion(SqliteMigrations.STEPS), json.get("schemaVersion").getAsInt());
        assertEquals(1, columnVersion(json, "rollups", "tps_avg"));
        assertEquals(3, columnVersion(json, "rollups", "heap_after_gc_pct_avg"));
        assertEquals(2, columnVersion(json, "audit_log", "payload"));
    }

    @Test
    void aMigrationStepThatAddsAColumnTheMapDoesNotKnowFailsTheCheck() throws Exception {
        Driver driver = SqliteTestSupport.loadRealDriver();
        List<SqliteMigrations.Step> steps = new ArrayList<>(SqliteMigrations.STEPS);
        steps.add(new SqliteMigrations.Step(4, c -> {
            try (Statement s = c.createStatement()) {
                s.execute("ALTER TABLE rollups ADD COLUMN sneaky_v4 REAL");
            }
        }));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> SqliteDataMapJson.checkSteps(driver, steps));
        assertTrue(e.getMessage().contains("rollups.sneaky_v4"), e.getMessage());
    }

    @Test
    void aMigrationStepThatAddsATableTheMapDoesNotKnowFailsTheCheck() throws Exception {
        Driver driver = SqliteTestSupport.loadRealDriver();
        List<SqliteMigrations.Step> steps = new ArrayList<>(SqliteMigrations.STEPS);
        steps.add(new SqliteMigrations.Step(4, c -> {
            try (Statement s = c.createStatement()) {
                s.execute("CREATE TABLE brand_new (x INTEGER)");
            }
        }));
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> SqliteDataMapJson.checkSteps(driver, steps));
        assertTrue(e.getMessage().contains("brand_new"), e.getMessage());
    }

    @Test
    void theRealStepsPass() throws Exception {
        assertEquals(3, SqliteMigrations.targetVersion(SqliteMigrations.STEPS));
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> SqliteDataMapJson.checkSteps(SqliteTestSupport.loadRealDriver(), SqliteMigrations.STEPS));
    }
}
