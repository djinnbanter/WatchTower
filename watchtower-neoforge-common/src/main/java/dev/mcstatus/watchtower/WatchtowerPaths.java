package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.WatchtowerFiles;
import dev.mcstatus.watchtower.runtime.ServerContext;

import java.nio.file.Path;

public final class WatchtowerPaths {
    public static final String ROOT_DIR = WatchtowerFiles.ROOT;
    public static final String BUNDLE_DIR = WatchtowerFiles.BUNDLE_DIR;

    private WatchtowerPaths() {
    }

    public static Path watchtowerRoot(Path serverDir) {
        return WatchtowerFiles.root(serverDir);
    }

    public static Path watchtowerRoot(ServerContext ctx) {
        return watchtowerRoot(ctx.serverDirectory());
    }

    public static Path bundleDir(Path serverDir) {
        return WatchtowerFiles.bundleDir(serverDir);
    }

    public static Path bundleDir(ServerContext ctx) {
        return bundleDir(ctx.serverDirectory());
    }

    public static Path reportDir(Path serverDir) {
        return WatchtowerFiles.reportDir(serverDir);
    }

    public static Path reportDir(ServerContext ctx) {
        return reportDir(ctx.serverDirectory());
    }

    public static Path confPath(Path serverDir) {
        return WatchtowerFiles.conf(serverDir);
    }

    public static Path confPath(ServerContext ctx) {
        return confPath(ctx.serverDirectory());
    }

    public static Path snapshotPath(Path serverDir) {
        return WatchtowerFiles.snapshot(serverDir);
    }

    public static Path snapshotPath(ServerContext ctx) {
        return snapshotPath(ctx.serverDirectory());
    }

    public static Path platformPath(Path serverDir) {
        return WatchtowerFiles.platform(serverDir);
    }

    public static Path platformPath(ServerContext ctx) {
        return platformPath(ctx.serverDirectory());
    }

    public static Path statePath(Path serverDir) {
        return WatchtowerFiles.state(serverDir);
    }

    public static Path statePath(ServerContext ctx) {
        return statePath(ctx.serverDirectory());
    }

    public static Path liveHistoryPath(Path serverDir) {
        return WatchtowerFiles.liveHistory(serverDir);
    }

    public static Path liveHistoryPath(ServerContext ctx) {
        return liveHistoryPath(ctx.serverDirectory());
    }

    public static Path liveHistoryTailPath(Path serverDir) {
        return WatchtowerFiles.liveHistoryTail(serverDir);
    }

    public static Path liveHistoryTailPath(ServerContext ctx) {
        return liveHistoryTailPath(ctx.serverDirectory());
    }

    public static Path performanceRollupsPath(Path serverDir) {
        return WatchtowerFiles.performanceRollups(serverDir);
    }

    public static Path performanceRollupsPath(ServerContext ctx) {
        return performanceRollupsPath(ctx.serverDirectory());
    }

    public static Path databasePath(Path serverDir) {
        return WatchtowerFiles.database(serverDir);
    }

    public static Path databasePath(ServerContext ctx) {
        return databasePath(ctx.serverDirectory());
    }

    public static Path databaseLockPath(Path serverDir) {
        return WatchtowerFiles.databaseLock(serverDir);
    }

    public static Path databaseLockPath(ServerContext ctx) {
        return databaseLockPath(ctx.serverDirectory());
    }

    public static Path nativeDirPath(Path serverDir) {
        return WatchtowerFiles.nativeDir(serverDir);
    }

    public static Path nativeDirPath(ServerContext ctx) {
        return nativeDirPath(ctx.serverDirectory());
    }

    public static Path opsCachePath(Path serverDir) {
        return WatchtowerFiles.opsCache(serverDir);
    }

    public static Path opsCachePath(ServerContext ctx) {
        return opsCachePath(ctx.serverDirectory());
    }

    public static Path incidentsDir(Path serverDir) {
        return WatchtowerFiles.incidentsDir(serverDir);
    }

    public static Path incidentsDir(ServerContext ctx) {
        return incidentsDir(ctx.serverDirectory());
    }

    public static Path dashboardAuthPath(Path serverDir) {
        return WatchtowerFiles.dashboardAuth(serverDir);
    }

    public static Path dashboardAuthPath(ServerContext ctx) {
        return dashboardAuthPath(ctx.serverDirectory());
    }

    public static Path auditLogPath(Path serverDir) {
        return WatchtowerFiles.auditLog(serverDir);
    }

    public static Path auditLogPath(ServerContext ctx) {
        return auditLogPath(ctx.serverDirectory());
    }

    public static Path configBackupsDir(Path serverDir) {
        return WatchtowerFiles.configBackupsDir(serverDir);
    }

    public static Path configBackupsDir(ServerContext ctx) {
        return configBackupsDir(ctx.serverDirectory());
    }

    public static Path authKeyPath(Path serverDir) {
        return WatchtowerFiles.authKey(serverDir);
    }

    public static Path authKeyPath(ServerContext ctx) {
        return authKeyPath(ctx.serverDirectory());
    }

    public static Path modStagingDir(Path serverDir) {
        return WatchtowerFiles.modStagingDir(serverDir);
    }

    public static Path modStagingDir(ServerContext ctx) {
        return modStagingDir(ctx.serverDirectory());
    }

    public static Path modBackupsDir(Path serverDir) {
        return WatchtowerFiles.modBackupsDir(serverDir);
    }

    public static Path modBackupsDir(ServerContext ctx) {
        return modBackupsDir(ctx.serverDirectory());
    }
}
