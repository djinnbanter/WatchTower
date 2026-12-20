# Rulebook

WatchTower decides what to warn you about, and what to tell you to do, with rules. The rules are plain YAML files bundled into one signed rulebook inside the jar. Most owners never touch it. This page explains where a rule can come from, how to switch one off, how updates work and what a paused rule means.

Rules are data. They cannot run commands, call out to other programs or write files.

## Two places a rule can live

| Source | Where it comes from |
| --- | --- |
| Built-in | The rulebook inside the WatchTower jar. |
| Official | A signed rulebook WatchTower downloaded, kept under `watchtower/rulebook/current/`. |

When both sources have a rule with the same id, official wins over built-in. The Rulebook list in **Settings** shows which source each rule came from.

Rules the server skips, such as a bad file or a rule that needs a newer WatchTower, do not stop it from starting.

Only built-in rules can raise a critical finding. An official rule that asks for `critical` is shown as `warning` with the note "Lowered from critical. Only built-in rules can raise a critical finding."

## Switching a rule off

Open **Settings** and find the Rulebook list. Each rule has a checkbox. Clear it to switch the rule off, and tick it to switch it back on. You need a login that can write. A view-only login sees the list but cannot change it. A rule that needs a newer WatchTower cannot be switched.

A switch is saved on the server. It does not change the rule file.

## Updates

The Rulebook panel in **Settings** has a checkbox for updates. Its words are "Once a day, WatchTower downloads a signed rulebook. Save Changes to apply."

Updates are on by default, and the setup wizard shows the box ticked. Nothing downloads until setup is finished. After that, once a day, WatchTower asks `djinnbanter.github.io` for a newer rulebook. The only thing it sends is its own version number, as part of the address. Like any web request, the host sees your server's IP address. A rulebook changes how WatchTower reads crashes, logs and lag. It never changes your mods, world, configs or players.

When a new rulebook arrives, WatchTower reads the crashes it has already labelled again, about 20 each time it checks, so the labels follow the new rules. Your reviewed marks stay. Switching a rule off does not start a re-read. Press **Scan now** on the Crashes page for that.

To stop updates, untick the box in setup, or later in **Settings → Internet use**. **Check for update now** in the Rulebook panel runs a check straight away, even before setup is finished.

These keys in `watchtower/watchtower.conf` control updates:

| Key | Default | What it does |
| --- | --- | --- |
| `RULEBOOK_UPDATES` | `on` | Turns automatic updates on or off. |
| `RULEBOOK_PIN` | (empty) | Pins WatchTower to one rulebook version. |
| `RULEBOOK_SOURCE` | `official` | Chooses where rules come from: official or builtin. |
| `RULEBOOK_DEV_URL` | (empty) | Points a test server at another rulebook address, which wins over `INTEL_PACK_URL` and the official address. |

A downloaded rulebook is used only when `RULEBOOK_SOURCE` is `official`. Set it to `builtin` and WatchTower still installs downloads but keeps using the rules in the jar. Until the first download arrives, the rules in the jar are used.

WatchTower checks the signature before it installs a download. A rulebook that fails the check is thrown away, and the one already in use stays. You can roll back to the previous rulebook or pin a version in the Rulebook panel. The download is one of the calls listed on [[Internet-Use]]. See [[Configuration]] for every key.

## A paused rule

A rule that uses a regular expression can run too long on a busy server. WatchTower stops that search and pauses the rule for a while. The Rulebook list shows the rule with the note "paused for about N more minutes after slow regex searches", where N counts down. When the pause ends, the rule runs again by itself.

## Health report issues

The health report raises its own issues, such as low free memory, a nearly full disk, a server that is down, slow ticks right now, backups and pregen stalls. Rules decide these the same way they decide live issues. WatchTower still writes each issue's sentence itself. The rule decides whether the issue is raised and how serious it is.

- A rule you switch off raises no issue when a report runs. Five checks run both live and in reports: abnormal stop, stale log, disk filling up, backup not found and stale backup. Switching one of those off removes both the live issue and the report issue.
- An official rule whose `applies_to` does not fit this server is skipped, and the built-in rule answers instead.
- If no rulebook can answer (a broken book, or a rule that timed out or is paused), WatchTower gives the answer it built itself.

## The older intelligence packs

Before the rulebook, WatchTower had a separate update called an intelligence pack. The rulebook replaces it. The old pack check, with its routes `GET /api/intel/packs` and `POST /api/intel/packs/check`, is removed. `INTEL_PACK_URL` still works as the address the rulebook download falls back to when `RULEBOOK_DEV_URL` is empty. See [[Intelligence-Packs]].

## Every rule and list in this release

This section is generated from the YAML files under `rulebook/rules/` and `rulebook/lists/` in the WatchTower source. Do not edit it by hand. Run `node tools/gen-rulebook-block.mjs` to refresh it.

<!-- rulebook:start -->

Generated from WatchTower 1.0.0-beta.24.

315 rules ship inside the jar.

| Rule id | Kind and area | What it says |
|---------|---------------|--------------|
| `advice.disk.days-until-full` | advice, disk | Disk is filling |
| `advice.disk.full` | advice, disk | Disk is full |
| `advice.disk.need-span` | advice, disk | Disk history is too short |
| `advice.disk.not-enough-history` | advice, disk | Not enough disk history |
| `advice.disk.stable` | advice, disk | Disk is stable |
| `advice.gc.adopt-baseline` | advice, gc | Adopt the baseline flags |
| `advice.gc.apply-large-overrides` | advice, gc | Apply the large-heap overrides |
| `advice.gc.complete-baseline` | advice, gc | Complete the baseline flags |
| `advice.gc.defaults-ok` | advice, gc | Default flags are fine |
| `advice.gc.fix-java-first` | advice, gc | Fix Java first |
| `advice.gc.gc-bound` | advice, gc | Garbage collection is the limit |
| `advice.gc.healthy` | advice, gc | JVM looks healthy |
| `advice.gc.heap-bound` | advice, gc | Heap is the limit |
| `advice.gc.keep` | advice, gc | Keep the current flags |
| `advice.gc.keep-advanced` | advice, gc | Keep the advanced flags |
| `advice.gc.optional-zgc` | advice, gc | ZGC is an option |
| `advice.gc.single-thread` | advice, gc | One core is the limit |
| `advice.gc.try-zgc` | advice, gc | Try ZGC |
| `advice.mod.ae2-grid` | advice, mod | Applied Energistics grid errors |
| `advice.mod.corrupt` | advice, mod | A file that a mod lists does not exist |
| `advice.mod.create-contraption` | advice, mod | Create contraption errors |
| `advice.mod.engine-missing` | advice, mod | WatchTower engine classes were missing |
| `advice.mod.engine-packaging` | advice, mod | WatchTower engine is missing from its jar |
| `advice.mod.kubejs-script` | advice, mod | KubeJS script errors |
| `advice.mod.load-failed` | advice, mod | A mod failed to load |
| `advice.mod.logger-error` | advice, mod | A mod logs errors |
| `advice.mod.loot-parse` | advice, mod | Loot tables failed to parse |
| `advice.mod.missing-migration` | advice, mod | A mod migration is missing |
| `advice.mod.recipe-compat` | advice, mod | Two mods disagree on recipes |
| `advice.mod.recipe-format` | advice, mod | Recipe format does not match |
| `advice.mod.recipe-missing-item` | advice, mod | Some recipes name items this server does not have |
| `advice.mod.registry-missing` | advice, mod | Some content names items this server does not have |
| `advice.mod.server-config-corrupt` | advice, mod | A server config file could not be read |
| `advice.mod.version-mismatch` | advice, mod | A mod lists a file its jar does not include |
| `advice.properties.consider-lowering` | advice, properties | Consider lowering |
| `advice.properties.consider-raising` | advice, properties | Consider raising |
| `advice.properties.fine-above-band` | advice, properties | A little above the usual range |
| `advice.properties.fine-below-band` | advice, properties | A little below the usual range |
| `advice.properties.fine-disabled` | advice, properties | Watchdog is off |
| `advice.properties.fine-in-band` | advice, properties | Setting is in the usual range |
| `advice.properties.fine-other` | advice, properties | Setting is acceptable |
| `advice.properties.missing` | advice, properties | Setting is not set |
| `advice.properties.odd-value` | advice, properties | Unexpected value |
| `advice.properties.rate-limit-on` | advice, properties | rate-limit is on |
| `advice.properties.settings-fine` | advice, properties | Setting is fine |
| `advice.properties.settings-lowering` | advice, properties | Consider lowering |
| `advice.properties.settings-raising` | advice, properties | Consider raising |
| `advice.properties.unparsable` | advice, properties | Setting cannot be read |
| `advice.ram.envelope-tight` | advice, ram | Heap leaves too little room |
| `advice.ram.insufficient-data` | advice, ram | Not enough heap history |
| `advice.ram.over-provisioned` | advice, ram | Heap is bigger than needed |
| `advice.ram.right-sized` | advice, ram | Heap size looks right |
| `advice.ram.right-sized-small-heap` | advice, ram | Heap size looks fine |
| `advice.ram.under-host-short` | advice, ram | Host cannot spare more heap |
| `advice.ram.under-provisioned` | advice, ram | Heap is too small |
| `advice.ram.upgrade-blocked` | advice, ram | More RAM will not help |
| `advice.restart.backup-aging` | advice, restart | The last backup is getting old |
| `advice.restart.backup-missing` | advice, restart | The last backup is missing |
| `advice.restart.backup-ok` | advice, restart | The last backup is recent |
| `advice.restart.backup-stale` | advice, restart | The last backup is stale |
| `advice.restart.disk-critical` | advice, restart | The disk is nearly full |
| `advice.restart.disk-warn` | advice, restart | The disk is filling |
| `advice.restart.gc-rising` | advice, restart | Garbage collection is taking more time |
| `advice.restart.health-critical` | advice, restart | Server health reads critical |
| `advice.restart.heap-pressure` | advice, restart | Heap use is high or climbing |
| `advice.restart.heap-stable` | advice, restart | Heap use looks steady |
| `advice.restart.players-online` | advice, restart | Players are online |
| `advice.restart.pregen-active` | advice, restart | World pre-generation is running |
| `advice.restart.pregen-clear` | advice, restart | No pre-generation is running |
| `advice.restart.pregen-paused` | advice, restart | World pre-generation is paused |
| `advice.restart.recent-crash` | advice, restart | A recent crash is unreviewed |
| `advice.restart.unreviewed-crashes` | advice, restart | Crashes are waiting for review |
| `crash.client.manual-debug` | crash, client | The crash was triggered on purpose |
| `crash.create.contraption-null-axis` | crash, create | Create contraption crash |
| `crash.env.lock` | crash, env | The server cannot lock a file or world folder it needs. Another server or program is probably using it. |
| `crash.external.kill` | crash, external | The server was stopped from outside |
| `crash.fml.conflicts` | crash, fml | The loader lists mods that cannot run together. |
| `crash.fml.missing-dependency` | crash, fml | The loader says a mod needs another mod that is missing or the wrong version. |
| `crash.fml.preload-incompatible` | crash, fml | The loader says some mods do not fit this game version or each other. |
| `crash.fml.unsupported-optional` | crash, fml | A mod's optional partner is installed in a version it does not support. |
| `crash.host.disk-full` | crash, host | The disk is full |
| `crash.host.file-access` | crash, host | The server had no access to a file |
| `crash.host.native-library` | crash, host | Missing or incompatible system native library |
| `crash.host.native-library-sable` | crash, host | Sable could not load its physics library |
| `crash.host.open-files` | crash, host | Too many files were open |
| `crash.host.port-in-use` | crash, host | The server port is already in use |
| `crash.host.resource` | crash, host | The server ran out of memory. |
| `crash.loader.failed` | crash, loader | The mod loader itself failed. |
| `crash.mod.api-mismatch` | crash, mod | A piece of code does not fit the class it uses. A method, a field or a type is not what it expects. |
| `crash.mod.carryon-potion` | crash, mod | Carry On crashed while someone was carrying a block |
| `crash.mod.client-on-server` | crash, mod | A mod loaded a client-only class on the server. |
| `crash.mod.corrupt` | crash, mod | The log says that a file which a mod lists does not exist. WatchTower cannot tell from this line why. |
| `crash.mod.duplicate-registry-key` | crash, mod | A mod registered the same key twice |
| `crash.mod.intdyn-unbound` | crash, mod | A registry value was never registered |
| `crash.mod.kotlin-missing-library` | crash, mod | Kotlin for Forge could not find its Kotlin library |
| `crash.mod.load-asset` | crash, mod | A name in a mod or datapack has a character Minecraft does not allow, so the game could not load it. |
| `crash.mod.load-compat` | crash, mod | Two mods do not work together. |
| `crash.mod.load-config` | crash, mod | A mod config could not be used |
| `crash.mod.load-dependency` | crash, mod | A mod needs another mod that is missing or the wrong version. |
| `crash.mod.load-duplicate` | crash, mod | One mod is installed twice. |
| `crash.mod.load-ecosystem` | crash, mod | A mod in a bigger mod family is out of step with the rest. |
| `crash.mod.load-error` | crash, mod | A mod failed to load, and no known cause was proven. |
| `crash.mod.load-failed` | crash, mod | The loader stopped because a mod failed to load. |
| `crash.mod.load-kubejs-datapack` | crash, mod | A KubeJS script or data pack failed to load. |
| `crash.mod.load-mixin` | crash, mod | A mixin config failed to start while a mod was loading. |
| `crash.mod.load-mixin-conflict` | crash, mod | Two mods patch the same game code and clash. |
| `crash.mod.load-provider-mismatch` | crash, mod | A mod needs a language provider this server does not have. |
| `crash.mod.load-script` | crash, mod | A script failed while mods were loading. |
| `crash.mod.load-worldgen` | crash, mod | World generation data failed to load. Either two mods add world features in an order that loops, or a datapack or mod sent data the server cannot read. The error lines name the files. |
| `crash.mod.mekanism-cap-cache` | crash, mod | A Mekanism block ticked on a cleared cache |
| `crash.mod.mixin-injection-failed` | crash, mod | A mixin could not attach to the code it expects. |
| `crash.mod.quark-double-namespace` | crash, mod | Quark config is from an older Minecraft version |
| `crash.mod.random-threads` | crash, mod | Two threads used the world's random numbers |
| `crash.mod.runtime` | crash, mod | A mod crashed the server while it was running. |
| `crash.mod.worldgen-feature-cycle` | crash, mod | A biome references a missing worldgen feature |
| `crash.platform.jpms-split-package` | crash, platform | Two mods bundle conflicting copies of the same Java library |
| `crash.platform.mismatch` | crash, platform | The server's Java does not match what the game or a mod needs. |
| `crash.watchdog.fired` | crash, watchdog | The server stopped ticking for too long, and the watchdog shut it down. |
| `crash.watchdog.followup` | crash, watchdog | The watchdog stopped the server right after another crash. It is the same incident. |
| `crash.watchdog.pregen` | crash, watchdog | The server stopped ticking while one mod was busy, and the watchdog shut it down. |
| `crash.world.data-file-corrupt` | crash, world | A compressed data file is damaged |
| `crash.world.nbt-corrupt` | crash, world | A world or chunk file is damaged, so the server could not read it. |
| `crash.world.nbt-too-big` | crash, world | A mod sent too much NBT data |
| `crash.world.ticking-block` | crash, world | The block `(type)` at (pos) crashed while it was running. That is where it happened, which does not prove the cause. |
| `crash.world.ticking-entity` | crash, world | The entity `(type)` at (pos) crashed while it was running. That is where it happened, which does not prove the cause. |
| `crash.world.ticking-player` | crash, world | The server crashed while it was updating the player (player_name). Look at the mod named in the crash before you touch the world. |
| `insight.hours.busy` | insight, hours | Typically busy hours |
| `insight.hours.busy-mspt` | insight, hours | Peak hours carry higher tick cost |
| `insight.hours.quiet` | insight, hours | Quietest hour |
| `insight.lag.disk-io` | insight, lag | Lag lined up with slow disk writes |
| `insight.lag.idle` | insight, lag | Repeated idle lag |
| `insight.lag.mspt-trend` | insight, lag | Average MSPT up vs prior period |
| `insight.lag.outlier-idle` | insight, lag | High MSPT with no players |
| `insight.lag.outliers-up` | insight, lag | More slow minutes than the last period |
| `insight.lag.player-correlation` | insight, lag | Ticks take longer with players online |
| `insight.lag.sticky` | insight, lag | Sticky lag after players left |
| `insight.lag.sticky-sessions` | insight, lag | Post-session sticky lag detected |
| `issue.backup.not-configured` | issue, backup | No backups set up |
| `issue.backup.not-found` | issue, backup | No backup found |
| `issue.backup.stale` | issue, backup | Backup is out of date |
| `issue.backup.verify-failed` | issue, backup | Backup file failed its check |
| `issue.config.corrupt` | issue, config | Broken config file |
| `issue.crash.report-missing` | issue, crash | Failure with no crash report |
| `issue.crash.report-waiting` | issue, crash | Crash files on disk |
| `issue.disk.fill-projected` | issue, disk | Disk is filling up |
| `issue.disk.high` | issue, disk | Disk almost full |
| `issue.disk.jump` | issue, disk | Free disk space dropped suddenly |
| `issue.external.oom` | issue, external | Server killed by the OS out-of-memory killer |
| `issue.external.other` | issue, external | Server killed from outside |
| `issue.external.panel-watchdog` | issue, external | Server force-killed from outside |
| `issue.gc.pressure` | issue, gc | Garbage collection is slowing the server |
| `issue.host.manual-reboot` | issue, host | Machine rebooted |
| `issue.join.fabric` | issue, join | A player cannot join: fabric |
| `issue.join.forge` | issue, join | A player cannot join: forge |
| `issue.join.luckperms-capability` | issue, join | Players cannot join: LuckPerms hit a known NeoForge 1.21.1 bug |
| `issue.join.mismatched-channel` | issue, join | A player cannot join: mismatched channel |
| `issue.join.missing-mod` | issue, join | A player cannot join: missing mod |
| `issue.join.neoforge` | issue, join | A player cannot join: neoforge |
| `issue.join.payload-unregistered` | issue, join | A mod sent data to a player who lacks its network channel |
| `issue.join.registry` | issue, join | A player cannot join: registry |
| `issue.join.unknown` | issue, join | A player cannot join |
| `issue.join.unknown-pack` | issue, join | A player cannot join: unknown pack |
| `issue.join.wrong-version` | issue, join | A player cannot join: wrong version |
| `issue.known.bind-address-bad` | issue, known | The server-ip setting is not an address of this machine |
| `issue.known.client-class-skipped` | issue, known | The server skipped client code of a mod |
| `issue.known.client-on-server` | issue, known | A client-only class was loaded on the server |
| `issue.known.config-too-early` | issue, known | A mod asked for a config value too early (mod identified) |
| `issue.known.config-too-early-unnamed` | issue, known | A mod asked for a config value too early (mod not identified) |
| `issue.known.connector-transform-failed` | issue, known | Connector could not convert Fabric jars |
| `issue.known.crash-assistant-server` | issue, known | Crash Assistant is on the server |
| `issue.known.data-file-corrupt` | issue, known | A data file could not be read as GZIP |
| `issue.known.direct-memory-oom` | issue, known | The server ran out of off-heap memory |
| `issue.known.ecliptic-map-config` | issue, known | Ecliptic Seasons reads a client setting on the server |
| `issue.known.eula-not-accepted` | issue, known | The server needs the EULA accepted |
| `issue.known.fabric-incompatible-mods` | issue, known | Fabric found mods that do not fit together |
| `issue.known.glibc-too-old` | issue, known | A native library needs a newer glibc |
| `issue.known.handler-error` | issue, known | An error in the code of a mod |
| `issue.known.handler-error-unnamed` | issue, known | An error in the server log, the mod is not known |
| `issue.known.huge-stall` | issue, known | The server stopped responding for minutes or hours |
| `issue.known.java-version` | issue, known | A jar needs a newer Java than the server runs |
| `issue.known.jdbc-driver-missing` | issue, known | A database driver is missing |
| `issue.known.jvm-start-failed` | issue, known | Java would not start the server |
| `issue.known.kubejs-plugin-notice` | issue, known | KubeJS skipped a plugin |
| `issue.known.kubejs-recipe-json` | issue, known | KubeJS could not create some custom recipes |
| `issue.known.kubejs-recipe-load` | issue, known | KubeJS skipped recipes |
| `issue.known.kubejs-tag-load` | issue, known | tags could not load |
| `issue.known.launch-file-missing` | issue, known | Java cannot find the server file |
| `issue.known.level-dat-unreadable` | issue, known | The server could not read level.dat |
| `issue.known.login-invalid-session` | issue, known | Players failed Mojang's login check |
| `issue.known.login-servers-unavailable` | issue, known | Mojang's login servers did not answer |
| `issue.known.mc-itemstack-count-range` | issue, known | An item stack has a count the game cannot save |
| `issue.known.mc-unregistered-mob-effect` | issue, known | A mod gave a player or mob an effect the game cannot save |
| `issue.known.missing-system-library` | issue, known | A native library could not load |
| `issue.known.mysticalag-top-dist` | issue, known | Mystical Agriculture loads a client class from its The One Probe support |
| `issue.known.netty-payload-disconnect` | issue, known | Players were disconnected when a packet could not be sent |
| `issue.known.newer-world-version` | issue, known | Paper found a world saved by a newer Minecraft version |
| `issue.known.oom-metaspace` | issue, known | Java ran out of Metaspace |
| `issue.known.oversized-chunk` | issue, known | Very large chunks are saved to side files |
| `issue.known.payload-too-large` | issue, known | A packet was too big to send |
| `issue.known.player-data-failed` | issue, known | Player data could not be saved or loaded |
| `issue.known.player-list-load-failed` | issue, known | A player list file is broken |
| `issue.known.player-timeouts` | issue, known | Several players timed out |
| `issue.known.plugin-error` | issue, known | A server plugin reported an error |
| `issue.known.port-in-use` | issue, known | The server port is already in use |
| `issue.known.proxy-forwarding` | issue, known | The proxy refused a connection |
| `issue.known.sable-udp-flood` | issue, known | Sable received unknown network packets |
| `issue.known.skipped-entity-mod-removed` | issue, known | Saved mobs or blocks from a missing mod were skipped |
| `issue.known.world-locked` | issue, known | The world folder is locked by another server or program |
| `issue.known.worldgen-far-setblock` | issue, known | World generation wrote blocks outside its chunk |
| `issue.lag.cant-keep-up` | issue, lag | Server can't keep up |
| `issue.lag.mspt-high` | issue, lag | Tick lag detected (warning) |
| `issue.lag.mspt-now` | issue, lag | Ticks are slow right now |
| `issue.lag.tick` | issue, lag | Tick lag detected (critical) |
| `issue.lag.tps-low` | issue, lag | TPS is low |
| `issue.log.stale` | issue, log | Server log looks stale |
| `issue.memory.low` | issue, memory | Low free memory |
| `issue.memory.oom` | issue, memory | Ran out of memory |
| `issue.memory.oom-heap` | issue, memory | Ran out of heap memory |
| `issue.memory.oom-metaspace` | issue, memory | Ran out of Metaspace |
| `issue.memory.oom-native` | issue, memory | Ran out of native memory |
| `issue.mod.client-on-server` | issue, mod | Client-only mod on the server |
| `issue.mod.corrupt-jar` | issue, mod | Corrupt mod jar |
| `issue.mod.data-files` | issue, mod | Data files the game could not load |
| `issue.mod.index-stale` | issue, mod | Mod class list is out of date |
| `issue.mod.jar-drift` | issue, mod | Mod jar changed |
| `issue.mod.load-failed` | issue, mod | Mod failed to load |
| `issue.mod.log` | issue, mod | Mod problem in the log |
| `issue.mod.set-changed` | issue, mod | Mod set changed |
| `issue.mod.update-conflict` | issue, mod | Mod update or compat conflict |
| `issue.mod.wrong-loader` | issue, mod | Mod for another loader (Fabric or Quilt) |
| `issue.mod.wrong-loader-forge` | issue, mod | Mod for another loader (Forge) |
| `issue.panel.down` | issue, panel | Host panel not running |
| `issue.pregen.chunk-errors` | issue, pregen | Chunk errors during pregen |
| `issue.pregen.chunky-degraded` | issue, pregen | Chunky pregen is slow |
| `issue.pregen.chunky-stall` | issue, pregen | Chunky pregen stalled |
| `issue.pregen.chunky-throttle` | issue, pregen | Chunky pregen under heavy load |
| `issue.pregen.dh-stall` | issue, pregen | Distant Horizons pregen stalled |
| `issue.pregen.dh-throttle` | issue, pregen | Distant Horizons pregen under heavy load |
| `issue.script.crafttweaker` | issue, script | CraftTweaker script error |
| `issue.script.datapack-json` | issue, script | Datapack JSON failed to parse |
| `issue.script.datapack-registry` | issue, script | Datapack names something that is not installed |
| `issue.script.datapack-vanilla` | issue, script | A data file names a block or item the server does not have |
| `issue.script.kubejs` | issue, script | KubeJS script error |
| `issue.script.reload-failed` | issue, script | /reload command failed |
| `issue.security.backdoor-mod` | issue, security | Known backdoor mod |
| `issue.server.abnormal-stop` | issue, server | Server stopped without a clean shutdown |
| `issue.server.crash-loop` | issue, server | Crash loop |
| `issue.server.down` | issue, server | Server not running |
| `issue.server.soft-hang` | issue, server | Server tick frozen |
| `issue.session.attach` | issue, session | Server stopped when a user session closed |
| `issue.session.attach-historical` | issue, session | Crafty su session closed earlier |
| `issue.world.chunk-save-backlog` | issue, world | Chunk save backlog (writes slow) |
| `issue.world.chunk-save-backlog-critical` | issue, world | Chunk save backlog (writes very slow) |
| `issue.world.heavy-chunk-generation` | issue, world | Heavy chunk generation while players are online |
| `issue.world.item-storm` | issue, world | Item storm (building up) |
| `issue.world.item-storm-critical` | issue, world | Item storm (severe) |
| `issue.world.mob-spike` | issue, world | Mob spike |
| `issue.world.pregen-outrunning-disk` | issue, world | Pregen is outrunning the disk (writes slow) |
| `issue.world.pregen-outrunning-disk-critical` | issue, world | Pregen is outrunning the disk (writes very slow) |
| `issue.world.risk-disabled` | issue, world | Disabled mod still tied to the world |
| `spark.attribution.unresolved` | spark, attribution | Much of the profile has no mod name |
| `spark.capacity.idle-share` | spark, capacity | The server thread had spare time |
| `spark.capture.mode` | spark, capture | How this profile was captured |
| `spark.capture.repeat` | spark, capture | Capture the problem again to compare |
| `spark.compare.chained-neighbor-updates` | spark, compare | Compare fewer chained neighbor updates |
| `spark.compare.entity-broadcast` | spark, compare | Compare a lower entity broadcast range |
| `spark.compare.idle-timeout` | spark, compare | Compare a player idle timeout |
| `spark.compare.mod` | spark, compare | Compare this mod with and without it |
| `spark.compare.simulation-distance` | spark, compare | Compare a lower simulation distance |
| `spark.compare.view-distance` | spark, compare | Compare a lower view distance |
| `spark.context.chained-neighbor-updates` | spark, context | The chained update limit is high |
| `spark.context.datapacks` | spark, context | Many datapacks came from the world folder |
| `spark.context.distance-settings` | spark, context | Distance settings are high |
| `spark.context.entity-broadcast` | spark, context | Entities are sent at full range |
| `spark.context.idle-timeout` | spark, context | Idle players are never kicked |
| `spark.context.players` | spark, context | Players were online |
| `spark.context.spectators-generate-chunks` | spark, context | Spectators can generate chunks |
| `spark.create.present` | spark, create | Create is in the profile |
| `spark.entity.composition-custom` | spark, entity | One entity type makes up a large share |
| `spark.entity.composition-glue` | spark, entity | Glue entities make up a large share |
| `spark.entity.composition-glue-warning` | spark, entity | Glue entities make up a large share |
| `spark.entity.composition-marker` | spark, entity | Markers make up a large share |
| `spark.entity.composition-marker-warning` | spark, entity | Markers make up a large share |
| `spark.entity.composition-xp` | spark, entity | Orbs, items or machines make up most entities |
| `spark.entity.concentration` | spark, entity | Entities are crowded in few chunks |
| `spark.entity.concentration-quiet` | spark, entity | Entities are crowded in few chunks |
| `spark.entity.distant-hotspots` | spark, entity | Busy chunks were far from online players |
| `spark.entity.hotspots` | spark, entity | One chunk is very busy |
| `spark.entity.hotspots-marker` | spark, entity | One chunk is very busy with markers |
| `spark.entity.hotspots-quiet` | spark, entity | One chunk is busy |
| `spark.entity.hotspots-quiet-marker` | spark, entity | One chunk is busy with markers |
| `spark.entity.unattended-hotspots` | spark, entity | Busy chunks were in dimensions with no players |
| `spark.host.check-swap` | spark, host | Check the host's swap use |
| `spark.inspect.entity-hotspots` | spark, inspect | Look at the busiest chunk |
| `spark.logs.observed` | spark, logs | The log names this mod |
| `spark.logs.review` | spark, logs | Review this mod from the log |
| `spark.quality.short-capture` | spark, quality | The capture was short |
| `spark.quality.stale-capture` | spark, quality | The capture is not fresh |
| `spark.quality.tick-filtered` | spark, quality | The capture kept only slow ticks |
| `spark.source.involvement` | spark, source | A mod shows up on many sampled paths |
| `spark.source.own-share` | spark, source | A mod uses a large share of server time |
| `spark.system.cpu-pressure` | spark, system | The CPU is under heavy load |
| `spark.system.cpu-pressure-host` | spark, system | The host CPU is busier than the server |
| `spark.system.gc-context` | spark, system | Garbage collections ran during the capture |
| `spark.system.swap-pressure` | spark, system | The host is using swap |
| `spark.system.swap-pressure-warning` | spark, system | The host is using swap |
| `spark.system.tick-vs-cpu` | spark, system | Slow ticks with a quiet CPU |
| `spark.tick.health` | spark, tick | Server tick health |
| `spark.tick.health-critical` | spark, tick | Server tick health is critical |
| `spark.tick.health-warning` | spark, tick | Server tick health is degraded |
| `spark.tick.single-stall` | spark, tick | Server had one long tick |
| `spark.timeline.chunks-aligned` | spark, timeline | Loaded chunks peaked with the worst tick |
| `spark.timeline.entities-aligned` | spark, timeline | Entities peaked with the worst tick |
| `spark.timeline.isolated-lag` | spark, timeline | Lag showed up in a few minutes |
| `spark.timeline.sustained-lag` | spark, timeline | Lag lasted through the capture |

39 lists ship with them. A rule names a list by its id.

| List id | Items | What it is for |
|---------|-------|----------------|
| `list.activity.config_ignore` | 15 | Config files the Activity page never reports as changed. Mods re-save these at every start, or they are pictures and backup copies that say nothing about how the server is set up. Each item is a path from the server folder with "/" between folders. "*" matches any characters inside one folder name, "**" matches any number of folders. Capital letters do not matter. Read by core/ops/PackChangeActivityScanner.java. |
| `list.crash.client_class_lines` | 1 | Lines in a crash report's failure detail that name a client class, such as "examplemod: ... net/minecraft/client/...": a class of a client package of the game or the loader, or a class the loader refused to load on a dedicated server. A mod that shows up on such a line is a client-only mod on a server. The crash scan and the disaster-recovery viewer read this item. |
| `list.crash.summary_safe_facts` | 7 | Facts a crash rule's summary may use and still be shown on the crash row. Everything else counts as raw crash or log text and the summary is left off the row (it can be seen by viewers). A name ending in .* stands for every fact under that prefix. Facts whose catalogue type is a number or yes/no are always safe. |
| `list.frames.builtin_sources` | 5 | Leaf frames where a thread is parked. Park time under a mod frame is credited to that mod, not to idle. Entries are class.method. |
| `list.frames.framework_prefixes` | 32 | The first 19 are the spec list. org.jline., org.h2., com.lmax. and org.xnio. were added from real logs. net.fabricmc. and org.lwjgl. were added from real logs. The Bukkit, Paper, Spigot, Arclight and Mohist packages were added because on a hybrid server their frames sit between a plugin and the game. org.cardboardpowered. is the same for Fabric only. org.spongepowered. is already above. |
| `list.frames.namespace_stops` | 4 | Package names that belong to a mod author or studio instead of one mod. A crash line often names a class such as dev.examplevendor.core.Thing, and the word examplevendor is not a mod id. This list says which installed mod ids that word can mean. Each item: the package word first, then one or more mod ids, all lower case, joined with spaces and nothing else. |
| `list.frames.namespaces` | 4 | Package names that belong to a mod author or studio instead of one mod. A crash line often names a class such as dev.examplevendor.core.Thing, and the word examplevendor is not a mod id. This list says which installed mod ids that word can mean. Each item: the package word first, then one or more mod ids, all lower case, joined with spaces and nothing else. |
| `list.frames.park_leaves` | 5 | Leaf frames where a thread is parked. Park time under a mod frame is credited to that mod, not to idle. Entries are class.method. |
| `list.log.fatal_lines` | 26 | Log lines that say the server stopped. When no crash report was written, the lines from the first match on become a crash summary for the crash rules. Most count only in a boot that has no Done line. A few count on a running server too. |
| `list.log.known_issues` | 53 | Known log-line problems. A hit becomes a silent-failure row, and a rule of that kind gives the title and the fix steps. |
| `list.log.lag_lines` | 4 | Log lines that count as server lag. One list, read by the full log scan and by the live tail. |
| `list.log.mod_errors` | 56 | Log lines that name a mod problem (missing recipe item, corrupt jar, KubeJS script error, and so on). The log scan, the live tail and the disaster-recovery viewer read these items to tell which mod a line blames and what kind of problem it is. |
| `list.log.mod_list_lines` | 11 | Lines of latest.log that list the installed mods. WatchTower reads the mod ids from them so a crash found only in the log can name a mod that is really installed (and drop a name that is not, such as a typo id or a library). Each item: one Java regex per item, case-insensitive, 200 characters at most. Capture group 1 is the mod id. |
| `list.log.silent_fails` | 12 | Log lines that mean a script or datapack failed without a crash (KubeJS, CraftTweaker, datapack files, /reload). The live log tail and the log scan read these items, in this order, and the first one that matches a line wins. |
| `list.log.tech_mod_errors` | 2 | Log lines from two tech mods that count as a problem for the mod hints: a KubeJS script error and an Applied Energistics 2 grid error. Create is read by list.log.mod_errors, not here. |
| `list.log.vanilla_loggers` | 32 | Logger names that belong to Minecraft or the loader, not to a mod. An [ERROR] line from one of them is not blamed on a mod. The log scan reads the logger name in lower case, first whole, then cut to the part after the last dot. |
| `list.mod_errors.optional_compat_skip` | 5 | Words that mark a mod-log error line as optional compat data, not a broken mod: a recipe or loot table that a mod or pack ships for another mod that is not installed, and that the game skips on purpose. A row whose line has one of these words is info, never a warning. Each item is plain text, matched without case anywhere in the line. A line that names an id of a mod that is not loaded is optional data too; that check needs the server's mod list and is skipped when the list is not known, so a real error is never hidden (NamespaceRelevance). |
| `list.mods.client_only` | 20 | No description in the file. |
| `list.mods.client_uncertain` | 5 | No description in the file. |
| `list.mods.compat_namespaces` | 11 | Mods that other mods ship compat files for. Each item is "namespace\|name": the id that starts the compat ids and the name an owner knows the mod by. A mod such as Create: Steam 'n' Rails ships tracks for these (railways:track_byg_embur names BYG inside the id). When the namespace is not installed, the game skips those files. Used to name the mod that is missing in a mod-log row (core/analyze/ModLogExplainer.java). Match is on whole words of the id, separated by underscores. An id that is not here is still handled: the row then names the namespace itself. |
| `list.mods.connector` | 2 | No description in the file. |
| `list.mods.create_ecosystem` | 3 | No description in the file. |
| `list.mods.excluded` | 8 | No description in the file. |
| `list.mods.frame_library` | 15 | Ids whose frames never name the mod that broke a crash, because they are code other mods call into (a library, or a mod whose classes sit in other mods' stacks). A frame guess drops them when another mod is in the stack, and a namespace hint never picks them. The loader naming one as failed ("X (id) has failed to load correctly") still names it. Unlike list.mods.library this list does not feed the client-side scorer, so no mod here is called a client library. |
| `list.mods.handler_skip` | 21 | Ids a mixin handler name never names as the cause of a crash. The loader parts and the optimisers hook code that every other mod runs through, so a handler of theirs in a stack says only that the code passed by. 'fabric_*' covers the Fabric API modules. Frames and loader lines that name one of these mods are not affected. |
| `list.mods.hint_infrastructure` | 14 | No description in the file. |
| `list.mods.hybrid` | 3 | No description in the file. |
| `list.mods.library` | 4 | No description in the file. |
| `list.mods.non_mod_ids` | 6 | No description in the file. |
| `list.mods.security_denylist` | 0 | No description in the file. |
| `list.mods.server_library` | 8 | No description in the file. |
| `list.mods.server_required` | 3 | No description in the file. |
| `list.mods.tech` | 3 | No description in the file. |
| `list.mods.thread_detector` | 1 | Thread-safety guard classes that throw when a foreign thread touches main-thread game state. |
| `list.mods.vanilla` | 3 | No description in the file. |
| `list.mods.wrapper` | 11 | Ids that sit between other mods and the game (a compatibility layer, a cross-loader API, a catcher of errors, the mixin libraries). A frame of theirs shows where the call went through, not what broke, so no reader blames one as the cause of a crash while another mod is in the frames, and a wrapper alone in the frames names no mod. The loader naming one as failed ("X (id) has failed to load correctly") still names it. |
| `list.native.benign_fallbacks` | 1 | Non-fatal native library probes that mods or vanilla log when an optional OS feature (like TTS) is absent. |
| `list.spark.create_mods` | 1 | No description in the file. |
| `list.spark.sable_mods` | 1 | No description in the file. |

<!-- rulebook:end -->
