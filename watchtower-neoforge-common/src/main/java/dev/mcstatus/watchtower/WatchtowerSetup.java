package dev.mcstatus.watchtower;

import dev.mcstatus.watchtower.core.storage.EngineAvailability;
import dev.mcstatus.watchtower.core.config.WatchtowerConf;
import dev.mcstatus.watchtower.core.config.ConfKeys;
import dev.mcstatus.watchtower.runtime.ModRuntime;
import dev.mcstatus.watchtower.runtime.ModRuntimeConfig;

import dev.mcstatus.watchtower.runtime.ServerContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Creates watchtower directories and optional watchtower.conf (no bash/python bundle).
 */
public final class WatchtowerSetup {

    private static volatile boolean ready;
    /** True when the last {@link #ensureUserConfig} wrote the first watchtower.conf, so this boot is a fresh install. */
    private static volatile boolean confCreatedThisBoot;
    private static volatile String message = "Not initialized";

    static final String BACKUP_CONF_SECTION = """

            # --- Backups (optional — choose folder in dashboard Backups tab) ---
            # Example Crafty: crafty-4/backups/<server-uuid>/  (timestamp .zip)
            # BACKUP_DIR=/var/opt/minecraft/crafty/crafty-4/backups
            # BACKUP_DIRS=/path/to/crafty-4/backups/<server-uuid>
            # CRAFTY_SERVER_UUID=server-uuid-from-crafty-panel
            # BACKUP_POLL_MIN=30
            # Off-disk backups (S3, panel, k8up): heartbeat file or webhook
            # BACKUP_EXTERNAL_MARKER=watchtower/backup-heartbeat.json
            # BACKUP_WEBHOOK_TOKEN=your-secret-token
            # BACKUP_SUPPRESS_LOCAL_MISSING=true
            # Set false to opt out of backup tracking (no BACKUP_* issues / Overview nudges)
            # BACKUP_TRACKING_ENABLED=true
            """;

    private WatchtowerSetup() {
    }

    public static boolean isReady() {
        return ready;
    }

    public static String getMessage() {
        return message;
    }

    /** True when this boot created watchtower.conf: a fresh install, not an upgrade. */
    public static boolean confCreatedThisBoot() {
        return confCreatedThisBoot;
    }

    public static void ensureReady(ServerContext server) throws IOException {
        Path watchtowerRoot = WatchtowerPaths.watchtowerRoot(server);
        Files.createDirectories(watchtowerRoot);
        ensureUserConfig(server);
        EngineAvailability.verify();
        if (EngineAvailability.isAvailable()) {
            ready = true;
            message = "OK";
            ModRuntime.logger().debug("Watchtower engine probe OK ({})", EngineAvailability.engineVersion());
            ModRuntime.logger().info("Watchtower ready (pure-Java engine). Reports: {}", watchtowerRoot);
        } else {
            ready = false;
            message = EngineAvailability.getFailureReason();
            ModRuntime.logger().error("Watchtower engine probe failed: {}", message, EngineAvailability.failure());
            ModRuntime.logger().error("Watchtower reports disabled: {}", message);
        }
    }

    static void ensureUserConfig(ServerContext server) throws IOException {
        Path conf = WatchtowerPaths.confPath(server);
        WatchtowerConfStore store = WatchtowerConfStore.forServerDir(server.serverDirectory());
        if (Files.isRegularFile(conf)) {
            confCreatedThisBoot = false;
            syncTomlIntoConf(store);
            return;
        }
        confCreatedThisBoot = true;
        // Through the store: under the conf lock, written atomically, and owner-only on a first-time file.
        ModRuntimeConfig runtime = ModRuntime.config();
        int tomlLookback = runtime.tomlLookbackHours();
        boolean tomlIncremental = runtime.tomlIncremental();
        int tomlRetention = runtime.tomlLiveRetentionHours();
        String defaults = buildDefaultConf(tomlLookback, tomlIncremental, tomlRetention);
        store.update(text -> text.isEmpty() ? defaults : text);
        ModRuntime.logger().info("Created default config: {}", conf);
        logSeededTomlValues(tomlLookback, tomlIncremental, tomlRetention, line -> ModRuntime.logger().info(line));
    }

    /**
     * Upsert TOML seed keys only when absent from conf text.
     * Keys: LOOKBACK_HOURS, INCREMENTAL, LIVE_RETENTION_HOURS.
     */
    static String seedTomlDefaultsIfAbsent(
            String confText,
            int lookbackHours,
            boolean incremental,
            int liveRetentionHours) {
        String updated = confText != null ? confText : "";
        Map<String, String> map = WatchtowerConf.parse(updated).present();
        if (!map.containsKey(ConfKeys.LOOKBACK_HOURS.name())) {
            updated = WatchtowerConfWriter.upsertLine(
                    updated, ConfKeys.LOOKBACK_HOURS.name(), String.valueOf(lookbackHours));
        }
        if (!map.containsKey(ConfKeys.INCREMENTAL.name())) {
            updated = WatchtowerConfWriter.upsertLine(
                    updated, ConfKeys.INCREMENTAL.name(), incremental ? "true" : "false");
        }
        if (!map.containsKey(ConfKeys.LIVE_RETENTION_HOURS.name())) {
            updated = WatchtowerConfWriter.upsertLine(
                    updated, ConfKeys.LIVE_RETENTION_HOURS.name(), String.valueOf(liveRetentionHours));
        }
        return updated;
    }

    private static void syncTomlIntoConf(WatchtowerConfStore store) throws IOException {
        // The store reads leniently; a conf that is not valid UTF-8 still stops boot here, as before, and is
        // never rewritten with replacement characters.
        store.requireDecodable();
        ModRuntimeConfig runtime = ModRuntime.config();
        moveTomlIntoConf(
                store,
                runtime.tomlLookbackHours(),
                runtime.tomlIncremental(),
                runtime.tomlLiveRetentionHours(),
                line -> ModRuntime.logger().info(line));
        warnTomlDiffers(store.currentFresh(), runtime.tomlLookbackHours(), runtime.tomlIncremental(),
                runtime.tomlLiveRetentionHours(), line -> ModRuntime.logger().warn(line));
    }

    /**
     * An upgraded server can hold an older copy of a moved setting in watchtower.conf. When the NeoForge value is
     * not the default and differs from the conf value, say once per boot that the conf wins. Nothing is written.
     */
    static List<String> warnTomlDiffers(
            WatchtowerConf conf, int lookbackHours, boolean incremental, int liveRetentionHours,
            Consumer<String> warn) {
        List<String> warned = new ArrayList<>();
        Map<String, String> present = conf.present();
        if (present.containsKey(ConfKeys.LOOKBACK_HOURS.name())
                && lookbackHours != Integer.parseInt(ConfKeys.LOOKBACK_HOURS.defaultValue())
                && lookbackHours != conf.integer(ConfKeys.LOOKBACK_HOURS)) {
            warned.add(differsLine("lookbackHours", String.valueOf(lookbackHours), ConfKeys.LOOKBACK_HOURS.name(),
                    String.valueOf(conf.integer(ConfKeys.LOOKBACK_HOURS))));
        }
        if (present.containsKey(ConfKeys.INCREMENTAL.name())
                && incremental != Boolean.parseBoolean(ConfKeys.INCREMENTAL.defaultValue())
                && incremental != conf.bool(ConfKeys.INCREMENTAL)) {
            warned.add(differsLine("incremental", String.valueOf(incremental), ConfKeys.INCREMENTAL.name(),
                    String.valueOf(conf.bool(ConfKeys.INCREMENTAL))));
        }
        if (present.containsKey(ConfKeys.LIVE_RETENTION_HOURS.name())
                && liveRetentionHours != Integer.parseInt(ConfKeys.LIVE_RETENTION_HOURS.defaultValue())
                && liveRetentionHours != conf.integer(ConfKeys.LIVE_RETENTION_HOURS)) {
            warned.add(differsLine("liveRetentionHours", String.valueOf(liveRetentionHours),
                    ConfKeys.LIVE_RETENTION_HOURS.name(), String.valueOf(conf.integer(ConfKeys.LIVE_RETENTION_HOURS))));
        }
        warned.forEach(warn);
        return warned;
    }

    private static String differsLine(String tomlName, String tomlValue, String confKey, String confValue) {
        return tomlName + " in the NeoForge config is " + tomlValue + " but watchtower.conf has " + confKey + "="
                + confValue + ". WatchTower uses watchtower.conf. Edit " + confKey + " there to change it.";
    }

    /**
     * Copies each NeoForge config value into the conf once, when the conf does not have the key yet, then logs it.
     * After that the NeoForge value is ignored. Returns the names that moved. One write, under the conf lock.
     */
    static List<String> moveTomlIntoConf(
            WatchtowerConfStore store,
            int lookbackHours,
            boolean incremental,
            int liveRetentionHours,
            Consumer<String> log) throws IOException {
        List<String> moved = new ArrayList<>();
        store.update(text -> {
            moved.clear();
            Map<String, String> present = WatchtowerConf.parse(text).present();
            if (!present.containsKey(ConfKeys.LOOKBACK_HOURS.name())) {
                moved.add("lookbackHours");
            }
            if (!present.containsKey(ConfKeys.INCREMENTAL.name())) {
                moved.add("incremental");
            }
            if (!present.containsKey(ConfKeys.LIVE_RETENTION_HOURS.name())) {
                moved.add("liveRetentionHours");
            }
            return ensureBackupSection(seedTomlDefaultsIfAbsent(text, lookbackHours, incremental, liveRetentionHours));
        });
        for (String tomlName : moved) {
            log.accept("Moved " + tomlName + " from the NeoForge config to watchtower.conf.");
        }
        return moved;
    }

    static String ensureBackupSection(String text) {
        if (text.contains("BACKUP_DIR=") || text.contains("BACKUP_DIRS=") || text.contains("# --- Backups")) {
            return text;
        }
        return text.stripTrailing() + BACKUP_CONF_SECTION;
    }

    /**
     * A fresh conf is seeded from the NeoForge config. When a value differs from the key default the admin changed
     * it there, so say where it lives now. A default value prints nothing. Returns the names logged.
     */
    static List<String> logSeededTomlValues(
            int lookbackHours, boolean incremental, int liveRetentionHours, Consumer<String> log) {
        List<String> moved = new ArrayList<>();
        if (lookbackHours != Integer.parseInt(ConfKeys.LOOKBACK_HOURS.defaultValue())) {
            moved.add("lookbackHours");
        }
        if (incremental != Boolean.parseBoolean(ConfKeys.INCREMENTAL.defaultValue())) {
            moved.add("incremental");
        }
        if (liveRetentionHours != Integer.parseInt(ConfKeys.LIVE_RETENTION_HOURS.defaultValue())) {
            moved.add("liveRetentionHours");
        }
        for (String tomlName : moved) {
            log.accept("Moved " + tomlName + " from the NeoForge config to watchtower.conf.");
        }
        return moved;
    }

    private static String buildDefaultConf(int lookback, boolean incremental, int liveRetention) {
        return String.format(Locale.ROOT, """
                # Watchtower configuration (auto-created; safe to edit)
                LOOKBACK_HOURS=%d
                LIVE_RETENTION_HOURS=%d
                INCREMENTAL=%s
                REPORT_SCHEDULE_MODE=off
                REPORT_WALL_CLOCK_HOURS=0,12
                REPORT_INTERVAL_MINUTES=720
                ISSUES_LIVE_ENABLED=true
                STARTUP_PROFILE_ON_BOOT=true
                CRASH_ENRICH_ON_MTIME=true
                MODS_LIGHT_ON_JAR_CHANGE=true
                MOD_JAR_DRIFT_ENABLED=true
                CLIENT_ON_SERVER_ISSUES_ENABLED=true
                EXTERNAL_KILL_DETECT_ENABLED=true
                RESTART_HYGIENE_ENABLED=true
                SILENT_FAIL_DETECT_ENABLED=true
                WORLD_PRESSURE_ENABLED=true
                # Published analysis pack. Leave blank to keep the pack that shipped with this mod.
                # Developer override. Still needs a valid signature.
                INTEL_PACK_URL=
                # Rulebook updates. on checks once a day, after setup is finished. off keeps the copy in the jar.
                RULEBOOK_UPDATES=on
                RULEBOOK_PIN=
                RULEBOOK_SOURCE=official
                # Developer override. Still needs a valid signature. Leave blank on a normal server.
                # RULEBOOK_DEV_URL=
                MOD_DISABLE_ENABLED=true
                WORLD_RISK_ENABLED=true
                BACKUP_VERIFY_AUTO=true
                BACKUP_VERIFY_DEFER_WHEN_PLAYERS=true
                BACKUP_VERIFY_MAX_MSPT=40
                BACKUP_TEST_RESTORE_ENABLED=true
                MODS_DEEP_ON_JAR_CHANGE=true
                MODS_DEEP_SEED_ON_BOOT=true
                MODS_DEEP_MAX_JARS_PER_WAKE=32
                ACTIVITY_GAP_BACKFILL_ENABLED=true
                ACTIVITY_GAP_THRESHOLD_MB=5
                ACTIVITY_GAP_CHUNK_MB=2
                PLAYER_DIRECTORY_POLL_SEC=900
                PANEL=auto
                # Panel override keys (if auto fails): CRAFTY_APP, PTERO_ROOT, PELICAN_ROOT,
                # PUFFER_ROOT, MCSM_ROOT, AMP_ROOT, MULTICRAFT_ROOT, PANEL_ROOT, SYSTEMD_UNIT
                JAVA_PATTERN=forge|neoforge|fabric|minecraft.*jar|unix_args
                DISK_WARN_PCT=85
                MEM_WARN_AVAIL_GB=2
                LOG_STALE_MINUTES=15
                CANT_KEEP_UP_WARN=5
                MSPT_WARN=50
                TPS_WARN=18
                CPU_THROTTLE_PCT=95
                TICK_LAG_THROTTLE_MS=5000
                L1_ROLLUP_ENABLED=true
                L1_RETENTION_DAYS=90
                DISK_JUMP_PCT=5
                DISK_JUMP_GB=10
                RSS_HEAP_RATIO_WARN=1.25
                OPS_POLL_SEC=60
                OPS_LOG_SCAN_SEC=60
                REPORT_RETENTION_COUNT=30
                REPORT_RETENTION_DAYS=90
                LAG_INCIDENT_ENABLED=true
                LAG_INCIDENT_COOLDOWN_SEC=180
                INCIDENT_MAX_FILES=50
                LOG_GZIP_COUNT=12
                BACKUP_WARN_DAYS=7
                BACKUP_STALE_HOURS=24
                BACKUP_POLL_MIN=0
                # Opt-in Modrinth side lookup (SHA-512 hashes only; off by default)
                # MODRINTH_LOOKUP=false
                # Legacy meta-only flag (reports never call Modrinth; dedicated scan owns network)
                # MODRINTH_LOOKUP_ON_REPORT=false
                # MODRINTH_AUTO_SCAN_ON_MOD_CHANGES=false
                # MODRINTH_RATE_LIMIT=5
                # Mod forensics toolbox (1.0.17) — master on; zip walk / index-on-report off by default
                # MOD_FORENSICS_SCAN=true
                # FORENSICS_CORRUPT_JAR_WALK=false
                # FORENSICS_INDEX_ON_REPORT=false
                # FORENSICS_STDERR_PATHS=logs/stderr.log,logs/stderr_stream.log
                # Crash rules
                # CRASH_RULE_BUILTIN=true
                # ISSUE_SUPPRESSIONS=CLIENT_ON_SERVER
                # ISSUE_SUPPRESSION_REGEX=
                """, lookback, liveRetention, incremental ? "true" : "false") + BACKUP_CONF_SECTION;
    }
}
