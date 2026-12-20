package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.fs.Durability;
import dev.mcstatus.watchtower.core.fs.SafeFiles;
import dev.mcstatus.watchtower.core.storage.SqliteBackup;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * The boot-time recovery actions an admin picks with {@code STORAGE_RECOVERY} in watchtower.conf (spec 4.8, A4).
 * Runs before the engine opens. A database is never rebuilt with {@code .dump} or {@code .recover}: a restore
 * copies the last clean backup and the copy goes through every normal open check. Nothing in a quarantine folder
 * is deleted; files are moved aside, never removed.
 */
final class StorageRecovery {

    /** Spec 4.10 "Restore with no backup"; boot logs it once, as the degraded detail or as its own line. */
    static final String NO_BACKUP_LINE = "STORAGE_RECOVERY=restore was set, but there is no backup in"
            + " watchtower/backups. Nothing was changed.";

    enum Action { NONE, RESTORE, NEW, JSON, RESTORE_NO_BACKUP, UNKNOWN }

    /**
     * What boot does next. {@code chosenBy} is the name after {@code by}, or null. {@code openSqlite} is false when
     * boot must not open the engine (json, or a restore with no backup). {@code auditText} is the sentence for the
     * first audit row; it is empty when nothing was applied.
     */
    record Outcome(Action action, String chosenBy, boolean openSqlite, Optional<String> auditText) {
    }

    private StorageRecovery() {
    }

    /** A conf value read the way boot reads it; {@code action} is UNKNOWN when it is badly formed or not a known word. */
    record Parsed(Action action, String word, String chosenBy) {
    }

    static Parsed parse(String raw) {
        dev.mcstatus.watchtower.core.storage.StorageRecoveryWord.Parsed p =
                dev.mcstatus.watchtower.core.storage.StorageRecoveryWord.parse(raw);
        Action action = switch (p.word()) {
            case "restore" -> Action.RESTORE;
            case "new" -> Action.NEW;
            case "json" -> Action.JSON;
            default -> Action.UNKNOWN;
        };
        return new Parsed(p.wellFormed() ? action : Action.UNKNOWN, p.word(), p.chosenBy());
    }

    static Outcome apply(Path serverDir, Map<String, String> conf, Logger log) throws IOException {
        String raw = conf.get(ConfKeys.STORAGE_RECOVERY.name());
        if (raw == null || raw.isBlank()) {
            return new Outcome(Action.NONE, null, true, Optional.empty());
        }
        Parsed parsed = parse(raw);
        String word = parsed.word();
        String chosenBy = parsed.chosenBy();
        Action action = parsed.action();
        if (action == Action.UNKNOWN) {
            log.warn("STORAGE_RECOVERY={} is not recognised. Use restore, new or json.", raw);
            return new Outcome(Action.UNKNOWN, null, true, Optional.empty());
        }
        WatchtowerConfStore store = WatchtowerConfStore.forServerDir(serverDir);
        String text;
        switch (action) {
            case RESTORE -> {
                Path backup = WatchtowerFiles.root(serverDir).resolve("backups").resolve(SqliteBackup.LATEST_FILE);
                if (!Files.isRegularFile(backup)) {
                    return new Outcome(Action.RESTORE_NO_BACKUP, chosenBy, false, Optional.empty());
                }
                moveCurrentAside(serverDir, "Moved aside by STORAGE_RECOVERY=restore.");
                copyBackup(backup, WatchtowerFiles.database(serverDir));
                text = sentence("restored the last backup", chosenBy);
            }
            case NEW -> {
                moveCurrentAside(serverDir, "Moved aside by STORAGE_RECOVERY=new.");
                text = sentence("started a new database", chosenBy);
            }
            default -> {
                text = sentence("went back to the JSON files", chosenBy);
            }
        }
        if (action == Action.JSON) {
            // one write for both keys: a failure cannot leave the engine switched with the action still set
            java.util.Map<dev.mcstatus.watchtower.core.config.ConfKey, String> pairs = new java.util.LinkedHashMap<>();
            pairs.put(ConfKeys.STORAGE_ENGINE, "json");
            pairs.put(ConfKeys.STORAGE_RECOVERY, "");
            store.write(pairs);
        } else {
            store.write(Map.of(ConfKeys.STORAGE_RECOVERY, ""));
        }
        StorageQuarantine.markResolved(serverDir, word);
        log.info(text);
        return new Outcome(action, chosenBy, action != Action.JSON, Optional.of(text));
    }

    private static String sentence(String what, String chosenBy) {
        return "Storage recovery: " + what + " (chosen " + (chosenBy == null || chosenBy.isBlank()
                ? "in watchtower.conf" : "by " + chosenBy) + ").";
    }

    /**
     * Moves the current database and any stray {@code -wal} / {@code -shm} into a new quarantine folder, so a new
     * or restored database never opens beside a stale WAL (ruling 30). Does nothing when none of the three exist.
     */
    private static void moveCurrentAside(Path serverDir, String reason) throws IOException {
        Path database = WatchtowerFiles.database(serverDir);
        boolean any = Files.exists(database)
                || Files.exists(database.resolveSibling(database.getFileName() + "-wal"))
                || Files.exists(database.resolveSibling(database.getFileName() + "-shm"));
        if (any) {
            StorageQuarantine.quarantine(serverDir, reason, Instant.now());
            if (Files.exists(database)
                    || Files.exists(database.resolveSibling(database.getFileName() + "-wal"))
                    || Files.exists(database.resolveSibling(database.getFileName() + "-shm"))) {
                // a new database must not open beside a stale WAL: leave the key set and try again next boot
                throw new IOException("A database file could not be moved into quarantine.");
            }
        }
    }

    /** Copies through a temp name in the same folder so a half copy is never named watchtower.db. */
    private static void copyBackup(Path backup, Path database) throws IOException {
        Files.createDirectories(database.getParent());
        SafeFiles.copy(backup, database, Durability.SYNC);
    }
}
