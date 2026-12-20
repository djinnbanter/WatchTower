# Health reports

WatchTower keeps the dashboard current on its own, so you do not need to run a report to see how the server is doing. This page explains the difference between the live tabs and a pack you share, lists the problem types you may see, and covers an optional report schedule left over from older versions.

---

## Live tabs and shared packs

| Live tabs | Support pack |
|-----------|--------------|
| **Live**, **Issues**, **Crashes** and **Mods** stay current through Watching and Scanning. | A frozen zip with a short summary, for someone outside your team. |
| Open [[Sources]] to see how fresh each source is. | Made from the top-bar **Support Pack** button. |

Watching and Scanning give you a daily path with no homework. See [[Understanding-Data-Sources]]. To build a zip for a host or a mod author, follow [[Build-a-Support-Pack]].

---

## Problem types you may see

These show in [[Issues]] and in `/watchtower issues`. Examples:

| ID | Plain English |
|----|---------------|
| `issue.server.down` | The server is not running |
| `issue.memory.oom` | The server ran out of memory |
| `issue.crash.report-waiting` | Crash files are on disk |
| `issue.disk.high` | The disk is almost full |
| `issue.disk.jump` | Disk use jumped since the last check |
| `issue.lag.cant-keep-up` and `issue.lag.tps-low` | The server cannot keep up. TPS means ticks per second. |
| `issue.lag.mspt-now` | Ticks are slow right now. MSPT means milliseconds per tick. The live slow-ticks warning is a separate issue. |
| `issue.lag.mspt-high` | The server is struggling, found by the live scan |
| `issue.server.soft-hang` | The process is up but ticks are frozen |
| `issue.backup.*` | A backup is not set up, missing or stale |
| `issue.mod.update-conflict` | Mod version problems |

Older versions used ids such as `DISK_HIGH` and `TICK_LAG`. An old id in the mutes in your `watchtower.conf` still works.

---

## Optional schedule (legacy deep audits)

Older versions ran deep reports on a timer. That schedule is optional now. A new install has it off, and you do not set it up in Settings. Watching and Scanning cover the daily work. Upgraded servers keep the schedule they already had until you turn it off.

| Command | Effect |
|---------|--------|
| `/watchtower schedule show` | Shows the current mode |
| `/watchtower schedule set 60` | Runs every 60 minutes (any number of minutes) |
| `/watchtower schedule off` | Turns the schedule off |

These need OP level 2 by default. You can also set the keys in `watchtower/watchtower.conf`:

| Key | Default on a new install | Notes |
|-----|--------------------------|-------|
| `REPORT_SCHEDULE_MODE` | `off` | `wall_clock`, `interval` or `off` |
| `REPORT_WALL_CLOCK_HOURS` | `0,12` | Hours 0 to 23, in server local time |
| `REPORT_INTERVAL_MINUTES` | `720` | Used when the mode is `interval` |

A scheduled run exports `watchtower-facts-*.json` and `watchtower-brief-*.txt` snapshot files. Every live screen in the dashboard reads live server data and works normally without ever generating a health report.

---

## See also

- [[Build-a-Support-Pack]]
- [[Understanding-Data-Sources]]
- [[Sources]]
- [[Commands]]
- [[Configuration]]
- [[Troubleshooting]]
