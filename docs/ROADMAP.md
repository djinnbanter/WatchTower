# Roadmap

This page lists what WatchTower does today, what is being built next, and what it will not try to be. It is for server owners deciding whether WatchTower fits their server.

WatchTower is ops software for Minecraft servers. It runs **on your machine**: you add one jar to your server and open the dashboard it serves. No cloud account. Nothing leaves your host unless you choose to share it.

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

- **Live dashboard**: TPS (ticks per second), tick lag, CPU, memory, and players updating while you watch
- **Watching + Scanning** — charts and Issues stay current without homework every visit
- **Fix inbox** — prioritized problems from continuous Scanning
- **Crash intelligence** — names the likely mod and the fix in plain English
- **Smart mod list** — Modrinth lookups, pack-impact updates, conflicts, client-vs-server hints
- **Performance Insights** — busy vs quiet hours, storage trends, config health, and baseline “slower than normal”
- **Spark integration** — turn a profile into “what ate the tick,” plus opt-in auto-capture on critical lag
- **GC / JVM + RAM advice** — Live GC pause % of wall, flags profile, and a conservative “do I need more RAM?” card
- **Config audit** — read-only keep / tweak / why for `server.properties` and startup flags
- **Safe to restart? + incident stories** — Overview checklist before `/stop`; Activity stitches lag → crash → missed backup
- **Smarter restart advice** — suggest a maintenance window from uptime and GC trends (your panel still does the restart)
- **Pack drift lock + client-only Issues** — checksum drift + high-confidence client-only jars on Issues
- **Weekly ops digest**: Insights → Digest plus an Overview teaser. It covers grade, crashes, disk, MSPT (milliseconds per tick) trend and one next action (local only)
- **External kill detection** — OS OOM-killer vs panel force-kill when there is no crash report (Crashes **Killed** chip + correct fix)
- **Silent script / datapack failures** — KubeJS / CraftTweaker / datapack /reload errors that never crash become Issues
- **World pressure / farm storytelling** — continuous entity & chunk census; item storms, mob spikes, unattended loaders on Insights → World + Issues
- **Join & pack sync clinic** — failed join → named mod diffs on Session → Join clinic + Issues; player-safe Copy fix (read-only)
- **Named admin accounts + audit log** — owner / admin / viewer logins; the **Accounts** and **Audit Log** tabs in Settings (`watchtower/audit-log.jsonl`)
- **Disk runway** — roughly how many days left, not just “82% full”
- **Sources** — poller freshness and next data pulls
- **Ops extras** — backups (local + Alpha panel/cloud), sessions, activity, logs, startup, Settings, and Help Center
- **Support packs** — redacted zip builder (presets, logs, crashes, a Spark profile list, Copy for Discord) when you need to share
- **Secure by default** — login, optional 2FA, honest metrics on hosted panels
- **Disaster recovery** — CLI + browser viewer when the server won’t boot

---

## Coming next

Grouped by situations every modded-server admin hits. Each line is one planned capability.

### When the server lags

*(Farm and chunk-loader trouble is covered by world pressure. See Works today.)*

### When you need to trust a restart or understand an outage

*(Restart advice is covered. See Works today.)*

### When players can't join or the pack drifts

*(The join clinic is covered. See Works today.)*

- **Pin a known-good pack** — freeze a good modlist; get a banner and named diff when jars drift
- **Mod Tree**: a map of the pack: which mods sit on which, and which are shared libraries. Not in the sidebar, and not ready in this version.

### When the world itself is the problem

- **Corrupt chunk playbook** — crash points at a likely region; guided stop → backup → repair path (no silent world wipes)

*(Farm and item-storm stories and silent script failures are covered. See Works today.)*

### For teams and checking in on the go

*(Named accounts and the audit log are covered. See Works today.)*

- **Public status page** — "are we up?" for Discord, without exposing the dashboard
- **Maintenance windows** — scheduled restarts stop looking like mystery outages
- **Mobile glance** — a fast phone-friendly health check you can pin to your home screen

### When you need to act or ask for help

- **Live command bridge** — preview and run safe triage commands (e.g. pause Chunky) from the dashboard; confirm first
- **Optional anonymous diagnostics**: after a report (with a daily cooldown), opt-in operators can send a redacted package of that report plus the full crash and log files it used, so WatchTower can learn real failures. Off by default; previewable; no continuous log streaming

---

## Later (bigger bets)

Parked apply / onboarding polish (still wanted, not scheduled):

- **First-hour sanity check** — green/amber/red on Java, loader, client-only jars, missing deps
- **Safe guided fixes** — apply vetted `server.properties` changes with preview and undo
- **Jar quarantine**: in progress. Move a bad or client-only jar aside instead of deleting it, with Undo (dashboard and mutate API).
- **Assisted Safe updates**: in progress, with the single-swap path shipping. The Modrinth Safe path downloads, verifies, backs up the old jar and swaps it. Batch and install come later.
- **Player-safe ops context** — lag vs timeout hints and richer restart roster
- **Player-safe explain / richer Discord paste** — short player blurb vs admin detail beyond today's support pack
- **Config secret sniff** — catch webhooks/tokens in known config paths
- **Did that update help?** — before/after performance after a mod change

Bigger bets:

- **Insights schedule intelligence** — 7d vs 30d habit trends on Patterns → Schedule (`3 (−2)` style), local-time calendars, restart/event window tips, and drift teasers when the week stops matching the month (local data only)
- **Fleet view** — TPS, crashes, and backups across many servers (proxy-aware for Velocity/Bungee); local hub first, optional **WatchTower Cloud** later for remote fleet + history when nodes go dark
- **WatchTower Cloud (paid, optional)**: same mod and pairing code; remote ops desk, multi-server account, retention and alerts. The local dashboard stays free forever
- **Alerts that reach you** — Discord / webhook pings for crashes, lag, stale backups, and pregen stalls (host-side and/or Cloud)
- **More platforms**, with the same dashboard and workflow, in this order:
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

- **Your data stays yours** — local-first; no telemetry; no log uploads by default (optional anonymous diagnostics contribution is explicit opt-in only; optional **WatchTower Cloud** sync is a separate paid opt-in)
- **You’re in control** — opt-in network features; preview and undo for risky actions; no quiet edits to mods or the world
- **Ops, not surveillance** — help run the server; don’t track players like an analytics product
- **Drop-in beside your host**: one jar added to your server, not a second control panel

---

## Help shape it

- **Vote and request:** [GitHub Issues](https://github.com/djinnbanter/WatchTower/issues)
- **Get running:** [Installation](https://github.com/djinnbanter/WatchTower/wiki/Installation) · [Troubleshooting](https://github.com/djinnbanter/WatchTower/wiki/Troubleshooting)
