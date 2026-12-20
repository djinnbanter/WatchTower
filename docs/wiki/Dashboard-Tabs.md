# Dashboard Tabs

This page maps every page in the WatchTower dashboard, plus the side rail and the top bar around them. Use it to find the right page fast. It is for anyone who has signed in.

---

## Find the page you need

| If you need | Open |
|-------------|------|
| The health picture, what to look at next | **Overview**, see [[Dashboard-Overview]] |
| TPS (ticks per second), lag and host load right now | **Live**, see [[Live-Charts]] |
| Patterns over days, the weekly digest, world pressure | **Insights**, see [[Insights]] |
| Who is online, joins and leaves | **Players**, see [[Session]] and [[Join-Clinic]] |
| The last boot and how long each phase took | **Startup**, see [[Startup]] |
| The list of problems to fix | **Issues**, see [[Issues]] |
| Crash groups and what to do about them | **Crashes**, see [[Crashes]] |
| Proof of what caused lag | **Spark**, see [[Spark]] |
| The raw server logs, with filters | **Logs**, see [[Logs]] |
| Installed mods and updates | **Mods**, see [[Mods]] |
| Whether backups are recent | **Backups**, see [[Backups]] |
| How much disk is left and where it goes | **Storage**, see [[Storage-Page]] |
| A timeline of commands, joins, lag and jobs | **Activity**, see [[Activity]] |
| Whether WatchTower itself is collecting data | **Sources**, see [[Sources]] |
| Guides and search | **Docs**, the **Help Center** |
| Thresholds, retention, security, accounts | **Settings** |

---

## Monitor

| Page | Job |
|------|-----|
| **Overview** | Health grade, vitals, the attention queue and restart advice. |
| **Live** | Real-time tick and host charts. |
| **Insights** | Patterns over a window. Tabs: Overview, Incidents, Load, Schedule, World, Settings and Java flags, Digest. See [[World-Pressure]] for **World**. |
| **Players** | The online roster, known players, and joins and leaves. |
| **Startup** | The last boot's verdict, phases and history. |

## Triage

| Page | Job |
|------|-----|
| **Issues** | The fix queue, with a recommended step for each issue. |
| **Crashes** | Crash groups with fix steps and evidence. |
| **Spark** | Reads Spark profiles taken during lag. Spark is a separate, optional mod, and this workspace is in alpha. |
| **Logs** | Browse the server log files. |

## Ops

| Page | Job |
|------|-----|
| **Mods** | Inventory, pre-swap dependency checks, update pairing and Mod history. |
| **Mod Tree** | Not in the sidebar. Not ready in this version. |
| **Backups** | Backup freshness, archives and disk runway. |
| **Storage** | Free disk space, how long it lasts, and a list or map of where the space goes. See [[Storage-Page]]. |
| **Activity** | Timeline of commands, joins, lag and jobs. |
| **Sources** | Whether Watching and Scanning are fresh. |

**Sources** appears in two places. The **Sources** page under Ops shows the health of WatchTower's own data collection. The **Mod Sources** tab inside **Spark** shows which mod owns profile time.

## System

| Page | Job |
|------|-----|
| **Docs** | The Help Center: these guides, with search. |
| **Settings** | Panels listed below. |

A **Kit** page exists in development builds only. It is not part of the product and these guides do not cover it.

---

## Settings tabs

**Settings** has these tabs: General, Appearance, Monitoring, Backups, Storage, **Data kept**, Internet use, Alerts, **Security & 2FA**, Integrations, Accounts, Audit Log and About. Each tab has its own address, `?tab=settings&panel=<id>`.

Accounts is for the owner. The audit log is for the owner and admins. See [[Accounts-And-Audit-Log]]. Settings that live in a file are listed on [[Configuration]].

**Appearance** is one list of rows in three groups: **Colours and font**, **Reading and motion** and **Times**.

**About** has three cards. **WatchTower** shows the version and has its own **Check now** for a new release. **Rulebook** has its own **Check now**. **This server** shows facts such as the host panel, which reads "None, started by a script or service", "Pterodactyl, detected" or "AMP (you chose)".

---

## Side rail and top bar

The side rail lists the pages above in their groups. At the bottom it shows your account name and role, a **Sign out** button, and the server's uptime. A theme button there opens a popover with Dark, Black, Light and Auto, and a choice of accent. The rail collapses to icons with the toggle at the left of the top bar.

The top bar shows, from left to right:

| Item | What it does |
|------|--------------|
| Breadcrumb | The group and the page you are on. |
| Clock | The current date and time. |
| **Watching · N open** | A dot that is green while live data arrives, and the number of open issues. |
| **Inbox** | Crash groups nobody has reviewed and update notices. Select one to jump to it. |
| **Support Pack** | Opens **Compose Support Bundle**. See [[Build-a-Support-Pack]]. |

First-run setup is not a page. It opens full screen after your first sign-in. See [[Quick-Start-Checklist]].

---

## See also

- [[Understanding-Data-Sources]] for what Watching and Scanning mean.
- [[Glossary]] for the terms the pages use.
- [[Troubleshooting]] to start from a symptom.
