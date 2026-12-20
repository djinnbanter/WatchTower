# Understanding Data Sources

WatchTower keeps the dashboard current in two continuous layers, Watching and Scanning. A third thing, the support pack, is built only when you ask. This page explains what each one is and how they fit together. It is for server owners who want to know how fresh a number is.

---

## Watching

Watching takes live samples about once a second while the server runs. The dashboard does not need to be open. These samples feed the charts and vitals on **Live** and **Overview**.

## Scanning

Scanning is a pass about once a minute over the logs, crashes, mods, backups and the Issues list. It feeds **Issues**, **Crashes**, **Activity**, **Mods** and **Backups**.

You do not need to run a manual deep audit for day-to-day use. Watching and Scanning keep tabs current on their own.

## The support pack

The support pack is a zip you build when you want to share a snapshot with your host or a mod author. It is not what the tabs read day to day.

- Open it with the **Support Pack** button in the top bar. It opens **Compose Support Bundle**, and **Download .ZIP** downloads it. The command `/watchtower run` builds the same kind of zip from the console.
- The support pack is redacted. IP addresses, tokens, passwords and private server paths are stripped. Player names stay unless you tick **Hide player names**.
- The disaster-recovery zip is a different file. The command-line tool builds it when the server will not start. Its text is redacted too, but player names are kept. On a database server it also carries raw copies of the database files under `storage/`, with a note `storage/NOT-REDACTED.txt`. Only those copies are unredacted and can hold player addresses. See [[Disaster-Recovery]].

---

## Checking freshness

The **Sources** page shows when each layer and job last updated and when the next pull is due. See [[Sources]]. It also shows which page reads which layer.

Do not confuse **Sources** under Ops, which lists collectors, with the **Mod Sources** tab inside **Spark**, which shows which mod owns profile time. See [[Spark]].

---

## Files on disk

| File | Layer | Written by |
| ---- | ----- | ---------- |
| `live-history.json` | Watching | Live samples while the server runs |
| `performance-rollups.json` | Minute history | Once per minute |
| `ops-cache.json` | Scanning | Logs, crashes, live issues (about 60 seconds) and delta jobs |
| `incidents/*.json` | Lag snapshots | Automatic lag detection |
| `watchtower-facts-support-*.json` | Support pack | Only when you build a pack |
| `watchtower-facts-*.json` | Old deep audits | Older installs and the optional old schedule only |

Old deep-audit files are still read when present. Day-to-day pages do not depend on them. If you keep the files in a database instead, see [[Storage-Engine]]. Every file is listed on [[On-disk-Files]].

## Timing settings

The sample rate, scan interval and delta job settings are in [[Configuration]].

---

## See also

- [[Glossary]] for the terms on this page.
- [[Sources]] to check freshness.
- [[Health-Reports]] for the support pack and the old schedule.
