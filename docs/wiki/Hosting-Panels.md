# Hosting panels

If your server runs under a hosting panel, WatchTower can detect it and show the panel's name as context. It does not find your backups through the panel. You set those up yourself.

---

## Which panels WatchTower knows

With `PANEL=auto`, which is the default, WatchTower looks for these panels on its own:

| Panel | Shown as |
|-------|----------|
| Crafty | Crafty |
| Pterodactyl | Pterodactyl |
| Pelican | Pelican |
| bloom.host | bloom.host |
| PufferPanel | PufferPanel |
| MCSManager | MCSManager |
| AMP | CubeCoders AMP |
| Multicraft | Multicraft |
| MineOS | MineOS |
| DiscoPanel | DiscoPanel |
| Docker | Docker |

With no panel found, WatchTower shows **Native**.

Three panels are never found automatically: TCAdmin, WISP and PebbleHost. To use them, set `PANEL` to `tcadmin`, `wisp` or `pebblehost` and set `PANEL_ROOT` to the panel's folder.

When the panel has a program running in the background, WatchTower checks that it is running. If it is not, the summary says "Management panel is not running."

---

## Choose your panel or host

You can tell WatchTower where your server runs. Pick it in the setup wizard, on the first step, **Where it runs**, or later in **Settings → General**, under **This server**. The default is **auto**, which uses what WatchTower finds on its own.

**What it changes.** The out-of-memory steps. WatchTower adds up to three short lines that name your setup and say where its memory limit and startup flags are set. They never tell you to raise or lower anything, because the crash card already gives the direction. They show in three places: on the crash card for a heap, native or unspecified out-of-memory crash, in the recommended actions of the report for those crashes, and on the issue for a server that was killed for using too much memory. A metaspace crash gets none, because a bigger heap does not fix it. A server with no panel (a start script or service) gets nothing extra, because the crash card already names user_jvm_args.txt.

WatchTower has its own lines for Pterodactyl, Pelican, AMP, Docker, Multicraft, Crafty, Shockbyte, exaroton, WinterNode and BerryByte. The menu paths come from each panel's or host's own documentation or source code, except AMP, which comes from CubeCoders staff forum posts. They have not all been tried on a live install. For any other panel or host, the lines name your setup and tell you to check its startup settings or ask its support, and they do not guess a path.

**What it does not change.** Detection and the check that the panel is running stay as they are. Picking a panel does not make WatchTower look for that panel's service or folders. Use `PANEL` and the folder keys for that.

**The conf key.** The choice is saved as `HOST_CHOICE` in `watchtower/watchtower.conf`. It is `auto` or one of these ids. The dashboard refuses an id it does not know. An unknown id written into the file by hand reads as **auto**.

| Group | Ids |
|-------|-----|
| Panels | `amp`, `crafty`, `pterodactyl`, `pelican`, `pufferpanel`, `mcsmanager`, `mineos`, `multicraft`, `discopanel`, `tcadmin`, `wisp`, `docker` |
| Hosting providers | `apex`, `bisect`, `bloom`, `shockbyte`, `pebblehost`, `sparked`, `mcprohosting`, `ggservers`, `akliz`, `nodecraft`, `serverminer`, `berrybyte`, `winternode`, `godlike`, `exaroton` |
| Other | `self` (no panel, a start script or service), `other-host` (a host that is not listed) |

**How it differs from `PANEL`.** `PANEL` controls what WatchTower looks for and shows as the detected panel. `HOST_CHOICE` only says which setup the advice should talk about. You can set both.

---

## Force a panel or turn detection off

Set these in `watchtower/watchtower.conf`. The dashboard settings, the overview, the server facts and the reports read `PANEL` fresh, so a change shows after the next refresh. The live host details on the dashboard (the host environment readings) are read when Minecraft boots, so restart Minecraft to update those.

```ini
PANEL=auto          # the default
PANEL=none          # turn panel detection off
PANEL=crafty        # force one panel
CRAFTY_ROOT=/path/to/crafty
```

Use `PANEL=none` if WatchTower shows the wrong panel. A value it does not recognise shows as "unknown".

The folder keys are `CRAFTY_ROOT`, `CRAFTY_APP`, `PTERO_ROOT`, `PELICAN_ROOT`, `BLOOM_ROOT`, `PUFFER_ROOT`, `MCSM_ROOT`, `AMP_ROOT` and `MULTICRAFT_ROOT`. `PANEL_ROOT` works for any panel. Other keys, such as `SYSTEMD_UNIT`, are in [[Configuration]].

---

## On bloom.host, a VPS or a container

| Concern | What to do |
|---------|------------|
| The dashboard is on a public IP | Listen on localhost and use an SSH tunnel. See [[Security-and-Access]]. |
| Some readings are missing | Hosted servers hide some machine readings. See [[Reading-Metrics-on-Hosted-Servers]]. |
| WatchTower cannot see the backup folder | Use **Settings → Backups** for backups that live only on the panel. |
| The recovery tool cannot write | Run the command-line tool with its output folder in `/tmp`. See [[Disaster-Recovery]]. |

---

## Backup hints

WatchTower may suggest where backups might live. You confirm the path.

- If the files are on this server, open the **Backups** tab and select **Choose backup folder**.
- If backups stay on the panel or in the cloud only, use **Settings → Backups**.

Backup problems show as `issue.backup.*` issues in [[Issues]]. See [[Backups]] and [[Set-Up-Backup-Checks]].

---

## Reach the dashboard on a panel

A new install makes the dashboard listen on the server only (`127.0.0.1`). Panels such as Pterodactyl pass traffic in through a port mapping, and that usually needs the dashboard to listen on every network card.

1. In `config/watchtower-server.toml`, set `dashboardBindHost = "0.0.0.0"`.
2. Restart the server. Changes to this file need a restart.
3. Map port 8787 in the panel, then keep it behind an SSH tunnel or a firewall. Do not open it to the internet.

WatchTower shows a yellow banner while the dashboard listens on every network card. See [[Security-and-Access]].

---

## See also

- [[Configuration]]
- [[Backups]]
- [[Security-and-Access]]
