# Switch storage engines

This page shows how to move WatchTower's records between JSON files and the database, and how to recover when the database has a problem. It is for the server owner. Only the Owner account can change where records are kept. Other accounts see "Only the owner can change where records are kept."

WatchTower uses one engine at a time. It never mixes the two. Logins, the encryption key, `watchtower.conf`, caches, wizard progress and the downloaded rule files stay as files whichever engine you pick. For what each engine is, read [[Storage-Engine]] first.

---

## Before you start

- Sign in as the Owner.
- Check free disk space in **Settings → Storage** under **Disk**. A switch copies every record and needs room for the copy. **Disk** shows **Database**, **Total with N backup copies** and **Free on this disk**. When WatchTower has saved a copy before changing the database, it also shows **Pre-migration backups**. That row is hidden when there are none.
- The database is not verified on Alpine Linux or ARM64 machines. If it cannot start there, WatchTower keeps using JSON files. See [[Storage-Engine]].
- A switch happens at the next restart. The server keeps running on the current engine until then.

---

## Switch to the database

1. Open **Settings → Storage**.
2. Under **Switch**, select **Switch to the database**. If the button is off, WatchTower prints the reason under it, for example that the disk type is not supported.
3. Read the confirmation and select **Confirm**. It says WatchTower copies its records into the database at the next restart and moves the old files to `watchtower/.migration-backup/`.
4. Restart the server.

At the restart WatchTower copies its records into `watchtower/watchtower.db` and moves the old JSON files into `watchtower/.migration-backup/<date>/`. It never deletes them. **Last switch** shows "Moved to the database on <date>." If WatchTower could not read a file, **Last switch** lists it and the file stays where it was. **Old files** lists what was moved aside, or says "No old files. Nothing has been moved aside."

On a new server you can choose the engine in the setup wizard instead. The step is called "Where WatchTower keeps its records". It offers **SQLite database** (marked Recommended, and picked for a new server) and **Plain files**. A server that already runs on plain files has those picked, and choosing the database moves the records at the next restart.

---

## Switch back to JSON files

1. Open **Settings → Storage**.
2. Select **Switch back to JSON files**, then **Confirm**.
3. Restart the server.

At the restart WatchTower copies its records back to JSON files and renames the database to `watchtower/watchtower.db.disabled`, with its `-wal` and `-shm` files. If that name is taken, it adds a time stamp. WatchTower keeps the renamed database. **Last switch** shows "Moved back to JSON files on <date>."

This switch is off while the database has a problem. Use the recovery buttons below. The page says "Switching is off while the database has a problem. Use Recovery below."

---

## Cancel a switch before the restart

1. Open **Settings → Storage**.
2. Select **Cancel the switch**.

Nothing was copied yet, so nothing needs undoing. While a switch is waiting you cannot start another. The page says "A switch is already waiting for the next restart. Cancel it first."

---

## Change the full-detail window

On the database, **Full detail** offers 1, 3 and 7 days. Select one. It applies at the next restart, and the page reads "Changes to <N> at the next restart." On JSON files the line reads "JSON keeps 1 day of full detail."

---

## Recover a database with a problem

The **Engine** section shows the database state in one word: **Working**, **Damaged**, **Stopped saving** or **Not checked**. When the database is damaged or has stopped saving, a banner appears and **Settings → Storage** shows a **Recovery** section. Pick one way forward. Nothing changes until you confirm, and it takes effect at the next restart.

| Button | What happens at the restart |
|--------|----------------------------|
| **Restore the last backup** | The last backup, `latest-safe-backup.db`, becomes the database. Everything since that backup is lost: history, reviews, audit entries, incidents and reports. |
| **Start a new database** | WatchTower starts an empty one. Reviews, the audit trail, incidents and reports start empty. Settings and logins are kept. |
| **Go back to JSON files** | WatchTower goes back to JSON files. Your old files, if it kept any, are in `watchtower/.migration-backup/`. Otherwise JSON starts empty. |

In each case the damaged file is moved aside, not deleted.

Once you have asked, the page reads "Asked to restore the last backup at the next restart." (or "start a new database", or "go back to JSON files"). A second request is refused with "A recovery is already waiting for the next restart."

**Restore the last backup** is off when there is no backup. The page says "There is no backup to restore."

---

## Recover from the config file

If the dashboard is not reachable, set `STORAGE_RECOVERY` in `watchtower/watchtower.conf` to `restore`, `new` or `json`, then restart. See [[Configuration]].

---

## How not to lose data

- Do not open `watchtower.db` with the `sqlite3` shell or any other tool while the server runs. Do not let another mod touch it.
- Copy all three database files together, with the server stopped. See [[Backups]].
- Keep the `.migration-backup` folder and `watchtower.db.disabled` until you are sure you do not need them. WatchTower never removes them.
- Copy the `watchtower/` folder before a switch if the records matter to you.

---

## See also

- [[Storage-Engine]] for how the two engines differ
- [[Configuration]] for the `STORAGE_*` keys
- [[Troubleshooting]] if the switch did not happen
