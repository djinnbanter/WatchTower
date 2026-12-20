# Commands

The `/watchtower` commands run in the server console or in game. They are for server owners who want a quick answer without opening the dashboard.

Every command starts with `/watchtower`. The lowest OP level that can run them is `commandPermissionLevel` in `config/watchtower-server.toml`. It defaults to 2. Two commands need level 4 (see below).

---

## Everyday commands

| Command | What it does |
|---------|--------------|
| `/watchtower status` | Shows a one-screen snapshot: TPS, lag, players, mods and issue counts |
| `/watchtower issues` | Lists up to 12 active issues, then says how many more there are |
| `/watchtower url` | Prints the dashboard address. It warns you if the dashboard listens on every network card (`0.0.0.0`) |
| `/watchtower pin [note]` | Saves a lag incident right now. The note is optional. The incident appears on **Insights** |
| `/watchtower run [lookbackHours]` | Builds a support pack with the Quick preset. `lookbackHours` is 1 to 720 and applies only to older report files |
| `/watchtower diagnostics` | Does the same as `run` |
| `/watchtower brief` | Prints up to 24 lines of the latest older-style report. If none exists it says so |

TPS means ticks per second. The dashboard does not need `run` for day-to-day use. For presets and log choices, use the **Support Pack** button in the top bar ([[Build-a-Support-Pack]]). A support pack is redacted: WatchTower strips secrets and player addresses before it writes the zip.

---

## Scheduled report

The scheduled report is an older feature. A new install has it off, and the dashboard does not need it. The commands below change the schedule and are not in **Settings**.

| Command | What it does |
|---------|--------------|
| `/watchtower schedule show` | Shows the current schedule |
| `/watchtower schedule set <minutes>` | Runs a report every so many minutes (1 to 10080) |
| `/watchtower schedule off` | Turns the schedule off |

The same schedule is set by `REPORT_SCHEDULE_MODE` in `watchtower/watchtower.conf`. See [[Health-Reports]].

---

## Dashboard login (OP level 4)

These two commands need OP level 4. Use them when the owner cannot sign in.

| Command | What it does |
|---------|--------------|
| `/watchtower dashboard reset-password` | Resets the owner account |
| `/watchtower dashboard reset-password clear-2fa` | Resets the owner account and also removes two-factor authentication and its recovery codes |

A reset does the following:

1. It keeps the owner's username and makes a new random password.
2. It writes the password to `watchtower/first-password.txt`. The password is never printed in the log. The log gets one line that names the file.
3. It signs out every session and clears the owner's login rate limit.
4. It forces a password change at the next sign-in.

Other accounts are not touched. See [[Security-and-Access]].

---

## Files the commands write

```text
<server>/watchtower/watchtower-support-<timestamp>.zip   support pack
<server>/watchtower/watchtower-facts-support-*.json      support pack data
<server>/watchtower/first-password.txt                   after a reset
```

---

## See also

- [[Build-a-Support-Pack]] for the **Support Pack** button.
- [[Configuration]] for `commandPermissionLevel` and the schedule keys.
- [[Disaster-Recovery]] for the command-line tool that works when the game will not start.
