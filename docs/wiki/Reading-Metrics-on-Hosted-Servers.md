# Reading Metrics on Hosted Servers

On bloom.host, Pterodactyl, Crafty and similar hosts, Minecraft often runs inside a container. Some numbers come from inside the game and some from the host machine. This page explains which to trust and which are easy to misread, especially when you set `-Xmx`. It is for owners on a hosted plan.

WatchTower labels each metric. Charts show memory in use, not a "free GB" figure that panels can make misleading.

---

## Numbers you can trust

| Metric | Why |
|--------|-----|
| **TPS** (ticks per second) | Measured from the game |
| **MSPT** (milliseconds per tick) | Measured from the game |
| **Players online** | From the player list |
| **Java heap** | Memory inside your Minecraft process (`-Xmx`) |
| **Entities and chunks** | From the running server |

## Numbers that are easy to misread

| Metric | Common mistake | What WatchTower does |
|--------|----------------|----------------------|
| **Host RAM** | Looks like you have a lot free | Shows Java heap on **Overview** and used and total on **Live** |
| **Host CPU %** | A whole-host percentage looks tiny on a big CPU, for example 7% while the panel shows about 300% | Samples container CPU when the cgroup is readable. Set `CPU_DISPLAY` (see **CPU display modes** below) |
| **Temperature** | Often missing in Docker | Shows a plain "unavailable" message |
| **Backups** | Panel backups may sit outside the container | Shows a badge on [[Backups]] and in **Settings → Backups** |

---

## CPU display modes

The setting is `CPU_DISPLAY` in `watchtower/watchtower.conf`. It accepts four values.

| Value | Meaning |
|-------|---------|
| `auto` | Panel style when container CPU is readable, otherwise whole host. This is the default. |
| `panel` | 100% is one core, so 300% is about three cores, as Pterodactyl-style panels show it |
| `quota` | Percent of the cores you are allocated. Needs a CPU limit from the container |
| `host` | Host-wide busy percentage from `/proc/stat` |

**Settings → Monitoring** has a **CPU display** list with the same four choices: **Automatic**, **Panel style**, **Share of your allocated cores** and **Whole host**. They save as `auto`, `panel`, `quota` and `host`. An older or unknown word in `watchtower.conf` (for example `host_pct`) is read as `auto`.

Changing the mode re-scales charts from stored cores-used history when it exists. Older points that only have host percent stay on the host scale.

Lag issues use the of-plan percentage when a limit is known, whatever mode you pick. Choosing `host` cannot hide overload on a capped plan.

---

## Three kinds of memory

1. **Java heap** is the room before `OutOfMemoryError` inside the game. It is set by `-Xmx`.
2. **Container or host RAM** is the limit the host gives your server. It can kill the process before the heap fills.
3. **Spark heap report** shows which mods hold memory during a profile. It is optional. See [[Using-Spark-with-WatchTower]].

---

## See also

- [[Live-Charts]]
- [[Understanding-Data-Sources]]
- [[Configuration]]
