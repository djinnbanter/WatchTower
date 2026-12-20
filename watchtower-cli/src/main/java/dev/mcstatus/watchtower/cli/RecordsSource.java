package dev.mcstatus.watchtower.cli;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.storage.StorageEngineKind;
import dev.mcstatus.watchtower.core.storage.StoragePending;
import dev.mcstatus.watchtower.core.storage.StorageRecoveryWord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Where a server keeps its records, by the same rule the mod uses at boot: the database when the conf
 * says SQLite with no import waiting, or JSON with an export still waiting, and watchtower.db exists.
 * A blank key follows the mod: the database when one exists, else the JSON files. Anything else, including a
 * conf that cannot be read, means the JSON files.
 */
enum RecordsSource {
    DATABASE,
    FILES;

    static RecordsSource detect(Path serverDir) {
        WatchtowerConf conf;
        try {
            // like the mod: a conf that is not valid UTF-8 cannot be trusted, so the JSON files
            if (Files.isRegularFile(WatchtowerFiles.conf(serverDir))) {
                java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(
                        java.nio.ByteBuffer.wrap(Files.readAllBytes(WatchtowerFiles.conf(serverDir))));
            }
            conf = WatchtowerConf.read(WatchtowerFiles.conf(serverDir));
        } catch (IOException | RuntimeException e) {
            return FILES;
        }
        String raw = conf.present().get(ConfKeys.STORAGE_ENGINE.name());
        if (!StorageEngineKind.isRecognised(raw)) {
            return FILES;
        }
        if (!Files.isRegularFile(WatchtowerFiles.database(serverDir))) {
            return FILES;
        }
        if (StorageEngineKind.forServer(raw, serverDir) == StorageEngineKind.SQLITE) {
            return StoragePending.isPending(conf.present(), ConfKeys.STORAGE_IMPORT) ? FILES : DATABASE;
        }
        return StoragePending.isPending(conf.present(), ConfKeys.STORAGE_EXPORT) ? DATABASE : FILES;
    }

    /**
     * The recovery word an admin has queued for the next restart: restore, new or json. Null when the key is absent,
     * blank, badly formed or not one of those words. Read by StorageRecoveryWord, the same parse the mod uses.
     */
    static String recoveryRequested(Path serverDir) {
        WatchtowerConf conf;
        try {
            conf = WatchtowerConf.read(WatchtowerFiles.conf(serverDir));
        } catch (IOException | RuntimeException e) {
            return null;
        }
        String raw = conf.present().get(ConfKeys.STORAGE_RECOVERY.name());
        if (raw == null || raw.isBlank()) {
            return null;
        }
        var parsed = StorageRecoveryWord.parse(raw);
        if (!parsed.wellFormed()) {
            return null;
        }
        return switch (parsed.word()) {
            case "restore", "new", "json" -> parsed.word();
            default -> null;
        };
    }
}
