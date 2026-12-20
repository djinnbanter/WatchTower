# WatchTower GitHub Wiki (source)

Markdown source for the [GitHub Wiki](https://github.com/djinnbanter/WatchTower/wiki). The dashboard Help Center bundles the same pages.

`_Sidebar.md` and the `NAV` array in `web/dashboard-v3/scripts/build-wiki.mjs` must stay in step: same groups, same pages, same order. The audit rules `wikiNavMatchesSidebar` and `navOrderMatchesSidebar` in `tools/audit-docs.mjs` check it. After any page change, run `node web/dashboard-v3/scripts/build-wiki.mjs`.

## Page list

| File | Wiki page |
| --- | --- |
| `Accounts-And-Audit-Log.md` | Accounts And Audit Log |
| `Activity.md` | Activity |
| `Backups.md` | Backups |
| `Build-a-Support-Pack.md` | Build a Support Pack |
| `Changelog.md` | Changelog |
| `Commands.md` | Commands |
| `Configuration.md` | Configuration |
| `Crashes.md` | Crashes |
| `DR-CLI-Reference.md` | DR CLI Reference |
| `DR-Viewer.md` | DR Viewer |
| `Dashboard-Overview.md` | Dashboard Overview |
| `Dashboard-Tabs.md` | Dashboard Tabs |
| `Disaster-Recovery.md` | Disaster Recovery |
| `Downloads-and-Releases.md` | Downloads and Releases |
| `Glossary.md` | Glossary |
| `HTTP-API.md` | HTTP API |
| `Health-Reports.md` | Health Reports |
| `Home.md` | Home |
| `Hosting-Panels.md` | Hosting Panels |
| `Insights.md` | Insights |
| `Installation.md` | Installation |
| `Intelligence-Packs.md` | Intelligence Packs |
| `Internet-Use.md` | Internet Use |
| `Issues.md` | Issues |
| `Join-Clinic.md` | Join Clinic |
| `Live-Charts.md` | Live Charts |
| `Logs.md` | Logs |
| `Mods.md` | Mods |
| `On-disk-Files.md` | On-disk Files |
| `Quick-Start-Checklist.md` | Quick Start Checklist |
| `Reading-Metrics-on-Hosted-Servers.md` | Reading Metrics on Hosted Servers |
| `Rulebook.md` | Rulebook |
| `Scheduled-Reports.md` | Scheduled Reports |
| `Script-Failed-Silently.md` | Script Failed Silently |
| `Security-and-Access.md` | Security and Access |
| `Session.md` | Players |
| `Set-Up-Backup-Checks.md` | Set Up Backup Checks |
| `Sources.md` | Sources |
| `Spark.md` | Spark |
| `Startup.md` | Startup |
| `Storage-Engine.md` | Storage Engine |
| `Switching-Storage-Engines.md` | Switching Storage Engines |
| `Troubleshooting.md` | Troubleshooting |
| `Understanding-Data-Sources.md` | Understanding Data Sources |
| `Using-Spark-with-Watchtower.md` | `Using Spark with Watchtower` |
| `What-WatchTower-Does-Not-Do.md` | What WatchTower Does Not Do |
| `World-Pressure.md` | World Pressure |
| `_Footer.md` | Footer |
| `_Sidebar.md` | Sidebar |

The pages `Downloads-and-Releases`, `Intelligence-Packs` and `Scheduled-Reports` are short stubs that keep old links working. They are not in the sidebar or in the in-app navigation.
