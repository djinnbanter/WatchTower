# Installation

This page covers getting WatchTower onto a NeoForge server: which files to download, where they go, and how to reach the dashboard. It is for server owners on Linux or Windows.

NeoForge is the mod loader for your Minecraft server, the folder that already has a `mods/` folder.

---

## What you need

| Requirement | Notes |
|-------------|-------|
| Linux or Windows server | A VPS, bare metal, a home machine or a hosting panel all work. |
| NeoForge 1.21.x | Minecraft 1.21.1 through the latest 1.21 patch. |
| Java 21 | NeoForge does not bring Java with it. Your host or launcher normally provides it. |

---

## Download the files

Each release has two files. Filenames carry the version number, so always take the current release.

| File pattern | Where it goes | Needed |
|--------------|---------------|--------|
| `watchtower-neoforge-<version>+mc1.21.jar` | Server `mods/` folder | Required |
| `watchtower-cli-<version>.jar` | The same `mods/` folder | Recommended |

The CLI jar is not loaded as a mod. You run it with `java -jar` over SSH when the server will not start. See [[Disaster-Recovery]]. Match its version to the mod when you can.

Get both files from one of these places:

| Source | Link |
|--------|------|
| GitHub Releases | https://github.com/djinnbanter/WatchTower/releases |
| Modrinth | https://modrinth.com/mod/watchtower |

The jars are not stored in the git repository. Download them from a release or build from source.

---

## Install the mod

1. Copy both jars into your server's `mods/` folder. Replace any older WatchTower jars.
2. Start or restart the server.
3. Check the console for WatchTower lines. A `watchtower/` folder now exists in the server folder.
4. Open `http://<your-server-ip>:8787` in a browser. The sign-in page loads.

You are done when the jars are in `mods/`, the server started without load errors from WatchTower, the `watchtower/` folder exists and the sign-in page loads. WatchTower creates `watchtower/` itself. See [[On-disk-Files]] for what goes in it.

Continue with [[Quick-Start-Checklist]].

---

## Keep port 8787 closed to the internet

A new install makes the dashboard answer on the server only (`127.0.0.1`). Do not open port 8787 to the internet. Reach it through an SSH tunnel.

1. On your own computer, open the tunnel: `ssh -L 8787:127.0.0.1:8787 you@your-server`.
2. Open `http://127.0.0.1:8787` in your browser.

If your server runs under a hosting panel such as Pterodactyl, the panel's port mapping usually needs the dashboard to listen on every network card. In `config/watchtower-server.toml`, set `dashboardBindHost = "0.0.0.0"` and restart the server. Then keep the port behind a tunnel or firewall. See [[Hosting-Panels]]. An existing `watchtower-server.toml` keeps the value it already has.

[[Security-and-Access]] covers sign-in, two-factor login and host names. Every setting that has a default is listed on [[Configuration]].

---

## Internet use

A fresh install makes no internet calls. Each call is off until you turn it on in the setup wizard or in **Settings → Internet use**. [[Internet-Use]] lists every address and what each call sends.

---

## See also

- [[Quick-Start-Checklist]] for the first sign-in through a working dashboard.
- [[Security-and-Access]] for the default login and the port advice.
- [[Changelog]] for what changed.
