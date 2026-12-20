package dev.mcstatus.watchtower.core;

import java.nio.file.Path;

/**
 * On-disk filenames under {@code <server>/watchtower/}.
 */
public final class WatchtowerFiles {
    public static final String ROOT = "watchtower";
    public static final String BUNDLE_DIR = ".bundle";
    public static final String CONF_FILENAME = "watchtower.conf";
    public static final String STATE_FILENAME = ".watchtower-state.json";
    public static final String FACTS_PREFIX = "watchtower-facts-";
    public static final String BRIEF_PREFIX = "watchtower-brief-";
    /** Support-compose artifacts — excluded from BAU {@link dev.mcstatus.watchtower.core.collect.ReportArtifactFinder}. */
    public static final String SUPPORT_FACTS_INFIX = "-support-";
    public static final String OPS_CACHE_FILENAME = "ops-cache.json";
    /** The ops document's entry name inside a Support pack (a zip entry, not a disk path). Same name as the file. */
    public static final String OPS_ZIP_ENTRY = OPS_CACHE_FILENAME;
    public static final String SNAPSHOT_FILENAME = "snapshot.json";
    public static final String PLATFORM_FILENAME = "platform.json";
    public static final String LIVE_HISTORY_FILENAME = "live-history.json";
    /** Points added since the last full rewrite of {@link #LIVE_HISTORY_FILENAME}, one JSON line each. */
    public static final String LIVE_HISTORY_TAIL_FILENAME = "live-history-tail.jsonl";
    public static final String PERFORMANCE_ROLLUPS_FILENAME = "performance-rollups.json";
    public static final String INCIDENTS_DIR = "incidents";
    public static final String DASHBOARD_AUTH_FILENAME = "dashboard-auth.json";
    public static final String AUDIT_LOG_FILENAME = "audit-log.jsonl";
    public static final String AUTH_KEY_FILENAME = ".auth-key";
    public static final String SPARK_UPLOAD_DIR = "spark-upload";
    public static final String HANGS_DIR = "hangs";
    public static final String RESTORE_VERIFY_DIR = "restore-verify";
    public static final String FORENSICS_CACHE_FILENAME = "forensics-cache.json";
    public static final String MODRINTH_CACHE_FILENAME = "modrinth-cache.json";
    public static final String MODRINTH_STATUS_FILENAME = "modrinth-status.json";
    public static final String DISCOVERY_STATUS_FILENAME = "discovery-status.json";
    public static final String CONFIG_BACKUPS_DIR = "config-backups";
    /** In-flight Modrinth jar downloads for assisted mutate jobs. */
    public static final String MOD_STAGING_DIR = "mod-staging";
    /** Successful swap/quarantine jar backups + index. */
    public static final String MOD_BACKUPS_DIR = "mod-backups";
    public static final String INTEL_DIR = "intel";
    public static final String INTEL_ACTIVE_FILENAME = "active.json";
    public static final String INTEL_STATUS_FILENAME = "status.json";
    /** SQLite storage file and its single-writer lock (used only when the sqlite engine is on). */
    public static final String DATABASE_FILENAME = "watchtower.db";
    public static final String DATABASE_LOCK_FILENAME = "watchtower.db.lock";
    /** Private folder for the unpacked SQLite native library. */
    public static final String NATIVE_DIR = ".native";
    /** Subfolder of {@link #NATIVE_DIR} that holds the extracted library. */
    public static final String NATIVE_LIB_DIR = "lib";

    private WatchtowerFiles() {
    }

    public static Path root(Path serverDir) {
        return serverDir.resolve(ROOT).normalize();
    }

    public static Path reportDir(Path serverDir) {
        return root(serverDir);
    }

    public static Path bundleDir(Path serverDir) {
        return root(serverDir).resolve(BUNDLE_DIR).normalize();
    }

    public static Path opsCache(Path serverDir) {
        return root(serverDir).resolve(OPS_CACHE_FILENAME).normalize();
    }

    public static Path state(Path serverDir) {
        return root(serverDir).resolve(STATE_FILENAME).normalize();
    }

    public static Path liveHistory(Path serverDir) {
        return root(serverDir).resolve(LIVE_HISTORY_FILENAME).normalize();
    }

    public static Path liveHistoryTail(Path serverDir) {
        return root(serverDir).resolve(LIVE_HISTORY_TAIL_FILENAME).normalize();
    }

    public static Path performanceRollups(Path serverDir) {
        return root(serverDir).resolve(PERFORMANCE_ROLLUPS_FILENAME).normalize();
    }

    public static Path database(Path serverDir) {
        return root(serverDir).resolve(DATABASE_FILENAME).normalize();
    }

    public static Path databaseLock(Path serverDir) {
        return root(serverDir).resolve(DATABASE_LOCK_FILENAME).normalize();
    }

    public static Path nativeDir(Path serverDir) {
        return root(serverDir).resolve(NATIVE_DIR).normalize();
    }

    public static Path snapshot(Path serverDir) {
        return root(serverDir).resolve(SNAPSHOT_FILENAME).normalize();
    }

    public static Path platform(Path serverDir) {
        return root(serverDir).resolve(PLATFORM_FILENAME).normalize();
    }

    public static Path incidentsDir(Path serverDir) {
        return root(serverDir).resolve(INCIDENTS_DIR).normalize();
    }

    public static Path dashboardAuth(Path serverDir) {
        return root(serverDir).resolve(DASHBOARD_AUTH_FILENAME).normalize();
    }

    public static Path auditLog(Path serverDir) {
        return root(serverDir).resolve(AUDIT_LOG_FILENAME).normalize();
    }

    public static Path authKey(Path serverDir) {
        return root(serverDir).resolve(AUTH_KEY_FILENAME).normalize();
    }

    public static Path sparkUploadDir(Path serverDir) {
        return root(serverDir).resolve(SPARK_UPLOAD_DIR).normalize();
    }

    public static Path hangsDir(Path serverDir) {
        return root(serverDir).resolve(HANGS_DIR).normalize();
    }

    public static Path restoreVerifyDir(Path serverDir) {
        return root(serverDir).resolve(RESTORE_VERIFY_DIR).normalize();
    }

    public static Path forensicsCache(Path serverDir) {
        return root(serverDir).resolve(FORENSICS_CACHE_FILENAME).normalize();
    }

    public static Path modrinthCache(Path serverDir) {
        return root(serverDir).resolve(MODRINTH_CACHE_FILENAME).normalize();
    }

    public static Path modrinthStatus(Path serverDir) {
        return root(serverDir).resolve(MODRINTH_STATUS_FILENAME).normalize();
    }

    public static Path discoveryStatus(Path serverDir) {
        return root(serverDir).resolve(DISCOVERY_STATUS_FILENAME).normalize();
    }

    public static Path conf(Path serverDir) {
        return root(serverDir).resolve(CONF_FILENAME).normalize();
    }

    public static Path configBackupsDir(Path serverDir) {
        return root(serverDir).resolve(CONFIG_BACKUPS_DIR).normalize();
    }

    public static Path modStagingDir(Path serverDir) {
        return root(serverDir).resolve(MOD_STAGING_DIR).normalize();
    }

    public static Path modBackupsDir(Path serverDir) {
        return root(serverDir).resolve(MOD_BACKUPS_DIR).normalize();
    }

    public static Path intelActive(Path serverDir) {
        return root(serverDir).resolve(INTEL_DIR).resolve(INTEL_ACTIVE_FILENAME).normalize();
    }

    public static Path intelStatus(Path serverDir) {
        return root(serverDir).resolve(INTEL_DIR).resolve(INTEL_STATUS_FILENAME).normalize();
    }

    /** Folder for the signed rulebook: current, previous, import and incoming sit under it. */
    public static final String RULEBOOK_DIR = "rulebook";

    public static Path rulebookDir(Path serverDir) {
        return root(serverDir).resolve(RULEBOOK_DIR).normalize();
    }

    public static Path rulebookCurrent(Path serverDir) {
        return rulebookDir(serverDir).resolve("current").normalize();
    }

    public static Path rulebookPrevious(Path serverDir) {
        return rulebookDir(serverDir).resolve("previous").normalize();
    }

    public static Path rulebookImport(Path serverDir) {
        return rulebookDir(serverDir).resolve("import").normalize();
    }

    public static Path rulebookIncoming(Path serverDir) {
        return rulebookDir(serverDir).resolve("incoming").normalize();
    }

    public static Path rulebookStatus(Path serverDir) {
        return rulebookDir(serverDir).resolve("status.json").normalize();
    }

    public static String relativeHangDump(String fileName) {
        String name = fileName == null ? "" : fileName.replace('\\', '/');
        return ROOT + "/" + HANGS_DIR + "/" + name;
    }
}
