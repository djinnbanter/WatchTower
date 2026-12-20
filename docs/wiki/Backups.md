# Backups

The **Backups** page, in the **Ops** group, shows whether your world backups are fresh, whole and restorable. It is for any server owner who already makes backups.

WatchTower does not create backups. It watches the ones you make. To point it at them, see [[Set-Up-Backup-Checks]].

## When to open it

- An issue says a backup is old, missing or broken.
- You want to know how much disk is left for backups.
- You want to check an archive before you rely on it.

## What the page shows

The header buttons are **Scan Folders** and **Browse Folder**. **Scan Folders** refreshes the archive list. **Browse Folder** opens a folder picker and saves your choice.

| Panel | What it tells you |
|-------|-------------------|
| **Archives Inventory** | Every archive WatchTower found. Search by file name or disk path. |
| **Tracked Storage & Disk Runway** | The folders being tracked and the disk space left. |
| **Disaster Recovery Checklist** | Which parts of backup tracking are set up. |
| **Backup Schedule · Week View** | When backups ran this week. |
| **Minecraft World Integrity Checks** | Light checks on the world data inside archives. |

The page also shows the last archive time, the freshness limit as **Stale after** a number of hours, and an **External backup:** note when a panel or cloud backup is tracked.

### Checklist items

- **Local tracking enabled**
- **Backup directory configured**
- **External storage configured**
- **Webhook notifications**
- **Suppress local-missing warnings**

## Integrity words

| Word | Meaning |
|------|---------|
| **Verified** | The archive passed the light check. |
| **Suspicious** | Something looks off. Check it before you trust it. |
| **Broken** | The archive could not be read. |
| **Unchecked** | No check has run yet. |

New archives are checked in the background when the server is quiet. WatchTower waits if players are online or MSPT (milliseconds per tick) is high.

## Check one archive

Each archive row has three buttons. Admins and owners can use them.

- **Verify now →** runs the integrity check again. A dialog asks **Check this backup?** first.
- **Test restore (Alpha)** extracts the archive under `watchtower/restore-verify/<id>/`. It never touches the live world.
- **Cleanup** removes the test extraction.

## Cloud storage

Owners see a **Cloud storage** block under **Disk and settings**. It shows what the last check found in your S3-style bucket: how many backups, how long ago the newest was made, and its size. It calls the newest backup old after 30 hours. If the check could not finish, it shows the reason. Admins and viewers do not see this block.

To set it up, open **Settings**, then **Backups**, and find **Cloud storage**. Fill in the bucket, the address, a key and a secret, then press **Save** and **Check now**. Leave the key and secret blank to keep the saved pair. **Remove** forgets the details. Saving does not switch the check on. If it is off, the block links to **Internet use**, where you turn on **Check backups in cloud storage**.

## Check when the poller last ran

Open [[Sources]] and find the **Backup scan** card. It shows the last run and when the next one is due. The pull interval is `BACKUP_POLL_MIN`. The default is 0, which means off. See [[Configuration]].

## Settings that affect this page

| Key | Default | What it does |
|-----|---------|--------------|
| `BACKUP_DIR`, `BACKUP_DIRS` | none | Folders to track. |
| `BACKUP_EXTERNAL_MARKER` | `watchtower/backup-heartbeat.json` | Marker file for a panel or cloud backup. |
| `BACKUP_STALE_HOURS` | 24 | Age at which the newest archive counts as stale. |
| `BACKUP_RUNNING_MAX_HOURS` | 12 | How long a running backup can last before it counts as stuck. |

## Healthy and problem

| Healthy | Problem |
|---------|---------|
| Newest archive is younger than the stale window and shows **Verified**. | Newest archive is older than **Stale after**, or shows **Suspicious** or **Broken**. |
| Disk runway has room for the next archive. | Disk runway is short. |

## Related

- [[Set-Up-Backup-Checks]]
- [[Issues]]
- [[Sources]]
- [[Configuration]]
- [[HTTP-API]]
