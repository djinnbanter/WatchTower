package dev.mcstatus.watchtower.core.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** Ordered schema upgrades past version 1. */
public final class SqliteMigrations {

    public interface SqlAction {
        void run(Connection c) throws SQLException;
    }

    public record Step(int toVersion, SqlAction run) {
    }

    public static final List<Step> STEPS = List.of(
            new Step(2, SqliteSchema::createVersion2Tables),
            new Step(3, SqliteSchema::addRollupAfterGcColumn));

    private SqliteMigrations() {
    }

    /** Version the file should end at: 1 for no steps, else the last step's version. Steps must be ascending. */
    public static int targetVersion(List<Step> steps) {
        return steps.isEmpty() ? 1 : steps.get(steps.size() - 1).toVersion();
    }

    /**
     * Runs every step above {@code from} in order inside one transaction and sets {@code user_version} to the last
     * step's version in that same transaction. A failure in any step rolls all of them back, so the file stays at
     * {@code from} and never rests at a version in between.
     */
    public static void upgrade(Connection c, int from, List<Step> steps) throws SQLException {
        List<Step> pending = steps.stream().filter(step -> step.toVersion() > from).toList();
        if (pending.isEmpty()) {
            return;
        }
        int last = pending.get(pending.size() - 1).toVersion();
        SqliteSchema.runInTransaction(c, last, () -> {
            for (Step step : pending) {
                step.run().run(c);
            }
        });
    }
}
