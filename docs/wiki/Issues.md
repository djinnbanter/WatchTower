# Issues

**Issues** is the fix queue. It lists what WatchTower found while Watching and Scanning: live problems, boot findings, pack changes and crash pointers. This page is for anyone working through what is wrong with the server.

## What you see

The page is called **Fix Queue & Incidents**. It has three views.

| View | What it holds |
|------|---------------|
| **Active Queue** | Open problems to work, grouped by severity: Critical, then Warning, then Info |
| **Reviewed / Parked** | Items you already handled |
| **Tools** | Bulk actions |

Pick a card to open its case file. The file has a **Recommended Fix** with a **Step-by-Step Remediation Guide**, a raw evidence log, and buttons to **Copy Fix Steps** and **Copy Raw Log**. Press `j` and `k` to step through cards. **Mark Case Reviewed & Advance** moves a card to **Reviewed / Parked** and opens the next one. **Move Back to Active Queue** undoes it. **Filter Severity** narrows the list. **Suppress Rule** records a server rule that mutes that issue by its id. The card stays in **Active Queue** until the next scan updates it or you mark it reviewed. An account that can only view sees the button greyed out.

Reviewing a card only clears it from your queue. It never deletes crash files or mod jars.

## Kinds of finding

| Finding | Usual severity | What it means |
|---------|----------------|---------------|
| Mod jar changed | Warning | A jar kept its file name and version but its checksum changed since the last baseline. Check the swap was on purpose. See [[Mods]] |
| Client-only jars | Info | Mods that very likely belong on a client, not on this server. See [[Mods]] |
| Script and datapack failures | Warning | KubeJS, CraftTweaker or datapack errors in the live log. See [[Script-Failed-Silently]] |
| World pressure | Warning | Item storms, mob spikes or heavy chunk writes. See [[World-Pressure]] |
| Join clinic | Warning or Info | Players rejected at join because of pack sync. See [[Join-Clinic]] |
| Server tick frozen | Critical | The process is up but ticks have stopped |

Each detector has an on/off key in `watchtower/watchtower.conf`: `WORLD_PRESSURE_ENABLED`, `CLIENT_ON_SERVER_ISSUES_ENABLED`, `JOIN_CLINIC_ENABLED`, `SILENT_FAIL_DETECT_ENABLED`, `EXTERNAL_KILL_DETECT_ENABLED` and `WORLD_RISK_ENABLED`. See [[Configuration]].

### Server tick frozen

The finding is `issue.server.soft-hang`. It shows the phase and how long the server has been stuck. Set `SOFT_HANG_THREAD_DUMP=true` to save a thread dump under `watchtower/hangs/`. When a dump exists, an **Open hang dump** button appears on the card, and WatchTower may name a likely cause and a suspect mod. Treat that as a lead, not proof. WatchTower never restarts the server.

## What to do next

1. Start at the top of **Active Queue**.
2. Read **Recommended Fix**. Follow its links into [[Crashes]], [[Mods]], [[Live-Charts]] or [[Sources]] when it points there.
3. Mark the card reviewed when you are done, so the queue stays honest.

**Bulk Acknowledge All Active Issues** on the **Tools** view parks every open issue at once. Use it to clear a queue you have already read.

## Issue ids

Every finding has an id such as `issue.disk.high` or `issue.world.item-storm.minecraft-overworld`. The id is the word `issue`, the area, what happened, and sometimes the mod, dimension or script involved. You see it on the card and in `/watchtower issues`.

Older versions used ids such as `DISK_HIGH` and `JOIN_SYNC:...`. Your reviews, acknowledgements and mutes carried over to the new ids. An old id in `ISSUE_SUPPRESSIONS` in `watchtower.conf`, such as `DISK_HIGH`, still mutes the matching new row. WatchTower never rewrites your `watchtower.conf` to do this.

## Issues from the health report

A health report raises a few issues of its own, such as low free memory, a nearly full disk, server down, and backup or pregeneration stalls. The rulebook decides them, so a rule you switch off raises no issue when a report runs. In the game, a full report runs only during the initial check in the setup wizard. The DR CLI `report` command runs one too. See [[Rulebook]].

Four report issues close on their own a short while after the report, once Watching is running: `issue.disk.high`, `issue.lag.cant-keep-up`, `issue.lag.mspt-now` and `issue.lag.tps-low`. A clean report does not close them, and the live checks do not test these conditions. A closed `issue.disk.high` therefore does not prove the disk has room. Check free space yourself. If the server still lags, a live lag issue takes the place of the report's lag issues.


## How long closed issues are kept

Closed issues stay in the list so you can see what was fixed. By default WatchTower removes one after 30 days. Choose 7, 30 or 90 days, or Forever, in the setup wizard, under **Settings → Alerts** in **Closed Issues**, or with `ISSUE_KEEP_RESOLVED_DAYS` in `watchtower.conf`. Open, reviewed and muted issues are always kept. The list holds at most 500 closed issues, even with Forever, and the oldest go first.

## Healthy and problem states

| Healthy | Problem |
|---------|---------|
| **Active Queue** is empty, or holds only Info cards | Repeated Critical or Warning cards for lag, crashes, disk or backups |
| [[Sources]] shows Watching and Scanning fresh | [[Sources]] is stale while Issues looks empty |

Issues does not replace crash work on [[Crashes]] or mod checks on [[Mods]].

## See also

- [[Crashes]] for crash groups and evidence
- [[Startup]] for boot findings
- [[Troubleshooting]] for symptoms by name
