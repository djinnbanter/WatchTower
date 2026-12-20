# Activity

The **Activity** page, in the **Ops** group, is the server diary. It lists pack changes, joins, commands, lag and background jobs from the latest ops scan, in time order. It is for an owner or admin asking what changed on this machine and what happened around then.

It is not player analytics. It has no chat, kills or playtime.

## When to open it

- Someone added or removed a mod jar and you want the time.
- A config file changed and you need the path.
- You want to line up a lag window with joins and commands.
- You want to know whether background jobs ran.

## How it differs from nearby pages

| Page | Job |
|------|-----|
| **Activity** | The event timeline. |
| **Insights** | Patterns over days and weeks. |
| **Issues** | The fix list you act on. |
| **Settings → Audit Log** | Who changed what inside WatchTower: logins, settings and jar actions. |

## What the page shows

The page title is **Activity & Audit Feed**. The first card is **Total Activity Volume**, with the pack-change count beside it.

**Scan Logs** runs a log scan now. **Export JSON** downloads the ledger as `watchtower-activity-<date>.json`.

Filters:

- **All**
- **Changes**, which hides player noise
- **Incidents & Crashes**
- **Backups**
- **Sessions**
- **Commands**

The lookback menu offers **Lookback: 24 Hours**, **Lookback: 7 Days** (the default) and **Lookback: Last 30 days**. **Search activity ledger** filters the rows by text.

Rows link to the page that explains them: **Open Issues**, **Open Backups**, **Open Logs**, **Open Overview**, **Open Mods** and **Open Players**.

## Event types

### Pack changes

| Type | Meaning |
|------|---------|
| `mod_jar_added`, `mod_jar_removed`, `mod_jar_updated` | A jar appeared, left or changed size or time under `mods/`. |
| `mod_disabled`, `mod_enabled` | A jar was soft-toggled between `.jar` and `.jar.disabled`. |
| `config_changed` | A file under `config/` was touched. The row shows the path only, not the change. |

Jar and config rows come from a snapshot taken on the ops scan cadence, about every minute. The first snapshot after start only sets a baseline, so you do not get a flood of changes. A config path has a five-minute cooldown, so repeated saves do not fill the feed.

### Other events

`player_join`, `player_leave`, `command`, `backup_job`, `restart_scheduled`, `lag_incident`, `tick_lag` and `performance_spike`. They come from log scanning.

## Retention

The ledger keeps at most 1500 events. A busy server can push older rows out. Use **Changes** when you only care about pack edits.

## What to do next

1. Select **Changes**, or search, to see only jar and config rows.
2. Follow a row's link into [[Mods]], [[Crashes]] or [[Backups]].
3. If the timeline looks thin, wait for the next scan or select **Scan Logs**.

## Related

- [[Dashboard-Overview]]
- [[Insights]]
- [[Issues]]
- [[Crashes]]
- [[Mods]]
- [[Backups]]
