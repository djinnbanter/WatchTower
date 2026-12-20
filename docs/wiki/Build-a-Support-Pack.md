# Build a support pack

A support pack is a zip you send to a host or a mod author when you need help. It holds your logs, crash reports and mod list, plus a short summary written for the person who opens it. WatchTower redacts it before it writes the zip. This page shows how to make one and what ends up inside.

You need the Owner account, or an Admin with **Allow support compose** ticked. Viewers see "Viewers cannot make a support pack."

---

## Make a pack in the dashboard

1. Select **Support Pack** in the top bar. The **Compose Support Bundle** dialog opens.
2. Under **Preset Template**, pick one:

   | Preset | Use it for |
   |--------|-----------|
   | **Quick** | A fast pack with logs and WatchTower's own records |
   | **Server issue** | A server problem: logs, crash reports, Spark snapshot, records |
   | **WatchTower bug** | A problem in WatchTower itself: logs, crash reports, records |
   | **Full evidence** | Everything, for a hard problem |
   | **Custom** | Your own picks: separate lists for logs, crash reports and records |

   Changing anything under **Adjust what goes in** also switches the choice to **Custom**.
3. Tick or untick the packages. They are **Logs (Tail ~2000 lines)**, **Crash Reports (Last 3)**, **Spark Profiler Snapshot** and **Ops Cache & Configs**.
4. Optional: tick **Hide player names** to replace player names with tokens, or **All evidence, no size cap** to lift the size limit.
5. Select **Download .ZIP**. The file is saved as `watchtower-support-<time>.zip`.

Before it builds the pack, WatchTower checks that the zip will be useful. It looks for a log, a mod list, the Java and loader versions, a crash report when one is relevant, and the time window of the incident. If something is missing, the dialog shows a warning and the button changes to **Compose anyway**. Select it to build the pack with the gap on record. It never blocks you.

**Copy Discord Summary** copies a short text summary you can paste into chat.

---

## Make a pack from the console

Run `/watchtower run` or `/watchtower diagnostics`. Both build a pack with the **Quick** preset. The zip lands in `watchtower/` as `watchtower-support-<timestamp>.zip`. See [[Commands]].

---

## What is inside

| Path in the zip | What it is |
|-----------------|-----------|
| `PROBLEM.txt` | A plain description of the problem and what to look at first |
| `report/brief.txt` | WatchTower's short summary of the server |
| `evidence/logs` | The log tail |
| `evidence/crashes` | Recent crash reports |
| `mods/` | The mod list |
| `environment.json` | Java, loader and system facts |

If you chose **Ops Cache & Configs**, WatchTower's own cached records and redacted config go in too. Spark profiles are binary files, so WatchTower does not put them in the zip. It lists them in a text file so the reader knows they exist.

A pack never contains dashboard logins, the audit log, world or player data, backups or mod jars.

**How to read a pack.** For a server problem, open `PROBLEM.txt`, then `report/brief.txt`, then `evidence/`. For a WatchTower bug, open `environment.json`, then the redacted config, then the cached records.

---

## What WatchTower redacts

A support pack is redacted. WatchTower removes secrets such as keys and passwords, IP addresses and player UUIDs from the text before it writes the zip. Player names stay unless you tick **Hide player names**. Read the zip before you post it somewhere public.

The disaster-recovery zip is a different file made by a different tool. Its text is redacted the same way, but it keeps player names, because the recovery command has no switch to hide them. On a server that uses the database, it also holds copies of the database files under `storage/`. Those copies are not redacted and can hold player names, player addresses and logins. A note called `storage/NOT-REDACTED.txt` sits beside them. Keep that zip private. See [[Disaster-Recovery]].

---

## See also

- [[Health-Reports]] for day-to-day checks and the problem types
- [[Commands]]
- [[Accounts-And-Audit-Log]] for who can make a pack
- [[Disaster-Recovery]]
