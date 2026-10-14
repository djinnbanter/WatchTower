# Intelligence packs

A new version of the WatchTower mod is for UI, features, and bugs.

How WatchTower reads issues and crashes can change without a new version. That reading includes the fix steps, and a new issue or crash type when the data is already collected. WatchTower publishes that as a pack. The mod checks once a day and applies it with no prompt. You do not edit the pack.

Settings, Monitoring, shows the pack id, the version, and the last update time. Check for update runs the same check now. With no address set, the pack is the one that shipped with this mod.

The address is `INTEL_PACK_URL` in `watchtower/watchtower.conf`. Leave it empty until you have somewhere for WatchTower to pull a pack from. A bad download keeps the previous pack, and the server still starts.

A published pack can change the words and the fix steps on these warnings: an overloaded world, a player who cannot join, a script or datapack that failed quietly, a soft hang, a client-only mod on the server, and a mod jar that changed. The warning still comes from the live data. A published pack can also replace the fix steps on a crash when the crash kind already matches. It does not change that kind.

A published pack can also change the words and the fix steps on disk filling up, a sudden drop in free space, backups, a log that stopped, the host killing the process, a mod error, and a disabled mod that still looks tied to the world. When a soft hang has already saved a dump, Issues can open that file.

A check that needs a new measurement still needs a new mod version. The pack cannot run commands on the server. WatchTower does not delete entities or unload chunks.

Files you put in `config/watchtower/rules/` stay the local crash-rule feature. They are not this update.
