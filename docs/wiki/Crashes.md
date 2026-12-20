# Crashes

**Crashes** groups crash reports by fingerprint, so a crash that repeats shows up once. This page is for anyone whose server crashed or restarted without warning.

## What you see

The page is called **Crash Forensics & Inbox**. It has three views.

| View | What it holds |
|------|---------------|
| **Crash Inbox** | Open crash groups to work |
| **Reviewed Archive** | Groups you already handled |
| **Tools & Scanner** | The crash folder scanner and bulk review |

A selected crash opens a case file in four parts:

1. **Actionable Fix & Remediation**, with a **Recommended Fix**. A **Verify jar** button checks the owning jar, and **Open Mods Desk** jumps to [[Mods]].
2. **Deobfuscated Stack Trace**, with **Copy Stack Trace**.
3. **Pre-Crash Vitals & TPS Chart**, the ticks per second (TPS) in the minutes before the crash, when WatchTower has them.
4. **Owning Jar & Technical Details**, including **Forensic Metadata & Disk Verification**.

Press `j` and `k` to step through crashes.

**Mark Crash Reviewed & Advance** moves a group to **Reviewed Archive** and opens the next. **Move Back to Crash Inbox** undoes it. Reviewing never deletes a file on disk. **Acknowledge All Unreviewed Crashes** on the **Tools & Scanner** view reviews every open group at once.

Any unreviewed crash turns the health grade on [[Dashboard-Overview]] to Critical until you review it.

## The report file

Each crash can also have a report file: a web page with the same name as the crash text, ending in `.html` instead of `.txt`. It sits beside the crash text in `crash-reports/`. Double-click it and it opens in any browser, with no dashboard and no internet. The top says what happened and what to do next, in the same words as this page. Below that come the minutes before the crash when WatchTower has them, recent mod changes, and the full crash text.

WatchTower writes the file at two moments:

- **As the server goes down.** Right after Minecraft saves the crash text, WatchTower tries to write the page before the process exits. This does not always work. A hard kill or a crash before WatchTower loads leaves no page.
- **On the next start.** The crash scan writes a page for any crash text that has none, and replaces a page written as the server went down with a fuller one.

The page holds the same player names, paths and addresses as the crash text and the server log. It is not cleaned for sharing, so treat it like the `.txt`. The recovery tool writes its own cleaned page when the server will not start. See [[DR-CLI-Reference]]. To send something to a host or mod author, build a support pack instead. See [[Build-a-Support-Pack]].

In the case file, **Owning Jar & Technical Details** has a **Report File** block. Admins and the owner get a **Download report file** button for each crash file in the group. A crash with no report file on disk shows "This crash has no report file yet."

## Scan the crash folder

WatchTower watches `crash-reports/` all the time. To force a full re-scan of old files, open **Tools & Scanner** and select **Scan crash-reports/ Folder Now**. Viewers cannot use this button.

The scan is separate from the support pack. To make a zip for a host or mod author, use the **Support Pack** button in the top bar. See [[Build-a-Support-Pack]].

## What to do next

1. Open the newest group in **Crash Inbox**.
2. Read **Recommended Fix**. Open the stack trace if you need proof.
3. Go to the [[Mods]] forensics view or to [[Logs]] when the fix points at raw files.
4. Build a support pack when you ask a host or mod author for help.

## Healthy and problem states

| Healthy | Problem |
|---------|---------|
| **Crash Inbox** is empty | The same fingerprint comes back after you applied a fix |
| [[Sources]] shows Scanning fresh | **Crash Inbox** is empty but `crash-reports/` has new files. Run **Scan crash-reports/ Folder Now** |

## See also

- [[Issues]] for the wider fix queue
- [[Troubleshooting]] for symptoms by name
