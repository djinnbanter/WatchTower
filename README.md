# WatchTower

WatchTower is a local ops dashboard for modded NeoForge servers. It answers two questions: is the server okay right now, and what should you fix next? This repository holds its source code. It is for people who want to build WatchTower or read how it works.

If you run a server and only want the mod, download it from [Modrinth](https://modrinth.com/mod/watchtower) or [GitHub Releases](https://github.com/djinnbanter/WatchTower/releases) and read the [wiki](https://github.com/djinnbanter/WatchTower/wiki).

## What is in this repository

| Folder | What it holds |
|--------|---------------|
| `watchtower-core/` | The analysis engine: collectors, rules and reports. It does not depend on a mod loader. |
| `watchtower-neoforge-common/` | The dashboard web server and code shared by the NeoForge mods. |
| `mods/neoforge-1.21/` | The NeoForge 1.21.x mod. |
| `watchtower-cli/` | The command-line tool for disaster recovery when the server will not boot. |
| `web/dashboard-v3/` | The dashboard (React and Vite). The mod build embeds it in the jar. |
| `web/dr-viewer/` | A static page that opens a disaster-recovery zip in the browser. |
| `rulebook/` | The rules WatchTower uses to read crashes and logs. They are data, not code. |
| `docs/wiki/` | The wiki pages, which also feed the dashboard's **Docs** page. |

WatchTower runs on your server. It needs no cloud account. Every internet call is off until the owner turns it on, except rulebook updates: setup shows that box ticked and says what it sends, and nothing downloads until setup is finished.

## Build

You need JDK 21 and Node.js 20 or newer.

```
cd web/dashboard-v3
npm ci
cd ../..
./gradlew build
```

On Windows use `.\gradlew.bat build`. Add `-x test` to skip the tests.

- Mod jar: `mods/neoforge-1.21/build/libs/`
- CLI jar: `watchtower-cli/build/libs/`

The mod build compiles the web dashboard in `web/dashboard-v3` and bundles the help pages from `docs/wiki`.

## Get help

- Read the [wiki](https://github.com/djinnbanter/WatchTower/wiki) for install, setup and fixes.
- Report a bug or ask for a feature in [Issues](https://github.com/djinnbanter/WatchTower/issues).
- See the [roadmap](docs/ROADMAP.md) for what is planned.

## License

GPL-3.0-or-later. See `LICENSE` and `NOTICE`.
