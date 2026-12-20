# Troubleshooting

This page is for server owners who hit a problem with the WatchTower dashboard, a sign-in, a support pack or the database. Find your symptom, read the one-line **Why:**, then work through the fixes in order.

If the Minecraft server will not start at all, go to [[Disaster-Recovery]].

## Quick index

| Symptom | Section |
|---|---|
| The default password does not work | [Default password does not work](#default-password-does-not-work) |
| You forgot the password | [Forgot password](#forgot-password) |
| You lost your 2FA device | [Lost 2FA device](#lost-2fa-device) |
| Sign-in says too many attempts | [Too many wrong attempts](#too-many-wrong-attempts) |
| The dashboard does not load from another computer | [Dashboard does not load remotely](#dashboard-does-not-load-remotely) |
| Overview or Issues is empty | [Overview or Issues is empty](#overview-or-issues-is-empty) |
| Crashes, Activity or Players is empty | [Crashes, Activity or Session is empty](#crashes-activity-or-players-is-empty) |
| Charts are blank or slow | [Charts are blank](#charts-are-blank) |
| The support pack will not download | [Support pack will not download](#support-pack-will-not-download) |
| Backups show "Not tracking" | [Backups show Not tracking](#backups-show-not-tracking) |
| A banner mentions the database | [The database has a problem](#the-database-has-a-problem) |

## Can't sign in

### Default password does not work

**Why:** the first password is random. It is not `password`.

1. Open `watchtower/first-password.txt` in the server folder. Sign in as `watchtower` with the password in that file.
2. The file stops working once the password is changed. If someone already changed it, use their new password.
3. If nobody knows it, follow [Forgot password](#forgot-password).

### Forgot password

**Why:** WatchTower stores only a hash of the password, so it cannot show the old one. A recovery code does not help here: it replaces only the 2FA code, after the password is accepted.

1. Run `/watchtower dashboard reset-password` in the server console, or in game as a player with permission level 4. See [[Commands]].
2. Read the new password in `watchtower/first-password.txt`. The command resets the Owner account only and keeps its username. The password is never written to the log.
3. Sign in. WatchTower makes you choose a new password right away.

Every signed-in session is signed out when you run the command.

### Lost 2FA device

**Why:** the sign-in needs the authenticator code, and the device that makes it is gone.

1. At the code prompt, choose **Use a recovery code** and paste one of the codes you saved when you turned 2FA on. The recovery code replaces only the authenticator code. You still need the password.
2. If you have no recovery code, run `/watchtower dashboard reset-password clear-2fa` (permission level 4). It resets the Owner password and also removes 2FA and the recovery codes.
3. Sign in with the new password from `watchtower/first-password.txt`, then turn 2FA on again under **Settings → Security & 2FA**.

### Too many wrong attempts

**Why:** WatchTower holds a person back after 5 failed sign-ins from one address or for one account name.

1. Wait about 15 minutes, then try again.
2. If you also forgot the password, the reset in [Forgot password](#forgot-password) clears the limit on the Owner account name. The limit on your IP address still runs out on its own after about 15 minutes.

## Dashboard does not load remotely

**Why:** a new install listens on the server only (`127.0.0.1`).

1. Use an SSH tunnel: `ssh -L 8787:127.0.0.1:8787 you@your-server`, then open `http://127.0.0.1:8787`.
2. Under a hosting panel, set `dashboardBindHost = "0.0.0.0"` in `config/watchtower-server.toml` and restart. Keep the port behind a tunnel or firewall. See [[Hosting-Panels]].

## Dashboard looks empty or stale

### Overview or Issues is empty

**Why:** Watching and Scanning are still warming up, or the browser holds an old copy of the page.

1. Wait a minute after the server boots. WatchTower fills **Overview** and **Issues** as Scanning runs. No separate audit is needed.
2. Open **Sources** to check how fresh each collector is. See [[Sources]].
3. Hard-refresh the browser with `Ctrl+Shift+R`. Do this after every mod update.
4. If setup was never finished, open **Settings → About** and choose **Relaunch setup wizard**.

### Crashes, Activity or Players is empty

**Why:** each page fills from Scanning, and a quiet server has little to show.

1. **Crashes**: WatchTower reads `crash-reports/` as it scans. If you know a report exists, wait one scan and reload. See [[Crashes]].
2. **Activity**: choose **Scan Logs** to scan the logs now. See [[Activity]].
3. **Players**: the server must be online. Playtime builds up from Scanning. See [[Session]].

### Charts are blank

**Why:** the mod jar and the dashboard are out of step, or the browser kept an old copy.

1. Check that the jar in `mods/` is the one you meant to install.
2. Hard-refresh the browser with `Ctrl+Shift+R`.
3. Open **Live** again. See [[Live-Charts]].

Long time ranges refresh less often and can look slow. Pick a shorter range.

## Support pack

### Support pack will not download

**Why:** the pack is built from data Scanning writes to `ops-cache.json`. That file is missing for the first minute after boot.

1. Wait a minute after the server starts.
2. Choose the **Support Pack** button in the top bar. **Compose Support Bundle** opens.
3. Choose **Download .ZIP** again.
4. If it still fails, run `/watchtower diagnostics` in the server console. It builds the same pack.
5. If the dashboard is down, run the recovery tool instead. See [[Disaster-Recovery]].

The support pack is redacted. The disaster-recovery zip keeps player names, and on a database server its database copy under `storage/` is not redacted, so keep it private. See [[Build-a-Support-Pack]].

## Backups

### Backups show Not tracking

**Why:** you have not pointed WatchTower at a backup folder yet.

1. Open **Backups** and finish the folder step in [[Set-Up-Backup-Checks]].
2. If the freshness looks wrong, open **Sources** and check the backup scan job, then **Settings → Backups**.

## Performance

### Lag spikes right now

**Why:** something on the server is slow this minute. TPS (ticks per second) dropped below 20.

1. Open **Live** to see when it started.
2. Open **Issues** for what WatchTower already flagged.
3. Capture a Spark profile while it lags. See [[Using-Spark-with-Watchtower]].

### Lag that comes and goes over days

**Why:** a pattern needs more than one bad minute to show.

1. Open **Insights** and read the **Schedule** and **Load** tabs. See [[Insights]].

### You suspect a mod

**Why:** a mod can hold the tick thread, and only a profile shows which one.

1. Open **Mods** for the installed list. See [[Mods]].
2. Use the **Mod Sources** tab in **Spark** for a profile. That is a profile share, not the ops **Sources** page.

## The database has a problem

These apply only if you use the database. See [[Storage-Engine]].

### The banner says the database is damaged

**Why:** WatchTower found the database damaged and moved it aside. The banner reads "The WatchTower database is damaged and was moved aside at ...". WatchTower still watches, but nothing new is saved. Changes since then are lost when the server restarts.

1. Open **Settings → Storage**. The banner links to it.
2. Under **Recovery**, pick **Restore the last backup**, **Start a new database** or **Go back to JSON files**, and confirm.
3. Restart the server.

The damaged file stays in `watchtower/corrupt-quarantine/`. See [[Switching-Storage-Engines]].

### The banner says WatchTower stopped saving

**Why:** a write to the database failed. The banner reads "WatchTower stopped saving to its database at ...". The server log has the reason.

1. Read the server log for the cause, for example a full disk.
2. Fix it and restart the server.
3. If it stays broken, use **Recovery** in **Settings → Storage**.

### A recovery will not go through

**Why:** WatchTower refuses a recovery it cannot carry out. The message tells you which case you are in.

1. "A recovery is already waiting for the next restart." You already asked. Restart the server.
2. "There is no backup to restore yet." Pick **Start a new database** or **Go back to JSON files**.
3. "Only the owner can change where records are kept." Sign in as the Owner.
4. In the server log, "STORAGE_RECOVERY=restore was set, but there is no backup in watchtower/backups. Nothing was changed." Remove the setting or pick another recovery.

### The database will not turn on

**Why:** WatchTower checks the disk and the driver first. **Settings → Storage** prints the reason under **Switch to the database**. Find your message below.

1. A network disk is refused unless `STORAGE_SQLITE_ALLOW_NETWORK_FS` is `true` in `watchtower.conf`.
2. "Another WatchTower process (PID 1234) has this world's database open. Stop it, then start the server again." Stop that process, then start the server.
3. "Another process has this world's database open. Stop it, then start the server again." WatchTower could not read the process number. Stop the other program.
4. "This server already has the world's database open." The server opened it twice. Restart the server.
5. "WatchTower could not open its database lock file (<reason>). Check the folder's permissions and free space, then start the server again." Fix the folder, then start the server.
6. "WatchTower did not update the database because there is not enough free disk space to back it up first. Free some space, then restart the server." WatchTower saves a copy in `watchtower/storage/backups` before it updates a database. It keeps the newest three. `STORAGE_PRE_MIGRATE_BACKUPS_KEEP` in `watchtower.conf` changes that, from 1 to 20.
7. "WatchTower could not save a backup copy of the database before updating it, so it did not update it. Your database is unchanged." Check the folder's permissions and free space, then restart.
8. "WatchTower could not update the database to the new format. Your database is unchanged, and a backup copy is in watchtower/storage/backups." Restart the server to try again.
9. "This database was made by a newer WatchTower." WatchTower never opens or changes it. Update WatchTower to use it.
10. "Database health unknown: the start-up check ran out of time." The database still works and WatchTower checks again at the next start.

While any of these holds, WatchTower keeps watching from memory. See [[Configuration]].

### The recovery tool says it could not read watchtower.db

**Why:** `dr` could not read its copy of the database, so it used the JSON files on disk. The line reads "Could not read watchtower.db (<reason>). Using the JSON files on disk instead; they may be out of date." The raw database files are still in the zip.

1. Run the tool from `mods/`, next to the WatchTower mod jar. The usual cause is no mod jar beside the tool.
2. See [[DR-CLI-Reference]].

### `watchtower-cli report` exits with code 2

**Why:** the server keeps its records in the database, and `report` does not run there.

1. Use the dashboard, or run `watchtower-cli dr`.

## When to escalate

- [[Build-a-Support-Pack]] for your host or a mod author.
- [[Disaster-Recovery]] when the server will not start.
- [[DR-CLI-Reference]] for the recovery tool flags.

## See also

- [[Dashboard-Tabs]] to find a page.
- [[Understanding-Data-Sources]] for how Watching and Scanning fill the pages.
- [[Commands]] for the console commands used above.
