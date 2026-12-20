# What WatchTower Does Not Do

WatchTower is an advisory ops dashboard that runs beside your server. This page lists what it will not do, so you know where it stops and what to use for the rest. It is for server owners deciding whether WatchTower fits.

---

## It advises. It does not take control.

WatchTower tells you what is wrong and what to try next. You make the change.

- It does not restart the server, and it has no scheduled restarts.
- It does not kill entities or unload chunks.
- It does not edit your mods or your world in the background.

Assisted mod changes exist, but they are the only exception and they stay under your control. A jar is changed only when an account with the `mods.mutate` right confirms a job. The feature is off by default: `MOD_MUTATE_ENABLED` is `false` in `watchtower/watchtower.conf`. WatchTower never restarts the server after one. See [[Mods]].

---

## It is not a host panel

WatchTower does not start or stop the server, browse files or give you a console. Use Pterodactyl, Crafty, AMP or your own shell for that. WatchTower is a jar in `mods/` that sits beside your host. It does not replace the panel. See [[Hosting-Panels]] for how the two work together.

---

## It is not player analytics

WatchTower does not track retention, GeoIP or leaderboards. Use a tool such as Plan for those.

It does show who is online during lag or a crash. That is ops triage, so you can see what the server was doing when it went wrong. It is not surveillance.

---

## It does not need a cloud

WatchTower is local first. It has no telemetry and uploads no logs by default. Every call to another site is off until the owner turns it on. **Settings → Internet use** lists each call and its switch. The full table is on [[Internet-Use]].

Anonymous diagnostics sharing is opt-in only. WatchTower Cloud sync is a separate paid opt-in and is not part of the local dashboard.

---

## It does not fix graphics crashes on a client

Client-side GPU and graphics crash tooling does not apply to a headless dedicated server, so WatchTower does not cover it.

---

## See also

- [[Understanding-Data-Sources]] for what WatchTower reads and when.
