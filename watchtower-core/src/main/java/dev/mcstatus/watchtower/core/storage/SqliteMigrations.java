package dev.mcstatus.watchtower.core.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** Ordered schema upgrades past version 1. Sprint 27b adds the first step. */
public final class SqliteMigrations {

    public interface SqlAction {
        void run(Connection c) throws SQLException;
    }

    public record Step(int toVersion, SqlAction run) {
    }

    public static final List<Step> STEPS = List.of();

    private SqliteMigrations() {
    }

    /** Version the file should end at: 1 for no steps, else the last step's version. Steps must be ascending. */
    public static int targetVersion(List<Step> steps) {
        return steps.isEmpty() ? 1 : steps.get(steps.size() - 1).toVersion();
    }

    /** Runs each step above {@code from} in order, one transaction each, bumping {@code user_version} inside it. */
    public static void upgrade(Connection c, int from, List<Step> steps) throws SQLException {
        for (Step step : steps) {
            if (step.toVersion() > from) {
                SqliteSchema.runInTransaction(c, step.toVersion(), () -> step.run().run(c));
            }
        }
    }
}
