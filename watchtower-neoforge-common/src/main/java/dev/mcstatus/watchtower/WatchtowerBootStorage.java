package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.net.OutboundUpgradeNotice;
import dev.mcstatus.watchtower.core.rulebook.RulebookText;
import dev.mcstatus.watchtower.core.report.state.StateManager;
import dev.mcstatus.watchtower.core.rulebook.RulebookService;
import dev.mcstatus.watchtower.core.storage.ServerThreadSaves;
import dev.mcstatus.watchtower.core.storage.SqliteDriverLoader;
import dev.mcstatus.watchtower.core.storage.StorageOpenSentences;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * The storage step of the server-started sequence. It opens storage before the saved report schedule is read, so
 * in SQLite mode that read and every later one get the bound store, never a JSON adapter. The bootstrap calls it
 * right after the setup that writes {@code watchtower.conf}.
 */
public final class WatchtowerBootStorage {

    private WatchtowerBootStorage() {
    }

    /** Never throws: a storage failure is logged. A world with a database keeps watching from memory; a fresh one runs on the JSON files. */
    public static void openThenLoadSchedule(Path serverDir, SqliteDriverLoader.ResourceSource source, Logger log,
            WatchtowerScheduler scheduler) {
        openThenLoadSchedule(serverDir, null, source, log, scheduler);
    }

    static void openThenLoadSchedule(Path serverDir, Path nativeDirOverride, SqliteDriverLoader.ResourceSource source,
            Logger log, WatchtowerScheduler scheduler) {
        try {
            WatchtowerStorage.open(serverDir, nativeDirOverride, source, log);
        } catch (Throwable t) {
            log.warn(StorageOpenSentences.openFailed(t.toString()) + WatchtowerStorage.FALLBACK, t);
        }
        loadSchedule(serverDir, log, scheduler);
        noteOutboundDefaults(serverDir, log);
        moveOldTpsWarn(serverDir, log);
    }

    /** D10 (C-8): once per server, after storage is open; see {@link TpsWarnMove}. Never throws. */
    private static void moveOldTpsWarn(Path serverDir, Logger log) {
        try {
            ServerThreadSaves.call("tps warn move", () -> TpsWarnMove.apply(WatchtowerConfStore.forServerDir(serverDir),
                    WatchtowerPaths.statePath(serverDir)));
        } catch (Throwable t) {
            log.warn("Could not check TPS_WARN in watchtower.conf: {}", t.toString());
        }
    }

    /**
     * R52 T7a: tell an upgraded server once that three internet calls are now off. Runs after storage is open, so
     * the flag is kept on the engine in use. Never throws.
     */
    private static void noteOutboundDefaults(Path serverDir, Logger log) {
        try {
            WatchtowerConf conf = WatchtowerConfStore.forServerDir(serverDir).currentFresh();
            // A known boot save, like the other boot-time state writes: it runs here so the flag is on disk before
            // any inbox read, and the one-time server-thread warning is not raised for it.
            List<String> calls = ServerThreadSaves.call("outbound upgrade marker", () -> OutboundUpgradeNotice.onBoot(
                    WatchtowerPaths.statePath(serverDir), conf, WatchtowerSetup.confCreatedThisBoot()));
            if (!calls.isEmpty()) {
                log.info(OutboundUpgradeNotice.logLine(calls));
            }
        } catch (Throwable t) {
            log.warn(RulebookText.say("text.outbound.upgrade_record_failed", RulebookText.values("reason", t.toString())));
        }
    }

    /** Builds and installs the live rulebook once storage is open and the boot import is done. Never throws. */
    public static RulebookService startRulebook(Path serverDir, Logger log, String jarVersion) {
        return WatchtowerStorage.startRulebook(serverDir, log, jarVersion);
    }

    /** Stops the engine and its writer at server stop. The handle stays, closed: a late save is refused. */
    public static void close() {
        WatchtowerStorage.close();
    }

    private static void loadSchedule(Path serverDir, Logger log, WatchtowerScheduler scheduler) {
        try {
            scheduler.applyScheduleFromConf(WatchtowerConfWriter.loadReportSchedule(WatchtowerPaths.confPath(serverDir)));
            Path statePath = WatchtowerPaths.statePath(serverDir);
            scheduler.loadPersistedScheduleState(
                    StateManager.getLastScheduledSlot(statePath),
                    StateManager.getLastScheduledReportAt(statePath));
            scheduler.loadPersistedRetry(
                    StateManager.getScheduledRetrySlot(statePath),
                    StateManager.getScheduledRetryCount(statePath));
            scheduler.setRetryPersister((slot, count) -> {
                try {
                    StateManager.setScheduledRetry(statePath, slot, count);
                } catch (IOException e) {
                    log.warn("Could not save the report retry count: {}", e.toString());
                }
            });
        } catch (IOException e) {
            log.warn("Could not read report schedule from watchtower.conf: {}", e.toString());
        }
    }
}
