# Live Charts

**Live** shows tick health, host load and network traffic as the server runs. This page is for anyone watching lag happen or checking a spike after the fact.

## What you see

Live has five sections of charts and an incident strip.

| Section | Charts |
|---------|--------|
| **Game Vitals & Tick Stream** | TPS (ticks per second), MSPT (milliseconds per tick), heap memory, players |
| **Host Resources & Storage I/O** | CPU, memory, disk fill, disk read and write speed |
| **Interface Bandwidth** | Incoming and outgoing network traffic |
| **Thermal Sensors & Heat Dissipation** | CPU temperature and ambient temperature, when the host reports them |
| **World background jobs** | Chunky pregeneration and Distant Horizons LOD generation, when they run |

When WatchTower finds something, **Active Takeaways & Incident Signals** lists it, with an **Open Fix Queue** link to [[Issues]].

Hover a chart, or drag on a touch screen, to read the exact time and value. Dashed lines mark the 20 TPS target and the 50 ms tick budget.

## Pick a time range

The header offers 5m, 15m, 1h, 6h, 24h, 7d and 30d, within the history WatchTower has saved. **Custom** opens a date bar with **Last 3 Days** and **Last 14 Days** shortcuts. **Reset to 1h preset** returns to the default.

The **Live** button follows the clock so the chart slides as time passes. It works only on 5m, 15m and 1h. Longer ranges do not slide.

A long range holds more readings than a chart can draw. With the SQLite storage engine, WatchTower then draws the first reading in each slice of time, plus the last reading in the range. A spike that falls in the middle of a slice is not drawn. Short ranges draw every reading. To look at a spike, pick a shorter range around the time it happened.

Overview shows a shorter set of vitals. Long-term patterns such as busy hours live on [[Insights]], not here.

## Read the lines

- Green, yellow and red on a readout show how the latest value compares with the warning levels.
- If a chart is empty after an update, hard-refresh the page with `Ctrl+Shift+R`.
- On some hosts, "free memory" misleads inside a container. WatchTower shows memory in use where it can and labels Java heap on its own. See [[Reading-Metrics-on-Hosted-Servers]].

## Read Java memory and garbage collection

The garbage collection (GC) numbers are on [[Insights]] under **Configs**, in the **JVM HEALTH & BASELINE** and **RAM Sizing Forensics** cards. The heap chart here shows the other half. Compare them like this:

- Heap is full and GC pauses are low. The server probably needs a higher `-Xmx`, or a mod leaks memory.
- GC pause time is high and the heap is not full. Fix the Java flags or the Java version before buying RAM.
- Heap and GC look fine but ticks are slow. The cost is in mod or tick work, and more RAM will not help.

To confirm on the server, run `/spark gc`.

## Settings that change what Live records

| Setting | File | Effect |
|---------|------|--------|
| `liveSampleIntervalSeconds` | `config/watchtower-server.toml` | How often a sample is recorded. Needs a restart |
| `LIVE_RETENTION_HOURS` | `watchtower/watchtower.conf` | How long history is kept. Takes effect at the next start |

WatchTower copies the old `liveRetentionHours` value from the NeoForge config into `watchtower.conf` once, then ignores the old key. See [[Configuration]].

## See also

- [[Insights]] for patterns over days and weeks
- [[Using-Spark-with-Watchtower]] to prove which mod causes lag
- [[Troubleshooting]] when charts stay empty
