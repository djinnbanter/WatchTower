# Sources

The **Sources** page, in the **Ops** group, shows how fresh WatchTower's data is and which background jobs feed each part of the dashboard. It is for an owner who sees a stale number and wants to know why.

This is not the Spark profile view. For lag proof from a profile, see [[Spark]].

## When to open it

- A chart or card looks old.
- You want to know when a scan last ran and when the next one is due.
- You want to change how often a job runs.

## What the page shows

The page title is **Telemetry Sources & Collectors**. Four plates sit at the top.

| Plate | Meaning |
|-------|---------|
| **Active Collectors** | How many jobs are running. |
| **Pipeline Freshness** | How recent the newest data is. |
| **Main-Thread Overhead** | Always shows a dash. The server does not report it. |
| **Ops Cache Storage** | The size of `watchtower/ops-cache.json` and when it last changed. |

The **3-Layer Telemetry Architecture** plate groups jobs into **Ingestion**, **Analysis** and **Presentation**. The chips **All Layers**, **Ingestion**, **Analysis** and **Presentation** filter the job cards.

### Job cards

Each card shows its layer, how often it runs, a status badge, the last success and what is due next. A job can read **Waiting**, **On request** or **Due now**. The **Cadence** button on a card opens the matching setting.

| Job | Layer | Runs |
|-----|-------|------|
| Live telemetry | Ingestion | Continuously. |
| Ops cache | Analysis | On the ops scan cadence. |
| Activity / log scan | Ingestion | On the ops scan cadence. |
| Mod scan | Analysis | On boot and on change. |
| Backup scan | Analysis | Every `BACKUP_POLL_MIN` minutes, or on a file watcher. |
| Modrinth lookup | Analysis | On request. |
| Issues live | Analysis | On the ops scan cadence. |
| Support compose | Presentation | On request. |

## Which tabs use which layer

WatchTower reads data in two ways. Watching takes live samples every second. Scanning makes a pass about once a minute over logs, crashes, mods, backups and issues. Support compose builds a support pack only when you ask. See [[Understanding-Data-Sources]] for the longer version.

| Tab | Reads |
|-----|-------|
| **Live** charts, **Overview** vitals | Watching only. |
| **Issues** | Watching peeks, plus the Scanning ledger. |
| **Crashes**, **Activity**, **Mods**, **Backups** | Scanning. |
| **Players** | A live poll, with Scanning adding playtime. |
| Share zip with host | Support compose only. |

The support pack is redacted and is built from the top-bar **Support Pack** button. It is not the disaster-recovery zip, which comes from the command-line tool. That zip keeps player names, and on a database server it holds unredacted database copies. See [[Build-a-Support-Pack]].

## Healthy and problem

| Healthy | Problem |
|---------|---------|
| Jobs show recent success and the next due time is near. | A job shows an old success time, or **Due now** stays on. |

## What to do next

1. Find the job that feeds the stale tab.
2. Check its last success.
3. If it is a cadence you want faster, select **Cadence**.
4. If a job is stuck, see [[Troubleshooting]].

## Related

- [[Understanding-Data-Sources]]
- [[Dashboard-Tabs]]
- [[Build-a-Support-Pack]]
- [[Troubleshooting]]
