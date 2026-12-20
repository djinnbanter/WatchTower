# Sample server sheet (Ruling 1, audit 003)

Every board shows this one server. If a board needs a fact not listed here, add it below first, then use it.

## Time and version
- Now: Sat 31 Oct 2026, 21:46. Top bar always says "last check 21:46".
- WatchTower 2.0.0. Jar `watchtower-neoforge-2.0.0+mc1.21.jar`. CLI `watchtower-cli-2.0.0.jar`. NeoForge 21.1.233.
- Admin account: `sam_ops`. Other people: ella (Owner, did the Thu 22 heap change), marlowe (Viewer).

## Memory
- Host: 24 GB. Java heap limit: 14 GB (raised from 10 GB by ella on Thu 22 Oct).
- Label "Heap" for Java heap, "Host memory" for the machine.

## Crashes
- This week: one crash, Fri 30 Oct 07:44, a Create contraption stopped the tick (Ticking entity). Back at 07:47, 3 minutes down.
  - Ruling note: the plan sheet said "out of memory" for this crash. Nearly every board (Overview, Issues, Crashes, Insights, Support, Sources, Startup) tells the Create contraption story, so the sheet follows the boards.
- Earlier out-of-memory crashes: Mon 12 Oct 20:31 and Tue 20 Oct 21:12. The heap went to 14 GB on Thu 22 Oct, and no memory crash happened since.
- Other history: server hang Sat 10 Oct 04:12 (watchdog, 60 s tick). Mon 5 Oct 09:20 crash.
- "Crashes, 4 to review" is a separate sample scenario and says so in its title.

## Changes this week (Sun 25 to Sat 31 Oct)
- Mon 26: view distance lowered 16 to 10. A second JEI jar landed in mods/ (an issue was opened). It is a duplicate file of a mod already installed, so it does not count as a mod added.
- Wed 28: three mods updated, none added: Supplementaries 3.0.4 to 3.1.10 and Moonlight Lib 2.11.0 to 2.13.4 (both by ella in WatchTower), Farmer's Delight 1.2.5 to 1.2.6 (outside WatchTower, found by the mods folder scan).
- Fri 30 Oct 09:40, after the crash: ella swapped Create 5.1.2 to 6.0.6 in WatchTower. Its jar backup is the third row in `mods-mutate-backups.json`, next to the two from 28 Oct, so the mod detail page has a history row with Undo. Create 6.0.10 is the update now waiting.
- Mods now installed: 146. Farmer's Delight shows 1.2.6 installed, no update waiting.
- Overview Mods tile: "146, 3 updated this week". Insights digest "Mod changes 3" and the Insights mod log agree.

## Clock
- The sample server runs on UTC, so every story time (21:46, 07:44, 03:00) is UTC and the mock timestamps end in Z.

## Server facts and display prefs (board data S2, 8 Dec 2026)
- `/api/server-facts`: Minecraft 1.21.1, NeoForge 21.1.233, Java 21.0.5 (Eclipse Adoptium), WatchTower 2.0.0, Spark 1.10.119 loaded. No host panel (the sample server runs native), so `panel` is empty.
- Every account saves density, scanlines and clock. The sample session reads the defaults: comfortable, scanlines off, 24h clock.

## Board numbers (F2 Task 1, 8 Dec 2026)
The preview fixtures carry the numbers the Concept 9 boards draw. `test/boardNumbers.test.ts` checks every sum below.
- Last start (Fri 30 Oct, done 07:47): 142.0 s = Mod construct 41.6 + Registry freeze 27.3 + Common setup 22.8 + Datapack / loot load 33.1 + Server start 17.2. Twelve starts in `boot_history`; the usual start is the median of the other eleven, 129.0 s, so this one is 13.0 s over. The start before it (Thu 29 Oct) took 135.9 s. Four warnings in two kinds (3 recipe parse failures in Farmer's Delight, 1 missing registry entry in Supplementaries).
- Disk, 1,000 GB: backups 158.9 + world 46.2 + rest of server 7.4 + other files 400.5 + free 387. World is Overworld 35.0, Nether 7.4, End 3.8. Server folder is 53.6 GB. Disk runway 19.2 days at 20.1 GB a day.
- Backups: one a day at 03:00, 18.4 GB last (18.2, 18.0, 17.9, 17.8, 17.7, 17.6 before it), 18.8 h old, 14 archives in all. The disk's "Backups" figure is the 158.9 GB of those 14.
- Host memory, 24 GB: Java 13.1, other programs 1.1, free 9.8. Heap limit 14 GB, 74% used.
- Pregen: Chunky Overworld 43.5%, about 7 days 8 hours left (ETA 176:00:00). Distant Horizons LODs 21.8%, about 5 hours 12 minutes left.
- Tick time, average per day Sun 25 to Sat 31 Oct: 28, 30, 29, 31, 33, 29, 37 ms (mean 31, busiest 37 tonight). Prior week averaged 29. Budget 50 ms.
- Last hour of tick time (the Issues chart): 31, 30, 31, 34, 38, 42, 45, 48, 50, 52, 51, 52, 52 ms every 5 minutes from 20:45 to 21:45. It passes the 40 ms warn line at 21:08, so the Live headline says "climbing at 21:08".
- Mods: 146 jars, 12 client-only (9 sure, 3 to check), so 134 server mods.

## Issue fields, copy commands and lag start (board data S6, 8 Dec 2026)
- Lag start: the lag issue and `overview-meta` `lag_tldr` both say `started_at` 2026-10-31T20:58:00Z, the same 20:58 the narrative names.
- Times an issue has happened (`occurrences`): the FridayGuest join problem 3, the Java memory note 2, the Create update note 1. The `issues_live` and `issues_list` rows agree.
- Copy commands: the Create crash (Fri 30 Oct 07:44, back at 07:47) offers `/tp @s 812 64 -2210` on its Issues row and on its crash group. The Java memory note offers `-Xmx13G`. The heap peaked at 12.6 GB of 24, so 13 GB still holds it and leaves 11 GB for everything else (the old text said 12G, which was under the peak). No command holds a player name and none runs anything.
- Who reviewed a crash group: `acknowledged_groups` on `/api/crashes/acks`. ella reviewed the out-of-memory group on 22 Oct, the Chunky group on 11 Oct and the AE2 group on 27 Sep. The Create group is still unreviewed.

## Backups and disk (board data S3, 9 Dec 2026)
- Disk mount: the sample server's drive is `/srv` (`latest.disk_mount`). Backups sit in `/srv/backups`, outside the server folder, so `storage.backups_inside_server_dir` is false and `storage.backups_gb` is 158.9, the same 14 archives as the disk split above. Nothing is counted twice.
- Backup check: the nightly checks run at 03:00 with no account name. The 30 Oct copy was checked by hand by ella at 09:12 (`verify.by`, `verify.checked_at`). While a check runs the mock row says `step` listing and `files_seen` 3,200; the test restore job moves checking_space, unpacking, reading_world, done.
- Test restore: needs about 18.4 GB free (`needed_bytes` 19,757,268,992, the unpacked size of the newest archive) and sees 387 GB free (`free_bytes`). The scratch folder is `restore-verify/<id>` under `watchtower/`, shown relative, never a full path.
- Backup growth per day (`backups_live.growth_gb_per_day`) is 0.5 GB. It matches the world, which grows 0.2 to 0.8 GB a day in the digest day rows (46.2 GB world, 0.5 on the latest week average). The mock disk projection still shows 20.1 GB a day with driver backups, which is older preview data and does not match; the Desk reads it separately.

## Player week and last seen (board data S1, rebuilt for the Players page, stage 8, 12 Dec 2026)
- One story for every Players mock, Sat 31 Oct 2026 21:46 UTC, 40 slots: 40 players seen this week, 27 on now, 13 off. `scripts/mock-stage8-data.ts` builds `players.json` and `players-week.json`; a test keeps the files equal to it.
- On now (27): Kestrel_, mossy_tam, Pellucid, Bramblewick, ella, quillfeather, NordWind, tinker_bo, Ashgrove, redstone_rae, Lumen_, copperjack, Wren, oakhart, Saffron_K, deepslate_dan, Mirela, tovarich, Glimmer, hollyhock, Bastion99, fennel, Corvid, juniper_ay, Otterpop, Ravenna, stonewort. Pings run 22 to 186 ms and two are over 120 ms (140 and 186). Each has one open visit in the week file.
- Off (13): ten who were on at 20:40 and left before the scan (Thistledown 20:41, rowan_mc 20:43, Pip_the_Mole 20:45, sundial 20:46, BrackenFox 20:48, lowtide 20:50, Marigold_7 20:52, cinderpaw 20:55, Hazelwood 21:03, amberleaf 21:18), and FridayGuest (turned away at 21:06, 21:09 and 21:12 today; one earlier visit Wed 28 Oct 19:40 to 22:40), Halcyon_ (left 21:44 after 2 h 31 m) and pinecone (20:36 to 20:58). Only the offline players have `last_seen`. Bramblewick timed out at 21:39 after 1 h 41 m and came back at 21:42; Pellucid joined at 21:32. These agree with the join and leave lines in `activity.json`, which now also has the ten early leavers.
- Tiles (recomputed from the rows by the tests): 40 players visited, 391.0 hours, peak 31 at 20:40 on 31 Oct, busiest day 31 Oct. Ended: 140 left, 17 timed out, 1 kicked (deepslate_dan, Wed 28 Oct), 3 turned away (all FridayGuest, today). Turned away rows have join equal to leave and 0 minutes, and are left out of players, hours, peak and busiest day. The peak is a real sweep of the visits: 31 at 20:40:14 when Mirela and stonewort join, never higher, and 27 at the scan. The board says "Players (30)"; the data has 40 because 31 people had to be on at once.
- `/api/players` has all 40 players with ping and a `minecraft:` dimension on the online ones, playtime in ticks and hours (hours = ticks / 72000), and `window_stats`: peak 31 at 20:40, 64.3 player hours, 39 players, the newest 20 visits of the last 24 hours.
- `/api/samples` players over 24 hours is one point an hour for today: 6, 4, 3, 2, 2, 1, 1, 2, 3, 4, 6, 8, 10, 11, 12, 13, 15, 18, 22, 26, 31, 27 for hours 00 to 21. Hours 22 and 23 have no points yet. The one hour read keeps its 60 minute points.
- FridayGuest's join problem (`ops-cache` `join_clinic`): Supplementaries server 3.1.10 against 3.0.4, Moonlight Lib server 2.13.4 against 2.11.0, nothing missing, nothing extra, turned away 3 times today.
- Setup: the wizard record is finished (`completedAt` 31 Oct 08:14 UTC). The first check walks its seven stages in about 6 seconds and ends with 1,284 logs, 3 crashes, 146 jars and 3 issues.

## Insights bins and day-by-day digest (board data S7, 9 Dec 2026)
- Worst 5% per player band (`player_bins[].mspt_p95`, `heap_avg_gb`, `cpu_avg_pct`, `low_tps_minutes` in `performance-dashboard`): the band values are the mean of the per-minute worst 5%, so the Desk labels them "about". The four bands add up to 48 slow minutes, the same 48 the 25 to 31 Oct digest names. Heap stays under the 14 GB limit; CPU climbs with players.
- Digest `days[]` (seven rows, oldest first) on both digests. The week to 31 Oct: slow minutes 0, 2, 0, 6, 9, 31, 0 (total 48); one crash on Fri 30 Oct, the Create crash at 07:44; average tick 28, 30, 29, 31, 33, 36, 30 ms (mean 31, as the digest says). Notes come from the activity list: JEI added on 26 Oct, three mod updates on 28 Oct. 31 Oct is the six hours before the 06:00 digest. World growth per day is 0.3 to 0.8 GB (backup growth is 0.5 GB a day, the same as the latest week average). The older digest (18 to 24 Oct) names the heap raise from 10 to 14 GB on Thu 22 Oct. Missing days would show `mspt_avg` and `world_growth_gb` as null; none are missing here.
