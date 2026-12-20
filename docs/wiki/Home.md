# WatchTower

WatchTower answers two questions on a modded Minecraft server: is the server okay right now, and what should you fix next? It runs on your machine as a jar in `mods/` with a web dashboard, and it keeps its data on the server. Every internet call is off until you turn it on, and no cloud account is needed.

These guides are for server owners. They're the same here and on GitHub.

---

## Start here

| You want to | Go to |
|-------------|-------|
| Add WatchTower to a server | [[Installation]] |
| Sign in and set it up | [[Quick-Start-Checklist]] |
| Know what each page does | [[Dashboard-Tabs]] |
| Check the server's health | [[Dashboard-Overview]] |
| Fix a problem | [[Troubleshooting]] |
| Recover a server that will not start | [[Disaster-Recovery]] |
| Look up a word | [[Glossary]] |

---

## What it does

| Part | What you get |
|------|--------------|
| Live dashboard | TPS (ticks per second), lag, players, memory and CPU in charts. See [[Live-Charts]]. |
| Fix list | Problems from continuous scanning, each with a next step. See [[Issues]]. |
| Crash reading | Crashes grouped, with fix steps. See [[Crashes]]. |
| Support pack | A redacted zip to share with your host or a mod author. See [[Build-a-Support-Pack]]. |
| Recovery tool | A command-line jar that builds a disaster-recovery zip when the server will not boot. See [[Disaster-Recovery]]. |
| Help Center | These guides, searchable from the dashboard. |

WatchTower advises. It does not restart your server, and it does not change your world or mods on its own. [[What-WatchTower-Does-Not-Do]] lists what it leaves to other tools.

---

## How it works

WatchTower watches the server all the time and scans its logs, crashes, mods and backups about once a minute. To see how fresh each source is, open **Sources** ([[Sources]]). For how Watching, Scanning and the support pack fit together, read [[Understanding-Data-Sources]].

---

## See also

- [[Changelog]] for what changed.
- [CONTRIBUTING.md](https://github.com/djinnbanter/WatchTower/blob/main/CONTRIBUTING.md) to build or contribute.
