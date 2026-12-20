# Startup

**Startup** shows how the last boot went: the verdict, how long each phase took, and what warned or failed. This page is for anyone after a restart or a crash loop.

## What you see

| Panel | What it shows |
|-------|---------------|
| **Boot Verdict & Duration** | The overall result and total time |
| **Error & Warning Triage** | What failed or looked risky |
| **Boot Log Warnings & Recipe Failures** | Warnings from the boot log, with **Triage All in Issues** |
| **Boot Milestones & Interactive Phase Inspector** | A timeline of boot phases. Select one for its details |
| **Historical Boot Performance (Last 8 Runs)** | Boot times across restarts, with the average |
| **Launch & JVM Config Audit** | The launch audit status, with **View in Insights** |
| **Modded Overhead Analysis** | The time added by mods, and how many mod issues the boot logged |

The **Top Bottleneck** card shows the slowest phase and its share of the boot. The modded share is the boot time after vanilla finished.

Warnings are grouped by mod. Each mod card lists up to 10 lines, and says "The first 10 of N lines" when there are more. The owner and admins get a **See all lines** button that opens every line for that mod.

The page also carries tuning tips, such as naming a mod that can speed up a phase. Those tips are fixed text in the dashboard, not a reading of your server. Treat them as general advice and confirm with your own mod list.

## What to do next

1. Read the errors and warnings first.
2. Open [[Issues]] with the boot filters if WatchTower raised cards.
3. Open [[Insights]] and its **Configs** tab for longer Java and config patterns.
4. If the server crashes before the dashboard loads, use [[Disaster-Recovery]].

## See also

- [[Issues]]
- [[Insights]]
- [[Configuration]]
- [[Crashes]]
