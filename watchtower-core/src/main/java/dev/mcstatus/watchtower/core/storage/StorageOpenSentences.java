package dev.mcstatus.watchtower.core.storage;

import dev.mcstatus.watchtower.core.rulebook.RulebookText;

/** The plain-English sentences for why the database did not open normally. The words live in the rulebook. */
public final class StorageOpenSentences {

    private StorageOpenSentences() {
    }

    /** Another process, or this one, holds the database lock. */
    public static String lockHeld(long holderPid) {
        if (holderPid > 0 && holderPid == ProcessHandle.current().pid()) {
            return RulebookText.say("text.storage.lock_held_self", RulebookText.values());
        }
        return holderPid > 0
                ? RulebookText.say("text.storage.lock_held_by_pid", RulebookText.values("pid", String.valueOf(holderPid)))
                : RulebookText.say("text.storage.lock_held_unknown", RulebookText.values());
    }

    public static String backupNoSpace() {
        return RulebookText.say("text.storage.backup_no_space", RulebookText.values());
    }

    public static String backupFailed() {
        return RulebookText.say("text.storage.backup_failed", RulebookText.values());
    }

    public static String migrationFailed() {
        return RulebookText.say("text.storage.migration_failed", RulebookText.values());
    }

    /** The notice for a database a newer WatchTower made (D-68): it is refused, never opened read-only. */
    public static String newerDatabase() {
        return RulebookText.say("text.storage.newer_database", RulebookText.values());
    }

    /** The same refusal as a full sentence for the Issues row, with what to do and what keeps running. */
    public static String newerDatabaseDegraded() {
        return RulebookText.say("text.storage.newer_database_degraded", RulebookText.values());
    }

    /**
     * The one calm line for a start-up check that ran out of time (D15, Q1). It is shown on Settings > Storage
     * only; it is never an Issues or Overview warning.
     */
    public static String healthUnknown() {
        return RulebookText.say("text.storage.health_unknown", RulebookText.values());
    }

    /** The general sentence for an open failure that has no sentence of its own. */
    public static String openFailed(String message) {
        return RulebookText.say("text.storage.open_failed", RulebookText.values("message", message == null ? "" : message));
    }

    /**
     * The sentence for a failed open that {@link StorageHandles#open} can name by itself. Reasons that have no
     * entry here (a missing driver, a network disk) fall back to a general sentence with the short message.
     */
    static String forFailure(SqliteStartException.Reason reason, String message, long holderPid) {
        return switch (reason == null ? SqliteStartException.Reason.OTHER : reason) {
            case LOCK_HELD -> lockHeld(holderPid);
            case LOCK_FILE_ERROR -> RulebookText.say("text.storage.lock_file_error",
                    RulebookText.values("reason", message == null ? "" : message));
            case NO_SPACE_FOR_BACKUP -> backupNoSpace();
            case BACKUP_FAILED -> backupFailed();
            case MIGRATION_FAILED -> migrationFailed();
            case NEWER_DATABASE -> newerDatabase();
            default -> openFailed(message);
        };
    }
}
