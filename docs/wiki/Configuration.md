# Configuration

This page covers the settings you can change and which file holds each one. It is for server owners who want to move a port, tune a warning level or switch a check off.

Most settings live in **Settings** in the dashboard. A few live in files on disk.

---

## Where settings live

| Where | Restart needed? | How to edit |
|-------|-----------------|-------------|
| **Settings** (in the sidebar) | No | The dashboard |
| `watchtower/watchtower.conf` | No | **Settings**, or a text editor |
| `config/watchtower-server.toml` | Yes | A text editor only |

Warning levels, backups and the switch for each check are in `watchtower.conf`. The dashboard port, the bind address and the live chart speed are in `config/watchtower-server.toml`. Restart Minecraft after you edit the TOML file.

Three settings used to live only in the NeoForge config: `lookbackHours`, `incremental` and `liveRetentionHours`. On boot, WatchTower copies each one into `watchtower.conf` once, if `watchtower.conf` does not have it yet. After that it uses `watchtower.conf` and ignores the NeoForge value. If the NeoForge value is not the default and differs from the one in `watchtower.conf`, the log gets one warning per boot, for example: `lookbackHours in the NeoForge config is 48 but watchtower.conf has LOOKBACK_HOURS=24. WatchTower uses watchtower.conf. Edit LOOKBACK_HOURS there to change it.` The warning changes nothing on disk.

---

## Settings in the dashboard

Open **Settings**, change a field and select **Save Changes**. A link such as `?tab=settings&panel=monitoring` opens one panel directly. The panel ids are `general`, `appearance`, `monitoring`, `backups`, `storage`, `data_kept`, `internet`, `alerts`, `security`, `integrations`, `accounts`, `audit` and `about`.

| Panel | What you can do |
|-------|-----------------|
| **General** | See the server name and port, set the lookback window, turn the metrics banner on or off |
| **Appearance** | Pick a theme, an accent colour and a font, and choose the time zone the dashboard shows. The fonts are WatchTower (the default), your system font, Atkinson Hyperlegible for low vision and OpenDyslexic. They ship inside the mod, so nothing is fetched from the internet. Below the font are three display rows: **Line spacing** (Normal or Roomy), **Motion** (follow your computer, or Reduce motion so numbers, pages and bars appear without moving) and **Row height** (Comfortable or Compact). Each account keeps its own choices |
| **Monitoring** | Set the TPS and MSPT warning levels, turn individual checks off, set the Ops scan cadence, and check for rulebook updates |
| **Backups** | Choose which folders count as backups and how old a backup can be before WatchTower flags it |
| **Storage** | Switch between JSON files and the database ([[Switching-Storage-Engines]]) |
| **Data kept** | See disk space used by each dataset and choose retention days (including Keep until full) and max row caps with removal previews before lowering limits |
| **Internet use** | Turn each outbound call on or off ([[Internet-Use]]) |
| **Alerts** | Set disk and chunk-saving warning levels |
| **Security & 2FA** | Change your password and turn two-factor authentication on or off ([[Security-and-Access]]) |
| **Integrations** | Turn Modrinth lookups on or off and set how Spark captures a profile when the server lags |
| **Accounts** | Owner only: add people, change roles, reset passwords ([[Accounts-And-Audit-Log]]) |
| **Audit Log** | Owner and admin: see who changed what |
| **About** | Three cards: WatchTower, Rulebook (each with its own **Check now**) and This server. Relaunch the setup wizard here |

Ticks per second (TPS) and milliseconds per tick (MSPT) are the two numbers the warning levels use.

The dashboard time zone is saved in your browser only. It changes how times look on **Insights** and **Overview**. It does not change any file on the server.

---

## Settings that need a restart

These live in `config/watchtower-server.toml`.

| Setting | What it controls | Default |
|---------|------------------|---------|
| `dashboardPort` | The dashboard port | `8787` |
| `dashboardBindHost` | The address the dashboard listens on. `127.0.0.1` answers on the server only, so you reach it through an SSH tunnel. Set `0.0.0.0` to answer on every network card, which a hosting panel's port mapping usually needs. Keep the port behind a tunnel or firewall | `127.0.0.1` |
| `liveSampleIntervalSeconds` | How often live metrics are recorded | `1` |
| `commandPermissionLevel` | The lowest OP level that can run `/watchtower` commands | `2` |
| `sampleIntervalSeconds` | How often the quick TPS and lag snapshot is saved | `60` |

The chart history length is `LIVE_RETENTION_HOURS` in `watchtower/watchtower.conf`. WatchTower copies the old `liveRetentionHours` value from the TOML file into `watchtower.conf` once, at boot, and ignores the TOML value after that.

---

## Timing settings

These decide how fresh each layer of data is. [[Understanding-Data-Sources]] explains the layers.

| What | Key | File | Default |
|------|-----|------|---------|
| Live chart sample rate | `liveSampleIntervalSeconds` | `config/watchtower-server.toml` | 1 second |
| Ops scan cadence | `OPS_POLL_SEC` | `watchtower.conf`, or **Settings → Monitoring** | 60 seconds |
| Log scan cadence | `OPS_LOG_SCAN_SEC` | `watchtower.conf`, or **Settings → Monitoring** | 60 seconds |
| Activity gap backfill | `ACTIVITY_GAP_*` | `watchtower.conf` | on |
| Deep mod scans | `MODS_DEEP_*` | `watchtower.conf` | on |
| Scheduled report | `REPORT_SCHEDULE_MODE` | `watchtower.conf` | `off` on a new install |

The scheduled report is an older feature. A new install has it off, and nothing in the dashboard needs it. `/watchtower schedule` changes it from the console ([[Commands]]).

---

## Allowed host names

The dashboard answers only requests addressed to a name it knows. It knows `localhost`, `127.0.0.1`, `[::1]`, the bind address, the server's own machine name and the IP address of every network card. Any other name gets a `421` answer with the text "Unknown host name. Add it to DASHBOARD_ALLOWED_HOSTS in watchtower.conf."

If you reach the dashboard through a DNS name, or through a proxy that passes the original `Host` name along, add that name to `watchtower/watchtower.conf` as a comma-separated list:

```
DASHBOARD_ALLOWED_HOSTS=panel.example.com,status.example.com
```

Write names only, without `http://` and without a port. Case does not matter. WatchTower reads the key when the dashboard starts, so restart Minecraft after you change it. You do not need the key for `localhost`, the server's IP address or an SSH tunnel.

---

## First sign-in

A new install has one login, `watchtower`, with the password in `watchtower/first-password.txt`. WatchTower makes you choose a new password the first time you sign in. See [[Security-and-Access]].

---

## Internet switches

Every call to another site is off on a fresh install. Each has its own key in `watchtower/watchtower.conf` and a switch in **Settings → Internet use**. The calls, their addresses and their keys are on [[Internet-Use]]. One of them, `MOD_MUTATE_ENABLED`, defaults to `false`. It lets the dashboard download a mod jar, and only when an account with permission asks for it.

The cloud backup check has its own keys: `BACKUP_CLOUD_CHECK_ENABLED` (the switch above, off by default), `BACKUP_S3_ENABLED`, `BACKUP_S3_ENDPOINT`, `BACKUP_S3_REGION`, `BACKUP_S3_BUCKET`, `BACKUP_S3_PREFIX`, `BACKUP_S3_ACCESS_KEY` and `BACKUP_S3_SECRET_KEY`. The two key values are secrets. They are written to the conf, hidden in a support pack and never returned by the dashboard.

---

## Storage

New installs keep their records in a database file. A server that already had JSON files stays on them until the owner moves it. Only one engine runs at a time. See [[Storage-Engine]] to decide and [[Switching-Storage-Engines]] to switch.

| Key | Default | Meaning |
|-----|---------|---------|
| `STORAGE_ENGINE` | empty, which means `json` | `json` or `sqlite`. Any other value is ignored with a log line, and WatchTower uses the JSON files. |

WatchTower reads the storage keys at startup, so a change needs a restart. The dashboard sets `STORAGE_IMPORT` and `STORAGE_EXPORT` when you switch, acts on them at the next restart and clears them. Do not set them by hand. `STORAGE_RECOVERY` (`restore`, `new` or `json`) is for a database with a problem. The other `STORAGE_*` keys and `LIVE_RAW_HOURS` are in the table at the end of this page.

---

## Weekly digest settings

The weekly digest is a local summary on **Insights** (the **Digest** tab), with a short teaser on **Overview**. All three keys are in `watchtower/watchtower.conf`.

| Key | Default | Meaning |
|-----|---------|---------|
| `WEEKLY_DIGEST_ENABLED` | `true` | `false` stops automatic and manual digests |
| `WEEKLY_DIGEST_INTERVAL_DAYS` | `7` | Days between automatic digests |
| `WEEKLY_DIGEST_HISTORY_MAX` | `8` | How many digests WatchTower keeps, newest first |

Digests are kept in `watchtower/ops-cache.json`. See [[Insights]] for what the digest shows.

---

## Check switches

Each check has an `..._ENABLED` key in `watchtower/watchtower.conf`. The table at the end of this page lists the defaults. Every check only reads and advises. None changes your mods or your world.

- `MOD_JAR_DRIFT_ENABLED` raises an issue when a jar changes without a version change. See [[Mods]].
- `CLIENT_ON_SERVER_ISSUES_ENABLED` raises an issue for jars that look client-only. See [[Issues]].
- `EXTERNAL_KILL_DETECT_ENABLED` tells an operating-system out-of-memory kill from a panel force-kill after an abrupt stop. See [[Crashes]].
- `RESTART_HYGIENE_ENABLED` suggests a maintenance restart from long uptime and rising garbage-collection time. It never starts or schedules a restart. See [[Dashboard-Overview]].
- `SILENT_FAIL_DETECT_ENABLED` raises issues for script and datapack failures that never crash the server. See [[Script-Failed-Silently]].
- `WORLD_PRESSURE_ENABLED` counts entities and chunks per dimension. The count interval is `liveWorldCensusIntervalSeconds` in `config/watchtower-server.toml`. See [[World-Pressure]].
- `JOIN_CLINIC_ENABLED` explains join failures. See [[Join-Clinic]].
- `WORLD_RISK_ENABLED` warns when a disabled mod still looks tied to the world.

---

## All settings in watchtower.conf

The generated table below lists every key WatchTower reads from `watchtower/watchtower.conf`. WatchTower builds it from the code.

<!-- conf-keys:start -->

Generated from WatchTower 1.0.0-beta.24.

| Key | Type | Default | Range | What it does |
|-----|------|---------|-------|--------------|
| `ACTIVITY_GAP_BACKFILL_ENABLED` | bool | `true` |  | Fills gaps in the activity history from logs. |
| `ACTIVITY_GAP_CHUNK_MB` | double | `2` |  | Sets the log chunk size, in megabytes, for backfill. |
| `ACTIVITY_GAP_THRESHOLD_MB` | double | `5` |  | Counts this many megabytes of log growth as a gap. |
| `AMP_ROOT` | path | (empty) |  | Sets the AMP install folder. |
| `AUDIT_LOG_MAX_ENTRIES` | int | `2000` | 100 to 20000 | Sets the most audit log entries WatchTower keeps. |
| `AUDIT_LOG_RETENTION_DAYS` | int | `90` | 0 to 3650 | Sets how many days WatchTower keeps audit log entries, or 0 to keep them until the list is full. |
| `BACKUP_CLOUD_CHECK_ENABLED` | bool | `false` |  | Turns on the read-only check of cloud backup storage, which sends list requests to the storage address you set and nothing else. |
| `BACKUP_DIR` | path | (empty) |  | Sets the first folder WatchTower checks for backups. |
| `BACKUP_DIRS` | list | (empty) |  | Lists the folders WatchTower checks for backups, separated by commas. |
| `BACKUP_EXTERNAL_MARKER` | path | `watchtower/backup-heartbeat.json` |  | Sets the path of the heartbeat file an outside backup tool writes. |
| `BACKUP_POLL_MIN` | int | `0` |  | Sets the minutes between backup checks, where 0 turns them off. |
| `BACKUP_RUNNING_MAX_HOURS` | int | `12` | 1 to 720 (clamped on read) | Marks a backup that has been running longer than this many hours as possibly stuck. |
| `BACKUP_S3_ACCESS_KEY` | string | (empty) |  | Sets the access key the check signs with, which is a secret. |
| `BACKUP_S3_BUCKET` | string | (empty) |  | Sets the bucket the check lists. |
| `BACKUP_S3_ENABLED` | bool | `false` |  | Turns on the check of one S3 style bucket, once the cloud check above is on. |
| `BACKUP_S3_ENDPOINT` | string | (empty) |  | Sets the address of the S3 style storage service, as a host name with no https:// in front. |
| `BACKUP_S3_PREFIX` | string | (empty) |  | Sets the folder inside the bucket that holds the backups, or blank for the whole bucket. |
| `BACKUP_S3_REGION` | string | `us-east-1` |  | Sets the region name the storage service uses to sign requests. |
| `BACKUP_S3_SECRET_KEY` | string | (empty) |  | Sets the secret key the check signs with, which is a secret. |
| `BACKUP_STALE_HOURS` | int | `24` | 1 to 720 (clamped on read) | Counts the newest backup as stale after this many hours. |
| `BACKUP_SUPPRESS_LOCAL_MISSING` | bool | `true` |  | Hides the missing-local-backup warning when external tracking is on. |
| `BACKUP_TEST_RESTORE_ENABLED` | bool | `true` |  | Lets WatchTower run test restores of backups. |
| `BACKUP_TRACKING_ENABLED` | bool | `true` |  | Turns backup tracking on or off. |
| `BACKUP_VERIFY_AUTO` | bool | `true` |  | Verifies backups automatically. |
| `BACKUP_VERIFY_DEFER_WHEN_PLAYERS` | bool | `true` |  | Waits for an empty server before verifying a backup. |
| `BACKUP_VERIFY_ENABLED` | bool | `true` |  | Turns the backup-verify rule pack on or off. |
| `BACKUP_VERIFY_MAX_MSPT` | int | `40` |  | Skips backup verifying while MSPT is above this number. |
| `BACKUP_VERIFY_WARN_FILES` | int | `50000` | 1000 to 10000000 (clamped on read) | Asks before checking a backup that holds more than this many files. |
| `BACKUP_WARN_DAYS` | int | `7` |  | Warns when no backup is newer than this many days. |
| `BACKUP_WEBHOOK_TOKEN` | string | (empty) |  | Sets the token the backup webhook needs, which is a secret. |
| `BASELINE_AUTO_CAPTURE` | bool | `true` |  | Captures a performance baseline automatically. |
| `BASELINE_REGRESSION_THRESHOLD_PCT` | double | `10` | 1 to 100 | Percent worse than your saved healthy baseline before WatchTower marks performance as slower than the baseline. No Desk page shows this comparison yet, and it does not raise an issue. Held to 1 to 100. |
| `BLOOM_HOST` | string | (empty) |  | Sets the Bloom panel host name. |
| `BLOOM_ROOT` | path | (empty) |  | Sets the Bloom install folder. |
| `CANT_KEEP_UP_WARN` | int | `5` |  | Warns when this many "can't keep up" log lines appear. |
| `CHUNKY_DEGRADED_CPS` | double | `5` |  | Counts Chunky as degraded below this many chunks per second. |
| `CHUNKY_STALL_MINUTES` | int | `10` |  | Counts a Chunky run as stalled after this many minutes without progress. |
| `CHUNK_GEN_FAIL_THRESHOLD` | int | `3` |  | Raises an issue after this many chunk generation failures. |
| `CHUNK_GEN_FAIL_WINDOW_MIN` | int | `30` |  | Sets the window, in minutes, in which failed chunk generations are counted. |
| `CHUNK_WRITE_GROWTH_CHUNKS` | int | `48` | 8 to 2000 | Counts this many extra written chunks as pressure. |
| `CHUNK_WRITE_PRESSURE_ENABLED` | bool | `true` |  | Watches chunk write growth. |
| `CHUNK_WRITE_SUSTAINED_SCANS` | int | `3` | 1 to 30 | Sets how many scans in a row the growth must last. |
| `CLIENT_ON_SERVER_ISSUES_ENABLED` | bool | `true` |  | Flags client-only mods on the server. |
| `CONFIG_AUDIT_ENABLED` | bool | `true` |  | Audits mod config files. |
| `CPU_DISPLAY` | string | `auto` |  | Chooses which CPU number the dashboard shows: auto, panel, quota or host. |
| `CPU_SAMPLE_INTERVAL_MS` | int | `200` |  | Sets the pause between the two CPU samples, in milliseconds. |
| `CPU_THROTTLE_PCT` | double | `95` |  | Counts the CPU as throttled above this percent. |
| `CRAFTY_API_TOKEN` | string | (empty) |  | Sets the Crafty API token, which is a secret. |
| `CRAFTY_APP` | path | (empty) |  | Sets the Crafty install folder when WatchTower cannot find it. |
| `CRAFTY_ROOT` | path | (empty) |  | Sets the Crafty install folder. |
| `CRAFTY_SERVER_UUID` | string | (empty) |  | Sets the id of the Crafty server to watch. |
| `CRAFTY_SYSTEMD_UNIT` | string | (empty) |  | Sets the name of the systemd unit that runs Crafty. |
| `CRAFTY_URL` | string | (empty) |  | Sets the address of the Crafty API. |
| `CRASH_ENRICH_ON_MTIME` | bool | `true` |  | Reads crash reports again when they change. |
| `CRASH_RULE_BUILTIN` | bool | `true` |  | Uses the built-in crash rules. |
| `DASHBOARD_ALLOWED_HOSTS` | list | (empty) |  | Lists extra host names the dashboard answers to, separated by commas. |
| `DIMENSION_STORAGE_SCAN` | bool | `true` |  | Measures world size per dimension. |
| `DISK_FILL_LOOKBACK_HOURS` | int | `24` |  | Sets how many hours of history the fill forecast uses. |
| `DISK_FILL_MIN_SPAN_HOURS` | int | `6` |  | Sets the fewest hours of history a forecast needs. |
| `DISK_FILL_OUTLIER_GB` | double | `5` |  | Ignores jumps larger than this many gigabytes in the forecast. |
| `DISK_FILL_WARN_DAYS` | int | `14` | 1 to 365 | Warns when the disk would fill within this many days. |
| `DISK_IO_LATENCY_WARN_MS` | double | `50` | 1 to 5000 | Warns when a disk write takes longer than this many milliseconds. |
| `DISK_IO_PROBE_ENABLED` | bool | `true` |  | Measures disk write speed. |
| `DISK_JUMP_GB` | double | `10` |  | Raises an issue when disk use jumps by this many gigabytes. |
| `DISK_JUMP_PCT` | double | `5` |  | Raises an issue when disk use jumps by this many percent. |
| `DISK_WARN_PCT` | int | `85` | 50 to 99 | Warns when the disk is fuller than this percent. |
| `ERROR_IGNORE_PATTERNS` | string | (empty) |  | Log lines that match these pipe-separated, case-insensitive patterns are not counted as errors. |
| `EXTERNAL_KILL_DETECT_ENABLED` | bool | `true` |  | Detects when something outside kills the server. |
| `FORENSICS_CORRUPT_JAR_WALK` | bool | `false` |  | Walks through jars looking for corruption. |
| `FORENSICS_INDEX_ON_REPORT` | bool | `false` |  | Rebuilds the class index during a report. |
| `FORENSICS_STDERR_PATHS` | list | `logs/stderr.log,logs/stderr_stream.log` |  | Lists the stderr log paths WatchTower reads, separated by commas. |
| `HOST_CHOICE` | string | `auto` |  | Sets where the server runs (a panel or a hosting provider), or auto to use what WatchTower finds. |
| `INCIDENT_MAX_FILES` | int | `50` | 5 to 500 | Sets how many incident files WatchTower keeps. |
| `INCIDENT_STORY_ENABLED` | bool | `true` |  | Builds incident stories. |
| `INCIDENT_STORY_LOOKBACK_HOURS` | int | `48` |  | Sets how many hours of history WatchTower scans for stories. |
| `INCIDENT_STORY_MAX` | int | `10` | 1 to 100 | Sets how many stories WatchTower keeps. |
| `INCIDENT_STORY_WINDOW_MIN` | int | `30` |  | Sets how many minutes of events join into one story. |
| `INCREMENTAL` | bool | `true` |  | Reports only cover what is new since the last one. |
| `INTEL_PACK_URL` | string | (empty) |  | Sets the address of the older intelligence pack. |
| `ISSUES_LIVE_ENABLED` | bool | `true` |  | Keeps the live Issues scan running. |
| `ISSUE_KEEP_RESOLVED_DAYS` | int | `30` |  | Sets how many days WatchTower keeps closed issues in the Issues list, or 0 to keep them until the list is full. |
| `ISSUE_MAX_ROWS` | int | `500` | 50 to 5000 | Sets the most issue rows WatchTower keeps before trimming the oldest closed rows. |
| `ISSUE_SUPPRESSIONS` | list | (empty) |  | Lists the issue ids to hide, separated by commas. |
| `ISSUE_SUPPRESSION_REGEX` | string | (empty) |  | Hides issues whose id matches this regular expression. |
| `JAVA_PATTERN` | string | `forge\|neoforge\|fabric\|minecraft` |  | Sets the text WatchTower matches to find the server Java process. |
| `JOIN_CLINIC_ENABLED` | bool | `true` |  | Explains why players are rejected on join. |
| `L1_RETENTION_DAYS` | int | `90` | 0 to 3650 | Sets how many days of roll-ups WatchTower keeps, or 0 to keep them without an age limit. |
| `L1_ROLLUP_ENABLED` | bool | `true` |  | Keeps hourly roll-ups of live metrics. |
| `LAG_INCIDENT_COOLDOWN_SEC` | int | `180` |  | Sets the least seconds between two lag incidents. |
| `LAG_INCIDENT_ENABLED` | bool | `true` |  | Records lag incidents. |
| `LIVE_RAW_HOURS` | int | `24` |  | Sets how many hours of full-detail live charts WatchTower keeps. |
| `LIVE_RETENTION_HOURS` | int | `2160` | 0 to 8760 (clamped on read) | Sets how many hours of live chart history WatchTower keeps, or 0 to keep history without an age limit. |
| `LOG_GZIP_COUNT` | int | `12` |  | How many rotated .gz logs a scan reads. |
| `LOG_STALE_ENABLED` | bool | `true` |  | Turns the stale-log rule pack on or off. |
| `LOG_STALE_MINUTES` | int | `15` |  | Counts the log as stale after this many minutes of silence. |
| `LOOKBACK_HOURS` | int | `24` | 1 to 720 (clamped on read) | How many hours back a report looks. |
| `MCSM_ROOT` | path | (empty) |  | Sets the MCSManager install folder. |
| `MEM_WARN_AVAIL_GB` | double | `2` |  | Warns when free memory falls below this many gigabytes. |
| `METRICS_CONTEXT_BANNER` | bool | `true` |  | Shows the banner about metrics on hosted servers. |
| `MODRINTH_AUTO_SCAN_ON_MOD_CHANGES` | bool | `false` |  | Looks up mods on Modrinth when the mod list changes. |
| `MODRINTH_LOOKUP` | bool | `false` |  | Lets WatchTower look up mods on Modrinth. |
| `MODRINTH_LOOKUP_ON_REPORT` | bool | `false` |  | Looks up mods on Modrinth while a report runs. |
| `MODRINTH_RATE_LIMIT` | int | `5` |  | Sets how many Modrinth requests WatchTower sends per rate window. |
| `MODS_DEEP_MAX_JARS_PER_WAKE` | int | `32` | 1 or more (clamped on read) | Sets how many jars a deep scan reads each time it wakes. |
| `MODS_DEEP_ON_JAR_CHANGE` | bool | `true` |  | Runs a deep mod scan when a jar changes. |
| `MODS_DEEP_SEED_ON_BOOT` | bool | `true` |  | Runs one deep mod scan at boot. |
| `MODS_LIGHT_ON_JAR_CHANGE` | bool | `true` |  | Runs a light mod scan when a jar changes. |
| `MOD_CONFIG_EDIT_ENABLED` | bool | `true` |  | Lets you edit mod configs from the dashboard. |
| `MOD_DISABLE_ENABLED` | bool | `true` |  | Lets you disable a mod from the dashboard. |
| `MOD_FORENSICS_SCAN` | bool | `true` |  | Scans mods for forensic clues. |
| `MOD_HISTORY_DAYS` | int | `90` | 0 to 3650 | Sets how many days WatchTower keeps mod change history, or 0 to keep entries until the list is full. |
| `MOD_HISTORY_MAX_ENTRIES` | int | `500` | 10 to 5000 | Sets the most mod change entries WatchTower keeps. |
| `MOD_ISSUES_ENABLED` | bool | `true` |  | Turns the mod-issues rule pack on or off. |
| `MOD_JAR_DRIFT_ENABLED` | bool | `true` |  | Raises an issue when a jar changes under the same name. |
| `MOD_MUTATE_ENABLED` | bool | `false` |  | Lets you make other mod changes from the dashboard. |
| `MOD_SIDE_SCAN` | bool | `false` |  | Turns on the deeper jar scan that tells client-only from server-only mods. Even when this is off, WatchTower reads the file names inside the jar of any mod it would call likely removable, to spot mods that add blocks or items (read-only, nothing is changed). |
| `MOD_SIDE_SCAN_MAX_JARS` | int | `50` |  | Sets how many jars one side scan reads at most. |
| `MSPT_WARN` | double | `50` | 1 to 500 | Warns when a tick takes longer than this many milliseconds. |
| `MULTICRAFT_ROOT` | path | (empty) |  | Sets the Multicraft install folder. |
| `OPS_LOG_SCAN_SEC` | int | `60` | 15 to 3600 | Sets the seconds between log scans. |
| `OPS_POLL_SEC` | int | `60` | 15 to 3600 | Sets the seconds between ops scans. |
| `PANEL` | string | `auto` |  | Sets the hosting panel, or auto to detect it. |
| `PANEL_ROOT` | path | (empty) |  | Sets the install folder of the hosting panel when WatchTower cannot find it alone. |
| `PELICAN_ROOT` | path | (empty) |  | Sets the Pelican install folder. |
| `PLAYER_AVATARS` | bool | `false` |  | Shows player head pictures in the dashboard, fetched from crafthead.net through this server. |
| `PLAYER_DIRECTORY_POLL_SEC` | int | `900` | 60 or more (clamped on read) | Sets the seconds between checks of the player folder. |
| `PLAYER_HISTORY_DAYS` | int | `90` | 0 to 365 (clamped on read) | How many days WatchTower keeps each player's join and leave times, with their names, or 0 to keep them until the list is full. |
| `PLAYER_HISTORY_MAX_ROWS` | int | `25000` | 100 to 250000 | Sets the most player session rows WatchTower keeps. |
| `PTERO_ROOT` | path | (empty) |  | Sets the Pterodactyl install folder. |
| `PUFFER_ROOT` | path | (empty) |  | Sets the PufferPanel install folder. |
| `RCON_ENTITY_POLL` | bool | `false` |  | Turns on reading entity counts over RCON. |
| `RCON_HOST` | string | `127.0.0.1` |  | Sets the host name WatchTower uses to reach RCON. |
| `RCON_PASSWORD` | string | (empty) |  | Sets the RCON password, which is a secret. |
| `RCON_PORT` | int | `25575` |  | Sets the port WatchTower uses to reach RCON. |
| `RCON_TPS_COMMAND` | string | `neoforge tps` |  | Sets the command WatchTower sends over RCON to read TPS. |
| `REPORT_INTERVAL_MINUTES` | int | `720` |  | Sets the minutes between reports in interval mode, where zero or less turns scheduled reports off. |
| `REPORT_RETENTION_COUNT` | int | `30` | 1 to 500 | Sets how many reports WatchTower keeps. |
| `REPORT_RETENTION_DAYS` | int | `90` | 0 to 3650 | Sets how many days WatchTower keeps reports, or 0 to keep them until the count cap is reached. |
| `REPORT_SCHEDULE_MODE` | string | `wall_clock` |  | How scheduled reports run: off, interval or wall_clock. |
| `REPORT_WALL_CLOCK_HOURS` | list | `0,12` |  | Sets the hours of the day (0 to 23) when wall-clock reports run. |
| `RESTART_HYGIENE_ENABLED` | bool | `true` |  | Warns when a long uptime comes with rising GC. |
| `RSS_HEAP_RATIO_WARN` | double | `1.25` |  | Warns when process memory is this many times the heap size. |
| `RULEBOOK_DEV_URL` | string | (empty) |  | Sets a development rulebook address, which wins over INTEL_PACK_URL. |
| `RULEBOOK_PIN` | string | (empty) |  | Pins WatchTower to one rulebook version. |
| `RULEBOOK_SOURCE` | string | `official` |  | Chooses where rules come from: official or builtin. |
| `RULEBOOK_UPDATES` | string | `on` |  | Turns rulebook automatic updates on or off. |
| `SCORECARD_LOW_TPS_MINUTES_24H` | int | `5` | 1 or more (clamped on read) | Sets how many minutes of low TPS in the last 24 hours the scorecard counts as a problem. |
| `SILENT_FAIL_DETECT_ENABLED` | bool | `true` |  | Finds scripts and datapacks that fail silently. |
| `SOFT_HANG_COOLDOWN_MIN` | int | `15` |  | Sets the least minutes between two freeze reports. |
| `SOFT_HANG_ENABLED` | bool | `true` |  | Detects a frozen server. |
| `SOFT_HANG_SECONDS` | int | `90` |  | Counts the server as frozen after this many seconds without a tick. |
| `SOFT_HANG_THREAD_DUMP` | bool | `false` |  | Takes a thread dump when the server is frozen. |
| `SPARK_AUTO_CAPTURE_COOLDOWN_SEC` | int | `900` | 60 to 86400 | Sets the least seconds between two automatic captures. |
| `SPARK_AUTO_CAPTURE_COPY_TO_UPLOAD` | bool | `true` |  | Copies captures into the upload folder. |
| `SPARK_AUTO_CAPTURE_ON_LAG` | bool | `false` |  | Captures a Spark profile when the server lags. |
| `SPARK_AUTO_CAPTURE_WINDOW_SEC` | int | `45` | 5 to 300 | Sets how many seconds an automatic capture lasts. |
| `SPARK_BYTEBIN_IMPORT` | bool | `false` |  | Lets WatchTower fetch a Spark profile from a pasted Spark link. |
| `SPARK_ENABLED` | bool | `true` |  | Lets WatchTower use Spark when it is installed. |
| `SPARK_FRESH_HOURS` | int | `24` |  | Counts a Spark profile as fresh for this many hours. |
| `SPARK_UPLOAD_DIR` | path | (empty) |  | Sets the Spark upload folder when WatchTower cannot find it. |
| `STARTUP_PROFILE_BOOT_DELAY_SEC` | int | `60` | 5 or more (clamped on read) | Sets how many seconds to wait after boot before profiling. |
| `STARTUP_PROFILE_ON_BOOT` | bool | `true` |  | Profiles the server startup. |
| `STORAGE_ENGINE` | string | (empty) |  | Chooses where records live: json or sqlite. An empty value means sqlite on a new install, and json when old JSON records are already there. |
| `STORAGE_EXPORT` | string | (empty) |  | Exports the database back to JSON on the next start when set to pending. |
| `STORAGE_IMPORT` | string | (empty) |  | Imports the JSON records into the database on the next start when set to pending. |
| `STORAGE_PRE_MIGRATE_BACKUPS_KEEP` | int | `3` | 1 to 20 | How many backup copies WatchTower keeps from before a database update. |
| `STORAGE_RECOVERY` | string | (empty) |  | Chooses what happens to a broken database on start: restore, new or json. |
| `STORAGE_SQLITE_ALLOW_NETWORK_FS` | bool | `false` |  | Lets the database sit on a network disk. |
| `STORAGE_SQLITE_WAL_SIZE_LIMIT_MB` | int | `32` | 1 to 1024 (clamped on read) | How large the database write-ahead file may grow, in megabytes. |
| `STORAGE_SQLITE_WRITER_TIMEOUT_MS` | int | `2000` | 100 to 60000 (clamped on read) | How long a database write waits before it gives up, in milliseconds. |
| `SYSTEMD_UNIT` | string | (empty) |  | Sets the name of the systemd unit that runs the server. |
| `TICK_LAG_THROTTLE_MS` | int | `5000` |  | Counts the server as throttled when ticks lag by this many milliseconds. |
| `TPS_WARN` | double | `18` | 1 to 20 | Warns when ticks per second fall below this number. |
| `UPDATE_CHECK` | bool | `false` |  | Checks whether a new WatchTower version exists. |
| `WEEKLY_DIGEST_ENABLED` | bool | `true` |  | Writes the weekly digest. |
| `WEEKLY_DIGEST_HISTORY_MAX` | int | `8` | 1 to 52 | Sets how many digests WatchTower keeps. |
| `WEEKLY_DIGEST_INTERVAL_DAYS` | int | `7` |  | Sets the days between digests. |
| `WORLD_PRESSURE_ENABLED` | bool | `true` |  | Counts entities and chunks per dimension. |
| `WORLD_RISK_ENABLED` | bool | `true` |  | Warns when a disabled mod is tied to the world. |
| Any key ending in `_ENABLED` | bool | `true` |  | Turns a detector or pack switch ending in _ENABLED on or off, where missing or blank means on. |

<!-- conf-keys:end -->

**TPS_WARN.** If your file still has the old default `TPS_WARN=19.5`, WatchTower changes it to 18 on first boot and keeps your old file as `watchtower.conf.pre-tps18`.

**Old ids in your mutes.** Issue ids now use the form `issue.<area>.<what>` (see [[Issues]]). An old id in `ISSUE_SUPPRESSIONS` still mutes the row or rows it became: `DISK_HIGH`, `TICK_LAG` and `CLIENT_ON_SERVER:iris` all still work. An id that never named one row, such as a bare `CLIENT_ON_SERVER`, matches nothing, as before.

---

## See also

- [[Commands]] for the `/watchtower` commands that change the schedule.
- [[On-disk-Files]] for what each file in `watchtower/` holds.
- [[Internet-Use]] for every outbound call and its key.
- [[Security-and-Access]] for the port, the bind address and host names.
