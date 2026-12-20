# Script Failed Silently

Some script, datapack and KubeJS errors never crash the server. They print once and scroll out of `latest.log`. This page is for an admin who runs scripts or datapacks and wants those errors to stay visible. WatchTower reads the log on each scan and raises them as issues.

WatchTower does not edit scripts or datapacks.

## What it detects

| Kind | Typical trigger | Severity |
|------|-----------------|----------|
| KubeJS | A `[KubeJS...]` line with ERROR, Exception or failed. | Warning |
| CraftTweaker | A `[CraftTweaker...]` ERROR line, often naming a `scripts/*.zs` file and a line. | Warning |
| Datapack JSON | `Couldn't parse data file` or `Couldn't parse element`. | Warning |
| Reload failed | `Failed to execute reload` or `Reload failed`. | Info |

When the failing file and line sit on the same log line as the error, the issue message includes them. For example: KubeJS script error, `kubejs/server_scripts/machines.js:42`. If the path appears only on a later stack-trace line, the issue is still raised, without a path.

## Where you see it

- **Issues**, in the Active list. The titles are KubeJS script error, CraftTweaker script error, Datapack JSON failed to parse and /reload command failed.
- The issue's action, **Open Logs**, takes you to [[Logs]].
- The issue id has the form `issue.script.<kind>`. Older ids that began `SILENT_FAIL:` are moved to the new form automatically.

An entry ages out after 7 days without a repeat. The issue then resolves. The seven days are fixed and have no setting.

## Fix a silent failure

1. Open the reported file, if one is named, and fix the syntax, the missing item or the bad JSON.
2. Run `/reload`, or the mod's own reload command. For KubeJS on 1.21.1 use `/kubejs reload server-scripts`, then read `logs/kubejs/server.log`.
3. Check [[Logs]] to confirm the error is gone.
4. Mark the issue **Reviewed** or hide it once you have dealt with it.

## Turn it off

| Key | Default | Effect |
|-----|---------|--------|
| `SILENT_FAIL_DETECT_ENABLED` | `true` | When false, these errors are not raised as issues. |

See [[Configuration]].

## Related

- [[Issues]]
- [[Logs]]
- [[Mods]]
- [[Configuration]]
- [[Join-Clinic]]
