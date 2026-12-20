# Set Up Backup Checks

This page shows a server owner how to point WatchTower at their backups, and how to keep a copy of WatchTower's own database. WatchTower does not make backups. It only watches the ones you already make and tells you when they look old or damaged.

Pick the path that matches where your backups live. For what the **Backups** page shows afterwards, see [[Backups]].

## Choose a path

| Where the backups are | Use |
|-----------------------|-----|
| In a folder on the same machine as the server | Track a local folder |
| In a host panel or a cloud service that makes the backup for you | Track a panel or cloud backup |
| Nowhere yet | Choose **Not tracking** in the wizard and come back later |

## Track a local folder

1. Open **Backups** in the **Ops** group.
2. Select **Browse Folder**. Pick the folder that holds your backup archives. WatchTower saves the choice.
3. Select **Scan Folders**. The archives appear in **Archives Inventory**.
4. Check **Tracked Storage & Disk Runway**. It shows the folder and how much disk is left.

You can also set the folder in **Settings → Backups**, under **Backup Tracking & Paths**. The **Browse →** button there takes you to the **Backups** page. Extra folders show under **Additional Tracking Roots**.

The config keys behind this are `BACKUP_DIR` and `BACKUP_DIRS`. They are listed in [[Configuration]].

## Set how old is too old

1. Open **Settings → Backups**.
2. Change **Freshness Stale Warning Window**. The default is 24 hours.
3. Select **Save Changes**.

When the newest archive is older than this window, WatchTower raises an issue. The key is `BACKUP_STALE_HOURS`.

## Track a panel or cloud backup

A panel or cloud backup leaves nothing in a folder WatchTower can read. Instead, your panel tells WatchTower when a backup starts, finishes or fails. This setup lives in the setup wizard, not on the **Backups** page.

1. Open **Settings → About**.
2. Select **Relaunch setup wizard**.
3. Go to the **Data backups** step and choose **Panel or cloud**.
4. Leave **Marker file (optional)** as it is, or point it at a file your backup job updates. The default is `watchtower/backup-heartbeat.json`.
5. Under **Webhook URLs**, select **Copy** next to each address you need. There are three, ending in `/api/backups/heartbeat/start`, `/complete` and `/fail`.
6. In your panel or backup job, call those addresses with the header `Authorization: Bearer <token>`.
7. Select **Save panel tracking & test**.

WatchTower shows a new token once, under **New token (save somewhere safe)**. Copy it before you leave the step. **Rotate token** makes a new one and the old one stops working.

Keep the dashboard on `localhost` or behind an SSH tunnel. Do not send these calls across the open internet.

## Turn backup tracking off

1. Relaunch the setup wizard as above.
2. At **Data backups**, choose **Not tracking**.

WatchTower stops raising backup issues, Overview backup alerts and folder polling. Saved folder paths stay, so you can turn tracking back on later. Local-missing warnings can also be silenced on the **Backups** page, in the **Disaster Recovery Checklist**.

## Back up WatchTower's own database

This applies only if you chose the database storage engine. See [[Storage-Engine]].

WatchTower keeps its own safe copy in `watchtower/backups/`. The file `latest-safe-backup.db` is the newest. Daily copies are named `daily-yyyy-MM-dd.db`, and the last three are kept. **Settings → Storage** shows how many copies exist.

To make your own copy:

1. Stop the server.
2. Copy `watchtower.db`, `watchtower.db-wal` and `watchtower.db-shm` together, from the same moment.
3. Do not open the database with the `sqlite3` tool. Opening it can change it.

With the JSON file engine, copy the whole `watchtower/` folder instead. See [[On-disk-Files]].

## Related

- [[Backups]]
- [[Configuration]]
- [[Storage-Engine]]
- [[On-disk-Files]]
