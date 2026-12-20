# Logs

**Logs** shows server log files as raw lines, with severity filters and search. This page is for anyone who needs the exact text behind a crash or a warning.

Use [[Crashes]] when you want crash reports grouped with fix steps. Logs shows the whole log, noise included.

## What you see

The page is called **Live Server Logs**.

- A file picker lists the log files on the server, with sizes.
- A **Live Streaming** badge, with a dot that pulses, shows when the page is following new lines. **Follow Live** turns following on and off.
- **Tail** sets how many lines to load: 100, 500, 1,000 or 10,000.
- Severity buttons filter the lines: All, Problems Only, Errors, Warnings, Info, Debug and Chat. Each shows a count.
- A thread filter narrows the lines to one thread.
- The search box accepts plain text or a regular expression. Press `/` to focus it, `n` for the next match and `p` for the previous one.
- Only exact repeats fold into one row with a count: same level, logger and message. Lines that only look alike stay apart. Folding waits while you search.
- **Visible Columns** hides or shows columns, including **Level**. Times are the server's own clock, as written in the log.
- **Copy Logs** copies the lines on screen. **Download .log** saves them.

Viewers cannot see the raw log.

## What to do next

1. Pick the file the fix steps named. It is often `latest.log` or a log next to a crash report.
2. Filter to Errors or Warnings before reading everything.
3. Go back to [[Crashes]] or [[Issues]] with what you found.

## See also

- [[Crashes]]
- [[Mods]]
- [[Troubleshooting]]
