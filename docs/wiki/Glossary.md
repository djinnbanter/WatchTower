# Glossary

The words WatchTower uses in the dashboard and in these pages, one plain sentence each. Use it when a term on screen is new to you.

---

## How data arrives

| Term | Meaning |
|------|---------|
| **Watching** | Live samples every second while the server runs. They feed the charts and vitals on **Live** and **Overview**. |
| **Scanning** | A pass about once a minute over logs, crashes, mods, backups and Issues. |
| **Freshness** | How long ago a layer or a job last updated. **Sources** shows it. |
| **Poller** | A background job that pulls one kind of data. |
| **Support pack** | A redacted zip you compose on request, to share with a host or a mod author. It is not what the tabs read day to day. |
| **Disaster-recovery zip** | A zip built by the command-line tool when the server will not start. Its text has secrets, addresses and ids removed, and player names stay. On a database server it also holds unredacted database copies under `storage/`, which can hold player addresses. |

---

## Status and problems

| Term | Meaning |
|------|---------|
| **Healthy** | No unreviewed crash, no run of low-TPS minutes, MSPT p95 under the warning level. |
| **Degraded** | Low-TPS minutes or a high MSPT p95 in the recent window, or no history yet. |
| **Critical** | At least one crash nobody has marked reviewed. |
| **Issue** | One problem on the fix list, with a recommended next step. |
| **Crash group** | Crashes with the same fingerprint, shown as one row on **Crashes**. |
| **Reviewed** | A crash or issue you have marked as looked at. It moves to the **Reviewed Archive**. |

---

## Performance

| Term | Meaning |
|------|---------|
| **TPS** | Ticks per second. A healthy server holds 20. |
| **MSPT** | Milliseconds per tick. Lower is better. A tick that takes more than 50 ms makes TPS drop. |
| **p95** | The value that 95 percent of samples stay under. |
| **Heap** | The Java memory the game uses. |
| **Spark profile** | A capture of where server time went during lag. Spark is a separate, optional mod. |

---

## Dashboard

| Term | Meaning |
|------|---------|
| **Docs** | The page in the dashboard that holds these guides. Its title is **Help Center**. |
| **First-run setup** | The full-screen setup that opens after your first sign-in. Relaunch it from **Settings → About**. |
| **Not tracking** | The backup choice for a server where you do not want WatchTower to look for backups. |
| **Weekly Ops Digest** | A local summary of the week. It is on **Overview** and on **Insights**. |
| **Owner, Admin, Viewer** | The three account roles. See [[Accounts-And-Audit-Log]]. |

---

## See also

- [[Understanding-Data-Sources]] for how Watching, Scanning and the support pack fit together.
- [[Dashboard-Tabs]] for a map of every page.
