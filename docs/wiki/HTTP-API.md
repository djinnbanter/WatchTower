# HTTP API

**Most owners can skip this page.** Use the dashboard and the `/watchtower` commands for normal work. This page is for people who write scripts against the dashboard.

The dashboard serves a REST API on the same port as the UI (default **8787**). Every endpoint except `/api/config` and `/api/auth/*` needs a signed-in session, and a 2FA code if 2FA is on.

---

## At a glance

- Base URL: `http://<server>:8787`
- Auth: session cookie after `POST /api/auth/login`
- Public: `/api/config`, `/api/auth/session`, login/logout flows
- Rate limit: 5 failed logins per IP per 15 minutes; the next attempt gets HTTP 429

---

## Authentication

| Endpoint | Method | Purpose |
|----------|--------|---------|
| `/api/auth/session` | GET | Session status (public) |
| `/api/auth/login` | POST | `{ username, password, remember? }` |
| `/api/auth/totp` | POST | `{ code, recovery? }`: complete 2FA |
| `/api/auth/logout` | POST | End session |
| `/api/auth/change-password` | POST | `{ current_password, new_password }` |
| `/api/auth/change-username` | POST | `{ username }` |
| `/api/auth/totp/setup` | POST | `{ current_password }`, plus `code` when 2FA is already on; returns the QR. Wrong password or code counts toward the 2FA lock |
| `/api/auth/totp/confirm` | POST | `{ code }`: enable 2FA + recovery codes |
| `/api/auth/totp/disable` | POST | `{ password, code }` |
| `/api/auth/recovery/regenerate` | POST | `{ password, code }`: new recovery codes |

Session JSON (`GET /api/auth/session` and login responses) includes `role` (`owner` / `admin` / `viewer`) when authenticated. When a Minecraft player is linked, it also includes `minecraft_uuid` and `minecraft_name`. Appearance prefs are included: `ui_theme`, `ui_accent` and `ui_timezone` when set on the account, and `ui_density`, `ui_scanlines`, `ui_clock` and `ui_font` once saved (a missing key reads as `comfortable`, `false`, `24h` and `watchtower`). Viewers get 403 `read_only_account` on every non-GET `/api/*` write except self-service routes such as `/api/accounts/me/minecraft` and `/api/accounts/me/appearance`. Account-management routes need `owner` or return 403 `owner_required`. If auth failed to initialize, protected routes return 503 `auth_unavailable` (recovery: `/watchtower dashboard reset-password`).

---

## Accounts and audit log

| Endpoint | Method | Who | Purpose |
|----------|--------|-----|---------|
| `/api/accounts` | GET | owner | `{ accounts: [{ id, username, role, disabled, totp_enabled, created_at, last_login_at, is_you, minecraft_uuid?, minecraft_name? }] }` |
| `/api/accounts` | POST | owner | `{ username, role }`; returns `{ ok, id, username, role, temp_password }` (temp password shown once) |
| `/api/accounts/update` | POST | owner | `{ id, role?, disabled?, minecraft_uuid?, minecraft_name?, clear_minecraft? }`: role/disable ends sessions; Minecraft fields are optional |
| `/api/accounts/me/minecraft` | POST | any signed-in | `{ uuid, name }` or `{ clear: true }`: link/unlink self only (viewers allowed) |
| `/api/accounts/me/appearance` | PUT | any signed-in | `{ theme, accent, timezone, density, scanlines, clock, font }`, every field optional (send at least one). `theme`: `light`\|`dark`\|`black`\|`system`; `accent`: `signal`\|`amber`\|`teal`\|`violet`\|`rose`\|`green`\|`coral`\|`slate`; `timezone`: an IANA zone name such as `Europe/Paris` or `UTC`; `density`: `compact`|`comfortable`|`roomy`; `scanlines`: `true` or `false`; `clock`: `24h`|`12h`|`off`; `font`: `watchtower`|`system`|`atkinson`|`opendyslexic`. A missing or blank field leaves the stored value as it is. `"timezone": null` clears the stored zone, so the session JSON stops carrying `ui_timezone` (viewers allowed) |
| `/api/accounts/reset-password` | POST | owner | `{ id, clear_2fa? }`; returns `{ ok, temp_password }`; ends that account’s sessions |
| `/api/accounts/delete` | POST | owner | `{ id }`: refuses self-delete and last owner |
| `/api/audit-log` | GET | owner or admin | `?limit=` (default 200, max 2000); returns `{ entries, truncated, retention_days: 90, max_entries: 2000 }` |

See [[Accounts-And-Audit-Log]].

---

## Config & settings

| Endpoint | Method | Purpose |
|----------|--------|---------|
| `/api/config` | GET | `live_sample_interval_sec`, `live_retention_hours`, `embedded`, `hostname`, `bind_exposed` |
| `/api/settings` | GET | Schedule, lookback, incremental, `modrinth_lookup`, `modrinth_auto_scan_on_mod_changes`, `spark_enabled`, `spark_mod_loaded`, `spark_auto_capture_on_lag`, `spark_auto_capture_window_sec`, `spark_auto_capture_cooldown_sec`, backup dirs, external tracking mode, panel, `rulebook_updates`, `rulebook_source` (only when `RULEBOOK_SOURCE` is set in the conf; sent as `official`, `builtin` or `custom`; any other value, such as a URL, is sent as `custom`), `ops_poll_sec`, `ops_log_scan_sec`, `report_retention_count`, `report_retention_days`, `live_sample_interval_seconds` |
| `/api/settings` | POST | `{ reportIntervalMinutes?, lookbackHours?, incremental?, modrinthLookup?, modrinthAutoScanOnModChanges?, sparkAutoCaptureOnLag?, internetUse?, … }`. `internetUse` is an object of Internet use conf keys to values: `MOD_MUTATE_ENABLED`, `MODRINTH_LOOKUP`, `SPARK_BYTEBIN_IMPORT`, `UPDATE_CHECK`, `RULEBOOK_UPDATES` and `PLAYER_AVATARS`, each true or false. The rulebook fallback address `INTEL_PACK_URL` is set in `watchtower/watchtower.conf` only. Any other name, or a wrong kind of value, answers 400. Only the owner may change `internetUse`, `updateCheck`, `modrinthLookup` or `rulebookUpdates`; any other role that sends a different value gets 403 `owner_required`. Resending the current value is accepted from any role, so the Desk can post the whole form. Each change is written to the audit log as a `settings_changed` row. |
| `/api/data-sources` | GET | Freshness timestamps for Sources tab: `live_at`, `ops_scan_at`, `full_report_at`, `issues_live_at`, `next_scheduled_minutes`, `ops_log_scan_sec`, `ops_poll_sec` |
| `/api/outbound` | GET | Every call this server can make to the internet, with its hosts and on/off state (owner only) |
| `/api/avatar/<uuid>` | GET | Player head picture for a player this server has seen (full session), fetched once a day when PLAYER_AVATARS is on |
| `/api/update/check` | GET | Read-only version check against GitHub Releases / Modrinth |
| `/api/health/jobs` | GET | Owner only. WatchTower's own background jobs: `all_running`, `failed_count`, `summary`, `jobs[]` (`name`, `label`, `owner`, `kind`, `state`, `runs`, `failures`, optional `last_ok_at`, `last_error_at`, redacted `last_error`). Failed means failed since server start |

---

## Onboarding (setup wizard)

| Endpoint | Method | Purpose |
|----------|--------|---------|
| `/api/onboarding/discovery/start` | POST | Start blocking Initial discovery (**deep audit baseline**). Returns 202 / 409 if already running. |
| `/api/onboarding/discovery/status` | GET | Discovery progress: `stage`, `stage_label`, `stage_detail`, `progress`, `counts`, `running`, `success`. |
| `/api/onboarding/audit` | POST | Alias that starts Initial discovery (prefer `/discovery/*` for progress). |
| `/api/config-audit` | GET | Read-only launch & config audit (`server.properties` verdicts + JVM summary from live/report). Same shape as facts `optional.config_launch_audit`. Kill-switch: `CONFIG_AUDIT_ENABLED=false`; returns `status: disabled`. |
| `/api/server-facts` | GET | Versions for the "this server" boards: `minecraft`, `loader` and `loader_version`, `java` and `java_vendor`, `watchtower`, `spark` (`loaded`, `version`) and `panel` (`name`). Any signed-in role. No folder paths or host name. A fact the server cannot name is left out of the body. Built once per server and kept. |
| `/api/weekly-digest` | GET | Bounded weekly ops digest history from the `weekly_digest` key of `ops-cache.json` (`history[]` newest-first, capped by `WEEKLY_DIGEST_HISTORY_MAX`). Empty `{ "history": [] }` when none yet. |
| `/api/weekly-digest` | POST | Body `{ "action": "generate_now" }`: build and persist a digest now (`trigger: "manual"`). Returns `{ "ok": true, "digest": … }` or `409` with `{ "ok": false, "reason": "disabled" }` when `WEEKLY_DIGEST_ENABLED=false`. |

---

## Live & samples

| Endpoint | Method | Query | Purpose |
|----------|--------|-------|---------|
| `/api/live` | GET | none | Latest snapshot, bandwidth, thermal, pregen |
| `/api/players` | GET | none | Online player roster |
| `/api/players/week` | GET | `before=` | The last 7 days of sessions: week tiles (unique players, hours, peak, busiest day, how sessions ended) and one row per player with every visit. Add `?before=<epoch milliseconds>` to step back: the 7 days that end at that moment (a bad value is a 400, a window older than the kept history is empty). Needs a full session. The history behind it is kept for `PLAYER_HISTORY_DAYS` days (7 to 365, default 90). |
| `/api/samples` | GET | `minutes=` or `hours=`, `max_points=` | Chart time series (TPS is ticks per second, MSPT is milliseconds per tick, CPU, heap, etc.) |

Default `max_points` is 2000 (clamped 100–5000). Client typically requests ~500 for charts.

`/api/samples` includes `mem_used_gb` series (host RAM used, not free) where host metrics exist. RAM charts plot **used** GB on Overview and Live. When thermal sensors are available, samples also include `thermal_package` and `thermal_ambient` (°C) for Live System dials. Live snapshots may include `jvm_gc` (pause % of wall), `heap_mb.pressure_pct`, `heap_mb.after_gc_pct` (how full the heap is right after garbage collection; left out when Java gives no such reading), `gc_pause_pct` series, and `jvm_health_live` (flags profile, verdict, advice, optional `recommended_flags`). Live may also include root-level `ram_envelope` (`envelope` = `ok|low|critical`, plus `host_mem_gb`, `xmx_gb`, `outside_headroom_gb`, `ram_source`) when host memory and `-Xmx` are known: Overview teasers use `critical` only. L1 rollup rows may include `heap_pressure_pct_avg`, `heap_pressure_pct_max`, `heap_after_gc_pct_avg` (average heap fullness right after garbage collection; left out of a row when Java gave no reading, never 0), `heap_used_gb_max`, `gc_pause_pct_avg`, and disk fields `disk_use_pct_avg`, `disk_free_gb_avg`, `disk_write_mb_s_avg`, `disk_write_await_ms_avg`. Live `disk_io` may include `write_await_ms` and `latency_source` (`diskstats` | `fsync_probe` | `unavailable`). `/api/live` also carries `disk_write_latency_ms` at the top level whenever a write time is known, even when no disk device is found (then `disk_io` is left out). `/api/samples` answers in clock-aligned buckets: each series is a list of `{ t, v, avg, max }` (`t` is the bucket start in UTC, `v` equals `avg`, `max` is the peak in the bucket, empty buckets are left out) and the top-level `bucket_sec` says the width (5 s for a window up to an hour, wider for longer ones). The same readings give the same buckets whatever time you ask. Report facts expose `optional.jvm_health`, `optional.disk_projection`, and may raise issues `GC_PRESSURE` and `DISK_FILL_PROJECTED`. `GET /api/performance/dashboard` includes `ram_sizing` (heap window + host envelope fields: `envelope`, `host_mem_gb`, `outside_headroom_gb`, `ram_source`; verdict may be `envelope_tight`), `baseline_regression`, and `disk_projection` plus optional `insight.lag.disk-io` insight.

---

## Performance rollups

**L1 minute history**: `GET /api/performance/rollups?hours=24`

| Endpoint | Method | Query | Purpose |
|----------|--------|-------|---------|
| `/api/performance/rollups` | GET | `hours=1`–`2160` (capped by L1 retention) | Summary + minute rows from `performance-rollups.json` |

Response shape:

```json
{
  "enabled": true,
  "hours": 24,
  "summary": { "tps_avg": 18.4, "mspt_avg": 41.0, "low_tps_minutes": 3, "sample_minutes": 1440 },
  "rows": [ { "ts": "…", "tps_avg": 19.2, "mspt_avg": 8.1, "entities_max": 4210, "chunks_max": 1180, "unattended_chunks_max": 800, "low_tps_flag": false } ]
}
```

Minute rows may also include `entities_max`, `chunks_max`, and `unattended_chunks_max` when the world-pressure census has run (see [[World-Pressure]]). Ops-cache `world_pressure` (same `/api/ops-cache` payload) holds the latest census dimensions, quiet-hours baseline (classifier-only), MSPT correlation, and sustained classifiers. `GET /api/performance/dashboard` also includes `world_pressure_compare` (`busy` p95 + window `peak`) for the selected `7d`/`30d` Insights window.

Reads **L1 local JSON only**, not health-report facts. Also serves `/api/performance/insights`, CSV export, and the **Insights** tab dashboard.

---

## Performance insights (Insights tab)

| Endpoint | Method | Query | Purpose |
|----------|--------|-------|---------|
| `/api/performance/insights` | GET | `window=7d\|30d` | Busy/quiet hours, player bins, outlier minutes, sticky lag episodes, ranked insights (Overview poll) |
| `/api/performance/dashboard` | GET | `window=7d\|30d` | Full **Insights** tab payload: insights + `hour_of_week`, `daily_series`, `period_compare`, `correlations`, `related_events`, `scorecard_perf`, `ram_sizing`, `baseline_regression`, `disk_projection`, `world_pressure_compare` |
| `/api/performance/baseline` | POST | `{ "action": "set_now" }` | Freeze a new performance baseline from recent L1 history; returns `baseline` + fresh `baseline_regression` |
| `/api/performance/export` | GET | `window=7d`, `format=csv` | Download minute rollup rows as CSV |

Insight and correlation cards carry a dotted `id` of the form `insight.<area>.<name>`, except `lag_busy_hours`, which keeps its old id. The old ids were single words with underscores: `sticky_lag` is now `insight.lag.sticky`, `busy_hours` is `insight.hours.busy`, `disk_io_lag_align` is `insight.lag.disk-io`, and so on. Only the `id` value changed; the JSON keys around the cards did not.

---

## Spark profiles

| Endpoint | Method | Query / body | Purpose |
|----------|--------|--------------|---------|
| `/api/spark/profiles` | GET | none | List `.sparkprofile` files on disk (newest first, capped). Includes `profiles`, `skipped`, `search_dirs`, report/auto-selected paths, and the `auto_capture` status envelope |
| `/api/spark/profile` | GET | `path=` | Parse one profile on demand. Parsed results are cached by normalized path + mtime + size |
| `/api/spark/tree` | GET | `path=`, optional `thread`, `window`, `source`, `search`, `min_share`, `max_nodes` | Return the bounded v2 call tree or a legacy flat-method fallback, with truncation metadata |
| `/api/spark/compare` | GET | `baseline=`, `target=` | Deterministic normalized comparison. `compatible=false` explains sampler-mode or thread-scope mismatches |
| `/api/spark/import` | POST | `{ "url": "https://spark.lucko.me/…" }` | Download a bytebin sampler into `watchtower/spark-upload/{key}.sparkprofile` (allowlisted hosts only) |
| `/api/spark/upload` | POST | `name=` and raw `.sparkprofile` request body | Validate and save a local profile under the configured upload directory (64 MB maximum) |

The parsed profile keeps legacy summary aliases while adding `analysis_version: 2`, mode-aware units, source own/involvement shares, deterministic evidence, and bounded tree data. See [[Using-Spark-with-WatchTower]] for capture and interpretation rules.

---

## Reports & support

| Endpoint | Method | Purpose |
|----------|--------|---------|
| `/api/reports/latest` | GET | Newest legacy facts + brief (excludes `-support-` artifacts) |
| `/api/reports/index` | GET | Report history list |
| `/api/reports/get` | GET | `?facts=<filename>` |
| `/api/reports/status` | GET | Compose status (`running`, `zip_ready`, `zip_path`, `success`, `message`) |
| `/api/reports/run` | POST | Alias for support compose (Quick preset unless body has `preset`); returns 202 |
| `/api/support/catalog` | GET | Builder catalog (logs, crashes, spark, stores, presets, budgets) |
| `/api/support/compose` | POST | Start async support compose with builder options JSON; returns 202 / 409 |
| `/api/support/bundle` | GET | Download ready support zip (`?path=` optional basename under `watchtower/`) |
| `/api/modrinth/status` | GET | Dedicated Modrinth scan status (`enabled`, `running`, `stage`, `stage_label`, `stage_detail`, `progress`, `batch`, `eta_seconds`, `last_run`, `stats`, `success`, `error`) |
| `/api/modrinth/scan` | POST | Start Modrinth scan; returns 202 once the scan has started; 400 if lookup disabled; 409 if already running |

### Facts `optional`: crash intelligence

Report JSON (`/api/reports/latest`, `/api/reports/get`) may include these blocks under `optional`:

**`optional.crash_summaries[]`**: classified crash rows (also drives the Crashes tab):

```json
{
  "file": "crash-2026-06-20_06.53.26-server.txt",
  "failure_kind": "watchdog_pregen",
  "rule_id": "crash.watchdog.pregen",
  "primary_mod_id": "squaremap",
  "stall_mod_id": "squaremap",
  "watchdog_tick_ms": 60000,
  "confidence": "high",
  "fix_hints": [
    "Pause Chunky pregen or reduce radius",
    "Defer squaremap full render until pregen completes"
  ],
  "incident_id": null,
  "paired_primary_file": null
}
```

Canonical `failure_kind` values: `mod_runtime`, `mod_load_dependency`, `mod_load_failed`, `mod_client_on_server`, `mod_load_script`, `mod_load_mixin`, `mod_load_mixin_conflict`, `mod_load_duplicate`, `mod_load_config`, `mod_load_asset`, `mod_load_worldgen`, `mod_load_compat`, `mod_load_ecosystem`, `platform_mismatch`, `env_lock`, `world_nbt_corrupt`, `watchdog`, `watchdog_followup`, `watchdog_pregen`, `host_resource`, `external_kill`, `loader`, `unknown`.

`rule_id` is the id of the rulebook rule that decided the crash, for example `crash.watchdog.pregen`. It is absent when no rule matched. It replaces the old `matched_rule_id` key, which new rows no longer carry. Crash rows saved by an older version may still hold `matched_rule_id`. WatchTower reads that key on old rows and does not rewrite the files. `/api/crashes` sends those rows with the old id moved to `rule_id` and the old key left out. An old report read through `/api/reports/get` still shows the key as it was saved. `matched_pack_id` still names the pack the rule came from.

Rows saved before this change may hold two retired kinds. WatchTower maps them when it reads them, so the Crashes page and `/api/crashes` show the new kinds: `oom` becomes `host_resource`, and `mod_load` becomes `mod_load_dependency` (or `unknown` when the row also carries a `rule_id`).

In `/api/crashes`, each group has a `fingerprint`, a `failure_kind` and a `label`. The group key starts with the `rule_id` when the row has one, and with `failure_kind` when it does not. The `label` is the crash row's `title`, the short plain-English name WatchTower writes for each crash, cut to 100 characters. A row with no title falls back to its kind. The catch-all groups read `Other crashes` or `Other` and the kind. Groups saved under the old keys may show as new groups once after an update, so an already reviewed crash can come back for review once.

`external_kill` rows may include `details.external_kill_subtype` of `oom` or `panel_watchdog` (no crash report on disk: synthetic Crashes entry).

**`optional.startup_profile`**: last boot window (Startup tab / Overview boot card):

```json
{
  "total_sec": 142.3,
  "done_at": "2026-06-20T00:37:12Z",
  "status": "warnings",
  "phases": [
    { "id": "registry", "label": "Registry freeze", "sec": 38.1 }
  ],
  "slowest": [{ "phase": "registry", "sec": 38.1 }],
  "warnings": [{ "id": "loot_parse", "count": 538 }],
  "errors": [{ "mod_id": "pride", "kind": "mod_corrupt", "blocking": false }],
  "compare_to_last_boot": { "delta_sec": 12.4, "direction": "slower" }
}
```

**`optional.fml_issues[]`**: ranked NeoForge `-- Mod loading issue --` blocks:

```json
[
  {
    "rank": 1,
    "mod_id": "examplemod",
    "kind": "mod_load_dependency",
    "message": "Missing dependency: cloth_config",
    "file": "examplemod-1.0.jar"
  }
]
```

---

## Activity, crashes, mods

| Endpoint | Method | Purpose |
|----------|--------|---------|
| `/api/activity` | GET | `?hours=`: timeline events (ops-cache ledger merged with report events when fresher) plus `incident_stories[]` when correlated |
| `/api/activity/scan` | POST | Incremental log tail, then update `ops-cache.json` activity ledger (also rebuilds incident stories) |
| `/api/issues/peek` | GET | Live lag + mod issues from ops cache (`lag_issues[]`, `mod_issues[]`); optional `log_stale` when live stale |
| `/api/issues/acks` | GET | Acknowledged Issues-tab keys (`acknowledged_issues`) |
| `/api/issues/ack` | POST | `{ id, reviewed?: true }`: mark/unmark an issue reviewed (`issue:…`, `lag:…`, `mod:…`, `backup:…`, `modrinth:…`, `log_stale`); requires **`crashes.review`** |
| `/api/issues/acknowledge-all` | POST | `{ ids: string[] }`: bulk mark reviewed; requires **`crashes.review`** |
| `/api/issues/suppressions` | GET | Conf ∪ state issue suppressions |
| `/api/issues/suppress` | POST | `{ issue_id }`: hide from Issues Active (persisted in state) |
| `/api/issues/unsuppress` | POST | `{ issue_id }`: restore |
| `/api/rules` | GET | Loaded crash rule packs + rule ids + priorities |
| `/api/rules/get` | GET | `?id=` rule id or `packId/ruleId` (sanitized detail) |
| `/api/rules/validate` | POST | Body YAML or `{ yaml }`; returns `{ valid, errors[] }` |
| `/api/mods/scan` | POST | Force unified log scan + running mods, then updates ops-cache; returns `{ scanned_at, mod_error_count, running_mod_count, mod_log_errors[], running_mods[], kubejs_failures[] }` |
| `/api/mods/disable` | POST | Soft-disable top-level jar under `mods/`: `{ jar, confirm_world_risk? }`; then rename to `*.jar.disabled` (requires **`mods.disable`**; `MOD_DISABLE_ENABLED`; 400 `world_risk_confirm_required` when high risk and confirm missing) |
| `/api/mods/enable` | POST | Re-enable: `{ jar }` basename of `*.jar.disabled` (or `*.disabled`); then rename back to `*.jar` |
| `/api/mods/mutate/status` | GET | Mutate lock + `needs_restart` + active job summary (logged in) |
| `/api/mods/mutate/versions` | GET | Compatible Modrinth versions for `?mod_id=` / `?project_id=` (metadata only). Add `&all=1` for every version on every loader and Minecraft version, newest first, at most 500 (`truncated` says if more exist) |
| `/api/mods/mutate/jobs/:id` | GET | Poll mutate job (`queued`, then `done`, `failed` or `cancelled`) |
| `/api/mods/mutate/backups` | GET | List jar backups (`?mod_id=` optional) |
| `/api/mods/mutate/swap` | POST | Start single swap: `{ mod_id, modrinth_version_id, impact_fingerprint, confirm:true }`; returns 202; requires **`mods.mutate`**; `MOD_MUTATE_ENABLED`; 409 `mutate_busy` |
| `/api/mods/mutate/batch` | POST | Batch swaps: `{ steps:[{mod_id,modrinth_version_id}], impact_fingerprint, confirm:true, continue_on_failure? }` |
| `/api/mods/mutate/install` | POST | Install missing required dep: `{ mod_id, project_id?, modrinth_version_id, confirm:true }` |
| `/api/mods/mutate/quarantine` | POST | Move live jar to `watchtower/mod-backups/`: `{ mod_id, confirm:true, confirm_world_risk? }`; requires **`mods.disable`** |
| `/api/mods/mutate/undo` | POST | Restore backup: `{ backup_id }` or `{ mod_id }` + `confirm:true`; requires **`mods.mutate`**, and also **`mods.disable`** when the backup is a quarantine |
| `/api/mods/configs` | GET | List files under `config/` (`files[]`: `path`, `size`, `mtime`, `has_backup`, `secret_hint`). With `?path=`: read one file (`content`, `mtime`, `parse_warnings[]`, `editor`: `form`\|`raw`, and `fields[]` when `editor=form`). Requires **`mods.config`** and `MOD_CONFIG_EDIT_ENABLED` (default true); otherwise 403 |
| `/api/mods/configs` | PUT | Save: `{ path, expected_mtime, content? }` or `{ path, expected_mtime, fields? }` and back up the file before writing it (requires **`mods.config`**). Prefer `fields` for TOML form saves (server serializes). `409` on mtime conflict; max 512 KiB. Audit `config_saved` (path only) |
| `/api/mods/configs/undo` | POST | `{ path }`: restore newest backup (requires **`mods.config`**). Audit `config_undone` |
| `/api/mods/tree` | GET | `?mod_id=`: nested dependency tree from latest report (`dependents` + `dependencies`, max depth 6) |
| `/api/mods/modrinth-text` | GET | `?mod=`: one mod's Modrinth page text from the cache (never asks Modrinth): `{ mod, body, url }`; `body` and `url` are null when lookup is off or nothing is cached. Long pages are cut at a line end near 20,000 characters |
| `/api/mods/forensics/status` | GET | Mod forensics index/status (`index.state`: `ready`\|`idle`\|`skipped`\|`error`; `config.mod_forensics_scan` / `corrupt_jar_walk`; stale cache reported without jar walk) |
| `/api/mods/forensics/find-class` | POST | `{ class, include_nested? }`; returns owning jar matches (rate limit 10/min); builds cache on demand |
| `/api/mods/forensics/find-package` | POST | `{ package, mode?: prefix\|exact_package }`; returns package ownership matches |
| `/api/mods/forensics/scan-corrupt` | POST | Top-level zip walk when `FORENSICS_CORRUPT_JAR_WALK=true` |
| `/api/mods/forensics/config-health` | GET | Last L3 `config_health[]` (or live scan fallback) |
| `/api/incidents` | GET | List auto + manual lag incident summaries |
| `/api/incidents/get` | GET | `?id=`: full incident JSON |
| `/api/incidents/pin` | POST | `{ note? }`: manual lag pin (same as `/watchtower pin`) |
| `/api/crashes` | GET | Fingerprint-grouped crashes (`groups[]`, `count`, `unreviewed`, `unreviewed_groups`, `scanned_at?`) |
| `/api/crashes/acks` | GET | Acknowledged crash files |
| `/api/crashes/ack` | POST | Mark crash reviewed; requires **`crashes.review`** |
| `/api/crashes/acknowledge-all` | POST | `{ scope?: "unreviewed", fingerprint? }`: bulk mark reviewed; requires **`crashes.review`** |
| `/api/crashes/scan` | POST | Scan `crash-reports/` and update `ops-cache.json`; returns `{ scanned_at, new_count, unreviewed, crashes[] }` |
| `/api/crashes/context` | GET | `?file=&minutes=`: pre-crash TPS/log context; admin only |
| `/api/crashes/report` | GET | `?file=`: raw crash report text (`{ file, content, truncated, size }`); admin only |
| `/api/inbox` | GET | Notification inbox items (`crash_group`, `update_check`) |
| `/api/inbox/dismiss` | POST | `{ id }`: dismiss inbox item into `state.json`; requires **`crashes.review`** |
| `/api/logs/list` | GET | List `logs/latest.log`, `debug.log`, and `*.log.gz` (`{ files:[{ name, size, mtime, gz }] }`) |
| `/api/logs/index` | GET | Alias of `/api/logs/list` (older dashboard builds) |
| `/api/logs/content` | GET | `?file=&tail=`: tail of a log file (plain or gzip); returns `{ file, content, truncated, size, lines }` |
| `/api/ops-cache` | GET | L2.5 ops cache (`crashes`, `scorecard`, `activity`, `lag_issues`, `incident_stories`, `mod_log_errors`, `running_mods`, `mod_issues`, `silent_fails`, `join_clinic`, `world_pressure`, `right_now`, `log_stale`, `backups_live`, `issues_live[]` continuous issue ledger, `startup_profile`, `mods_light`, `player_directory`, reconcile timestamps) |
| `/api/client-mods/ignores` | GET | Ignored client-only mods |
| `/api/client-mods/ignore` | POST | Ignore/unignore client mod |

---

## Backups & filesystem

| Endpoint | Method | Purpose |
|----------|--------|---------|
| `/api/backups/scan` | POST | Rescan backup inventory; persists `backups_live` in ops-cache |
| `/api/backups/verify` | POST | Light integrity verify: `{ path }` under configured backup dirs; updates inventory `verify` (admin+) |
| `/api/backups/test-restore` | POST | Start async extract under `watchtower/restore-verify/<id>/`: `{ path }` (`BACKUP_TEST_RESTORE_ENABLED`) |
| `/api/backups/test-restore/status` | GET | Current test-restore job |
| `/api/backups/test-restore/cleanup` | POST | Delete sandbox: `{ id? }` |
| `/api/backups/dirs` | POST | `{ dirs: ["path"] }`: save paths + scan + `backups_live` |
| `/api/backups/heartbeat` | POST | External backup webhook: requires `BACKUP_WEBHOOK_TOKEN`; Bearer or `X-Watchtower-Backup-Token` |
| `/api/backups/external` | POST | External backup setup: session auth; `{ trackingEnabled?, trackingMode?, generateWebhookToken?, backupExternalMarker?, backupSuppressLocalMissing? }`. `trackingEnabled: false` writes `BACKUP_TRACKING_ENABLED=false`, clears external signals, and silences backup Issues/alerts (dirs kept). |
| `/api/backups/external/test` | POST | Test panel backup signal from dashboard: **Settings, Backups: Test it worked**; session auth; updates `backup_external` ops-cache |
| `/api/backups/sources` | GET | Cloud backup source (owner only). `{ check_enabled, sources: [{ id, provider, label, enabled, endpoint, region, bucket, prefix, has_secret, last?, history? }] }`. The keys never come back: `has_secret` says whether both are set. `last` and the up to 30 `history` rows hold `state` (`ok`, `stale`, `empty` or `error`), `count`, `newest_at`, `newest_size_bytes`, `checked_at` and, on an error, plain words in `error` |
| `/api/backups/sources` | PUT | Save the source (owner only). `{ enabled?, endpoint?, region?, bucket?, prefix?, access_key?, secret_key? }`, every field optional; a missing field is left as it is and a blank key clears it. `endpoint` is a host name with no `https://` and no slash, else 400 `bad_endpoint`. Answers like GET. The global switch `BACKUP_CLOUD_CHECK_ENABLED` is changed in **Settings, Internet use**, not here |
| `/api/backups/sources/{id}` | DELETE | Take the source out (owner only): its settings go blank and off and its saved checks are forgotten. `id` is `s3`; any other id is 404 |
| `/api/backups/sources/check` | POST | Check now (owner only). Lists the bucket once, signed with the keys, and saves the result. `{ ran, results }`; `ran` is false when either switch is off or a check is already running. Reads only: nothing in the bucket is written, copied or deleted |
| `/api/fs/roots` | GET | Browse roots for folder picker; admin only |
| `/api/fs/list` | GET | `?path=`: directory listing; admin only |

**Ops scans:**

- Always-on: `OPS_LOG_SCAN_SEC` runs unified log tail, running mod list, log-stale check, and crash folder mtime scan
- Performance insights: `GET /api/performance/insights`, `GET /api/performance/dashboard`, and CSV export read minute rollups
- External backup poll: reads `backup-heartbeat.json` / webhook into `backup_external` ops-cache
- Backup slow poll: `BACKUP_POLL_MIN` rescans backup folders into `backups_live`
- Session-gated (optional): `OPS_POLL_SEC` runs extra crash folder refreshes while ≥1 dashboard session is open

`GET /api/overview/meta` adds `mod_tldr`, `right_now`, `performance_insights_tldr`, `baseline_regression_tldr` (when active; also prefers into `performance_insights_tldr`), `safe_restart`, `restart_hygiene`, `log_stale_tldr`, `mods_changed_tldr`, `disk_jump_tldr`, `disk_projection` / `disk_projection_tldr`, `backup_mode`, `backup_external_tldr`, `backup_poll_active`, `backups_scanned_at`, and related ops fields.

### `restart_hygiene`

Advisory payload on overview meta. Never mutates the server.

When suppressed:

```json
{ "active": false, "suppressed_reason": "disabled|low_uptime|healthy_metrics|insufficient_metrics", "checked_at": "2026-07-28T19:00:00Z" }
```

When active:

```json
{
  "active": true,
  "severity": "info",
  "headline": "Consider a maintenance restart",
  "uptime_sec": 136800,
  "signals": [
    { "id": "gc_rising", "current": 4.2, "prior": 2.8, "delta_pct": 50.0 },
    { "id": "heap_stable", "current": 71.0 }
  ],
  "quiet_window": {
    "next_start_at": "2026-07-29T03:00:00Z",
    "next_end_at": "2026-07-29T05:00:00Z",
    "avg_players": 0.2,
    "avg_mspt": 24.0,
    "sample_minutes": 42
  },
  "checked_at": "2026-07-28T19:00:00Z"
}
```

`quiet_window.next_start_at` / `next_end_at` are UTC ISO-8601 instants (no local-time formatting from the API). Dashboard Settings timezone preference converts them for display. Kill-switch: `RESTART_HYGIENE_ENABLED`.

---

## Security headers

Responses include `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, and Content-Security-Policy restricting scripts to same origin.

### Common auth error codes

| HTTP | `error` code | Meaning |
|------|--------------|---------|
| 403 | `read_only_account` | Viewer tried a write |
| 403 | `owner_required` | Non-owner hit an `/api/accounts*` route |
| 503 | `auth_unavailable` | Auth store did not initialize: use `/watchtower dashboard reset-password` |

---

## Route table

<!-- routes:start -->
Generated from WatchTower 1.0.0-beta.24.

| Path | Methods | Access |
| --- | --- | --- |
| `/` | GET | PUBLIC |
| `/api/accounts` | GET, POST | ROLE_OWNER |
| `/api/accounts/delete` | POST | ROLE_OWNER |
| `/api/accounts/me/appearance` | PUT | FULL_SESSION |
| `/api/accounts/me/minecraft` | POST | FULL_SESSION |
| `/api/accounts/reset-password` | POST | ROLE_OWNER |
| `/api/accounts/update` | POST | ROLE_OWNER |
| `/api/activity` | GET | FULL_SESSION |
| `/api/activity/scan` | POST | FULL_SESSION |
| `/api/audit-log` | GET | FULL_SESSION |
| `/api/auth/change-password` | POST | PUBLIC |
| `/api/auth/change-username` | POST | FULL_SESSION |
| `/api/auth/login` | POST | PUBLIC |
| `/api/auth/logout` | POST | PUBLIC |
| `/api/auth/recovery/regenerate` | POST | FULL_SESSION |
| `/api/auth/session` | GET | PUBLIC |
| `/api/auth/totp` | POST | PUBLIC |
| `/api/auth/totp/confirm` | POST | FULL_SESSION |
| `/api/auth/totp/disable` | POST | FULL_SESSION |
| `/api/auth/totp/setup` | POST | FULL_SESSION |
| `/api/avatar/` | GET | FULL_SESSION |
| `/api/backups/dirs` | POST | FULL_SESSION |
| `/api/backups/external` | POST | FULL_SESSION |
| `/api/backups/external/test` | POST | FULL_SESSION |
| `/api/backups/heartbeat` | POST | TOKEN |
| `/api/backups/scan` | POST | FULL_SESSION |
| `/api/backups/sources` | DELETE, GET, PUT | ROLE_OWNER |
| `/api/backups/sources/check` | POST | ROLE_OWNER |
| `/api/backups/test-restore` | POST | FULL_SESSION |
| `/api/backups/test-restore/cleanup` | POST | FULL_SESSION |
| `/api/backups/test-restore/status` | GET | FULL_SESSION |
| `/api/backups/verify` | POST | FULL_SESSION |
| `/api/client-mods/ignore` | POST | FULL_SESSION |
| `/api/client-mods/ignores` | GET | FULL_SESSION |
| `/api/config` | GET | PUBLIC |
| `/api/config-audit` | GET | FULL_SESSION |
| `/api/crashes` | GET | FULL_SESSION |
| `/api/crashes/ack` | POST | CAPABILITY (crashes.review) |
| `/api/crashes/acknowledge-all` | POST | CAPABILITY (crashes.review) |
| `/api/crashes/acks` | GET | FULL_SESSION |
| `/api/crashes/context` | GET | ROLE_ADMIN |
| `/api/crashes/page` | GET | ROLE_ADMIN |
| `/api/crashes/report` | GET | ROLE_ADMIN |
| `/api/crashes/scan` | POST | FULL_SESSION |
| `/api/data-sources` | GET | FULL_SESSION |
| `/api/fs/list` | GET | ROLE_ADMIN |
| `/api/fs/roots` | GET | ROLE_ADMIN |
| `/api/health/jobs` | GET | ROLE_OWNER |
| `/api/inbox` | GET | FULL_SESSION |
| `/api/inbox/dismiss` | POST | CAPABILITY (crashes.review) |
| `/api/incidents` | GET | FULL_SESSION |
| `/api/incidents/get` | GET | FULL_SESSION |
| `/api/incidents/pin` | POST | FULL_SESSION |
| `/api/issues/ack` | POST | CAPABILITY (crashes.review) |
| `/api/issues/acknowledge-all` | POST | CAPABILITY (crashes.review) |
| `/api/issues/acks` | GET | FULL_SESSION |
| `/api/issues/peek` | GET | FULL_SESSION |
| `/api/issues/suppress` | POST | FULL_SESSION |
| `/api/issues/suppressions` | GET | FULL_SESSION |
| `/api/issues/unsuppress` | POST | FULL_SESSION |
| `/api/live` | GET | FULL_SESSION |
| `/api/logs/content` | GET | ROLE_ADMIN |
| `/api/logs/index` | GET | FULL_SESSION |
| `/api/logs/list` | GET | FULL_SESSION |
| `/api/modrinth/cache/clear` | POST | ROLE_ADMIN |
| `/api/modrinth/scan` | POST | FULL_SESSION |
| `/api/modrinth/status` | GET | FULL_SESSION |
| `/api/mods/configs` | GET, PUT | CAPABILITY (mods.config) |
| `/api/mods/configs/undo` | POST | CAPABILITY (mods.config) |
| `/api/mods/disable` | POST | CAPABILITY (mods.disable) |
| `/api/mods/enable` | POST | CAPABILITY (mods.disable) |
| `/api/mods/forensics/config-health` | GET | FULL_SESSION |
| `/api/mods/forensics/find-class` | POST | FULL_SESSION |
| `/api/mods/forensics/find-package` | POST | FULL_SESSION |
| `/api/mods/forensics/scan-corrupt` | POST | FULL_SESSION |
| `/api/mods/forensics/status` | GET | FULL_SESSION |
| `/api/mods/history` | GET | FULL_SESSION |
| `/api/mods/icon` | GET | FULL_SESSION |
| `/api/mods/log-lines` | GET | ROLE_ADMIN |
| `/api/mods/modrinth-text` | GET | FULL_SESSION |
| `/api/mods/mutate/backups` | GET | FULL_SESSION |
| `/api/mods/mutate/batch` | POST | CAPABILITY (mods.mutate) |
| `/api/mods/mutate/install` | POST | CAPABILITY (mods.mutate) |
| `/api/mods/mutate/jobs` | GET | FULL_SESSION |
| `/api/mods/mutate/quarantine` | POST | CAPABILITY (mods.disable) |
| `/api/mods/mutate/status` | GET | FULL_SESSION |
| `/api/mods/mutate/swap` | POST | CAPABILITY (mods.mutate) |
| `/api/mods/mutate/undo` | POST | CAPABILITY (mods.mutate) |
| `/api/mods/mutate/versions` | GET | FULL_SESSION |
| `/api/mods/scan` | POST | FULL_SESSION |
| `/api/mods/tree` | GET | FULL_SESSION |
| `/api/mods/updates/plan` | POST | FULL_SESSION |
| `/api/onboarding/audit` | POST | FULL_SESSION |
| `/api/onboarding/discovery/start` | POST | FULL_SESSION |
| `/api/onboarding/discovery/status` | GET | FULL_SESSION |
| `/api/onboarding/wizard` | GET, POST | ROLE_OWNER |
| `/api/ops-cache` | GET | FULL_SESSION |
| `/api/outbound` | GET | ROLE_OWNER |
| `/api/overview/meta` | GET | FULL_SESSION |
| `/api/performance/baseline` | POST | FULL_SESSION |
| `/api/performance/dashboard` | GET | FULL_SESSION |
| `/api/performance/export` | GET | FULL_SESSION |
| `/api/performance/insights` | GET | FULL_SESSION |
| `/api/performance/rollups` | GET | FULL_SESSION |
| `/api/players` | GET | FULL_SESSION |
| `/api/players/week` | GET | FULL_SESSION |
| `/api/reports/get` | GET | FULL_SESSION |
| `/api/reports/index` | GET | FULL_SESSION |
| `/api/reports/latest` | GET | FULL_SESSION |
| `/api/reports/run` | POST | FULL_SESSION |
| `/api/reports/status` | GET | FULL_SESSION |
| `/api/rulebook` | GET | FULL_SESSION |
| `/api/rulebook/limits` | GET | FULL_SESSION |
| `/api/rulebook/rules` | GET | FULL_SESSION |
| `/api/rulebook/rules/switch` | POST | FULL_SESSION |
| `/api/rulebook/update` | POST | FULL_SESSION |
| `/api/rules` | GET | FULL_SESSION |
| `/api/rules/get` | GET | FULL_SESSION |
| `/api/samples` | GET | FULL_SESSION |
| `/api/server-facts` | GET | FULL_SESSION |
| `/api/server/icon` | GET | FULL_SESSION |
| `/api/settings` | GET, POST | FULL_SESSION |
| `/api/settings/data-kept` | GET | FULL_SESSION |
| `/api/settings/data-kept/preview` | POST | FULL_SESSION |
| `/api/soft-hang/dump` | GET | FULL_SESSION |
| `/api/spark/compare` | GET | FULL_SESSION |
| `/api/spark/import` | POST | FULL_SESSION |
| `/api/spark/profile` | GET | FULL_SESSION |
| `/api/spark/profiles` | GET | FULL_SESSION |
| `/api/spark/tree` | GET | FULL_SESSION |
| `/api/spark/upload` | POST | FULL_SESSION |
| `/api/storage` | GET | FULL_SESSION |
| `/api/storage/browse` | GET | FULL_SESSION |
| `/api/storage/cancel` | POST | ROLE_OWNER |
| `/api/storage/engine` | POST | ROLE_OWNER |
| `/api/storage/full-detail` | POST | ROLE_OWNER |
| `/api/storage/recovery` | POST | ROLE_OWNER |
| `/api/support/bundle` | GET | ROLE_ADMIN |
| `/api/support/catalog` | GET | FULL_SESSION |
| `/api/support/compose` | POST | CAPABILITY (support.compose) |
| `/api/support/quality-gate` | POST | FULL_SESSION |
| `/api/update/check` | GET | FULL_SESSION |
| `/api/weekly-digest` | GET, POST | FULL_SESSION |
<!-- routes:end -->

## See also

- [[Dashboard-Overview]]
- [[Security-and-Access]]
- [[Accounts-And-Audit-Log]]
- [[Live-Charts]]
- [[Using-Spark-with-WatchTower]]
