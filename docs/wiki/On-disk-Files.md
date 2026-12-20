# On-disk Files

This page lists what WatchTower saves on your server and where. It is for owners who back up, move or clean a server folder. You rarely need to edit any of these files by hand. Use the dashboard and **Settings** instead.

Most files live in `<server>/watchtower/`.

---

## Files and folders

| Path | What it holds |
|------|---------------|
| `watchtower/watchtower.conf` | Most settings. Edit it in **Settings** or by hand ([[Configuration]]) |
| `config/watchtower-server.toml` | Dashboard port, bind address and chart speed. Needs a restart |
| `watchtower/first-password.txt` | The first sign-in password, or the new one after a reset. It stops working once the owner changes it |
| `watchtower/dashboard-auth.json` | Named accounts, hashed passwords and 2FA. Managed in **Settings → Security & 2FA** and **Settings → Accounts** |
| `watchtower/audit-log.jsonl` | The ledger shown in **Settings → Audit Log** |
| `watchtower/live-history.json` | Live chart history, one point per second at first |
| `watchtower/live-history-tail.jsonl` | The newest chart points, saved since the last full save of `live-history.json` |
| `watchtower/performance-rollups.json` | Minute-by-minute history for **Insights** |
| `watchtower/ops-cache.json` | What Scanning found: issues, crashes, activity, weekly digests |
| `watchtower/snapshot.json` | The quick TPS (ticks per second) and lag snapshot |
| `watchtower/.watchtower-state.json` | Internal state: reviewed crashes, scan positions |
| `watchtower/watchtower-support-<timestamp>.zip` | A support pack you built |
| `watchtower/watchtower-facts-*.json`, `watchtower-brief-*.txt` | Older-style report data and its short summary |
| `watchtower/DR-README.txt` | The emergency recovery command, written after the initial check in the setup wizard |
| `watchtower/spark-upload/` | Spark profiles you imported or uploaded |
| `watchtower/mod-backups/` | Jars kept when a mod change replaced or moved them |
| `watchtower/restore-verify/` | Test-restore folders. The live world is never touched |
| `mods/*.jar.disabled` | Jars you turned off with **Mods**. The loader ignores them until you enable them and restart |

---

## Database files

These exist only when the database is on, or after you have used it. See [[Storage-Engine]].

| Path | What it holds |
|------|---------------|
| `watchtower/watchtower.db` | The database. It holds the records the JSON files would hold |
| `watchtower/watchtower.db-wal`, `watchtower/watchtower.db-shm` | Side files that exist while the database is open |
| `watchtower/watchtower.db.lock` | Stops a second program opening the database |
| `watchtower/.native/` | The database driver, unpacked from the mod jar on first use |
| `watchtower/backups/` | Database backup copies: `latest-safe-backup.db` and up to three `daily-yyyy-MM-dd.db` |
| `watchtower/.migration-backup/` | Your old JSON files, moved here when you switched to the database |
| `watchtower/corrupt-quarantine/` | A damaged database, moved aside |
| `watchtower/watchtower.db.disabled` | The database, renamed when you switched back to JSON files. WatchTower adds a time stamp if the name is taken |

- Copy `watchtower.db`, `watchtower.db-wal` and `watchtower.db-shm` together, with the server stopped. The `-wal` file can hold recent records that are not in `watchtower.db` yet. See [[Backups]].
- Do not open `watchtower.db` while the server runs. Do not use the `sqlite3` shell on it, and do not let another mod touch it.
- Leave `watchtower.db.lock` and `.native/` alone.
- WatchTower never deletes `.migration-backup/`, `corrupt-quarantine/` or `watchtower.db.disabled`. Remove them yourself when you are sure you no longer need them.

Logins, `watchtower.conf`, caches and setup wizard progress stay as files whichever engine you use.

---

## What happens if you delete a file

| File | If deleted |
|------|------------|
| `dashboard-auth.json` | WatchTower makes a new first login on the next start. The password is in `first-password.txt` |
| `audit-log.jsonl` | The audit history starts empty |
| `.watchtower-state.json` | You lose crash review marks and scan positions |
| `live-history.json` and `live-history-tail.jsonl` | Live charts start empty and fill in again over time. Delete both together. Deleting only the tail loses up to the last 10 minutes of chart history |
| `watchtower-facts-*.json` | That report leaves the dashboard history |

---

## Details

### `dashboard-auth.json`

Each account has a username, a role (`owner`, `admin` or `viewer`), a hashed password, and optionally a 2FA secret and recovery codes. The first time WatchTower upgrades the file it saves a one-time copy beside it, ending in `.bak`. Do not edit the file by hand. See [[Accounts-And-Audit-Log]].

### `audit-log.jsonl`

One JSON line for each settings change, review, mute, account change and sign-in event. WatchTower keeps the newest 2000 entries and drops entries older than 90 days when it adds a new one.

### `snapshot.json`

A light TPS and MSPT snapshot, saved about every 60 seconds (`sampleIntervalSeconds` in `config/watchtower-server.toml`). MSPT means milliseconds per tick.

### `live-history.json`

Live chart history. Most series are saved every second. Slower host readings such as RAM are saved every 15 to 30 seconds. The newest 24 hours keep full detail, and older data is averaged to one-minute and five-minute points. WatchTower saves the whole file every 10 minutes and when the server stops cleanly.

### `live-history-tail.jsonl`

One chart point per line, added every `liveFlushIntervalSeconds` (default 30, in `config/watchtower-server.toml`). It holds only the points since the last full save, and WatchTower deletes it after each full save. A crash loses at most about that many seconds of chart history. WatchTower reads the tail at startup together with `live-history.json`. A missing tail file is normal.

### `.watchtower-state.json`

Reviewed crashes, ignored client-only mods, scan positions and the trend samples behind `/watchtower status`.

---

## See also

- [[Configuration]] for the two settings files.
- [[Storage-Engine]] and [[Switching-Storage-Engines]] for the database.
- [[Security-and-Access]] for logins and the first password.
- [[Accounts-And-Audit-Log]] for roles and the audit log.
