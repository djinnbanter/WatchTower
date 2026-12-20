# DR CLI Reference

This page lists every command and flag of the WatchTower command-line tool. Use it when the game server will not boot and you have SSH access, or when you want a health report without opening the dashboard. The tool is one jar you run with `java -jar`. It has four commands: `dr`, `report`, `forensics` and `rules`.

## Quick usage

```bash
cd /path/to/your/server/mods
java -jar watchtower-cli-<version>.jar dr
```

The zip is `watchtower-dr-bundle-<timestamp>.zip`, in `watchtower/dr/` inside the server folder. Use the same version as your mod when you can. See [[Installation]].

## Commands

| Command | What it does |
|---|---|
| `dr` | Builds a recovery zip for a server that will not boot. |
| `report` | Exports a health report snapshot from the command line. |
| `forensics` | Finds which mod jar holds a class or package. |
| `rules` | Checks a crash rule pack, or lists the packs the server would load. |
| `list-updates` | Lists recent WatchTower mod update batches, newest first. |
| `undo-update` | Restores every jar from one update batch (`watchtower/mod-backups/index.json`). |
| `undo-last-update` | Restores the newest WatchTower mod update batch while the server is stopped. |

`--help` (or `-h`) works on every command and exits 0.

## Where files go

The tool never writes into `mods/`.

| Command | Default output |
|---|---|
| `dr` | `watchtower/dr/` in the server folder |
| `report` | `watchtower/cli/report-<yyyyMMdd-HHmmss>/` |
| `forensics` | `watchtower/cli/forensics-<yyyyMMdd-HHmmss>/` |

`--out` replaces the default on all three. The tool refuses an `--out` path and exits 2 in these cases:

- The path is inside `mods/`. The message is `The output folder cannot be inside mods/. Pick another folder.`
- The path is the server's `watchtower/` folder, or inside it, except under `watchtower/cli/` and `watchtower/dr/`. Those two are fine.

The mod never reads `watchtower/cli/`. You can delete a folder in it at any time.

## dr

Builds the recovery zip. Open it yourself or load it in the [[DR-Viewer]]. The Fix list is guidance from the zip. Someone still has to apply it on the server.

```bash
java -jar watchtower-cli-<version>.jar dr
java -jar watchtower-cli-<version>.jar dr --server /home/container
java -jar watchtower-cli-<version>.jar dr --out /tmp
```

| Flag | Value | Default | Meaning |
|---|---|---|---|
| `--server` | path | the parent of `mods/` when you run from `mods/` | Server folder. Needed when you run from anywhere else. |
| `--minutes` | 1 to 1440 | 1440 | Log window to read when no boot time is found. |
| `--out` | folder or `.zip` path | `watchtower/dr/` | Where to write the zip. A path ending in `.zip` is used as the exact file name. |
| `--help` | none | none | Show help. |

`dr` also writes `watchtower-dr-report.html` beside the zip. Open that file first. It opens in any browser and says what went wrong and what to do next. Its text is cleaned with the same rules as a support pack: passwords, tokens, IP addresses and player UUIDs are removed. Player names stay, so read it before you post it somewhere public. Upload the zip to the [[DR-Viewer]] only when you need the full logs and mod lists. The run ends with these lines:

```text
DR report completed.
Report: <path>/watchtower-dr-report.html
  Open this file first. It names the cause and the next steps.
Bundle: <path>/watchtower-dr-bundle-<timestamp>.zip (<size>)
  Upload the zip to the WatchTower DR viewer for the full logs and mod tabs.
```

`dr` also writes `issues.json` and `advice.json` into the `--out` folder, next to the zip, and prints an `Issues` and an `Advice` section after the summary. They are not inside the zip. [Issues and advice](#issues-and-advice) under `report` explains how the rulebook is chosen.

If your panel will not let you save files in the server folder, use `--out /tmp` and download the zip with SFTP or the panel's file manager.

If `dr` cannot work out the server folder, it says so and exits 1.

### Whether the server is running

`dr` checks the world's `session.lock` file. Minecraft holds that lock while the world is open.

- If the lock is free, `dr` treats the server as stopped.
- If the lock is held, it treats the server as running.
- If there is no world folder or no lock file, it cannot tell. A server that will not boot often has no world yet. In that case `dr` raises no "server down" or "abnormal stop" finding in the bundle. This is a known limit, so the bundle can miss those two findings on such a server.

## report

Runs the health report and writes the brief, the facts file, `issues.json` and `advice.json`.

```bash
java -jar watchtower-cli-<version>.jar report --server /path/to/server --preset full
```

| Flag | Value | Default | Meaning |
|---|---|---|---|
| `--server` | path | the current folder | Server folder. |
| `--preset` | `quick`, `full` or `panel` | `full` | `quick`: 6 hour lookback, incremental. `full`: 24 hour lookback. `panel`: 24 hour lookback, for a panel cron job where the server may be stopped. |
| `--lookback` | 1 to 720 | set by the preset | Lookback window in hours. A value outside the range is moved to the nearest end. |
| `--incremental` | none | set by the preset | Force an incremental window. |
| `--no-incremental` | none | set by the preset | Force a full window. If you pass both, `--no-incremental` wins. |
| `--out` | folder | `watchtower/cli/report-<time>/` | Where to write the report. |
| `--into-live` | none | off | Write into the server's own report files. See below. |
| `--help` | none | none | Show help. |

`--out` and `--into-live` cannot be used together. That is a usage error and exits 2.

### What report prints

The run prints the server folder, the preset and the report folder. Then it prints one line about the server:

- `Server running: yes`
- `Server running: no`
- `Could not tell whether the server is running.`

### Issues and advice

After the report, the tool prints two sections, `Issues` and `Advice`. Each lists the findings from the rulebook, one line each: the severity or verdict in brackets, the title, then the summary. A section with nothing to say prints `none`.

The same findings are written to the report folder as `issues.json` and `advice.json`. Each file is a list of findings. The other files in the folder are unchanged.

The tool uses the installed rulebook only when `watchtower.conf` says `RULEBOOK_SOURCE=official`. It reads the copy in `watchtower/rulebook/current/` and checks the signature of that official copy itself. If the check fails, the tool falls back to the built-in rulebook and prints one line on stderr saying so. The tool also follows the rule switches saved in the dashboard. It reads the switches from the state copy and never writes `state.json`.

If the ops cache is missing or cannot be read, the tool prints `Issues: not checked` and writes no `issues.json`, so a missing file never reads as an all-clear. If the findings step fails, it prints that findings could not be worked out, and the brief and facts are still written.

With `--into-live`, `issues.json` and `advice.json` go into the live report folder, next to the server's own report files.

### The server's own files stay as they were

By default `report` does not change the server's report, `state.json` or ops cache. It copies `state.json` and `ops-cache.json` into the report folder and works on the copies. The dashboard of a running server keeps showing what the server itself found. Running `report` beside a live server does not make the dashboard show "server down".

Because the run starts from a copy, a default run carries over the live state as it was at that moment. The report adds its own results to the copy only.

### The --into-live flag

`--into-live` makes the report write the server's own files. It runs only when the server is stopped. If the server is running, or `report` could not tell, it prints this and exits 3:

```text
The server is running (or WatchTower could not tell). Stop it first, or run without --into-live.
```

### When it cannot tell whether the server is running

`report` and `dr` look for `<world>/session.lock`. The world folder is the `level-name` in `server.properties` (default `world`). If that folder or file does not exist, or the file cannot be opened, the tool cannot tell. It says so and does not guess.

In that state:

- It raises no "server down" or "abnormal stop" finding.
- The brief says "Could not tell whether the server is running." and shows `Java: UNKNOWN` where a known stopped server would show `DOWN`.
- `--into-live` is refused with exit 3.

Common causes: the server has never created its world, `level-name` points somewhere else, or `--server` points at the wrong folder.

### Servers that use the database

`report` cannot run on a server that keeps its records in the database. It prints this line, exits with code 2 and creates no folder:

```text
This server keeps its records in a database, so watchtower-cli report cannot run here. Use the dashboard, or run watchtower-cli dr for a recovery bundle.
```

## forensics

Finds which mod jar holds a class or a package.

```bash
java -jar watchtower-cli-<version>.jar forensics find-class com.example.Thing --server /path/to/server
java -jar watchtower-cli-<version>.jar forensics find-package com.example --mode exact_package
```

| Subcommand | Argument | Meaning |
|---|---|---|
| `find-class` | class name | Which jar holds this class. |
| `find-package` | package name | Which jars hold this package. |

| Flag | Value | Default | Meaning |
|---|---|---|---|
| `--server` | path | the current folder | Server folder. |
| `--out` | folder | `watchtower/cli/forensics-<time>/` | Where to write the result. |
| `--mode` | `prefix` or `exact_package` | `prefix` | How `find-package` matches. |
| `--no-nested` | none | off | `find-class` skips jars inside jars. |
| `--help` | none | none | Show help. |

The result prints to the screen and is saved as `forensics-result.json` in the output folder. The class index cache is a copy in that folder, so the server's own cache is not changed. The tool does not share that cache with the server. A run rebuilds the index unless the server already has one to copy.

## Exit codes

| Code | Meaning |
|---|---|
| 0 | Done. |
| 1 | Failed while running, or the command was missing or unknown. Examples: a read or write error, a server folder that does not exist, no command given, an unknown command or subcommand, `dr` unable to work out the server folder, `forensics` without a class or package. |
| 2 | Bad usage. Examples: an unknown flag, a missing value, a number out of range, a refused `--out` folder, `--out` together with `--into-live`. Also `report` on a database server. |
| 3 | The server state does not allow it: `--into-live` while the server is running or unknown. |

Running the tool with no command prints the usage and exits 1. `--help` exits 0. An unknown flag is an error. A typo such as `--lookbak` exits 2 with `Unknown flag: --lookbak` and the command's usage.

A flag that needs a value takes the next word as its value, even if that word starts with `--`.

## list-updates, undo-update and undo-last-update

Use these commands over SSH when the server fails to start after a mod update and the dashboard is unreachable. They run with the server stopped and read `watchtower/mod-backups/index.json`.

```bash
java -jar watchtower-cli-<version>.jar list-updates /path/to/server
java -jar watchtower-cli-<version>.jar undo-last-update /path/to/server
java -jar watchtower-cli-<version>.jar undo-update /path/to/server <backup-id>
```

`list-updates` prints one line per batch (id, time, how many mods, and `(restored)` once it has been put back), then a table of its mods, newest batch first. The table shows versions when WatchTower knows them and jar names otherwise:

```
Recent WatchTower updates (newest first):

mut_f929c1 · 19 Dec 18:42 · 2 mods
  MOD        FROM          TO
  ---------  ------------  ------------
  moonlight  1.21.1-3.8.2  1.21.1-3.9.6
  jei        19.21.0.247   19.21.1.1
```

`undo-last-update` and `undo-update` print `Restored update <id>`, then a table of what was removed and what was put back:

```
Restored update mut_f929c1

  MOD        REMOVED                     PUT BACK
  ---------  --------------------------  --------------------------
  moonlight  moonlight-1.21.1-3.9.6.jar  moonlight-1.21.1-3.8.2.jar
```

On a console that cannot show the middle dot, it prints as `|`.

After an undo, the command leaves `watchtower/cli-undo-pending.json`. At the next start WatchTower reads it, shows the undo in Mod history as "Put back N mods (undo from the command line)", and deletes the file. If the jars in `mods/` do not match it, the file is ignored and the changes show as made by hand.

Each restore removes the updated jars WatchTower placed in `mods/` and puts the original jars back, printing every file touched. If a jar currently in `mods/` no longer matches what WatchTower installed (it was changed by hand after the update), the command refuses unless you pass `--force`.

## Limits

- A default `report` starts from a copy of the live `state.json` and ops cache, as described above.
- `dr` raises no "server down" finding when it cannot tell whether the server is running.
- The tool does not clean up old `watchtower/cli/` folders. Each `report` and `forensics` run adds one. Delete old ones yourself.

## dr on a server that uses the database

If `watchtower/watchtower.conf` says `STORAGE_ENGINE=sqlite` and `watchtower.db` exists, `dr` reads the records from the database instead of the JSON files.

`dr` picks what to read the same way the mod does at boot, and only when `watchtower.db` exists. With no `watchtower.db`, or with no storage engine named in the conf, it reads the JSON files.

- `STORAGE_ENGINE=sqlite` with no import waiting: it reads a copy of the database.
- `STORAGE_ENGINE=sqlite` with `STORAGE_IMPORT=pending`: the import has not run yet, so it reads the JSON files.
- `STORAGE_ENGINE=json` with `STORAGE_EXPORT=pending`: the export has not run yet, so it reads the database.
- `STORAGE_ENGINE=json` with no export waiting: it reads the JSON files.

The steps are:

1. It opens `watchtower.db` read-only, once, and asks SQLite for a clean copy. It does not change the records in your database. While the server runs, SQLite may update its shared `watchtower.db-shm` index file. The tool does not copy `watchtower.db-wal` or `watchtower.db-shm`.
2. It makes a second copy of the clean copy and reads that one, read-only.
3. It puts the clean copy in the zip as `storage/watchtower.db`.

To read the database, `dr` needs the database driver from the WatchTower mod jar. Run it from `mods/`, next to the mod jar, or keep the mod jar in the server's `mods/` folder.

The zip's manifest has a `records_source` field that says where the records came from: `database`, `files` or `files-fallback`. When a storage recovery is waiting for the next restart, the manifest also has a `storage_recovery_requested` field (`restore`, `new` or `json`), and the database in `storage/` is the state before that recovery runs.

If the copy cannot be read, `dr` prints this line, builds the zip from the JSON files on disk, and still adds the raw database files:

```text
Could not read watchtower.db (<reason>). Using the JSON files on disk instead; they may be out of date.
```

If the server looks like it is still running, `dr` prints this line:

```text
The server looks like it is still running, so the database copy may be a few seconds behind.
```

### Privacy of the zip

The text files in the zip have secrets, addresses and ids removed. Logs, facts, the brief and incidents are redacted this way, and `redaction.json` counts what was removed. Player names stay, because `dr` has no switch to hide them. The database copies under `storage/` are not redacted. `redaction.json` counts them as raw files, and `storage/NOT-REDACTED.txt` lists them. They can hold player addresses. Signed rulebook pack files are left as they are. If your server uses the database, share the zip only with people you trust.

## What is in the zip

- Summary JSON and brief text.
- Log excerpts around the last start attempt.
- Crash summaries.
- The mod list and changes against the prior report, when available.
- On a database server, one clean copy of `watchtower.db` under `storage/`. If that copy cannot be made, the zip holds the raw `watchtower.db` files instead.

## Where to put the jar

Put it in `mods/`, next to the WatchTower mod. NeoForge does not load it as a mod, and the mod does not list or count it as a mod anywhere. This needs a tool jar from this version or later. An older tool jar in `mods/` still shows up in the mod list. You only run it with `java -jar` over SSH.

## See also

- [[Disaster-Recovery]] for the steps when a server will not start.
- [[DR-Viewer]] to read the zip.
- [[Storage-Engine]] for what a database server keeps.
- [[Commands]] for the in-game commands.
