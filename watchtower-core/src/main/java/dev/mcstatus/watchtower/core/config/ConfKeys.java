package dev.mcstatus.watchtower.core.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Every watchtower.conf key WatchTower reads, in one table. Defaults are the values the running mod uses today.
 * Where copies disagreed, the ledger of sprint R41 names the loser.
 *
 * <p>Left out on purpose: OVERLAP_MINUTES, LOG_TAIL_LINES and REPORT_DIR. Old confs carry them; no code reads them.
 * The runtime-injected names (SERVER_DIR, STATE_FILE, REPORT_MODE and the like) are not conf keys either.
 */
public final class ConfKeys {

    private static final List<ConfKey> REG = new ArrayList<>();

    private static ConfKey reg(String name, ConfKey.Type type, String def, Number min, Number max,
                               boolean clampOnRead, String sentence, String note) {
        return reg(name, type, def, min, max, clampOnRead, false, sentence, note);
    }

    private static ConfKey reg(String name, ConfKey.Type type, String def, Number min, Number max,
                               boolean clampOnRead, boolean pattern, String sentence, String note) {
        ConfKey key = new ConfKey(name, type, def, min == null ? null : min.doubleValue(),
                max == null ? null : max.doubleValue(), clampOnRead, pattern, sentence, note);
        REG.add(key);
        return key;
    }

    // ---- Keys ReportConfig.fromMap reads ----

    public static final ConfKey LOOKBACK_HOURS = reg("LOOKBACK_HOURS", ConfKey.Type.INT, "24", 1, 720, true, "How many hours back a report looks.", "The mod path clamps 1..720 on read; the CLI builders and the settings read did not. The headless builder sets it from its own option.");
    public static final ConfKey PLAYER_HISTORY_DAYS = reg("PLAYER_HISTORY_DAYS", ConfKey.Type.INT, "90", 0, 365, true, "How many days WatchTower keeps each player's join and leave times, with their names, or 0 to keep them until the list is full.", "0 keeps all ages until the row cap; positive values outside 7 to 365 are clamped and logged once at start. The Players week view always shows the last 7 days of what is kept.");
    public static final ConfKey PLAYER_HISTORY_MAX_ROWS = reg("PLAYER_HISTORY_MAX_ROWS", ConfKey.Type.INT, "25000", 100, 250000, false, "Sets the most player session rows WatchTower keeps.", null);
    public static final ConfKey INCREMENTAL = reg("INCREMENTAL", ConfKey.Type.BOOL, "true", null, null, false, "Reports only cover what is new since the last one.", "DR builder forces false; headless builder sets it from its own option.");
    public static final ConfKey LOG_GZIP_COUNT = reg("LOG_GZIP_COUNT", ConfKey.Type.INT, "12", null, null, false, "How many rotated .gz logs a scan reads.", "ReportConfig.fromMap says 5, the template says 12 and all three report builders inject 12, so the running mod reads 12. DR and headless builders set 12 when the key is absent.");
    public static final ConfKey ERROR_IGNORE_PATTERNS = reg("ERROR_IGNORE_PATTERNS", ConfKey.Type.STRING, "", null, null, false, "Log lines that match these pipe-separated, case-insensitive patterns are not counted as errors.", null);
    public static final ConfKey JAVA_PATTERN = reg("JAVA_PATTERN", ConfKey.Type.STRING, "forge|neoforge|fabric|minecraft", null, null, false, "Sets the text WatchTower matches to find the server Java process.", "The new-install template writes a wider pattern; the conf value wins when present.");
    public static final ConfKey CRAFTY_APP = reg("CRAFTY_APP", ConfKey.Type.PATH, "", null, null, false, "Sets the Crafty install folder when WatchTower cannot find it.", null);
    public static final ConfKey BACKUP_DIR = reg("BACKUP_DIR", ConfKey.Type.PATH, "", null, null, false, "Sets the first folder WatchTower checks for backups.", null);
    public static final ConfKey BACKUP_DIRS = reg("BACKUP_DIRS", ConfKey.Type.LIST, "", null, null, false, "Lists the folders WatchTower checks for backups, separated by commas.", null);
    public static final ConfKey BACKUP_WARN_DAYS = reg("BACKUP_WARN_DAYS", ConfKey.Type.INT, "7", null, null, false, "Warns when no backup is newer than this many days.", null);
    public static final ConfKey BACKUP_STALE_HOURS = reg("BACKUP_STALE_HOURS", ConfKey.Type.INT, "24", 1, 720, true, "Counts the newest backup as stale after this many hours.", "ReportConfig.fromMap clamps 1..720; the settings read did not.");
    public static final ConfKey BACKUP_RUNNING_MAX_HOURS = reg("BACKUP_RUNNING_MAX_HOURS", ConfKey.Type.INT, "12", 1, 720, true, "Marks a backup that has been running longer than this many hours as possibly stuck.", "Held to 1 to 720 on read.");
    public static final ConfKey BACKUP_VERIFY_WARN_FILES = reg("BACKUP_VERIFY_WARN_FILES", ConfKey.Type.INT, "50000", 1000, 10000000, true, "Asks before checking a backup that holds more than this many files.", "Held to 1000 to 10000000 on read.");
    public static final ConfKey CPU_SAMPLE_INTERVAL_MS = reg("CPU_SAMPLE_INTERVAL_MS", ConfKey.Type.INT, "200", null, null, false, "Sets the pause between the two CPU samples, in milliseconds.", null);
    public static final ConfKey DISK_WARN_PCT = reg("DISK_WARN_PCT", ConfKey.Type.INT, "85", 50, 99, false, "Warns when the disk is fuller than this percent.", null);
    public static final ConfKey MEM_WARN_AVAIL_GB = reg("MEM_WARN_AVAIL_GB", ConfKey.Type.DOUBLE, "2", null, null, false, "Warns when free memory falls below this many gigabytes.", null);
    public static final ConfKey LOG_STALE_MINUTES = reg("LOG_STALE_MINUTES", ConfKey.Type.INT, "15", null, null, false, "Counts the log as stale after this many minutes of silence.", null);
    public static final ConfKey CANT_KEEP_UP_WARN = reg("CANT_KEEP_UP_WARN", ConfKey.Type.INT, "5", null, null, false, "Warns when this many \"can't keep up\" log lines appear.", null);
    public static final ConfKey MSPT_WARN = reg("MSPT_WARN", ConfKey.Type.DOUBLE, "50", 1, 500, false, "Warns when a tick takes longer than this many milliseconds.", null);
    public static final ConfKey TPS_WARN = reg("TPS_WARN", ConfKey.Type.DOUBLE, "18", 1, 20, false, "Warns when ticks per second fall below this number.", null);
    public static final ConfKey CPU_THROTTLE_PCT = reg("CPU_THROTTLE_PCT", ConfKey.Type.DOUBLE, "95", null, null, false, "Counts the CPU as throttled above this percent.", null);
    public static final ConfKey TICK_LAG_THROTTLE_MS = reg("TICK_LAG_THROTTLE_MS", ConfKey.Type.INT, "5000", null, null, false, "Counts the server as throttled when ticks lag by this many milliseconds.", null);
    public static final ConfKey RCON_HOST = reg("RCON_HOST", ConfKey.Type.STRING, "127.0.0.1", null, null, false, "Sets the host name WatchTower uses to reach RCON.", null);
    public static final ConfKey RCON_PORT = reg("RCON_PORT", ConfKey.Type.INT, "25575", null, null, false, "Sets the port WatchTower uses to reach RCON.", null);
    public static final ConfKey RCON_PASSWORD = reg("RCON_PASSWORD", ConfKey.Type.STRING, "", null, null, false, "Sets the RCON password, which is a secret.", null);
    public static final ConfKey RCON_TPS_COMMAND = reg("RCON_TPS_COMMAND", ConfKey.Type.STRING, "neoforge tps", null, null, false, "Sets the command WatchTower sends over RCON to read TPS.", null);
    public static final ConfKey RCON_ENTITY_POLL = reg("RCON_ENTITY_POLL", ConfKey.Type.BOOL, "false", null, null, false, "Turns on reading entity counts over RCON.", null);
    public static final ConfKey CRAFTY_URL = reg("CRAFTY_URL", ConfKey.Type.STRING, "", null, null, false, "Sets the address of the Crafty API.", null);
    public static final ConfKey CRAFTY_API_TOKEN = reg("CRAFTY_API_TOKEN", ConfKey.Type.STRING, "", null, null, false, "Sets the Crafty API token, which is a secret.", null);
    public static final ConfKey CRAFTY_SERVER_UUID = reg("CRAFTY_SERVER_UUID", ConfKey.Type.STRING, "", null, null, false, "Sets the id of the Crafty server to watch.", null);
    public static final ConfKey MOD_SIDE_SCAN = reg("MOD_SIDE_SCAN", ConfKey.Type.BOOL, "false", null, null, false, "Turns on the deeper jar scan that tells client-only from server-only mods. Even when this is off, WatchTower reads the file names inside the jar of any mod it would call likely removable, to spot mods that add blocks or items (read-only, nothing is changed).", null);
    public static final ConfKey MOD_SIDE_SCAN_MAX_JARS = reg("MOD_SIDE_SCAN_MAX_JARS", ConfKey.Type.INT, "50", null, null, false, "Sets how many jars one side scan reads at most.", null);
    public static final ConfKey MODRINTH_LOOKUP = reg("MODRINTH_LOOKUP", ConfKey.Type.BOOL, "false", null, null, false, "Lets WatchTower look up mods on Modrinth.", null);
    public static final ConfKey MODRINTH_LOOKUP_ON_REPORT = reg("MODRINTH_LOOKUP_ON_REPORT", ConfKey.Type.BOOL, "false", null, null, false, "Looks up mods on Modrinth while a report runs.", null);
    public static final ConfKey MODRINTH_AUTO_SCAN_ON_MOD_CHANGES = reg("MODRINTH_AUTO_SCAN_ON_MOD_CHANGES", ConfKey.Type.BOOL, "false", null, null, false, "Looks up mods on Modrinth when the mod list changes.", null);
    public static final ConfKey MODRINTH_RATE_LIMIT = reg("MODRINTH_RATE_LIMIT", ConfKey.Type.INT, "5", null, null, false, "Sets how many Modrinth requests WatchTower sends per rate window.", null);
    public static final ConfKey CHUNKY_STALL_MINUTES = reg("CHUNKY_STALL_MINUTES", ConfKey.Type.INT, "10", null, null, false, "Counts a Chunky run as stalled after this many minutes without progress.", null);
    public static final ConfKey CHUNKY_DEGRADED_CPS = reg("CHUNKY_DEGRADED_CPS", ConfKey.Type.DOUBLE, "5", null, null, false, "Counts Chunky as degraded below this many chunks per second.", null);
    public static final ConfKey CHUNK_GEN_FAIL_THRESHOLD = reg("CHUNK_GEN_FAIL_THRESHOLD", ConfKey.Type.INT, "3", null, null, false, "Raises an issue after this many chunk generation failures.", null);
    public static final ConfKey CHUNK_GEN_FAIL_WINDOW_MIN = reg("CHUNK_GEN_FAIL_WINDOW_MIN", ConfKey.Type.INT, "30", null, null, false, "Sets the window, in minutes, in which failed chunk generations are counted.", null);
    public static final ConfKey METRICS_CONTEXT_BANNER = reg("METRICS_CONTEXT_BANNER", ConfKey.Type.BOOL, "true", null, null, false, "Shows the banner about metrics on hosted servers.", null);
    public static final ConfKey CPU_DISPLAY = reg("CPU_DISPLAY", ConfKey.Type.STRING, "auto", null, null, false, "Chooses which CPU number the dashboard shows: auto, panel, quota or host.", "Raw value may be blank or any word; ReportConfig.normalizeCpuDisplay turns it into auto, panel, quota or host.");
    public static final ConfKey UPDATE_CHECK = reg("UPDATE_CHECK", ConfKey.Type.BOOL, "false", null, null, false, "Checks whether a new WatchTower version exists.", null);
    public static final ConfKey L1_ROLLUP_ENABLED = reg("L1_ROLLUP_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Keeps hourly roll-ups of live metrics.", null);
    public static final ConfKey L1_RETENTION_DAYS = reg("L1_RETENTION_DAYS", ConfKey.Type.INT, "90", 0, 3650, false, "Sets how many days of roll-ups WatchTower keeps, or 0 to keep them without an age limit.", null);
    public static final ConfKey DIMENSION_STORAGE_SCAN = reg("DIMENSION_STORAGE_SCAN", ConfKey.Type.BOOL, "true", null, null, false, "Measures world size per dimension.", null);
    public static final ConfKey RSS_HEAP_RATIO_WARN = reg("RSS_HEAP_RATIO_WARN", ConfKey.Type.DOUBLE, "1.25", null, null, false, "Warns when process memory is this many times the heap size.", null);
    public static final ConfKey OPS_POLL_SEC = reg("OPS_POLL_SEC", ConfKey.Type.INT, "60", 15, 3600, false, "Sets the seconds between ops scans.", null);
    public static final ConfKey OPS_LOG_SCAN_SEC = reg("OPS_LOG_SCAN_SEC", ConfKey.Type.INT, "60", 15, 3600, false, "Sets the seconds between log scans.", null);
    public static final ConfKey BACKUP_POLL_MIN = reg("BACKUP_POLL_MIN", ConfKey.Type.INT, "0", null, null, false, "Sets the minutes between backup checks, where 0 turns them off.", null);
    public static final ConfKey BACKUP_EXTERNAL_MARKER = reg("BACKUP_EXTERNAL_MARKER", ConfKey.Type.PATH, "watchtower/backup-heartbeat.json", null, null, false, "Sets the path of the heartbeat file an outside backup tool writes.", "Absent gives the default heartbeat path; present but blank gives an empty string.");
    public static final ConfKey BACKUP_WEBHOOK_TOKEN = reg("BACKUP_WEBHOOK_TOKEN", ConfKey.Type.STRING, "", null, null, false, "Sets the token the backup webhook needs, which is a secret.", null);
    public static final ConfKey BACKUP_SUPPRESS_LOCAL_MISSING = reg("BACKUP_SUPPRESS_LOCAL_MISSING", ConfKey.Type.BOOL, "true", null, null, false, "Hides the missing-local-backup warning when external tracking is on.", null);
    public static final ConfKey BACKUP_CLOUD_CHECK_ENABLED = reg("BACKUP_CLOUD_CHECK_ENABLED", ConfKey.Type.BOOL, "false", null, null, false, "Turns on the read-only check of cloud backup storage, which sends list requests to the storage address you set and nothing else.", "Off by default. Each source also has its own switch; both must be on before WatchTower sends anything.");
    public static final ConfKey BACKUP_S3_ENABLED = reg("BACKUP_S3_ENABLED", ConfKey.Type.BOOL, "false", null, null, false, "Turns on the check of one S3 style bucket, once the cloud check above is on.", null);
    public static final ConfKey BACKUP_S3_ENDPOINT = reg("BACKUP_S3_ENDPOINT", ConfKey.Type.STRING, "", null, null, false, "Sets the address of the S3 style storage service, as a host name with no https:// in front.", "Works with Amazon S3, Backblaze B2, MinIO, Cloudflare R2 and Wasabi. Only this host is ever contacted.");
    public static final ConfKey BACKUP_S3_REGION = reg("BACKUP_S3_REGION", ConfKey.Type.STRING, "us-east-1", null, null, false, "Sets the region name the storage service uses to sign requests.", "Blank means us-east-1.");
    public static final ConfKey BACKUP_S3_BUCKET = reg("BACKUP_S3_BUCKET", ConfKey.Type.STRING, "", null, null, false, "Sets the bucket the check lists.", null);
    public static final ConfKey BACKUP_S3_PREFIX = reg("BACKUP_S3_PREFIX", ConfKey.Type.STRING, "", null, null, false, "Sets the folder inside the bucket that holds the backups, or blank for the whole bucket.", null);
    public static final ConfKey BACKUP_S3_ACCESS_KEY = reg("BACKUP_S3_ACCESS_KEY", ConfKey.Type.STRING, "", null, null, false, "Sets the access key the check signs with, which is a secret.", "Use a key that can only list the bucket.");
    public static final ConfKey BACKUP_S3_SECRET_KEY = reg("BACKUP_S3_SECRET_KEY", ConfKey.Type.STRING, "", null, null, false, "Sets the secret key the check signs with, which is a secret.", "Use a key that can only list the bucket.");
    public static final ConfKey BACKUP_TRACKING_ENABLED = reg("BACKUP_TRACKING_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Turns backup tracking on or off.", null);
    public static final ConfKey BACKUP_VERIFY_AUTO = reg("BACKUP_VERIFY_AUTO", ConfKey.Type.BOOL, "true", null, null, false, "Verifies backups automatically.", null);
    public static final ConfKey BACKUP_VERIFY_DEFER_WHEN_PLAYERS = reg("BACKUP_VERIFY_DEFER_WHEN_PLAYERS", ConfKey.Type.BOOL, "true", null, null, false, "Waits for an empty server before verifying a backup.", null);
    public static final ConfKey BACKUP_VERIFY_MAX_MSPT = reg("BACKUP_VERIFY_MAX_MSPT", ConfKey.Type.INT, "40", null, null, false, "Skips backup verifying while MSPT is above this number.", null);
    public static final ConfKey BACKUP_TEST_RESTORE_ENABLED = reg("BACKUP_TEST_RESTORE_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Lets WatchTower run test restores of backups.", null);
    public static final ConfKey LAG_INCIDENT_COOLDOWN_SEC = reg("LAG_INCIDENT_COOLDOWN_SEC", ConfKey.Type.INT, "180", null, null, false, "Sets the least seconds between two lag incidents.", null);
    public static final ConfKey LAG_INCIDENT_ENABLED = reg("LAG_INCIDENT_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Records lag incidents.", null);
    public static final ConfKey INCIDENT_MAX_FILES = reg("INCIDENT_MAX_FILES", ConfKey.Type.INT, "50", 5, 500, false, "Sets how many incident files WatchTower keeps.", null);
    public static final ConfKey SPARK_ENABLED = reg("SPARK_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Lets WatchTower use Spark when it is installed.", null);
    public static final ConfKey SPARK_FRESH_HOURS = reg("SPARK_FRESH_HOURS", ConfKey.Type.INT, "24", null, null, false, "Counts a Spark profile as fresh for this many hours.", null);
    public static final ConfKey SPARK_UPLOAD_DIR = reg("SPARK_UPLOAD_DIR", ConfKey.Type.PATH, "", null, null, false, "Sets the Spark upload folder when WatchTower cannot find it.", null);
    public static final ConfKey SPARK_AUTO_CAPTURE_ON_LAG = reg("SPARK_AUTO_CAPTURE_ON_LAG", ConfKey.Type.BOOL, "false", null, null, false, "Captures a Spark profile when the server lags.", null);
    public static final ConfKey SPARK_AUTO_CAPTURE_WINDOW_SEC = reg("SPARK_AUTO_CAPTURE_WINDOW_SEC", ConfKey.Type.INT, "45", 5, 300, false, "Sets how many seconds an automatic capture lasts.", null);
    public static final ConfKey SPARK_AUTO_CAPTURE_COOLDOWN_SEC = reg("SPARK_AUTO_CAPTURE_COOLDOWN_SEC", ConfKey.Type.INT, "900", 60, 86400, false, "Sets the least seconds between two automatic captures.", null);
    public static final ConfKey SPARK_BYTEBIN_IMPORT = reg("SPARK_BYTEBIN_IMPORT", ConfKey.Type.BOOL, "false", null, null, false, "Lets WatchTower fetch a Spark profile from a pasted Spark link.", "Off until you turn it on in Internet use. The fetch goes to spark-usercontent.lucko.me only.");
    public static final ConfKey SPARK_AUTO_CAPTURE_COPY_TO_UPLOAD = reg("SPARK_AUTO_CAPTURE_COPY_TO_UPLOAD", ConfKey.Type.BOOL, "true", null, null, false, "Copies captures into the upload folder.", null);
    public static final ConfKey BASELINE_AUTO_CAPTURE = reg("BASELINE_AUTO_CAPTURE", ConfKey.Type.BOOL, "true", null, null, false, "Captures a performance baseline automatically.", null);
    public static final ConfKey BASELINE_REGRESSION_THRESHOLD_PCT = reg("BASELINE_REGRESSION_THRESHOLD_PCT", ConfKey.Type.DOUBLE, "10", 1, 100, false, "Percent worse than your saved healthy baseline before WatchTower marks performance as slower than the baseline. No Desk page shows this comparison yet, and it does not raise an issue. Held to 1 to 100.", null);
    public static final ConfKey DISK_FILL_WARN_DAYS = reg("DISK_FILL_WARN_DAYS", ConfKey.Type.INT, "14", 1, 365, false, "Warns when the disk would fill within this many days.", null);
    public static final ConfKey DISK_FILL_LOOKBACK_HOURS = reg("DISK_FILL_LOOKBACK_HOURS", ConfKey.Type.INT, "24", null, null, false, "Sets how many hours of history the fill forecast uses.", null);
    public static final ConfKey DISK_FILL_MIN_SPAN_HOURS = reg("DISK_FILL_MIN_SPAN_HOURS", ConfKey.Type.INT, "6", null, null, false, "Sets the fewest hours of history a forecast needs.", null);
    public static final ConfKey DISK_FILL_OUTLIER_GB = reg("DISK_FILL_OUTLIER_GB", ConfKey.Type.DOUBLE, "5", null, null, false, "Ignores jumps larger than this many gigabytes in the forecast.", null);
    public static final ConfKey DISK_JUMP_PCT = reg("DISK_JUMP_PCT", ConfKey.Type.DOUBLE, "5", null, null, false, "Raises an issue when disk use jumps by this many percent.", "OpsScanService repeats this default and parses it on its own, so a bad PCT does not drop a good GB.");
    public static final ConfKey DISK_JUMP_GB = reg("DISK_JUMP_GB", ConfKey.Type.DOUBLE, "10", null, null, false, "Raises an issue when disk use jumps by this many gigabytes.", "OpsScanService repeats this default and parses it on its own.");
    public static final ConfKey DISK_IO_LATENCY_WARN_MS = reg("DISK_IO_LATENCY_WARN_MS", ConfKey.Type.DOUBLE, "50", 1, 5000, false, "Warns when a disk write takes longer than this many milliseconds.", null);
    public static final ConfKey DISK_IO_PROBE_ENABLED = reg("DISK_IO_PROBE_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Measures disk write speed.", null);
    public static final ConfKey INCIDENT_STORY_ENABLED = reg("INCIDENT_STORY_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Builds incident stories.", null);
    public static final ConfKey INCIDENT_STORY_WINDOW_MIN = reg("INCIDENT_STORY_WINDOW_MIN", ConfKey.Type.INT, "30", null, null, false, "Sets how many minutes of events join into one story.", null);
    public static final ConfKey INCIDENT_STORY_LOOKBACK_HOURS = reg("INCIDENT_STORY_LOOKBACK_HOURS", ConfKey.Type.INT, "48", null, null, false, "Sets how many hours of history WatchTower scans for stories.", null);
    public static final ConfKey INCIDENT_STORY_MAX = reg("INCIDENT_STORY_MAX", ConfKey.Type.INT, "10", 1, 100, false, "Sets how many stories WatchTower keeps.", null);
    public static final ConfKey WEEKLY_DIGEST_ENABLED = reg("WEEKLY_DIGEST_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Writes the weekly digest.", null);
    public static final ConfKey WEEKLY_DIGEST_INTERVAL_DAYS = reg("WEEKLY_DIGEST_INTERVAL_DAYS", ConfKey.Type.INT, "7", null, null, false, "Sets the days between digests.", null);
    public static final ConfKey WEEKLY_DIGEST_HISTORY_MAX = reg("WEEKLY_DIGEST_HISTORY_MAX", ConfKey.Type.INT, "8", 1, 52, false, "Sets how many digests WatchTower keeps.", null);
    public static final ConfKey MOD_JAR_DRIFT_ENABLED = reg("MOD_JAR_DRIFT_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Raises an issue when a jar changes under the same name.", null);
    public static final ConfKey CLIENT_ON_SERVER_ISSUES_ENABLED = reg("CLIENT_ON_SERVER_ISSUES_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Flags client-only mods on the server.", null);
    public static final ConfKey EXTERNAL_KILL_DETECT_ENABLED = reg("EXTERNAL_KILL_DETECT_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Detects when something outside kills the server.", null);
    public static final ConfKey SOFT_HANG_ENABLED = reg("SOFT_HANG_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Detects a frozen server.", null);
    public static final ConfKey SOFT_HANG_SECONDS = reg("SOFT_HANG_SECONDS", ConfKey.Type.INT, "90", null, null, false, "Counts the server as frozen after this many seconds without a tick.", null);
    public static final ConfKey SOFT_HANG_THREAD_DUMP = reg("SOFT_HANG_THREAD_DUMP", ConfKey.Type.BOOL, "false", null, null, false, "Takes a thread dump when the server is frozen.", null);
    public static final ConfKey SOFT_HANG_COOLDOWN_MIN = reg("SOFT_HANG_COOLDOWN_MIN", ConfKey.Type.INT, "15", null, null, false, "Sets the least minutes between two freeze reports.", null);
    public static final ConfKey RESTART_HYGIENE_ENABLED = reg("RESTART_HYGIENE_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Warns when a long uptime comes with rising GC.", null);
    public static final ConfKey SILENT_FAIL_DETECT_ENABLED = reg("SILENT_FAIL_DETECT_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Finds scripts and datapacks that fail silently.", null);
    public static final ConfKey WORLD_PRESSURE_ENABLED = reg("WORLD_PRESSURE_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Counts entities and chunks per dimension.", null);
    public static final ConfKey CHUNK_WRITE_PRESSURE_ENABLED = reg("CHUNK_WRITE_PRESSURE_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Watches chunk write growth.", null);
    public static final ConfKey CHUNK_WRITE_GROWTH_CHUNKS = reg("CHUNK_WRITE_GROWTH_CHUNKS", ConfKey.Type.INT, "48", 8, 2000, false, "Counts this many extra written chunks as pressure.", null);
    public static final ConfKey CHUNK_WRITE_SUSTAINED_SCANS = reg("CHUNK_WRITE_SUSTAINED_SCANS", ConfKey.Type.INT, "3", 1, 30, false, "Sets how many scans in a row the growth must last.", null);
    public static final ConfKey JOIN_CLINIC_ENABLED = reg("JOIN_CLINIC_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Explains why players are rejected on join.", null);
    public static final ConfKey MOD_DISABLE_ENABLED = reg("MOD_DISABLE_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Lets you disable a mod from the dashboard.", null);
    public static final ConfKey MOD_CONFIG_EDIT_ENABLED = reg("MOD_CONFIG_EDIT_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Lets you edit mod configs from the dashboard.", null);
    public static final ConfKey MOD_MUTATE_ENABLED = reg("MOD_MUTATE_ENABLED", ConfKey.Type.BOOL, "false", null, null, false, "Lets you make other mod changes from the dashboard.", null);
    public static final ConfKey WORLD_RISK_ENABLED = reg("WORLD_RISK_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Warns when a disabled mod is tied to the world.", null);
    public static final ConfKey CONFIG_AUDIT_ENABLED = reg("CONFIG_AUDIT_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Audits mod config files.", null);
    public static final ConfKey REPORT_RETENTION_COUNT = reg("REPORT_RETENTION_COUNT", ConfKey.Type.INT, "30", 1, 500, false, "Sets how many reports WatchTower keeps.", null);
    public static final ConfKey REPORT_RETENTION_DAYS = reg("REPORT_RETENTION_DAYS", ConfKey.Type.INT, "90", 0, 3650, false, "Sets how many days WatchTower keeps reports, or 0 to keep them until the count cap is reached.", null);
    public static final ConfKey MOD_HISTORY_DAYS = reg("MOD_HISTORY_DAYS", ConfKey.Type.INT, "90", 0, 3650, false, "Sets how many days WatchTower keeps mod change history, or 0 to keep entries until the list is full.", null);
    public static final ConfKey MOD_HISTORY_MAX_ENTRIES = reg("MOD_HISTORY_MAX_ENTRIES", ConfKey.Type.INT, "500", 10, 5000, false, "Sets the most mod change entries WatchTower keeps.", null);
    public static final ConfKey AUDIT_LOG_RETENTION_DAYS = reg("AUDIT_LOG_RETENTION_DAYS", ConfKey.Type.INT, "90", 0, 3650, false, "Sets how many days WatchTower keeps audit log entries, or 0 to keep them until the list is full.", null);
    public static final ConfKey AUDIT_LOG_MAX_ENTRIES = reg("AUDIT_LOG_MAX_ENTRIES", ConfKey.Type.INT, "2000", 100, 20000, false, "Sets the most audit log entries WatchTower keeps.", null);
    public static final ConfKey MOD_FORENSICS_SCAN = reg("MOD_FORENSICS_SCAN", ConfKey.Type.BOOL, "true", null, null, false, "Scans mods for forensic clues.", null);
    public static final ConfKey FORENSICS_CORRUPT_JAR_WALK = reg("FORENSICS_CORRUPT_JAR_WALK", ConfKey.Type.BOOL, "false", null, null, false, "Walks through jars looking for corruption.", null);
    public static final ConfKey FORENSICS_INDEX_ON_REPORT = reg("FORENSICS_INDEX_ON_REPORT", ConfKey.Type.BOOL, "false", null, null, false, "Rebuilds the class index during a report.", "Headless builder forces false when a state file is set.");
    public static final ConfKey FORENSICS_STDERR_PATHS = reg("FORENSICS_STDERR_PATHS", ConfKey.Type.LIST, "logs/stderr.log,logs/stderr_stream.log", null, null, false, "Lists the stderr log paths WatchTower reads, separated by commas.", null);
    public static final ConfKey CRASH_RULE_BUILTIN = reg("CRASH_RULE_BUILTIN", ConfKey.Type.BOOL, "true", null, null, false, "Uses the built-in crash rules.", null);
    public static final ConfKey ISSUE_SUPPRESSIONS = reg("ISSUE_SUPPRESSIONS", ConfKey.Type.LIST, "", null, null, false, "Lists the issue ids to hide, separated by commas.", null);
    public static final ConfKey ISSUE_SUPPRESSION_REGEX = reg("ISSUE_SUPPRESSION_REGEX", ConfKey.Type.STRING, "", null, null, false, "Hides issues whose id matches this regular expression.", null);
    public static final ConfKey ISSUE_KEEP_RESOLVED_DAYS = reg("ISSUE_KEEP_RESOLVED_DAYS", ConfKey.Type.INT, "30", null, null, false, "Sets how many days WatchTower keeps closed issues in the Issues list, or 0 to keep them until the list is full.", "Open, reviewed and muted rows are never dropped by age or the row cap. Oldest closed rows go first.");
    public static final ConfKey ISSUE_MAX_ROWS = reg("ISSUE_MAX_ROWS", ConfKey.Type.INT, "500", 50, 5000, false, "Sets the most issue rows WatchTower keeps before trimming the oldest closed rows.", null);
    public static final ConfKey ISSUES_LIVE_ENABLED = reg("ISSUES_LIVE_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Keeps the live Issues scan running.", null);
    public static final ConfKey STARTUP_PROFILE_ON_BOOT = reg("STARTUP_PROFILE_ON_BOOT", ConfKey.Type.BOOL, "true", null, null, false, "Profiles the server startup.", null);
    public static final ConfKey STARTUP_PROFILE_BOOT_DELAY_SEC = reg("STARTUP_PROFILE_BOOT_DELAY_SEC", ConfKey.Type.INT, "60", 5, null, true, "Sets how many seconds to wait after boot before profiling.", null);
    public static final ConfKey MODS_LIGHT_ON_JAR_CHANGE = reg("MODS_LIGHT_ON_JAR_CHANGE", ConfKey.Type.BOOL, "true", null, null, false, "Runs a light mod scan when a jar changes.", null);
    public static final ConfKey MODS_DEEP_ON_JAR_CHANGE = reg("MODS_DEEP_ON_JAR_CHANGE", ConfKey.Type.BOOL, "true", null, null, false, "Runs a deep mod scan when a jar changes.", null);
    public static final ConfKey MODS_DEEP_SEED_ON_BOOT = reg("MODS_DEEP_SEED_ON_BOOT", ConfKey.Type.BOOL, "true", null, null, false, "Runs one deep mod scan at boot.", null);
    public static final ConfKey MODS_DEEP_MAX_JARS_PER_WAKE = reg("MODS_DEEP_MAX_JARS_PER_WAKE", ConfKey.Type.INT, "32", 1, null, true, "Sets how many jars a deep scan reads each time it wakes.", null);
    public static final ConfKey PLAYER_AVATARS = reg("PLAYER_AVATARS", ConfKey.Type.BOOL, "false", null, null, false, "Shows player head pictures in the dashboard, fetched from crafthead.net through this server.", "Off until you turn it on in Internet use. With it off the dashboard shows initials.");
    public static final ConfKey PLAYER_DIRECTORY_POLL_SEC = reg("PLAYER_DIRECTORY_POLL_SEC", ConfKey.Type.INT, "900", 60, null, true, "Sets the seconds between checks of the player folder.", null);
    public static final ConfKey CRASH_ENRICH_ON_MTIME = reg("CRASH_ENRICH_ON_MTIME", ConfKey.Type.BOOL, "true", null, null, false, "Reads crash reports again when they change.", null);
    public static final ConfKey ACTIVITY_GAP_BACKFILL_ENABLED = reg("ACTIVITY_GAP_BACKFILL_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, "Fills gaps in the activity history from logs.", null);
    public static final ConfKey ACTIVITY_GAP_THRESHOLD_MB = reg("ACTIVITY_GAP_THRESHOLD_MB", ConfKey.Type.DOUBLE, "5", null, null, false, "Counts this many megabytes of log growth as a gap.", "Megabytes; ReportConfig turns it into bytes with a floor of 1024 bytes.");
    public static final ConfKey ACTIVITY_GAP_CHUNK_MB = reg("ACTIVITY_GAP_CHUNK_MB", ConfKey.Type.DOUBLE, "2", null, null, false, "Sets the log chunk size, in megabytes, for backfill.", "Megabytes; ReportConfig turns it into bytes with a floor of 1024 bytes.");

    // ---- Keys read outside ReportConfig.fromMap ----

    public static final ConfKey REPORT_SCHEDULE_MODE = reg("REPORT_SCHEDULE_MODE", ConfKey.Type.STRING, "wall_clock", null, null, false,
            "How scheduled reports run: off, interval or wall_clock.",
            "The code default is wall_clock and stays the default; the new-install template writes off. ReportSchedule also treats a missing mode with REPORT_INTERVAL_MINUTES present as interval.");
    public static final ConfKey REPORT_WALL_CLOCK_HOURS = reg("REPORT_WALL_CLOCK_HOURS", ConfKey.Type.LIST, "0,12", null, null, false,
            "Sets the hours of the day (0 to 23) when wall-clock reports run.", null);
    public static final ConfKey REPORT_INTERVAL_MINUTES = reg("REPORT_INTERVAL_MINUTES", ConfKey.Type.INT, "720", null, null, false,
            "Sets the minutes between reports in interval mode, where zero or less turns scheduled reports off.", null);
    public static final ConfKey PANEL = reg("PANEL", ConfKey.Type.STRING, "auto", null, null, false,
            "Sets the hosting panel, or auto to detect it.",
            "The DR and headless builders set auto when the key is absent.");
    public static final ConfKey HOST_CHOICE = reg("HOST_CHOICE", ConfKey.Type.STRING, "auto", null, null, false,
            "Sets where the server runs (a panel or a hosting provider), or auto to use what WatchTower finds.",
            "Only changes the advice WatchTower words for that setup. It never changes how the panel is detected or checked. An unknown value reads as auto.");
    public static final ConfKey LIVE_RAW_HOURS = reg("LIVE_RAW_HOURS", ConfKey.Type.INT, "24", null, null, false,
            "Sets how many hours of full-detail live charts WatchTower keeps.",
            "The clamp depends on the storage engine (LiveRawWindow.clampJson is always 24, clampSqlite is 24..336), so it stays in code and is not a ConfKeys range. Callers also test whether the key is in the file.");
    public static final ConfKey LIVE_RETENTION_HOURS = reg("LIVE_RETENTION_HOURS", ConfKey.Type.INT, "2160", 0, 8760, true,
            "Sets how many hours of live chart history WatchTower keeps, or 0 to keep history without an age limit.",
            "Copied once from the NeoForge config on first start; the conf is the only home after that.");

    public static final ConfKey STORAGE_ENGINE = reg("STORAGE_ENGINE", ConfKey.Type.STRING, "", null, null, false,
            "Chooses where records live: json or sqlite. An empty value means sqlite on a new install, and json when old JSON records are already there.", "WatchTower writes json once at start on an install that already has JSON records and no value. An unknown word logs a warning and uses json.");
    public static final ConfKey STORAGE_IMPORT = reg("STORAGE_IMPORT", ConfKey.Type.STRING, "", null, null, false,
            "Imports the JSON records into the database on the next start when set to pending.", null);
    public static final ConfKey STORAGE_EXPORT = reg("STORAGE_EXPORT", ConfKey.Type.STRING, "", null, null, false,
            "Exports the database back to JSON on the next start when set to pending.", null);
    public static final ConfKey STORAGE_RECOVERY = reg("STORAGE_RECOVERY", ConfKey.Type.STRING, "", null, null, false,
            "Chooses what happens to a broken database on start: restore, new or json.", "Any other word logs a warning.");
    public static final ConfKey STORAGE_SQLITE_ALLOW_NETWORK_FS = reg("STORAGE_SQLITE_ALLOW_NETWORK_FS", ConfKey.Type.BOOL, "false", null, null, false,
            "Lets the database sit on a network disk.", null);
    public static final ConfKey STORAGE_SQLITE_WAL_SIZE_LIMIT_MB = reg("STORAGE_SQLITE_WAL_SIZE_LIMIT_MB", ConfKey.Type.INT, "32", 1, 1024, true,
            "How large the database write-ahead file may grow, in megabytes.",
            "SqlitePragmas clamps 1..1024 when it uses the value.");
    public static final ConfKey STORAGE_SQLITE_WRITER_TIMEOUT_MS = reg("STORAGE_SQLITE_WRITER_TIMEOUT_MS", ConfKey.Type.INT, "2000", 100, 60000, true,
            "How long a database write waits before it gives up, in milliseconds.",
            "SqliteWriter.clampSubmitTimeoutMs clamps 100..60000 when it uses the value.");
    public static final ConfKey STORAGE_PRE_MIGRATE_BACKUPS_KEEP = reg("STORAGE_PRE_MIGRATE_BACKUPS_KEEP", ConfKey.Type.INT, "3", 1, 20, false,
            "How many backup copies WatchTower keeps from before a database update.",
            "WatchtowerStorage reads it on start; a value that is not a whole number from 1 to 20 logs a warning and keeps 3.");

    public static final ConfKey RULEBOOK_UPDATES = reg("RULEBOOK_UPDATES", ConfKey.Type.STRING, "on", null, null, false,
            "Turns rulebook automatic updates on or off.", null);
    public static final ConfKey RULEBOOK_PIN = reg("RULEBOOK_PIN", ConfKey.Type.STRING, "", null, null, false,
            "Pins WatchTower to one rulebook version.", null);
    public static final ConfKey RULEBOOK_SOURCE = reg("RULEBOOK_SOURCE", ConfKey.Type.STRING, "official", null, null, false,
            "Chooses where rules come from: official or builtin.", null);
    public static final ConfKey RULEBOOK_DEV_URL = reg("RULEBOOK_DEV_URL", ConfKey.Type.STRING, "", null, null, false,
            "Sets a development rulebook address, which wins over INTEL_PACK_URL.", null);
    public static final ConfKey INTEL_PACK_URL = reg("INTEL_PACK_URL", ConfKey.Type.STRING, "", null, null, false,
            "Sets the address of the older intelligence pack.",
            "When a conf repeats this key the last line wins; the old pack reader took the first.");
    public static final ConfKey DASHBOARD_ALLOWED_HOSTS = reg("DASHBOARD_ALLOWED_HOSTS", ConfKey.Type.LIST, "", null, null, false,
            "Lists extra host names the dashboard answers to, separated by commas.", "Read once when the dashboard starts.");

    public static final ConfKey SCORECARD_LOW_TPS_MINUTES_24H = reg("SCORECARD_LOW_TPS_MINUTES_24H", ConfKey.Type.INT, "5", 1, null, true,
            "Sets how many minutes of low TPS in the last 24 hours the scorecard counts as a problem.",
            "The dashboard scorecard reads it with a floor of 1 and no upper limit; bad text reads 5.");

    // Pack switches. ReportConfig.fromMap does not read these; the rule packs do. All default to on.
    public static final ConfKey BACKUP_VERIFY_ENABLED = reg("BACKUP_VERIFY_ENABLED", ConfKey.Type.BOOL, "true", null, null, false,
            "Turns the backup-verify rule pack on or off.", null);
    public static final ConfKey LOG_STALE_ENABLED = reg("LOG_STALE_ENABLED", ConfKey.Type.BOOL, "true", null, null, false,
            "Turns the stale-log rule pack on or off.", null);
    public static final ConfKey MOD_ISSUES_ENABLED = reg("MOD_ISSUES_ENABLED", ConfKey.Type.BOOL, "true", null, null, false,
            "Turns the mod-issues rule pack on or off.", null);

    // Hosting-panel overrides. PanelContext reads the conf first, then the environment variable of the same name.
    public static final ConfKey PANEL_ROOT = reg("PANEL_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the install folder of the hosting panel when WatchTower cannot find it alone.",
            "ModReportConfig also sets this when it detects a panel.");
    public static final ConfKey SYSTEMD_UNIT = reg("SYSTEMD_UNIT", ConfKey.Type.STRING, "", null, null, false,
            "Sets the name of the systemd unit that runs the server.", null);
    public static final ConfKey CRAFTY_SYSTEMD_UNIT = reg("CRAFTY_SYSTEMD_UNIT", ConfKey.Type.STRING, "", null, null, false,
            "Sets the name of the systemd unit that runs Crafty.", null);
    public static final ConfKey CRAFTY_ROOT = reg("CRAFTY_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the Crafty install folder.", null);
    public static final ConfKey BLOOM_HOST = reg("BLOOM_HOST", ConfKey.Type.STRING, "", null, null, false,
            "Sets the Bloom panel host name.", null);
    public static final ConfKey BLOOM_ROOT = reg("BLOOM_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the Bloom install folder.", null);
    public static final ConfKey PELICAN_ROOT = reg("PELICAN_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the Pelican install folder.", null);
    public static final ConfKey PTERO_ROOT = reg("PTERO_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the Pterodactyl install folder.", null);
    public static final ConfKey PUFFER_ROOT = reg("PUFFER_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the PufferPanel install folder.", null);
    public static final ConfKey MCSM_ROOT = reg("MCSM_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the MCSManager install folder.", null);
    public static final ConfKey AMP_ROOT = reg("AMP_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the AMP install folder.", null);
    public static final ConfKey MULTICRAFT_ROOT = reg("MULTICRAFT_ROOT", ConfKey.Type.PATH, "", null, null, false,
            "Sets the Multicraft install folder.", null);

    /**
     * Detector and pack switches (DetectorCheckCatalog.CHECKS and the intelligence-pack switch list) are looked up
     * by name at run time. Any name ending in _ENABLED that has no entry above is a bool that defaults to on.
     */
    private static final ConfKey ENABLED_SWITCH = reg("[A-Z][A-Z0-9_]*_ENABLED", ConfKey.Type.BOOL, "true", null, null, false, true,
            "Turns a detector or pack switch ending in _ENABLED on or off, where missing or blank means on.", null);

    /** Every key, in the order above. The last entry is the _ENABLED pattern. */
    public static final List<ConfKey> ALL = List.copyOf(REG);

    private ConfKeys() {
    }

    /** The key for a name: an exact entry first, then the _ENABLED pattern. */
    public static Optional<ConfKey> find(String name) {
        if (name == null) {
            return Optional.empty();
        }
        for (ConfKey k : ALL) {
            if (!k.pattern() && k.name().equals(name)) {
                return Optional.of(k);
            }
        }
        for (ConfKey k : ALL) {
            if (k.pattern() && k.matches(name)) {
                return Optional.of(k.forName(name));
            }
        }
        return Optional.empty();
    }
}
