# Changelog

What changed in each WatchTower release, for server owners. Downloads are on [GitHub Releases](https://github.com/djinnbanter/WatchTower/releases) and [Modrinth](https://modrinth.com/mod/watchtower).

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## 1.0.0 (unreleased)

WatchTower 1.0 is the first full release. The builds before it were early alphas. Most of it shows on the dashboard: one status word everywhere, one rulebook for what gets flagged, and an optional database for the records. Every internet call is off until you turn it on, except rulebook updates, which setup shows ticked.

### New

- A database for the records. WatchTower keeps its records in one SQLite file (`watchtower/watchtower.db`) instead of plain JSON files. New installs start on the database. A server that already has JSON records stays on them until the owner moves it in Settings, Storage, and the move happens at the next restart, chart history included. WatchTower never uses both at once, and it keeps your old files. See [Storage Engine](https://github.com/djinnbanter/WatchTower/wiki/Storage-Engine).
- A broken database does not stop the dashboard. If the database is damaged or cannot be written, WatchTower keeps watching from memory, shows a banner that links to Settings, Storage, and does not write JSON files as a stand-in.
- One rulebook. What WatchTower notices and how it words issues, crashes and advice now comes from one signed rulebook inside the jar. The Rulebook list in Settings shows each rule's name and where it came from, with a box to switch it off. You can add your own rules as files in `config/watchtower/rules/`. See [Rulebook](https://github.com/djinnbanter/WatchTower/wiki/Rulebook).
- Owners can pick their self-hosted panel or hosting provider in setup and Settings, and out-of-memory steps follow that choice. See [Hosting Panels](https://github.com/djinnbanter/WatchTower/wiki/Hosting-Panels).
- A new dashboard. The rebuilt dashboard replaces the old one. The pages are the same, the layout is cleaner, and every number comes from your server.
- Permissions per account. The owner can let an admin disable mods, edit mod configs, review crashes or build a Support pack as separate ticks. Existing admins do not get the new ones until the owner turns them on.
- Rulebook updates. Once a day WatchTower checks for a newer signed rulebook, so how it reads crashes, logs and lag can improve without a new jar. This is the one internet call that is on by default. Setup shows the box ticked and says what it sends, and nothing downloads until setup is finished. Untick it there or in Settings, Internet use. You can roll back or pin a version in Settings, Rulebook. See [Rulebook](https://github.com/djinnbanter/WatchTower/wiki/Rulebook).
- Settings, Internet use is one place to switch each outside call on or off. It lists every address WatchTower can contact and what it sends. See [Internet Use](https://github.com/djinnbanter/WatchTower/wiki/Internet-Use).
- A Players page. It shows who is online, who joined and left, and a week of sessions you can page back through. WatchTower keeps player history for 90 days by default. Set `PLAYER_HISTORY_DAYS` in `watchtower.conf` to anything from 7 to 365. Support packs hash the names.
- Docs and Roadmap pages inside the dashboard. Docs holds the guides with search. Roadmap says what works today and what does not.
- The setup wizard is part of the new dashboard. It walks an owner through the first checks, the internet switches, the rulebook updates box and an optional cloud backup check, and it can be run again later.
- A cloud backup check. WatchTower can look at an S3-style bucket (Amazon S3, Backblaze B2, Cloudflare R2 or similar) and tell you whether a recent backup is there. It only lists files, never reads or changes them. It is off until you turn it on in Settings, Internet use, and saving the setup also turns it on. The Backups page shows the result. Set it up, check now or remove it in Settings, Backups, Cloud storage. The owner sees the form, and the secret key is never shown again.
- Density, scanlines and the 12 or 24 hour clock are saved on your account, so they follow you between browsers.
- The weekly digest lists each day with a short note. Insights charts show p95 MSPT, average heap, average CPU and minutes of low TPS.
- Item piles. When an item storm hits, the alert names the chunk, and the world pressure data lists the biggest piles by type.
- On Issues, a step that is a slash command or a Java memory flag such as `-Xmx` gets a Copy button.
- Overview has a folded list of the files WatchTower could not read. It stays hidden when there are none.
- On Insights, each takeaway card has an "Open" link to the tab it talks about.
- The outlier minutes log says "newest 20 of N" when it shows only part of the list.
- A crash report you can open in a browser. Next to each crash text in `crash-reports/`, WatchTower writes a `.html` file with the same name. It says what happened and what to do next, in the same words as the dashboard, and works with no dashboard or internet. WatchTower tries to write it as the server goes down, and writes or completes it on the next start. Admins can download it from the crash's details. It is as raw as the crash text and the server log, so share it with care. See [Crashes](https://github.com/djinnbanter/WatchTower/wiki/Crashes).
- The recovery tool's `dr` command now writes `watchtower-dr-report.html` beside its zip. Open that first. Its text is cleaned like a support pack. See [DR CLI Reference](https://github.com/djinnbanter/WatchTower/wiki/DR-CLI-Reference).
- The CPU display setting in Settings offers the four values the server understands: auto, panel, quota and host.
- A Modrinth tab on Mods. It runs a Modrinth check on demand and shows how many mods were found, not found and out of date. When Modrinth lookup is on during setup, the first check includes it.
- Support packs can be built your own way. The four templates are starting points; you choose which logs and how many lines, how many crash reports (or exactly which), Spark profiles, how much chart history, and which server details go in. The page shows an estimated size.
- Mod settings open in a window from the mod's page and from the Configs tab, which now lists mods on the left and their files on the right.

### Changed

- The dashboard listens on 127.0.0.1 by default. Before, a new install listened on every network address. To reach it from another machine, use an SSH tunnel, or set `dashboardBindHost = "0.0.0.0"` in `config/watchtower-server.toml` and restart. WatchTower shows a yellow banner while it listens on 0.0.0.0. A server that already has a saved value keeps it.
- Internet calls are off until you turn them on. That covers the update check, mod downloads and the version lookup before a mod change. A server that upgraded gets a one-time notice on Overview.
- One status word. Overview, the Issues list and the `/watchtower status` command all say Healthy, Degraded or Critical, and they agree. Hiding the only critical warning lowers the status.
- Crash reports you have not marked reviewed can hold the status at Critical. Mark them reviewed and they stop. The files stay on disk, and Overview and the Crashes page show the same count.
- A long tick in an otherwise healthy minute, usually an autosave, is shown as a save pulse and is not counted as lag. Two bad moments in the same minute still count.
- Issues from the health report (low memory, disk nearly full, server down, slow ticks, backups, pregen stalls and the rest) are decided by the built-in rules, the same as live issues. Switching a rule off in the Rulebook list removes its issue from reports.
- The disk-fill warning in reports uses the rulebook limit, 3 days by default, as the live check already did.
- Mod log advice comes from rules, in the game and in the DR viewer. The words are the same.
- A local rule with `window: report` can add its own issue to the health report, capped at warning. A local insight rule with `severity: none` hides its card. Insight rules can see your Minecraft version and loader, so `applies_to` works on them.
- The stale-log issue shows a recommended fix. A stale-log issue saved before a restart closes on the first check that finds the log fresh.
- A Support pack is scrubbed and says so. A disaster-recovery zip goes through the same redaction and carries a `redaction.json` that counts what was removed. Only the raw database copies under `storage/` are left as they are, with a note beside them.
- Quarantining a mod needs the `mods.disable` right, and so does undoing a quarantine. Before, `mods.mutate` was enough. An admin who has only `mods.mutate` can still undo a swap. The Quarantine and Undo buttons follow the same rule.
- Replies to `/watchtower` commands in the game start with `[WatchTower]`. A password reset from the console or in the game is written to the audit log. The first-sign-in line in the server log names the owner account.
- The `watchtower-cli` recovery tool prints plain hyphens where it used dashes, so Windows consoles show them right.
- Mod errors sent to the browser are short fixed phrases. The detail stays in the server log.
- The support pack grade follows Overview. A pack with no scorecard yet reads "warning" instead of "ok". A pack whose only open issue is critical still reads "ok" but shows the issue in the open count and the worst severity.
- The Sources page no longer has a Main-Thread Overhead plate.
- Server errors on routes that failed with a raw exception now come back as one plain sentence, and the detail goes to the server log.
- The built-in rulebook is version 2026.11.25.
- API and DR CLI. World pressure classifiers no longer carry `severity`; read the issue row. The DR CLI reports `issue.server.crash-loop`, `issue.crash.report-missing` and `issue.mod.set-changed` in place of `CRASH_LOOP`, `MISSING_CRASH_REPORT` and `MOD_SET_CHANGED`. Rows on `/api/rulebook/rules` carry `title`. A missing crash file answers 400 with a JSON error body, like other routes. New routes: `GET /api/server-facts`, `GET /api/players/week` and the cloud backup check routes under `/api/backups/sources/s3`, owner only.

### Removed

- The old intelligence-pack check. `GET /api/intel/packs` and `POST /api/intel/packs/check` are gone. An old pack file left installed from an alpha is ignored and the built-in rulebook runs. If you use `INTEL_PACK_URL`, set it in `watchtower/watchtower.conf` only. It is the address the rulebook download falls back to, and it no longer appears under Settings, Internet use.
- Six old field names that sat beside their real names. In `ops-cache.json`, the `activity`, `backups_live` and `world_pressure` blocks, and the crash block written by a reconcile, no longer carry `scanned_at`; read `updated_at`. `/api/mods/scan` no longer sends `new_mod_error_count` (use `corrupt_count`) or `scanned`. This matters only if you wrote a script that reads those files or routes. The dashboard does not use the old names, and old `ops-cache.json` files still load.

### Fixed

- The heap warning fires only when heap use is above its limit, not at it. The advice and the Desk bands now agree.
- Recorded incidents that share a start time now list in the same order, newest first, on JSON and SQLite storage.
- With the database engine, the Storage page now shows the time of the backup made when the server stops.
- A save that failed on a locked or missing file now says why in plain words, not a Java class name.
- A report interval of 0 minutes now saves as off, not as 1 minute.
- The Linux CPU reading works again on newer `sysstat` versions.
- The favicon went from 419 KB to under 2 KB, so the first load is lighter.
- The DR viewer shows plain titles for crash loop, failure with no crash report and changed mod set.
- A pause every five minutes that got worse over time. WatchTower rewrote its whole performance-history file on the game's main thread, and the file grew with uptime. That work now happens in the background, and the file cannot be left half-written if the server is killed.
- The server would not start with the mod on some setups. A library bundled inside WatchTower clashed with one NeoForge provides, and a dedicated server stopped at launch with a `ResolutionException`. The library is no longer bundled.
- More WatchTower work moved off the world thread: reading host CPU, disk and network numbers, checking the log for pregen progress, tidying chart history and saving a lag incident. WatchTower also measures its own tick cost and skips some extra scans while it is over budget.
- A large-pack lag capture no longer freezes the server (issue #5). Mod jar details are read in the background.
- Lag issues that never closed. After a spike, its entry on the Issues page stayed open. It is now marked resolved once the server has been healthy for about a minute, and a report no longer re-opens it. An incident you record with `/watchtower pin` closes the same way.
- The Issues list refreshes right away when a lag spike is captured or clears, and the same lag no longer shows twice.
- Healthy shows green and Degraded amber on Overview, and the grade tile is no longer blank.
- The sidebar account box shows who is signed in and their role.
- `Failed to write watchtower snapshot` no longer appears in the log right after boot.
- Not every crash with a failure note is called a "mod failed to load" any more. Watchdog follow-ups after a mod crash get the hang story and no false Chunky pregen blame. Paired crashes keep the link to the first report.
- The DR viewer no longer calls a crash "Mod failed to load" from a bare "Failure message:" line alone. Its crash explanations match the dashboard, and many crashes that said "could not determine a cause" are now explained.
- World disk size no longer counts the world folder and each dimension folder twice, and the space map total adds up when backups are on the map.
- Mod changes: a swap or quarantine uses a live jar hint only if it belongs to that mod. A batch request with a bad step is rejected with an error. Quarantining a high world-risk mod needs the same extra confirm as Disable. Installing an update needs a verified impact check, like a swap. Applying an update sends the Modrinth primary file hash.
- Mod downloads accept only `https://cdn.modrinth.com`, with no redirects, and the version must belong to the project you asked for.
- The baseline window you pick in the setup wizard is kept across restarts and used by the first audit.
- If the server stops during the first audit, the next start is not stuck on "already running".
- Saving the ops-log interval or backup folders takes effect without a restart. Cleanup stays off while a backup test restore is running.
- Login rate limits use the real remote address, so a spoofed `X-Forwarded-For` header no longer gets around them.
- Changing a password or turning on 2FA signs out your other sessions. WatchTower never writes the documented default password over an existing one.
- The folder picker browses only the folders the backup picker shows.
- Support packs scrub passwords in the middle of a line and in JSON, scrub hang dumps and snapshots before zipping, and name Spark profile files without attaching them raw. The quality checklist now tests the scrubbing.
- Disaster-recovery reports keep the last-good-start anchor and no longer widen to the full lookback.

### Upgrading from an alpha

- A regex mute in `watchtower.conf` that names one player's old join-clinic id no longer matches. Mutes written as `^JOIN_SYNC` still work.
- Some crash groups you marked reviewed, and some dismissed crash inbox items, show up again once. Crash kinds and fingerprints changed, so the old marks no longer match. Mark them again.
- An intelligence pack left installed from a beta is ignored. You do not need to remove it. If you set `INTEL_PACK_URL` in `watchtower.conf`, it keeps working as the rulebook fallback address.
- Scripts that read `scanned_at` or `new_mod_error_count` need the new names (see Removed).
- If your admins used `mods.mutate` to quarantine mods, give them `mods.disable` too.
- Internet calls stay off after the upgrade unless you already turned them on. Check Settings, Internet use.
- Replace both jars in `mods/` and restart. Your logins, settings and records carry over.

## [0.0.1-alpha.10] — 2026-08-02 (published as 1.2.0-beta.1)

**Artifacts:** `watchtower-neoforge-1.2.0-beta.1+mc1.21.jar` · `watchtower-cli-1.2.0-beta.1.jar`

Release: [v1.2.0-beta.1](https://github.com/djinnbanter/WatchTower/releases/tag/v1.2.0-beta.1) (**pre-release / beta**)

> **Beta:** expect rough edges. Try on a test pack first.

> **Updating from 1.1.x:** your existing dashboard login keeps working and becomes the **owner** — no reset. Everyone signs in again after the restart. Pre-upgrade file kept as `watchtower/dashboard-auth.json.pre-1.1.18.bak`.

- **Backup integrity verify** — Backups list shows Verified / Suspicious / Broken; Verify now; optional test restore into `watchtower/restore-verify/` only (never the live world)
- **Soft jar Disable / Enable** — Mods can rename a jar to `*.jar.disabled` (and back). Disabled jars stay in the list; filters All / Enabled / Disabled. Restart chip on Overview until you reboot. Admin/owner only — no Delete
- **World risk** — Badge when the save may depend on a mod (dimension folders / jar data). Extra confirm before disable. Issue if a disabled mod still has world dimension folders left behind
- **Named admin accounts** — owner / admin / viewer; Settings → Accounts (owner adds people and hands over a one-time temp password)
- **Audit log** — Settings → Audit log records settings, acks, suppressions, accounts, and sign-ins (`watchtower/audit-log.jsonl`, newest 2000 / 90 days)
- **Join & pack sync clinic** — rejects for mismatched channels / missing / wrong-version mods from `latest.log`; Issues `JOIN_SYNC` + Session → **Session activity** (joins / leaves / failed joins with **Copy fix**)
- **Session activity plate** — replaces Join clinic + Recent sessions with one right-column feed
- **Dashboard look** — bold blue accent, tighter corners, clearer gauge colours (metric vs healthy/warn), shared hero plates; less generic dark-SaaS chrome
- **React dashboard is the real app** — old Preact/alpha UI archived; packaging and docs follow `web/dashboard`
- **Insights → Storage Space map** — treemap of where disk goes (world / mods / logs / backups drill-in); meters and tables stay
- **Spark → Map** — pan/zoom chunk heat from the selected profile’s entity hotspots; click a square for chunk details
- **Insights → World** depth — dimension cards, compare bars, forceload + players (ties to 1.1.9 world pressure)
- **Live charts** — less jump/flash; calmer hover; better downsample
- **Snappier shell** — lazy routes, less query thrash, tabs scroll to top on change
- **Issues inbox** — severity groups only (Critical / Warning / Info); drift / silent-fail / world-pressure still show as Issues with the right Fix actions
- **Mods → Log errors** — Active / Reviewed + Mark reviewed
- **Support packs** — chooser is pack type + optional note + size; Customize files stays optional; tighter redaction and size accounting
- **Settings Appearance** — theme and accent on one row
- **Screenshots** — docs assets recaptured for Overview, Live, Insights, Mods, Issues, Crashes, Spark, Backups

## [0.0.1-alpha.9] — 2026-07-29 (published as 1.1.9)

**Artifacts:** `watchtower-neoforge-1.1.9+mc1.21.jar` · `watchtower-cli-1.1.9.jar`

Release: [v1.1.9](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.9)

> 1.1.8 (pack pin storytelling) is deferred — this release skips that number.

- **World pressure** — continuous entity/chunk census by dimension; item-storm / mob-spike classifiers vs quiet hours; Insights → World dimension cards show forceload share + players; Issues band (`WORLD_PRESSURE_ENABLED`). Never auto-cleans entities/chunks; Spark World still owns per-chunk hotspots

## [0.0.1-alpha.8] — 2026-07-29 (published as 1.1.7)

**Artifacts:** `watchtower-neoforge-1.1.7+mc1.21.jar` · `watchtower-cli-1.1.7.jar`

Release: [v1.1.7](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.7)

- **Silent script / datapack failures** — KubeJS, CraftTweaker, datapack JSON, and `/reload` errors that never crash become Issues (with a path when on the same log line); Active band **Script & datapack failures** (`SILENT_FAIL_DETECT_ENABLED`)

## [0.0.1-alpha.7] — 2026-07-28 (published as 1.1.6)

**Artifacts:** `watchtower-neoforge-1.1.6+mc1.21.jar` · `watchtower-cli-1.1.6.jar`

Release: [v1.1.6](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.6)

- **Uptime & restart hygiene** — Overview suggests a maintenance restart when uptime is long and GC/heap is worsening, plus the next quiet window from Schedule evidence; never auto-restarts (`RESTART_HYGIENE_ENABLED`)
- **Dashboard timezone** — Settings → Timezone (this browser only) shows Schedule and quiet-window times in your zone; stored data stays UTC

## [0.0.1-alpha.6] — 2026-07-28 (published as 1.1.5)

**Artifacts:** `watchtower-neoforge-1.1.5+mc1.21.jar` · `watchtower-cli-1.1.5.jar`

Release: [v1.1.5](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.5)

- **Watchdog and OOM force-kill detection** — when the previous session was killed from outside the JVM (OS/container OOM-killer or panel force-kill) with no Minecraft crash report, Crashes shows a **Killed** entry with the right fix (raise memory limit vs raise panel stop timeout); kill-switch `EXTERNAL_KILL_DETECT_ENABLED`

## [0.0.1-alpha.5] — 2026-07-28 (published as 1.1.4)

**Artifacts:** `watchtower-neoforge-1.1.4+mc1.21.jar` · `watchtower-cli-1.1.4.jar`

Release: [v1.1.4](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.4)

- **Pack drift lock** — same jar name + version with a different checksum shows as Jar drift on Issues (verify intentional — not labeled corrupted)
- **Client-only jars on Issues** — high-confidence likely-removable client mods appear under Client-only jars (not only Mods filters)

## [0.0.1-alpha.4] — 2026-07-28 (published as 1.1.3)

**Artifacts:** `watchtower-neoforge-1.1.3+mc1.21.jar` · `watchtower-cli-1.1.3.jar`

Release: [v1.1.3](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.3)

- **Weekly ops digest** — Insights → Digest (and a dismissible Overview card) summarizes the week: grade, crashes, disk change, MSPT trend, mod churn, and one “do this next” action; history stays local in `ops-cache.json`; optional kill-switch / cadence keys in `watchtower.conf` (`WEEKLY_DIGEST_*`); no email or webhooks

## [0.0.1-alpha.3] — 2026-07-26 (published as 1.1.2)

**Artifacts:** `watchtower-neoforge-1.1.2+mc1.21.jar` · `watchtower-cli-1.1.2.jar`

Release: [v1.1.2](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.2)



- **Setup 2FA QR code** — setup wizard and Settings Security show the server QR (`qr_data_url`) next to the manual key
- **Wizard discovery crash/issue counts** — finished discovery shows real crash and issue totals (not blank dashes)
- **Support Bundle Builder** — rail Support opens a chooser (presets, logs Off/Tail/Full, crashes, Spark, extras); async compose; redacted pack v4 (`environment.json`, recipe, budgets); Settings Quick download + Customize; Copy for Discord; Add to support pack from Logs/Spark
- **Zero-BAU Pass 4** — reviewing disk-fill / tick-lag Issues no longer reopens on daily days-until-full drift or lag entry-count changes (stable fingerprints)
- **Zero-BAU Pass 3** — action queue gates on ops backups/crashes; Issues Hidden works without facts; ops-first Backups/crash drivers; empty Mods/Insights/Startup/Overview + wiki retarget Scanning / Support (Initial discovery stays the one-time baseline)
- **Zero-BAU Pass 2** — Support facts stay out of the BAU report index; Overview no longer forever-stale with schedule Off; Mods tree + `/watchtower issues` use Scanning when no legacy facts; brief/status wording matches Support compose
- **Zero-BAU Pass 1** — ops-cache/state path locks on remaining writers; Issues ledger contracts (log stale `active`, disk projection fields, skip resolved lag, stable backup fingerprints); backup scans refresh Issues; Acknowledge all syncs `issues_live`
- **Backup Issues “lookback window”** — BAU Issues use a **24-hour** freshness gate (not report lookback); missing archive vs older-than-24h messages updated
- **Crash Scan stuck on Unknown** — manual Scan force-reclassifies all crash reports; ops enrich overrides weak facts labels
- **Crash groups showing Unknown** — NeoForge stacks classify as loader when no mod id; titles prefer exception/display label; continuous enrich no longer sticks on Unknown
- **Modrinth update blockers** — missing required dependencies show the Modrinth project title (not the raw project id)
- **First-login account setup** — username/password change gate runs before the wizard/audit (login no longer skipped it)
- **Wizard Options** — enable Modrinth lookup before Initial discovery
- **Wizard discovery progress** — live counts for logs / crashes / mods / issues when discovery finishes (dashes only while unknown)
- **Settings without Deep audit schedule** — General no longer shows schedule / lookback / incremental; optional legacy schedule is conf or `/watchtower schedule` only
- **Preview mode on live servers** — fixed embedded flag injection so the dashboard no longer shows fixture Preview mode when served from the mod
- **Fresh install empty dashboard** — Initial discovery runs a full deep audit baseline again (facts + brief); empty live `latest: {}` no longer blocks Overview; wizard hydrates stores when discovery finishes
- **Wizard Initial discovery** — blocking first-run deep audit baseline with ReportEngine stage progress; Next locked until complete; Watching + Scanning keep deltas after that
- **Wizard without Support schedule** — no scheduled-bundle step; use rail Support when you need a zip
- **Zero-BAU audit fixes** — scheduled tick runs Support compose (not full ReportEngine); ops-cache delta writes synchronized; Modrinth scan works without legacy facts; Modrinth/Updates tabs ungated; Sources shows last support compose time; `MODS_DEEP_MAX_JARS_PER_WAKE` enforced
- **Zero-BAU wiki (Z10)** — in-app Docs: Understanding Data Sources, Health Reports, Commands, dashboard guides, HTTP API, Configuration; Support compose is the operator ask
- **Zero-BAU hardening (Z11)** — preview fixture includes continuous `issues_live` + `mods_deep`; ops tick regression test (no StagingBuilder on 60s path)
- **SupportComposer (Z7–Z8)** — Support zip and `/watchtower run` / `/watchtower diagnostics` compose from continuous ops + rollups; `watchtower-facts-support-*` is for the zip only (BAU ignores `-support-` artifacts)
- **Session tab (Z6)** — live online roster poll + stats mtime cursor; no deep-audit CTAs
- **Activity gap backfill (Z5)** — large `latest.log` gaps backfill into ops activity asynchronously (`ACTIVITY_GAP_*`)
- **Post-continuous UX** — no Catch-up on the rail; Support compose for shareable zips; schedule defaults **Off** on new installs
- **Spark hardening** — auto-capture failure cooldown (~60s) instead of burning the full 15m window; list cache for unchanged profiles; lag↔Spark correlation window 60 minutes; Overview shows Spark summary; Issues Fix panel **Open in Spark**; sub-tab/profile remembered in the browser; import size limit 64 MB; docs/conf.example match reality (`SPARK_*`, no dead `RCON_SPARK_TPS`)
- **Modrinth cache** — fixed cache wipe after every scan (timestamps + update deps now persist); update labels match Fabric/Quilt/Forge/NeoForge; Overview banner respects lookup off; Ops KPIs fill after a scan
- **Continuous Issues** — background scans keep an Issues ledger so Active stays useful with schedule Off; provenance chips (Live / Scanning / Event / Deep audit); Issues UI no longer requires a facts file
- **Startup without report** — boot timeline can appear after the server finishes starting (ops-cache `startup_profile`)
- **Crash enrich on mtime** — new crash files get a light summary without a deep audit (`CRASH_ENRICH_ON_MTIME`)
- **Mods light on jar change** — jar add/remove refreshes side scores into ops-cache; Mods Overview prefers them when fresher than the last report
- **Spark Overview without report** — fresh on-disk / auto-capture profiles show on Overview even before a deep audit
- **Support zip sooner** — download a support pack (dashboard or `/watchtower diagnostics`) from ops data before the first deep audit
- **New installs** — scheduled deep audits default Off
- **Data sources copy** — Watching / Scanning / Deep audit framing; Issues peeks + background scan cover day-to-day without a full audit
- **Mods UI consistency** — catalog rows match Issues/Crashes inbox; secondary-tab search in chrome; Forensics EmptyState
- **Crashes inbox** — list rows match the Issues inbox look
- **Overview Storage UX** — dropped RAM free; tighter dial + World/RSS layout, dimension share %, Classic Sass polish
- **Live RAM used** — toolbar + chart show host RAM used instead of free
- **Live toolbar vitals** — CPU, RAM used, and temps join TPS / MSPT / Players in the top bar
- **Overview storage dial** — “Disk used” above the dial; center shows only the %
- **Live temp dials** — title above the dial; center shows only the temperature
- **Live network / host temps on large screens** — Network and Host temperatures sit side-by-side from 1200px
- **Live network layout** — Receive / Send stack like host temps: graph left, animated Mbps on the right
- **Live disk read/write charts** — preview again fills Disk read/write (and net) history from envelope I/O; write-latency chip moved out of the chart grid
- **Live host temps** — CPU package and Ambient stack one above the other; dial on the right of each graph
- **Sass rail width** — side nav matches Aero width (no longer wider)
- **Live chart readout** — current value sits in the card header next to the title (not on the plot); hover still updates it
- **Live toolbar UX** — status + vitals sit together; Window / Poll / Pin lag stay on the right; freshness age only (no second “Live”); Sass Classic vitals and window chrome
- **Live 5m window** — range picker now includes **5m** before 15m
- **Sass Live chart polish** — taller plots; smaller left/bottom axis gutters
- **Sass Live thermal + network** — temp gauges and network strip match Classic cards (no aero glow / hard cyan)
- **Sass Insights heatmaps** — Patterns → Schedule maps follow the skin palette (orange accent under Sass, not blue); tighter Classic cell chrome
- **Sass chart wells** — Live/Overview graphs no longer show a harsh black inset border; plot blends with the card
- **Sass skin polish** — darker OLED black theme; mission tone washes fixed; Classic vitals/trust chrome cleaned up
- **Overview mission band** — denser two-row layout: compact grade + verdict on top, full-width live vitals strip below; KPI chips as a tight wrap
- **Sass skin (Classic v1.0 look)** — rail **Skin** cycles Aero (default glass) ↔ Sass (Deep Orange `#FF5722`, Inter + JetBrains Mono, glass cards, solid orange active rail, pill Run Report, left severity bars); pairs with Theme (dark / light / black)
- **Config and launch audit** — Startup shows a read-only Launch & config audit for `server.properties` (consider raising/lowering); Insights → Configs lists the same rows next to JVM flag advice; dismiss per key in the browser; `GET /api/config-audit`; padded Card/ListRow layout on Startup and Configs
- **Incident story timeline** — Activity shows a stitched “what happened” card when lag, crash, mod change, and backup signals line up; Overview teasers the latest story with a jump to Activity (demo fixture includes a sample story); Activity page layout cleaned up for clearer hierarchy
- **Blank dashboard after motion revival** — fixed Overview crash (`DUR is not defined` in vitals) and bad `AnimatedNumber` import paths
- **Motion revival** — mount-once page enters (no Overview/Live poll flash), metric count-ups from 0 on tab open and tween on change, animated gauges, one-shot chart reveals, bar grow-in, heatmap stagger, tab transitions, and safer button press feedback; respects `prefers-reduced-motion`
- **Spark profile subtabs** — Overview / Mods / World / Over time / Technical: plain labels, glossed tick rate/time, numbered next steps, mod spotlight, friendly entity names; section headers and cards get real padding
- **Spark tab UX polish** — padded Refresh/Import buttons; collapsible capture help; clearer empty + import chrome; profile meta row
- **Spark tab Refresh + Import from URL** — toolbar Refresh rescans disk; paste a `spark.lucko.me` link to download once into `watchtower/spark-upload/`; unreadable profiles show a skipped notice; `source_path` stays relative for deep links
- **Modrinth false updates** — no longer flags an older parent-MC build (e.g. Farmer’s Delight `1.21-1.2.4`) as an update over a newer `1.21.1-*` install; pack MC prefers patch-level jar/version votes
- **Empty Minecraft version on live reports** — server now always stamps MC + loader into snapshot/`platform.json` (with `VERSION_STRING` fallback); Modrinth uses that before guessing from jars
- **Server won't start with C2ME** — fixed JPMS split-package crash (`watchtower` vs jar-in-jar common both exporting `dev.mcstatus.watchtower`); drop in a fresh jar from `releases/latest`
- **Disk fill projection** — Overview/Insights Storage show days-until-full; Live write latency; Issue `DISK_FILL_PROJECTED` when runway is short; MSPT↔disk write correlation
- **Performance baseline** — Insights → Patterns: freeze a known-good window, flag when the last 7 days are ≥10% slower; **Set new baseline**; Overview teaser; Settings → Monitoring toggles
- **1.1.x quality pass** — Monitoring settings stick after save; baseline healthy gate ~30 min; Configs prefers report JVM health; Restart uses unreviewed crash time
- **RAM right-sizing** — Insights → **Configs**: conservative “do I need more RAM?” card from 7d+ heap history vs `-Xmx` (blocks “add RAM” when single-thread bound; GC-bound only when pressure is not already high)
- **Live chart order** — GC pause % wall sits after Players online
- **Backup false “failure” + Scan now** — lookback alone no longer shows **Backup failure** (warn days drive stale); hybrid fresh local or external is OK; Backups **Scan now** refreshes inventory / Overview / Issues without a full report
- **Safe to restart** — Overview Restart card: Safe / Caution / Wait from backups, pregen, players, disk, and recent crashes (informational only)
- **GC / JVM health** — Live shows GC pause % of wall, heap pressure, and flags profile; **Insights → Configs** recommends the best Aikar / flags.sh baseline for this Java/Minecraft/heap, lists missing flags worth adding, and shows a paste box when useful (card spacing fixed so padding is visible); Insights Load adds heap/GC columns; Issues can raise **GC / heap pressure** when the heap is full or GC is eating wall time — without shaming custom/ZGC setups
- **Issues / Crashes selection** — clicking another row switches the detail pane; leaving the tab is no longer blocked (selection no longer fights URL navigation or freezes a stale Issues tree)
- **Dashboard thrash while offline** — connection-lost no longer freezes tab switching (was re-rendering the shell on every failed poll)
- **Dashboard UI polish** — clearer glass cards, shared Issues/Crashes/Mods search chrome, honest Live/report freshness stamps, Fix-first queue details, `/` j/k `r` shortcuts on queues, Modrinth links show they open in a new tab
- **v2 ALPHA concept preview removed** — interactive mock on `:8081` scrapped; 1.x dashboard unchanged
- **Auto-Spark lag capture** — opt-in in Settings → Monitoring (off by default): on critical lag, Watchtower can run Spark ~45s, save a profile on disk, and show which mod was chewing the tick in Issues + Spark
- **Auto-Spark lag peek** — attaching Spark to a lag incident no longer reopens a resolved Issues row
- **Roadmap page** — rebuilt to match the share poster (legend, situation panels, promises)
- **Roadmap share image** — neo-Frutiger Aero poster of the public roadmap
- **Roadmap** — rewritten for clarity (today / coming next by situation / later / not our job); wiki + in-app tab match
- **Navigation** — rail tabs and page subtabs update immediately again (no F5); same root-render stall as Live charts
- **Live charts** — fixed blank charts when navigating to Live (no more F5); uPlot survives dashboard re-renders and samples fetch immediately on entry
- **Overview layout** — healthy/steady Overview keeps a 2-column layout (instruments stacked + triage side), matching incident mode at the same width
- **Modrinth updates** — fixed false “0 updates” on NeoForge when Minecraft version wasn’t on the mods list; scan now resolves MC from snapshot/Spark/NeoForge mapping
- **Mods list** — only top-level jars in mods/; nested jar-in-jar mods show on the parent Details pane
- **Report Retry** — failed Run Report modal now shows Retry (and Run again after success)
- **Dashboard updates stick** — live HTML/JS/CSS no longer cached aggressively, so Overview layout matches the jar after refresh
- **Startup boot phases** — fixed absurd phase durations when a log line lacked a timestamp; phases stay within total boot time
- **Spark preview** — five fixture profiles load on the Spark tab in preview (selector + Summary/Mods/World/Window/Advanced use parser-shaped mock data)
- **Roadmap page** — new System rail tab with a glass showcase of what’s coming next (Live today, vision themes, fleet/alerts horizons, trust chips, GitHub CTA)
- **Instrument plate across pages** — Overview-style glass + tone wash + top gradient hairline on featured cards, Live charts/thermals, Session/Startup heroes, Sources, Mods forensics KPIs, and other verdict surfaces
- **Overview Storage** — Heap tile removed from Storage (still in vitals); smaller disk used % readout
- **Live charts** — paint filled immediately again (no empty stagger/reveal; samples prefetch at boot)
- **Dashboard navigation** — rail clicks and back/forward now switch pages reliably again (signals SCU patch + root re-render on route changes)
- **Overview vivid & alive** — glowing grade beacon, channel-coloured live vitals (clear numbers, no sparklines), one consolidated status chip strip (MC / loader / Java / session / mods / backup), colour-washed instruments, and triage as a flush glass list; Heap vital restored; honours reduced-motion
- **Overview mission control** — grade + vitals hero band, trust chips, instrument cards (Storage dial, Boot strip); less duplicated status chrome
- **Rail brand header** — glass plate + icon cradle, stronger WatchTower wordmark, quiet “Server ops” tagline
- **Rail + topbar UX** — Reports glass plate; System label; Theme/Collapse tool row; collapse restores on boot; mobile drawer always expanded; short Live/Offline + freshness chips; Search primary then quiet Inbox; theme stays on the rail
- **Issues / Crashes / Mods chrome parity** — shared glass search+filter strip; Mods detail uses Crashes panel chrome; sticky detail panes without nested scrollbars
- **Issues tab overhaul** — Active / Reviewed / Tools; list+detail with Fix | Details (same panel/step chrome as Crashes); Hidden under Tools; deep links via `view` + `issue`
- **Crashes subtabs** — Review / Reviewed / Tools; list+detail with Fix | Evidence | Details; Tools for Scan, Mark all, Find owning jar
- **Crashes inbox list** — collapsible day groups; Today expanded by default
- **Crashes Fix pane** — numbered step cards, clearer action tiers, confidence in header
- **Crashes Evidence & Details** — shared panel chrome with Fix; grouped Details sections; richer Evidence layout
- **Crashes list layout** — styles.css rebuild so list rows render as a proper stack (not overlapping bare buttons)
- **Mods → Modrinth** — dedicated scan tab (KPIs, progress/ETA, Overview banner); reports no longer call Modrinth (cache-only); optional auto-scan after mod changes
- **Mods Overview catalog** — paginated full list (25 per page, First/Prev/Next/Last) with sort (Name, Mod ID, Server→Client, Updates first, Version); remembered in the browser
- **Mods list/details** — 50/50 split; details pane two columns; pagination instead of nested list scroll
- **Mods Client/server signals** — Modrinth logo + plain labels (Server required / Client only) instead of raw `modrinth:…` keys
- **Mods subtabs** — removed Client-only and Dependencies pages; dependency trees now live in an expandable section on Overview / Updates detail panes
- **Mods → Updates** — pack-impact verdicts for Modrinth-compatible outdated jars (see main [CHANGELOG.md](https://github.com/djinnbanter/WatchTower/blob/main/CHANGELOG.md))
- **Themed scrollbars** — soft sky-glass thumbs across the dashboard

---

## [0.0.1-alpha.2] — 2026-07-13 (published as 1.1.0)

**Artifacts:** `watchtower-neoforge-1.1.0+mc1.21.jar` · `watchtower-cli-1.1.0.jar`

Release: [v1.1.0](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.0)

Watchtower **1.1.0** builds on **1.0.0** / **1.0.0a** with a large ops toolkit upgrade:

### Dashboard

- **Overview welcome** — personalized greeting with hostname and a short live status summary
- **Session** — cleaner player roster (vitals → top playtime → directory; online-first sort)
- **Insights Patterns** — Overview / Schedule / Load / Incidents sub-panels with Schedule heatmaps
- **Setup wizard** — live discovery audit, optional 30-day baseline, actionable Backups / schedule / Security steps
- **Backups Not tracking** — opt out of backup age Issues and nudges while keeping folder paths
- **UI polish** — clearer type scale, tooltips, loading spinners, Crashes/Spark/Logs chrome

### Intelligence & triage

- Crash fix advice is evidence-first (Create/watchdog/OOM and related playbooks)
- Declarative crash rule packs, mod forensics, and CA parity crash kinds
- Crash inbox groups, Startup boot profile, Logs viewer, Issues acknowledge / Reviewed
- Modrinth identity + update hints (opt-in); assisted jar mutate requires mods.mutate

### Live & chrome

- Live chart windows through 30d, collapsible sections, System temps-only dials
- Neo-Frutiger Aero glass themes; Run Report stage progress
- Short guided tour: one card per rail page

---

## [0.0.1-alpha.1] — First test release — 2026-06-24 (published as 1.0.0)

**Artifacts:** `watchtower-neoforge-1.0.0+mc1.21.jar` · `watchtower-cli-1.0.0.jar`

Watchtower **1.0.0** is the complete ops toolkit for NeoForge **1.21.x** Linux servers:

### Core

- Live dashboard at `:8787` with login + optional 2FA
- Scheduled health reports (default twice daily) with plain-English **brief** + **facts** JSON
- Disaster recovery CLI + browser DR viewer when the server will not boot
- **GPL-3.0-or-later** · one mod JAR for Minecraft **1.21.1** through latest **1.21.x** (`+mc1.21`)

### Dashboard tabs

- **Overview** — vitals, server health peek, performance insights teaser, setup resume card
- **Live** — TPS, MSPT, CPU, RAM, disk, network charts with linked time range
- **Insights** — busy/quiet hours, lag patterns, mod changes, storage trends, CSV export
- **Issues** — prioritized fix list from reports + live lag/mod peek
- **Crashes** — crash review with pre-crash context
- **Mods** — full mod list, log errors, conflict guidance
- **Backups** — folder inventory + panel/cloud heartbeat tracking
- **Activity** — live event ledger and lag spike incidents
- **Session** — roster, peak players, search/sort, copy UUID
- **Spark** — profiler workflow, profile picker, five detail sub-tabs
- **Sources** — freshness matrix for live vs scan vs report data
- **Docs** — full operator wiki built into the dashboard

### Operator tools

- **Setup wizard** — first-run audit, backups, schedule, optional 2FA (`?setup=1` to reopen)
- **Settings → Backups** — 2-step panel backup setup with test heartbeat
- **Settings → Monitoring** — read-only poll intervals and retention
- Always-on background scan (~60s) for logs, crashes, mod errors, and activity
- Version chip + update banner (GitHub / Modrinth check)
- Hosted-panel metrics honesty (cgroup labels, trust badges)

### Commands

`/watchtower run`, `brief`, `status`, `issues`, `schedule`, `diagnostics`, `url`, `pin`, `dashboard reset-password`

---

## Links

- [Release v1.1.0](https://github.com/djinnbanter/WatchTower/releases/tag/v1.1.0)
- [Release v1.0.0](https://github.com/djinnbanter/WatchTower/releases/tag/v1.0.0)
- [[Roadmap]] — what is planned next
