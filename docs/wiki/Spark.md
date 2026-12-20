# Spark

The **Spark** page, in the **Triage** group, reads a saved Spark profile and turns it into plain evidence about what is using server time. It is for an admin who has seen lag and wants proof of the cause.

Spark itself is a separate, optional mod. WatchTower does not install it and does not need it to run. The deeper Spark views are in alpha, and the page says so. To capture and open a profile, follow [[Using-Spark-with-Watchtower]].

## When to open it

Start on [[Live-Charts]] and [[Issues]]. Open **Spark** when you need proof, for example which mod owns the time during a lag spike. It is not a daily report.

## The page header

The page is titled **Spark**, with the line "Lag proof from a saved capture." and an **Alpha** badge.

| Control | What it does |
|---------|--------------|
| `spark.lucko.me URL` box and **Import** | Fetches a shared profile by link. Off by default. See below. |
| **Upload** | Adds a `.sparkprofile` file from your computer. |
| Profile menu | Picks which saved profile to read. |
| **Refresh** | Looks for new profiles. |
| **Spark viewer** | Opens Spark's own viewer. |

WatchTower lists up to 25 profiles. Uploads and imports are saved under `watchtower/spark-upload/`. WatchTower also reads profiles that Spark saved under `config/spark/`.

Import by link is an internet call, and it is off until the owner turns it on with `SPARK_BYTEBIN_IMPORT` in **Settings → Internet use**. See [[Internet-Use]].

## Sub-tabs

| Sub-tab | What it shows |
|---------|---------------|
| **Overview** | Capture health, findings, next actions and the limits of the evidence. |
| **Findings** | Ranked evidence. |
| **World & Dims** | Entity and chunk context, when the capture has it. |
| **Chunk Map** | Busy chunks from this capture on a grid you can pan and zoom. It is not a live world map. |
| **Mod Sources** | Which mod owns time in this profile. |
| **Timeline** | One-minute windows for TPS (ticks per second), typical and peak milliseconds per tick, and CPU. |
| **Call Tree** | Searchable thread trees. |
| **Technical** | Sampler settings, JVM details and where the data came from. |
| **Compare** | Two captures side by side: TPS, **Slow ticks (p95)**, players, entities and duration. |

**Mod Sources** here is about one profile. The Ops page [[Sources]] is about WatchTower's own background jobs. They are different pages.

## How WatchTower reads a profile

- Execution mode records where CPU or wall time went, in milliseconds.
- Allocation mode records newly allocated memory, in bytes. It is not CPU time and cannot prove a leak on its own.
- Inclusive time covers a whole stack. Self time covers one frame.
- Source involvement counts the inclusive weight at each source's entry points. Nested frames are not counted twice.
- When Spark's class sources are missing, WatchTower falls back to matching jar names and says so. Unknown and native frames stay visible.

Trust the evidence limits on **Overview**.

## What a profile can and cannot show

| Helps | Does not prove |
|-------|----------------|
| Which mods dominate tick time during the capture. | That a mod is bad for all time. |
| The call paths in a lag window. | Network or client-only problems. |
| The change between two captures. | A memory leak, from allocation mode alone. |

## Settings

| Key | Default | What it does |
|-----|---------|--------------|
| `SPARK_ENABLED` | true | Turns profile reading on or off. |
| `SPARK_BYTEBIN_IMPORT` | false | Allows import by link. |
| `SPARK_UPLOAD_DIR` | empty | Sets the upload folder when WatchTower cannot find it. |
| `SPARK_AUTO_CAPTURE_ON_LAG` | false | Lets WatchTower start a capture when lag is detected. |
| `SPARK_AUTO_CAPTURE_WINDOW_SEC` | 45 | Length of an automatic capture. |
| `SPARK_AUTO_CAPTURE_COOLDOWN_SEC` | 900 | Wait between automatic captures. |
| `SPARK_FRESH_HOURS` | 24 | How old a profile can be and still count as fresh. |

See [[Configuration]] for the full list.

## Related

- [[Using-Spark-with-Watchtower]]
- [[Live-Charts]]
- [[Issues]]
- [[World-Pressure]]
- [[Sources]]
- [[Internet-Use]]
