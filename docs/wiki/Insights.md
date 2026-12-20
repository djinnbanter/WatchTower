# Insights

**Insights** shows patterns over days and weeks: busy and quiet hours, config and Java health, world pressure and the weekly digest. This page is for anyone planning around the server, not reacting to this minute.

For right-now ticks per second (TPS) and tick lag, use [[Live-Charts]].

## What you see

Insights has seven tabs. Disk space has its own page, see [[Storage-Page]].

| Tab | What it shows |
|-----|---------------|
| **Overview** | A summary of the chosen window |
| **Incidents** | The shape of repeating incidents |
| **Load** | Tick time by players online, every number by band and what moves together |
| **Schedule** | Quietest and busiest hours, a typical day and the week as a heatmap, in your dashboard timezone |
| **World** | Live entity and chunk pressure against busy-hours and peak values |
| **Settings and Java flags** | Java and config health, RAM sizing and recommended Java flags |
| **Digest** | The weekly ops digest |

**Export CSV Telemetry** saves the window's readings.

### Load and Schedule

Each of these tabs opens with one line that answers its question. **Load** says how many players the server carries inside its tick budget. **Schedule** names the quietest hour and the busiest stretch of a typical day. Both follow the 7 day or 30 day choice.

Heatmaps and busy or quiet cards are stored in UTC and shown in the timezone you pick under **Settings → Appearance** in **Timezone**. The choice applies in your browser only. Changing it updates the Schedule labels at once.

When Overview shows restart hygiene, it links here as evidence for the next quiet window. WatchTower only suggests a window. It never schedules or runs a restart.

### World

The **World** tab compares live values with the busy-hours 95th percentile and the peak minute of the chosen 7d or 30d window. Quiet-hour baselines only help WatchTower raise issues. See [[World-Pressure]].

### Settings and Java flags

The **Settings and Java flags** tab holds three things:

- **JVM HEALTH & BASELINE** shows the Java version, the share of time spent in garbage collection (GC) pauses, and how many of the recommended Java flags you already use.
- **RAM Sizing & Envelope** and **RAM Sizing Forensics** compare host or container memory with your `-Xmx` setting, then heap history over the window. If the heap leaves too little room outside Java, the advice is to lower `-Xmx` or raise the plan. It does not tell you to add RAM on a box that has none to give, because that invites an out-of-memory kill from outside Java.
- A flag comparator with copy buttons for Aikar G1GC and generational ZGC flags (Java 21 and later).

### Weekly ops digest

The **Digest** tab shows a weekly summary built only from data WatchTower already holds. It sends no mail and calls no webhook. Select **Generate Fresh Digest Now** to build one early, **Copy Discord Summary** to copy it as text, and **Digest History Archive** to read earlier weeks. Overview shows a dismissible teaser when a digest exists.

A digest is a headline, one short line per area (crashes, startup warnings, mod errors, performance, disk, mod changes) and one **Do this**. The headline says why the grade is what it is, for example when old crash reports nobody has reviewed keep it at Critical. The first scan of your mods folder is not counted as added mods.

How often it builds, how many weeks it keeps and how to switch it off are in [[Configuration]].

### Insight cards

Rules decide most takeaway and correlation cards. Each has an id such as `insight.lag.sticky` (lag that stayed after players left), `insight.lag.outlier-idle` (slow minutes with nobody online), `insight.hours.busy` and `insight.hours.quiet`. The busy-hours card is built in and keeps its id `lag_busy_hours`.

- **Slow minutes are counted in full.** A card that gives a number of slow idle minutes counts all of them. The Outlier Minutes Forensic Log still lists only the 20 newest.
- **Averages skip missing readings.** A minute with no MSPT (milliseconds per tick) reading is left out of hour and heatmap averages instead of counting as 0.
- **Disk-write lag has its own card.** **Lag lined up with slow disk writes** says how many slow minutes also had slow disk write latency.
- **Weekly bars** on the 30-day view are calendar weeks, Monday to Sunday in UTC. A week with no data has no bar.
- **Metric Correlations** lists plain-language callouts and shows no correlation number.
- **A critical card shows red.** A card under **Actionable Takeaways** whose rule says `critical` gets a red badge. No built-in insight rule is critical, so only a rule you add can do this.
- **You can hide a card.** A local or official insight rule with the card's id and `severity: none` hides that card when the rule fires. Built-in rules never hide a card. Insight rules also see your Minecraft version and loader, so `applies_to` can limit a rule to some servers. See [[Rulebook]].

## Insights and Live

| Insights | Live |
|----------|------|
| The last days and weeks | The last minutes and hours |
| Disk fill and RAM sizing in plain language | Instant heap and TPS |

## What to do next

1. Pick the window that matches your question.
2. Plan host disk from the runway on the [[Storage-Page]].
3. Open [[Configuration]] if **Settings and Java flags** points at a key that needs a restart.
4. Return to [[Issues]] if a pattern turns into an open problem.

## See also

- [[Live-Charts]] for the last hour
- [[Storage-Page]] for free space and where the disk goes
- [[Dashboard-Overview]] for the teasers that link here
- [[Activity]] for the incident story
