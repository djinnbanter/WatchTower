# Dashboard Overview

**Overview** is the first screen after sign-in. It answers one question, "is the server okay?", and points you at the page that helps next. This page is for anyone who checks the server daily.

## What you see

| Panel | What it shows |
|-------|---------------|
| **Health grade** | One word for the whole server: Healthy, Degraded or Critical |
| **Low-TPS minutes (24h)** | Minutes in the last day when ticks per second (TPS) fell below the warning level |
| **Tick time p95** | The slow end of tick time in milliseconds (MSPT, milliseconds per tick) over the last day |
| **Open crashes** | Crash groups you have not reviewed |
| **Reboot Readiness & Posture** | Whether now is a good moment to restart |
| **Live Telemetry Vitals** | Current TPS, tick time, memory, players and CPU |
| **World & Storage** | World size, disk use and how long the disk will last. Detail is on the **Storage** page, see [[Storage-Page]] |
| **Attention Queue** | The next things to open: issues, crashes, backups |
| **Under Observation** | An incident card for a recent lag spell, with its TPS, MSPT and a short story. A link opens the Spark call tree |
| **Weekly Ops Digest** | A dismissible weekly summary. History is on [[Insights]] under **Digest** |
| **Boot Profile** | A short view of the last start. Detail is on [[Startup]] |
| **Do this next** | The one action WatchTower suggests |

**More Technical Context** folds away the extra detail.

A lag incident card links to [[Spark]] for proof of which mod caused it.

## What the health grade means

The server decides the grade from live readings only. Old reports do not count.

| Grade | When it appears | What to do |
|-------|-----------------|------------|
| **Healthy** | No unreviewed crashes, and TPS and tick time are inside the warning levels | Keep the daily check short: Overview, then [[Issues]], then [[Sources]] |
| **Degraded** | Too many low-TPS minutes, tick time above the warning level, or no saved history yet | Open the listed reason and its linked page before peak hours |
| **Critical** | At least one unreviewed crash | Open [[Crashes]] first, then [[Issues]] and [[Live-Charts]] |

A new server can read Degraded for a short while because it has no saved history yet. The warning levels come from your settings; see [[Configuration]].

## Restart readiness

**Reboot Readiness & Posture** gives one of three verdicts. It is advice only. It never blocks `/stop` or your host panel, and WatchTower never restarts the server for you.

| Verdict | Meaning |
|---------|---------|
| **Safe** | Backup is fresh, no pregeneration is running and the disk is fine |
| **Caution** | A restart is possible. Read the listed notes first |
| **Wait** | Something is in progress or at risk, such as pregeneration, an old backup, a full disk or an unreviewed crash |

Each reason has a button that opens the page behind it. The checks cover backups, pregeneration, players online, disk, crashes and health.

## Banners

| Banner | Meaning |
|--------|---------|
| Port exposed | The dashboard port is open on all network interfaces. Use localhost or an SSH tunnel. See [[Security-and-Access]] |
| Database damaged or stopped saving | WatchTower keeps watching from memory but saves nothing new. A link opens **Settings → Storage**. See [[Storage-Engine]] |

## First visit

1. Sign in and change the first password. See [[Security-and-Access]].
2. Finish the setup wizard. Its first act, the initial check, is required. The second act, a tour of the desk, can be skipped.
3. Open [[Sources]] and confirm that Watching and Scanning are fresh.
4. Read **Attention Queue** and the health grade.
5. Set up [[Backups]], or choose not to track them on purpose.

The rail, the top bar, the **Support Pack** button and the Search box are covered on [[Dashboard-Tabs]]. Settings panels are covered on [[Configuration]].

## See also

- [[Dashboard-Tabs]] for the map of every page
- [[Issues]] for the fix queue
- [[Understanding-Data-Sources]] for Watching, Scanning and the support pack
