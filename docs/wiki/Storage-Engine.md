# Storage Engine

WatchTower keeps its records in one of two ways: plain JSON files, or one SQLite database. This page explains what each one holds and why WatchTower never mixes them. It is for server owners deciding which to use. To change engines, see [[Switching-Storage-Engines]].

---

## The two engines

**JSON files** are plain files in the `watchtower/` folder, such as `ops-cache.json` and `audit-log.jsonl`. You can open them in a text editor. A server that already had them when it upgraded stays on them until the owner moves it, and WatchTower uses them when the database cannot start on that machine.

**The database** is where a new install keeps its records: one file, `watchtower/watchtower.db`. It is quicker for history and suits busy servers that want a longer window of full-detail charts. The choice is stored as `STORAGE_ENGINE` in `watchtower/watchtower.conf`.

---

## Why one engine at a time

Two stores holding the same records would drift apart, and WatchTower could not tell you which was right on a bad night. With one engine, every record has one home. A switch copies everything across at a restart. WatchTower keeps the old files, in `watchtower/.migration-backup/` or as `watchtower.db.disabled`, and never deletes them.

---

## What the database holds

With the database on, these records live in it instead of in files:

- the ops data that Scanning produces
- state, such as acknowledged crashes and scan progress
- the audit log
- incidents
- reports
- snapshots
- live chart history and the Insights rollups

These stay as ordinary files in every mode: logins (`dashboard-auth.json`), `watchtower.conf`, caches, setup wizard progress, intelligence-pack files and bulky binary folders. A database problem does not stop you signing in.

---

## Full detail

Live charts keep every sample for a window, then fall back to one-minute and five-minute averages. On JSON files the window is 1 day. On the database the owner can pick a longer window in **Settings → Storage**, and the choice applies at the next restart.

---

## Backups of the database

While the database is on, WatchTower copies it into `watchtower/backups/`. It writes `latest-safe-backup.db`, plus a `daily-yyyy-MM-dd.db` copy about once a day, and keeps the three newest daily copies. It also writes `latest-safe-backup.db` when the server stops cleanly. A restore uses `latest-safe-backup.db`.

These are copies of WatchTower's own records, not world backups. For world backups, see [[Backups]].

---

## When the database has a problem

If the database is damaged, or WatchTower can no longer save to it, WatchTower goes into degraded mode.

- It keeps watching. Charts, Issues and the dashboard still work from memory.
- Nothing new is saved. What WatchTower learns after that point is lost when the server restarts.
- A banner in the dashboard says so and links to **Settings → Storage**.
- WatchTower does not write JSON files as a stand-in. A broken database never turns into a half-JSON, half-database server.

A damaged file is moved into `watchtower/corrupt-quarantine/` and never deleted. The owner then picks a recovery in **Settings → Storage**: restore the last backup, start a new database, or go back to JSON files. The choice takes effect at the next restart.

---

## Where it has been tested

- Tested: Windows x64, and Linux x86_64 with glibc (Ubuntu 24.04). On Ubuntu it also started normally with `/tmp` mounted `noexec`, because the database library is unpacked into `watchtower/.native/lib`.
- Not tested: Alpine Linux (musl) and ARM64. The jar carries database libraries for many kinds of machine, so it may work there. WatchTower does not promise it.
- If the database cannot start and you have not used it before, WatchTower stays on JSON files and writes a line to the log saying SQLite could not start on this system. If a database file already exists, WatchTower does not go back to JSON. It keeps watching from memory, saves nothing new until you restart, and shows a warning in the dashboard.
- Disks: WatchTower refuses a network disk unless `STORAGE_SQLITE_ALLOW_NETWORK_FS` is `true`. Nothing more is promised for container file systems or network disks.

## Protecting the database file

WatchTower is the only program meant to write `watchtower.db`. A second program can lock or damage it. Do not open it with the `sqlite3` shell or let another mod touch it while the server runs. Copy it for inspection only with the server stopped.

---

## See also

- [[Switching-Storage-Engines]] for the steps.
- [[On-disk-Files]] for every file and folder.
- [[Configuration]] for the `STORAGE_*` keys.
- [[Disaster-Recovery]] for a server that will not start.
