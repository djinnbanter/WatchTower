# Disaster Recovery

This page is for a server owner whose Minecraft server will not start: a crash loop, a mod error on boot, or a panel that keeps restarting. The dashboard is not available then, so you work over SSH on the host and build a recovery zip with the WatchTower recovery tool.

If the server runs, use the dashboard instead. The recovery tool has no live charts.

## Before you need it

1. Keep `watchtower-cli-<version>.jar` in `mods/` ahead of time. NeoForge does not load it as a mod. Match its version to the mod jar when you can. See [[Installation]].
2. After the initial check in the setup wizard succeeds, WatchTower writes the exact command for your server to `watchtower/DR-README.txt`.

## Build the recovery zip

1. Connect to the host over SSH and go to the `mods/` folder.

   ```bash
   cd /path/to/your/server/mods
   ```

2. Run the tool.

   ```bash
   java -jar watchtower-cli-<version>.jar dr
   ```

3. Wait for it to print the zip name. The file is `watchtower-dr-bundle-<timestamp>.zip`, in `watchtower/dr/` inside the server folder.
4. Download the zip over SFTP or the panel's file manager.
5. Read the zip yourself, or open it in the [[DR-Viewer]].

In the viewer, the Fix list shows what to try. The Fix list is guidance from the zip. Someone still has to apply it on the server.

Keep the zip private. Its text files have secrets, addresses and ids removed, but player names stay, and on a database server the database copy under `storage/` is not redacted and can hold player addresses. A note beside that copy lists it. To share evidence with a host or a mod author, send a support pack from the dashboard when it is up. See [[Build-a-Support-Pack]].

### If your panel will not let you save the zip

Write it somewhere else and download it from there.

```bash
java -jar watchtower-cli-<version>.jar dr --out /tmp
```

Flags are in [[DR-CLI-Reference]].

## Undo a bad mod update

If the server will not start right after updating mods in the dashboard, you can put the whole batch back before building a zip:

```bash
java -jar watchtower-cli-<version>.jar list-updates /path/to/server
java -jar watchtower-cli-<version>.jar undo-last-update /path/to/server
```

Add `--force` if you also edited one of those jars in `mods/` by hand afterwards. See [[DR-CLI-Reference]] for details.

## If your server uses the database

The recovery tool handles a database server too. It opens `watchtower.db` read-only, once, and asks SQLite for a clean copy. It reads its records from the copy and puts the clean copy in the zip. It does not change the records in your database.

- If it cannot read the copy, it says so, builds the zip from the JSON files on disk, and still includes the raw database files. Those JSON files may be out of date.
- If the server looks like it is still running, it says the copy may be a few seconds behind.
- `watchtower-cli report` does not run on a database server. Use `dr`.

The exact messages are in [[DR-CLI-Reference]]. If the problem is the database itself, see [[Switching-Storage-Engines]] and [[Troubleshooting]].

## Work without the tool

If you cannot run the tool, open these files yourself, or drop them into the viewer.

- `logs/latest.log` (required)
- `crash-reports/*.txt` (recommended)
- `mods/*.jar` (optional)

## Privacy of the viewer

The viewer runs in your browser. Nothing in the zip is sent to a WatchTower server.

## See also

- [[DR-CLI-Reference]] for every flag.
- [[DR-Viewer]] to read the zip.
- [[Storage-Engine]] for what a database server keeps.
- [[Troubleshooting]] for problems on a running server.
