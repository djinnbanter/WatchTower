# Roadmap

This page lists what WatchTower does today, what is being built next, and what it will not try to be. It is for server owners deciding whether WatchTower fits their server.

WatchTower is ops software for Minecraft servers. It runs **on your machine**: you add one jar to your server and open the dashboard it serves. No cloud account. Nothing leaves your host except the daily rulebook check, which you can switch off in setup or in Settings, Internet use.

**Today:** NeoForge **1.21.x** · **Coming later:** Fabric, Minecraft **26.x** and **1.20.1**, and Paper  
[Modrinth](https://modrinth.com/mod/watchtower) · [Changelog](../CHANGELOG.md) · [Install guide](https://github.com/djinnbanter/WatchTower/wiki/Installation)

Releases ship when they’re ready, with no fake dates. When something lands, it shows up in the [Changelog](../CHANGELOG.md).

---

## How to read this

| Section | Meaning |
| ------- | ------- |
| **Works today** | Already in the jar you can download |
| **Coming next** | Planned work, grouped by the problem it solves for you |
| **Later** | Bigger bets (fleet, alerts, more loaders) |
| **Not our job** | Things other tools do better, so we stay out of the way |

Nothing here is a contract. Loud community requests move up the list.

---

## Works today

If you install WatchTower now, you already get:

- Live dashboard: TPS (ticks per second), tick lag, CPU, memory and players, updating while you watch.
- Watching and Scanning: charts and Issues stay current without homework every visit.
- Fix inbox: problems from continuous Scanning, with the most urgent first.
- Crash intelligence: names the likely mod and the fix in plain English.
- Mod list with Modrinth lookups: pack-impact updates, conflicts and client-versus-server hints.
- Performance Insights: busy and quiet hours, storage trends, config health, and a baseline for "slower than normal".
- Spark integration: turns a profile into "what used the tick", plus opt-in auto-capture on critical lag.
- GC, JVM and RAM advice: Live shows GC pause as a share of wall time and a flags profile, and a cautious "do I need more RAM?" card.
- Config audit: a read-only keep, tweak or why for `server.properties` and startup flags.
- Safe to restart and incident stories: an Overview checklist before `/stop`, and an Activity card that stitches lag, a crash and a missed backup together.
- Restart window suggestion: proposes a maintenance window from uptime and GC trends. Your panel still does the restart.
- Pack drift lock and client-only Issues: checksum drift and likely client-only jars show up on Issues.
- Weekly ops digest: Insights, Digest, plus an Overview teaser. It covers grade, crashes, disk, MSPT (milliseconds per tick) trend and one next action. Local only.
- External kill detection: tells an OS out-of-memory kill from a panel force-kill when there is no crash report, with the matching fix.
- Silent script and datapack failures: KubeJS, CraftTweaker and datapack `/reload` errors that never crash the server become Issues.
- World pressure: a continuous entity and chunk census, with item storms, mob spikes and unattended loaders on Insights, World and on Issues.
- Join and pack sync clinic: a failed join names the mod differences on Session activity and Issues, with a player-safe Copy fix (read-only).
- Named admin accounts and audit log: owner, admin and viewer logins, with the Accounts and Audit Log tabs in Settings (`watchtower/audit-log.jsonl`).
- Disk runway: roughly how many days are left, not just "82% full".
- Sources: poller freshness and the next data pulls.
- Ops extras: backups (local, with alpha panel and cloud checks), sessions, activity, logs, startup, Settings, and the Docs page.
- Support packs: a redacted zip builder (presets, logs, crashes, a Spark profile list, Copy for Discord) for when you need to share.
- Sign-in and metrics: login with optional 2FA. Memory charts show RAM in use, not a free-memory figure that hosting panels can make misleading.
- Disaster recovery: a CLI and a browser viewer for when the server will not boot.

---

## Coming next

Grouped by situations every modded-server admin hits. Each line is one planned capability.

### When the server lags

*(Farm and chunk-loader trouble is covered by world pressure. See Works today.)*

### When you need to trust a restart or understand an outage

*(Restart advice is covered. See Works today.)*

### When players can't join or the pack drifts

*(The join clinic is covered. See Works today.)*

- Pin a known-good pack: freeze a good mod list, and get a banner and a named diff when jars drift.
- Mod Tree: a map of the pack, showing which mods sit on which and which are shared libraries. It is not in the sidebar and is not ready in this version.

### When the world itself is the problem

- Corrupt chunk playbook: when a crash points at a likely region, a guided path of stop, backup, then repair. No silent world wipes.

*(Farm and item-storm stories and silent script failures are covered. See Works today.)*

### For teams and checking in on the go

*(Named accounts and the audit log are covered. See Works today.)*

- Public status page: an "are we up?" page for Discord that does not expose the dashboard.
- Maintenance windows: scheduled restarts stop looking like mystery outages.
- Mobile glance: a quick health check made for phones that you can pin to your home screen.

### When you need to act or ask for help

- Live command bridge: preview and run safe triage commands, such as pausing Chunky, from the dashboard. It asks you to confirm first.
- Optional anonymous diagnostics: after a report (with a daily cooldown), owners who opt in can send a redacted package of that report plus the full crash and log files it used, so WatchTower can learn real failures. Off by default, previewable, and no continuous log streaming.

---

## Later (bigger bets)

Parked apply / onboarding polish (still wanted, not scheduled):

- First-hour sanity check: a green, amber or red result for Java, loader, client-only jars and missing dependencies.
- Safe guided fixes: apply vetted `server.properties` changes with a preview and undo.
- Jar quarantine, in progress: move a bad or client-only jar aside instead of deleting it, with Undo (dashboard and mutate API).
- Assisted Safe updates, in progress, with the single-swap path shipping: the Modrinth Safe path downloads, verifies, backs up the old jar and swaps it. Batch and install come later.
- Player-safe ops context: lag versus timeout hints and a richer restart roster.
- Player-safe explain and a richer Discord paste: a short player note next to the admin detail, beyond today's support pack.
- Config secret sniff: catch webhooks and tokens in known config paths.
- "Did that update help?": before and after performance for a mod change.

Bigger bets:

- Insights schedule trends: 7-day versus 30-day habits on Patterns, Schedule (shown like `3 (-2)`), local-time calendars, restart and event window tips, and a note when the week stops matching the month. Local data only.
- Fleet view: TPS, crashes and backups across many servers, proxy-aware for Velocity and Bungee. A local hub comes first, with optional WatchTower Cloud later for remote fleet and history when nodes go dark.
- WatchTower Cloud (paid, optional): the same mod and pairing code, with a remote ops desk, a multi-server account, retention and alerts. The local dashboard stays free.
- Alerts that reach you: Discord and webhook pings for crashes, lag, stale backups and pregen stalls (host-side, Cloud, or both).
- More platforms, with the same dashboard and workflow, in this order:
  1. Fabric **1.21.1**
  2. NeoForge and Fabric **26.x**
  3. Forge and Fabric **1.20.1**
  4. Paper and Purpur

---

## Not our job

We stay focused so the product stays clear:

| We don’t replace… | Use instead / leave alone |
| ----------------- | ------------------------- |
| Host panels (start/stop, files, console) | Pterodactyl, Crafty, AMP, bare metal, etc. |
| Player analytics (retention, GeoIP, leaderboards) | [Plan](https://www.playeranalytics.net/) and similar |
| Client GPU / graphics crash tooling | Doesn’t apply to headless dedicated servers |

WatchTower **does** show who’s online during lag or crashes. That’s ops triage, not surveillance.

---

## Promises that don’t change

- Your data stays yours: local-first, no telemetry and no log uploads by default. Optional anonymous diagnostics are explicit opt-in only, and optional WatchTower Cloud sync is a separate paid opt-in.
- You are in control: network features are opt-in, risky actions get a preview and undo, and nothing quietly edits your mods or world.
- Ops, not surveillance: WatchTower helps run the server and does not track players like an analytics product.
- Drop-in beside your host: one jar added to your server, not a second control panel.

---

## Help shape it

- Vote and request: [GitHub Issues](https://github.com/djinnbanter/WatchTower/issues)
- Get running: [Installation](https://github.com/djinnbanter/WatchTower/wiki/Installation) · [Troubleshooting](https://github.com/djinnbanter/WatchTower/wiki/Troubleshooting)
