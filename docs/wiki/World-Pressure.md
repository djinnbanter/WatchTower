# World Pressure

Farms, item storms and chunk loaders often look like "the server needs more RAM" when the real cause is too many entities or loaded chunks. World pressure is WatchTower's per-dimension census. It raises a plain issue when the load holds, and it points you to the area to check. It is for an admin who sees lag with no crash.

WatchTower never kills entities or unloads chunks. For exact chunk coordinates, use a Spark profile. See [[Spark]].

## What the census measures

About once a minute, WatchTower counts the loaded entities in each dimension, mod dimensions included (up to 24). The census interval is `liveWorldCensusIntervalSeconds` in `config/watchtower-server.toml`. The default is 60 seconds and the range is 30 to 600.

| Field | Meaning |
|-------|---------|
| entities | Total loaded entities. |
| items and living | Item entities against living entities. |
| top types | The eight most common entity types. |
| loaded chunks | Chunks currently loaded. |
| forced chunks | Chunks kept by vanilla `/forceload`. |
| spawn chunks | An estimate of the spawn area kept loaded (Overworld only). |
| mod force-loads | Chunks kept by mod chunk loaders. |
| players | Players in that dimension. |

The count runs on the server tick thread, because world state is not safe to read from elsewhere. The comparing and the issue logic run off that thread.

Loaded chunks can stay high with no players online. Spawn, `/forceload` and mod loaders keep areas awake.

## The comparison bars

On **Insights**, open the **World** view. Each classifier card compares four values.

| Bar | Meaning |
|-----|---------|
| Now | The live count for that dimension. |
| **Quiet Hours (p95)** | The 95th percentile of entities in the hours your server is usually quiet. |
| **Busy Hours (p95)** | The same for the hours it is usually busy. |
| Peak | The highest single minute in the chosen window, 7 or 30 days. |

While WatchTower is still learning your quiet hours, the view shows a short note in place of these bars. Learning needs 360 minutes of samples.

## The classifiers

| Kind | Fires when | Held for |
|------|-----------|----------|
| `item_storm` | 1200 or more items, and items are 40% or more of all entities or entities are 2 times the quiet-hours p95. | 3 scans |
| `mob_spike` | 900 or more living entities, and entities are 2 times the quiet-hours p95. | 3 scans |
| `pregen_outrunning_disk` | Pregeneration is running and disk write latency is at or above `DISK_IO_LATENCY_WARN_MS`. | `CHUNK_WRITE_SUSTAINED_SCANS` scans |
| `chunk_save_backlog` | Disk write latency stays high with no pregeneration. | `CHUNK_WRITE_SUSTAINED_SCANS` scans |
| `heavy_chunk_generation` | Players are online and loaded chunks grew by `CHUNK_WRITE_GROWTH_CHUNKS` or more since the last scan. | `CHUNK_WRITE_SUSTAINED_SCANS` scans |

An `item_storm` turns critical at 3000 items, or when entity load tracks MSPT (milliseconds per tick) across the busiest and quietest quarters of a day. While quiet hours are still being learned, `mob_spike` stays silent. An item storm can still fire without the "times quiet" wording.

The held-for count keeps short bursts, such as a TNT farm, from opening an issue.

The chunk-write classifiers watch disk write latency, because WatchTower cannot read the save queue. Their settings:

| Key | Default | Range |
|-----|---------|-------|
| `CHUNK_WRITE_PRESSURE_ENABLED` | true | |
| `DISK_IO_LATENCY_WARN_MS` | 50 | 1 to 5000 |
| `CHUNK_WRITE_GROWTH_CHUNKS` | 48 | 8 to 2000 |
| `CHUNK_WRITE_SUSTAINED_SCANS` | 3 | 1 to 30 |

WatchTower will not pause pregeneration for you. The advice is to pause it and let saves catch up.

## Where you see it

- **Insights**, **World** view: totals, classifier cards, **CHUNK LOADING FORENSICS** and the entity table. The link **Inspect Dimension in Spark →** opens the profile view.
- In **Issues**, the Active list is sorted by severity. The action is **Open World pressure**.
- Issue ids look like `issue.world.item-storm.minecraft-overworld`. A critical row adds `-critical` to the kind for item storms, chunk save backlogs and pregeneration outrunning the disk. Mob spikes and heavy chunk generation have no critical twin. One mute covers both. An old `WORLD_PRESSURE` id in `watchtower.conf` still mutes these rows.

## Work through a world pressure issue

1. Read the issue detail: the dimension, the counts and, when shown, the ratio to quiet hours.
2. Use the bars to see whether load is above a normal quiet or busy hour, or near the peak.
3. Go to the busy area. Check hoppers, spawners, `/forceload` and mod chunk loaders.
4. Capture a Spark profile if you need proof at chunk level.
5. Mark the issue **Reviewed** or hide it once it is handled.

## Turn it off

`WORLD_PRESSURE_ENABLED` is true by default. See [[Configuration]].

## Related

- [[Issues]]
- [[Insights]]
- [[Spark]]
- [[Dashboard-Tabs]]
- [[Configuration]]
