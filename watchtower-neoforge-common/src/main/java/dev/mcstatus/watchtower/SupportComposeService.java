package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.core.collect.SparkPaths;
import dev.mcstatus.watchtower.core.live.LiveHistoryStore;
import dev.mcstatus.watchtower.core.panel.PanelLabels;
import dev.mcstatus.watchtower.core.report.engine.ReportConfig;
import dev.mcstatus.watchtower.core.report.support.SupportComposeOptions;
import dev.mcstatus.watchtower.core.report.support.SupportComposer;
import dev.mcstatus.watchtower.core.report.SupportEnvironmentBuilder;
import dev.mcstatus.watchtower.core.report.SupportSources;
import dev.mcstatus.watchtower.core.storage.StorageHandle;
import dev.mcstatus.watchtower.core.storage.StorageHandles;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Server-context bridge for {@link SupportComposer} (dashboard Support + CLI diagnostics/run).
 */
public final class SupportComposeService {

    private SupportComposeService() {
    }

    /**
     * Where a Support pack reads its records from: the stores this server hands out, whatever engine is running.
     * The chart history comes from the live service; before it has started there is none yet, so it returns null.
     */
    public static SupportSources sources(Path serverDir) {
        return new SupportSources(
                StorageHandles.opsStoreForServer(serverDir),
                StorageHandles.rollupSource(WatchtowerPaths.performanceRollupsPath(serverDir)),
                StorageHandles.stateView(WatchtowerPaths.statePath(serverDir)),
                StorageHandles.snapshotStore(WatchtowerFiles.root(serverDir)),
                SupportComposeService::liveSnapshot,
                StorageHandles.reportStore(WatchtowerFiles.reportDir(serverDir)),
                recordsSource(serverDir));
    }

    /** Where the records are: memory when the world is degraded, the database, or the JSON files (D30). */
    private static String recordsSource(Path serverDir) {
        StorageHandle handle = StorageHandles.find(serverDir).or(() -> StorageHandles.closed(serverDir)).orElse(null);
        if (handle == null) {
            return "files";
        }
        return switch (handle.engine()) {
            case MEMORY -> "memory";
            case SQLITE -> "database";
            case JSON -> "files";
        };
    }

    private static LiveHistoryStore.FlushSnapshot liveSnapshot() {
        LiveMetricsService live = LiveMetricsService.get();
        return live == null ? null : live.metrics().snapshotForFlush();
    }

    /** Null (unknown) when the game JVM cannot see the panel daemon or the check could not be made. */
    static Boolean panelRunningFor(ReportConfig config) {
        return PanelLabels.shouldSuppressPanelDown(config.panelDetected()) || config.panelRunningUnknown()
                ? null
                : config.panelRunning();
    }

    public static SupportComposer.ComposeResult compose(ServerContext server) throws IOException {
        return compose(server, SupportComposeOptions.quickDefaults());
    }

    public static SupportComposer.ComposeResult compose(ServerContext server, SupportComposeOptions options)
            throws IOException {
        if (server == null) {
            throw new IOException("Server not ready");
        }
        ReportConfig config = ModReportConfig.forServer(server);
        Path serverDir = server.serverDirectory().toAbsolutePath().normalize();
        Path sparkDir = SparkPaths.uploadDir(serverDir, config);
        if (!SparkPaths.isUnderRoot(serverDir, sparkDir)) {
            sparkDir = WatchtowerFiles.sparkUploadDir(serverDir);
        }
        SupportEnvironmentBuilder.Context env = new SupportEnvironmentBuilder.Context(
                server.modVersion(),
                server.minecraftVersion(),
                config.loader(),
                null,
                config.hostname(),
                config.panelDetected(),
                config.javaRunning(),
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", ""));
        // A containerized game JVM cannot see the host panel daemon, so a false probe must read as unknown.
        Boolean panelRunning = panelRunningFor(config);
        return SupportComposer.compose(new SupportComposer.ComposeRequest(
                WatchtowerPaths.reportDir(server),
                serverDir,
                sources(serverDir),
                config.hostname(),
                config.loader(),
                config.panelDetected(),
                config.javaRunning(),
                config.logStaleMinutes(),
                options != null ? options : SupportComposeOptions.quickDefaults(),
                env,
                sparkDir,
                server.modVersion(),
                server.minecraftVersion(),
                panelRunning,
                server.loaderVersion(),
                dev.mcstatus.watchtower.core.rulebook.RulebookKeys.fromClasspath()));
    }
}
