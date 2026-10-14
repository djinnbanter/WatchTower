# WatchTower

Source for the WatchTower NeoForge mod (Minecraft 1.21.1) and its disaster-recovery CLI.

Licensed under GPL-3.0-or-later. See `LICENSE` and `NOTICE`.

## Build

You need JDK 21 and Node.js 20 or newer.

```
cd web/dashboard-v2
npm ci
cd ../..
./gradlew build
```

On Windows use `.\gradlew.bat build`. Add `-x test` to skip the tests.

- Mod jar: `mods/neoforge-1.21/build/libs/`
- CLI jar: `watchtower-cli/build/libs/`

The mod build compiles the web dashboard in `web/dashboard-v2` and bundles the help pages from `docs/wiki`.
