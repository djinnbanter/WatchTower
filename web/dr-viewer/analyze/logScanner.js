/**
 * Port of LogScanner (DR subset) — latest.log tail scan.
 * 1.0.13: Done duration, map_render, startup_profile, fml_issues.
 */
import { aggregateModLogErrors } from './modErrorCategory.js';
import { parseFmlIssues } from './fmlIssueParser.js';
import { scanStartupProfile } from './startupProfileScanner.js';
import { newKnownScan } from './logKnownIssues.js';
import { newOomLines } from './oomLine.js';
import { redactLine } from './redactLine.js';

const LOG_TIME_RE = /^\[(\d{2}\w{3}\d{4} \d{2}:\d{2}:\d{2}(?:\.\d+)?)\]/;
const SERVER_STARTED_RE = /Done \((\d+\.?\d*)s\)! For help, type "help"/i;
const DONE_DURATION_RE = /Done \(([\d.]+)s\)!/i;
const CLEAN_SHUTDOWN_RE = /Stopping server/i;
const SQUAREMAP_RUNTIME_RE = /squaremap/i;
const SQUAREMAP_RUNTIME_ACTION = /FullRender|render|UpdatePlayers|task|queue depth/i;
const BLUEMAP_RUNTIME_RE = /bluemap/i;
const BLUEMAP_RUNTIME_ACTION = /render|update|task|FullRender/i;
const MOD_DISCOVERER_SCAN = /ModDiscoverer|SCAN/i;
const MAX_LINES = 15000;

// The log lines that count toward cant_keep_up_count: the 'both' items of the rulebook's list.log.lag_lines
// (each item is '<both|scan> <contains|regex> <text>'; the live tail and this scan share the 'both' ones).
// Without a usable list the one line this scan counted before the list existed stays in force.
const LAG_REGEX_MAX_PATTERN = 200;
const LAG_REGEX_MAX_LINE = 2000;
const FALLBACK_LAG_ITEMS =["both contains Can't keep up!"];
let lagMatchers = lagMatchersOf(FALLBACK_LAG_ITEMS);

const warnedLagItems = new Set();
function warnLagItem(item, why) {
  const key = String(item);
  if (warnedLagItems.has(key)) return;
  warnedLagItems.add(key);
  console.warn(`list.log.lag_lines: '${key.length > 60 ? key.slice(0, 60) + '...' : key}' ${why}, so it is skipped.`);
}

function lagMatchersOf(items) {
  const out = [];
  for (const item of items) {
    const p = String(item).split(' ');
    if (p.length < 3 || p[0] !== 'both') continue;
    const text = p.slice(2).join(' ');
    if (!text) continue;
    if (p[1] === 'contains') {
      const m = (line) => line.includes(text);
      m.atStart = (message) => message.startsWith(text);
      out.push(m);
    }
    else if (p[1] === 'regex') {
      if (text.length > LAG_REGEX_MAX_PATTERN) {
        warnLagItem(item, `has a pattern over ${LAG_REGEX_MAX_PATTERN} characters`);
        continue;
      }
      try {
        const re = new RegExp(text, 'i');
        const sticky = new RegExp(text, 'iy');
        // A pack pattern only sees the first LAG_REGEX_MAX_LINE characters of a line, so it cannot stall the scan.
        const m = (line) => re.test(line.length > LAG_REGEX_MAX_LINE ? line.slice(0, LAG_REGEX_MAX_LINE) : line);
        m.atStart = (message) => {
          sticky.lastIndex = 0;
          return sticky.test(message);
        };
        out.push(m);
      } catch {
        warnLagItem(item, 'is not a valid pattern');
      }
    }
  }
  return out;
}

// The header of a server log line, up to the colon before the message: "[time] [thread/LEVEL] [logger]: ",
// "[time] [thread/LEVEL]: " or Paper's "[HH:mm:ss LEVEL]: ". Twin of LogLagLines.LOG_HEAD / CLIENT_HEAD.
const LOG_HEAD_RE = /^(?:\[[^\]]{1,80}\]\s*){1,3}:\s*/;
const CLIENT_HEAD_RE = /^(?:\[[^\]]{1,80}\]\s*)?\[(?:Render thread|Client thread)\//;

/** A line that says 5 minutes or more behind is a frozen machine, not lag. Twin of LogPatterns.HUGE_STALL_MS. */
const HUGE_STALL_MS = 300000;
function isHugeStall(line) {
  const m = /Running (\d+)ms (?:or \d+ ticks )?behind/.exec(line);
  if (!m) return false;
  return m[1].length >= 15 || Number(m[1]) >= HUGE_STALL_MS;
}

/**
 * True for a "Can't keep up" line: a 'both' item matches the start of the message, right after the log header, on a
 * line that is not a client thread's. A chat line that quotes the words and the watchdog lines do not count
 * (LL5 Seam 4). Twin of LogLagLines.matchesCantKeepUp.
 */
export function matchesCantKeepUp(line) {
  if (line == null) return false;
  const s = line.length > LAG_REGEX_MAX_LINE ? line.slice(0, LAG_REGEX_MAX_LINE) : line;
  if (CLIENT_HEAD_RE.test(s)) return false;
  // A line with no log header (a console or panel line) is all message.
  const head = LOG_HEAD_RE.exec(s);
  const message = head ? s.slice(head[0].length) : s;
  return lagMatchers.some((m) => m.atStart(message));
}

/** Point the lag count at a bundle's lists block. Nothing, or no usable 'both' item, goes back to the built-in line. */
export function useLagLines(lists) {
  const items = lists && Array.isArray(lists['list.log.lag_lines']) ? lists['list.log.lag_lines'] : null;
  const matchers = items ? lagMatchersOf(items) : [];
  lagMatchers = matchers.length ? matchers : lagMatchersOf(FALLBACK_LAG_ITEMS);
}

function parseLogTimestamp(line) {
  const m = LOG_TIME_RE.exec(line);
  if (!m) return null;
  try {
    const d = new Date(m[1].replace(/(\d{2})(\w{3})(\d{4})/, '$2 $1 $3'));
    return Number.isNaN(d.getTime()) ? null : d.toISOString();
  } catch {
    return null;
  }
}

function tailLines(content, maxLines = MAX_LINES) {
  const lines = content.split(/\r?\n/);
  if (lines.length <= maxLines) return lines;
  return lines.slice(lines.length - maxLines);
}

function isMapRenderRuntime(line) {
  if (!line || MOD_DISCOVERER_SCAN.test(line)) return null;
  if (SQUAREMAP_RUNTIME_RE.test(line) && SQUAREMAP_RUNTIME_ACTION.test(line)) {
    return 'squaremap';
  }
  if (BLUEMAP_RUNTIME_RE.test(line) && BLUEMAP_RUNTIME_ACTION.test(line)) {
    return 'bluemap';
  }
  return null;
}

/**
 * @param {{ name: string, content: string }[]} logFiles — prefer latest.log
 * @param {{ previousTotalSec?: number|null, now?: string, installed?: Set<string> }} [opts] installed: lower-case mod ids the rows may name (none known: nothing is filtered); now: the time the gap is measured to (ISO); a pack made earlier passes its own report time
 */
export function scanLogs(logFiles, opts = {}) {
  const mc = {
    log_had_activity_in_window: false,
    clean_shutdown_seen: false,
    oom_in_logs: false,
    cant_keep_up_count: 0,
    new_crash_reports: [],
    tick_lag_evidence: [],
    oom_evidence: [],
    worst_tick_lag_ms: 0,
  };
  const events = [];
  let allLines = [];
  let primaryLog = 'logs/latest.log';

  const sorted = [...logFiles].sort((a, b) => {
    const aLatest = a.name.includes('latest.log') ? 0 : 1;
    const bLatest = b.name.includes('latest.log') ? 0 : 1;
    return aLatest - bLatest || a.name.localeCompare(b.name);
  });

  for (const f of sorted) {
    const lines = tailLines(f.content);
    allLines = allLines.concat(lines);
    if (f.name.includes('latest.log')) primaryLog = f.name;
  }

  let maxTs = null;
  let maxLine = '';
  let maxLineRaw = '';
  let maxLineNo = 0;
  let serverStarted = null;
  let errorCount = 0;
  let doneDurationSec = null;
  let mapRender = null;
  let sawFmlIssue = false;
  // Known log-line problems (list.log.known_issues): one pass beside the other checks, hits kept in list order.
  const known = newKnownScan(opts.installed);
  const oom = newOomLines();
  // The time of the record of every out of memory line. A stack line has no time of its own.
  const oomTimes = [];
  let recordTime = null;
  const knownIssues = [];

  for (let i = 0; i < allLines.length; i++) {
    const line = allLines[i];
    knownIssues.push(...known.line(line));
    const ts = parseLogTimestamp(line);
    if (ts) recordTime = ts;
    if (ts && (!maxTs || ts > maxTs)) {
      maxTs = ts;
      // Kept raw here; it is redacted once after the loop, before the cut.
      maxLineRaw = line;
      maxLineNo = i + 1;
    }
    const doneMatch = SERVER_STARTED_RE.exec(line) || DONE_DURATION_RE.exec(line);
    if (doneMatch) {
      serverStarted = ts || new Date().toISOString();
      const sec = Number.parseFloat(doneMatch[1]);
      if (Number.isFinite(sec)) {
        doneDurationSec = Math.round(sec * 10) / 10;
      }
    }
    if (CLEAN_SHUTDOWN_RE.test(line)) mc.clean_shutdown_seen = true;
    if (oom(line)) {
      mc.oom_in_logs = true;
      oomTimes.push(recordTime);
      mc.oom_evidence.push({ time: ts, line: redactLine(line).slice(0, 200) });
    }
    if (matchesCantKeepUp(line) && !isHugeStall(line)) mc.cant_keep_up_count++;
    if (line.includes('[ERROR]') || line.includes('[FATAL]')) errorCount++;
    if (line.includes('Mod loading has failed') || line.includes('Failed to start the minecraft server')) {
      mc.log_had_activity_in_window = true;
    }
    if (line.includes('Mod loading issue')) sawFmlIssue = true;

    const mapSrc = isMapRenderRuntime(line);
    if (mapSrc) {
      mapRender = {
        active: true,
        source: mapSrc,
        last_line: redactLine(line).slice(0, 240),
        time: ts,
      };
    }
  }

  if (allLines.length > 0) mc.log_had_activity_in_window = true;

  // Redacted before the cut, so a cut cannot leave half an address.
  if (maxLineRaw) maxLine = redactLine(maxLineRaw).slice(0, 300);

  if (maxLine) {
    mc.last_log_line = maxLine;
    mc.last_log_file = primaryLog;
    mc.last_log_line_no = maxLineNo;
  }
  if (maxTs) {
    mc.last_log_time = maxTs;
    let nowMs = opts.now ? new Date(opts.now).getTime() : Date.now();
    if (Number.isNaN(nowMs)) nowMs = Date.now();
    const gapMin = (nowMs - new Date(maxTs).getTime()) / 60000;
    mc.health_log_gap_minutes = Math.min(Math.max(gapMin, 0), 9999);
  }
  if (serverStarted) mc.server_started = serverStarted;
  if (doneDurationSec != null) mc.done_duration_sec = doneDurationSec;

  knownIssues.push(...known.finish());
  const modLogErrors = aggregateModLogErrors(allLines, opts.installed);
  const startupProfile = scanStartupProfile(allLines, {
    previousTotalSec: opts.previousTotalSec ?? null,
  });
  const fmlIssues = sawFmlIssue ? parseFmlIssues(allLines.join('\n')) : [];

  return {
    minecraft: mc,
    modLogErrors,
    events,
    health_log_gap_minutes: mc.health_log_gap_minutes ?? null,
    logPath: primaryLog,
    allLines,
    mapRender,
    startupProfile,
    fmlIssues,
    // The Java full scan turns these into silent-fail rows for the Issues list. The viewer has no such list, so
    // run.js does not read them; the field stays as the viewer's parity check of the Java scan (logKnownIssues tests).
    knownIssues,
    oomTimes,
  };
}
