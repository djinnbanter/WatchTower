package dev.mcstatus.watchtower.core.rulebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.ops.InMemoryOpsStore;
import dev.mcstatus.watchtower.core.ops.OpsStore;
import dev.mcstatus.watchtower.core.ops.SqliteOpsStore;
import dev.mcstatus.watchtower.core.report.JsonStateStore;
import dev.mcstatus.watchtower.core.report.SqliteStateStore;
import dev.mcstatus.watchtower.core.report.state.StateFile;
import dev.mcstatus.watchtower.core.report.StateStore;
import dev.mcstatus.watchtower.core.rules.IssueSuppressionStore;
import dev.mcstatus.watchtower.core.storage.SqliteStoreFixture;
import dev.mcstatus.watchtower.core.storage.StorageImport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An export made before a rule was renamed still carries the old id. Boot import brings that state in, then
 * the migration step (which reads the {@code replaces} lines of the merged book) moves it to the new id.
 */
class ImportedOldExportMigratesAtBootTest {

    private static final String FILE = "crash-2026-10-20_12.00.00-server.txt";
    private static final String OLD = "create-contraption-npe";
    private static final String NEW = "crash.create.contraption-null-axis";

    private static JsonObject oldExport() {
        return JsonParser.parseString("{\"acknowledged_crashes\":{\"" + FILE
                + "\":{\"ackedAt\":\"2026-10-20T13:00:00+00:00\",\"by\":\"wtadmin\",\"rule_id\":\"" + OLD + "\"}}}")
                .getAsJsonObject();
    }

    private static void migrateAndCheck(StateStore state, OpsStore ops) throws Exception {
        Rulebook merged = RulebookSources.merge(RulebookService.builtin().current(), null, Switches.none());
        MigrationReport report = RuleIdMigration.apply(RuleIdMigration.fromReplaces(merged), state,
                IssueSuppressionStore.load(null, "", ""), ops);
        assertEquals(1, report.crashReviews());
        assertTrue(report.pairsApplied().contains(OLD + "->" + NEW));
        assertEquals(NEW, state.read().getAsJsonObject("acknowledged_crashes").getAsJsonObject(FILE)
                .get("rule_id").getAsString());
    }

    @Test
    void importedOldExportMigratesAtBootJson(@TempDir Path server) throws Exception {
        Path statePath = WatchtowerFiles.state(server);
        Files.createDirectories(statePath.getParent());
        StateFile.write(statePath, oldExport());
        migrateAndCheck(new JsonStateStore(statePath), new InMemoryOpsStore());
    }

    @Test
    void importedOldExportMigratesAtBootSqlite(@TempDir Path server) throws Exception {
        Path statePath = WatchtowerFiles.state(server);
        Files.createDirectories(statePath.getParent());
        StateFile.write(statePath, oldExport());
        SqliteStoreFixture fixture = SqliteStoreFixture.open(server);
        try {
            try (var c = fixture.readConnection()) {
                StorageImport.run(c, server, Instant.now(), s -> { });
            }
            StateStore state = SqliteStateStore.open(fixture.writer());
            assertEquals(OLD, state.read().getAsJsonObject("acknowledged_crashes").getAsJsonObject(FILE)
                    .get("rule_id").getAsString(), "the import keeps the old id as it was");
            migrateAndCheck(state, SqliteOpsStore.open(fixture.writer(), statePath));
        } finally {
            fixture.close();
        }
    }
}
