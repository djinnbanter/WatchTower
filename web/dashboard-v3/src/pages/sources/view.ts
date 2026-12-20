import type { WireDataSources, WireHealthJobs, WireOpsCache, WireOverviewMeta, WireRulebook, WireRulebookRules, WireSettings } from '../../api/wire.gen';
import type { JobInfo, JobRow, JobsView, JobState, RowState, RulebookSource, RulebookView, SourceGroup, SourceRow } from './types';

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);
const str = (v: unknown): string => (typeof v === 'string' ? v : '');
const NOT_YET = 'Not yet';

/** First candidate that is an ISO time, as epoch milliseconds. */
function firstTime(...c: unknown[]): number | null {
  for (const v of c) {
    const s = str(v).trim();
    if (!s) continue;
    const t = Date.parse(s);
    if (Number.isFinite(t)) return t;
  }
  return null;
}

/** Plain length of time: "5 s", "7 min", "1 h 14 min". */
export function spanText(sec: number): string {
  const s = Math.max(0, Math.round(sec));
  if (s < 60) return `${s} s`;
  if (s < 3600) return `${Math.round(s / 60)} min`;
  if (s >= 86400) {
    const d = Math.floor(s / 86400);
    const h = Math.floor((s % 86400) / 3600);
    return `${d} ${d === 1 ? 'day' : 'days'}${h > 0 ? ` ${h} h` : ''}`;
  }
  const h = Math.floor(s / 3600);
  const m = Math.round((s % 3600) / 60);
  return m > 0 && m < 60 ? `${h} h ${m} min` : `${m === 60 ? h + 1 : h} h`;
}

function fmt(ms: number, zone: string | undefined, o: Intl.DateTimeFormatOptions): string {
  try {
    return new Intl.DateTimeFormat('en-GB', { ...o, timeZone: zone || undefined }).format(ms);
  } catch {
    return new Intl.DateTimeFormat('en-GB', o).format(ms);
  }
}

const CLOCK: Intl.DateTimeFormatOptions = { hour: '2-digit', minute: '2-digit', hour12: false };
const CLOCK_SEC: Intl.DateTimeFormatOptions = { ...CLOCK, second: '2-digit' };
const DAY: Intl.DateTimeFormatOptions = { year: 'numeric', month: '2-digit', day: '2-digit' };
const HEAD: Intl.DateTimeFormatOptions = { weekday: 'short', day: 'numeric', month: 'short' };

/** "21:46" today, "Thu 29 Oct, 18:12" on another day. Seconds only for jobs that run about every minute. */
function whenText(ms: number | null, now: number, zone: string | undefined, secs = false): string {
  if (ms === null) return NOT_YET;
  const clock = fmt(ms, zone, secs ? CLOCK_SEC : CLOCK);
  return fmt(ms, zone, DAY) === fmt(now, zone, DAY) ? clock : `${fmt(ms, zone, HEAD)}, ${clock}`;
}

export function wantsHealthJobs(role: string | undefined): boolean {
  return role === 'owner';
}

type Spec = {
  id: string;
  group: string;
  name: string;
  reads: string;
  howOften: string;
  at: number | null;
  everySec: number | null;
  /** Null for jobs that run when asked: they are never late. */
  lateAfterSec: number | null;
  active: boolean;
  idleNext: string;
  /** Fixed words for the Next column when it cannot be worked out. */
  nextText: string | null;
  readyLabel?: string;
};

/** Fixed words for the How this is collected card. The times on the card come from the row itself. */
const INFO: Record<string, JobInfo> = {
  live: { does: 'Takes a reading every second or so for the live charts and the lag checks.', feeds: 'Live, Overview, Insights', setting: 'live_sample_interval_seconds' },
  activity: { does: 'Reads the new lines in latest.log and looks for new crash reports.', feeds: 'Activity, Logs, Issues, Crashes', setting: 'ops_log_scan_sec' },
  issues: { does: 'Runs the rulebook over the newest scan and updates the list of things to fix.', feeds: 'Issues, Overview', setting: 'None, it follows the scan' },
  backups: { does: 'Looks in the backup folders for new archives and checks how old the newest one is.', feeds: 'Backups, Overview', setting: 'backup_poll_min' },
  'ops-cache': { does: 'Builds the saved picture of the server that most pages read.', feeds: 'Overview, Mods, Storage, Insights', setting: 'ops_poll_sec' },
  'timer-full': { does: 'Saves everything above as one report on the report schedule.', feeds: 'Reports, Insights', setting: 'report_schedule_mode' },
  mods: { does: 'Reads the jars in mods/ at start and again when one changes.', feeds: 'Mods, Issues', setting: 'None, it follows the files' },
  modrinth: { does: 'Asks Modrinth for newer versions, matched by file hash. It only asks when internet use is on.', feeds: 'Mods', setting: 'Internet use, in Settings' },
  support: { does: 'Builds a zip to send for help, with IPs and secrets hidden.', feeds: 'Support pack', setting: 'None, it runs when you ask' },
};

function row(s: Spec, now: number, zone: string | undefined): SourceRow {
  const base = { id: s.id, info: INFO[s.id], name: s.name, reads: s.reads, howOften: s.howOften, lastRan: whenText(s.at, now, zone, s.everySec !== null && s.everySec <= 60) };
  if (s.lateAfterSec === null) return { ...base, next: s.nextText, state: 'ready', stateLabel: s.readyLabel ?? 'Ready' };
  if (!s.active) return { ...base, next: s.idleNext, state: 'idle', stateLabel: 'Not running' };
  if (s.at === null) return { ...base, next: s.nextText, state: 'idle', stateLabel: 'Waiting for first run' };
  const age = (now - s.at) / 1000;
  const late = age > s.lateAfterSec;
  const left = s.everySec !== null ? s.at / 1000 + s.everySec - now / 1000 : null;
  const next = s.nextText ?? (left === null ? null : left > 0 ? `in ${spanText(left)}` : late ? 'overdue' : 'due now');
  const r: SourceRow = { ...base, next, state: late ? 'late' : 'on_time', stateLabel: late ? 'Late' : 'On time' };
  if (late) {
    const every = s.everySec !== null ? ` It should run every ${spanText(s.everySec)}, and` : ' And';
    r.lateNote = `Late by ${spanText(age)}.${every} WatchTower marks it late after ${spanText(s.lateAfterSec)} without a run.`;
  }
  return r;
}

export function buildSources(input: {
  dataSources?: WireDataSources;
  meta?: WireOverviewMeta;
  ops?: WireOpsCache;
  settings?: WireSettings;
  jobs?: WireHealthJobs;
  rules?: WireRulebookRules;
  rulebook?: WireRulebook;
  now: number;
  zone?: string;
}): { lead: string; jobsLine: string; groups: SourceGroup[]; rulebook: RulebookView; jobs: JobsView; ownerDetail: boolean } {
  const { now, zone } = input;
  // data-sources: DataSourcesRoutes.java:35-93. overview-meta and ops-cache: wire shapes (WireOverviewMeta, WireOpsCache).
  const d = rec(input.dataSources);
  const m = rec(input.meta);
  const o = rec(input.ops);
  const st = rec(input.settings);
  const modrinth = rec(o.modrinth_scan);
  const posN = (v: unknown): number | null => (num(v) !== null && (num(v) as number) > 0 ? (num(v) as number) : null);

  const liveSec = posN(st.live_sample_interval_seconds);
  const opsSec = posN(d.ops_poll_sec) ?? posN(st.ops_poll_sec);
  const logSec = posN(d.ops_log_scan_sec) ?? posN(st.ops_log_scan_sec);
  const backupMin = posN(st.backup_poll_min);
  const backupSec = backupMin !== null ? backupMin * 60 : null;
  const every = (sec: number | null, none: string) => (sec === null ? none : `every ${spanText(sec)}`);

  const scanAt = firstTime(d.ops_scan_at, m.ops_cache_updated_at, o.updated_at);
  const activityAt = firstTime(rec(o.activity).updated_at, m.activity_scanned_at);
  const issuesAt = firstTime(d.issues_live_at, o.issues_live_updated_at, scanAt);
  const backupsAt = firstTime(rec(o.backups_live).updated_at, m.backups_scanned_at);
  const logOn = m.ops_log_scan_active === true;
  const opsOn = m.ops_poll_active === true;
  const mods = num(m.running_mod_count);
  const nextReport = num(d.next_scheduled_minutes);
  const backupDir = str(st.backup_dir);

  const none = null;
  const specs: Spec[] = [
    { id: 'live', group: 'always', name: 'Live readings', reads: 'TPS, tick time, memory, CPU and players', howOften: every(liveSec, 'Every few seconds'), at: firstTime(d.live_at), everySec: liveSec, lateAfterSec: 60, active: true, idleNext: '', nextText: none },
    { id: 'activity', group: 'always', name: 'Log scan', reads: 'latest.log and crash-reports/', howOften: every(logSec, 'On a timer'), at: activityAt, everySec: logSec, lateAfterSec: 300, active: logOn, idleNext: 'not running', nextText: none },
    { id: 'issues', group: 'always', name: 'Issue checks', reads: 'Runs the rulebook on each scan', howOften: 'After each scan', at: issuesAt, everySec: null, lateAfterSec: 300, active: logOn || opsOn, idleNext: 'not running', nextText: 'waits for the scan' },
    { id: 'backups', group: 'always', name: 'Backup folder', reads: backupDir || 'The backup folders you set', howOften: backupSec ? every(backupSec, '') : 'When the folder changes', at: backupsAt, everySec: backupSec, lateAfterSec: 3600, active: m.backup_poll_active === true, idleNext: 'not running', nextText: none },
    { id: 'ops-cache', group: 'dashboard', name: 'Server scan', reads: 'The saved picture of the server that most pages use', howOften: every(opsSec, 'On a timer'), at: scanAt, everySec: opsSec, lateAfterSec: 300, active: opsOn, idleNext: 'when someone opens the dashboard', nextText: none },
    {
      id: 'timer-full',
      group: 'timer',
      name: 'Full report',
      reads: 'Everything above, saved as one report',
      howOften: 'On the report schedule',
      at: firstTime(d.full_report_at),
      everySec: null,
      lateAfterSec: null,
      active: true,
      idleNext: '',
      nextText: nextReport === null || nextReport < 0 ? 'not scheduled' : nextReport === 0 ? 'due now' : `in ${spanText(nextReport * 60)}`,
    },
    { id: 'mods', group: 'needed', name: 'Mod index', reads: mods !== null ? `mods/, ${mods} ${mods === 1 ? 'mod' : 'mods'}` : 'mods/', howOften: 'At start, and when a jar changes', at: firstTime(m.mods_scanned_at), everySec: null, lateAfterSec: null, active: true, idleNext: '', nextText: 'on change' },
    {
      id: 'modrinth',
      group: 'needed',
      name: 'Modrinth lookup',
      reads: 'Newer versions, matched by file hash',
      howOften: 'When you ask, and after mod changes',
      at: firstTime(rec(modrinth.last_run).finished_at, modrinth.finished_at),
      everySec: null,
      lateAfterSec: null,
      active: true,
      idleNext: '',
      nextText: 'when asked',
      readyLabel: modrinth.running === true ? 'Running now' : 'Ready',
    },
    { id: 'support', group: 'needed', name: 'Support pack', reads: 'A zip to send for help, with IPs and secrets hidden', howOften: 'When you build one', at: firstTime(d.support_compose_at, o.last_support_compose_at), everySec: null, lateAfterSec: null, active: true, idleNext: '', nextText: 'when asked' },
  ];

  const rows = specs.map((s) => ({ group: s.group, row: row(s, now, zone), at: s.at }));
  const TITLES: Record<string, string> = {
    always: 'Runs all the time',
    dashboard: 'Runs while someone has the dashboard open',
    timer: 'Runs on a timer',
    needed: 'Runs when needed',
  };
  const groups: SourceGroup[] = Object.keys(TITLES)
    .map((id) => ({ id, title: TITLES[id], rows: rows.filter((r) => r.group === id).map((r) => r.row) }))
    .filter((g) => g.rows.length > 0);

  const jobs = jobsForOwner(input.jobs, now, zone);
  const timed = rows.filter((r) => r.row.state === 'on_time' || r.row.state === 'late');
  const late = timed.filter((r) => r.row.state === 'late');
  const lastAt = timed.reduce<number | null>((a, r) => (r.at !== null && (a === null || r.at > a) ? r.at : a), null);
  const lastClock = lastAt !== null ? fmt(lastAt, zone, CLOCK) : '';
  const others = rows.length - timed.length;
  let lead: string;
  if (timed.length === 0) lead = 'WatchTower has not reported when its jobs last ran yet.';
  else if (late.length === 0) lead = `All ${timed.length} timed jobs are on time. The last ran at ${lastClock}.`;
  else lead = `${late.length} of ${timed.length} timed jobs ${late.length === 1 ? 'is' : 'are'} late: ${late.map((r) => r.row.name).join(', ')}. The last run was at ${lastClock}.`;
  if (timed.length > 0) lead += ` The other ${others} run on a timer or when needed.`;
  if (jobs.failed > 0) lead += ` ${jobs.failed} background ${jobs.failed === 1 ? 'job' : 'jobs'} failed since start.`;

  const lateCount = late.length;
  const jobsLine = `${rows.length} data feeds, ${lateCount === 0 ? 'none' : lateCount} late.`;

  return { lead, jobsLine, groups, rulebook: rulebookView(input.rules, input.rulebook), jobs, ownerDetail: input.jobs !== undefined };
}

// health-jobs: HealthRoutes.java:73-117. Kinds: runtime/JobStatus.java:24-35. States: JobStatus.java:37-44.
const KIND_GROUP: Record<string, string> = {
  periodic: 'Runs on a timer',
  once: 'Runs once each start',
  single_flight: 'Runs when needed',
  thread: 'Runs all the time',
  pool: 'Runs all the time',
};

export function jobsForOwner(jobs: WireHealthJobs | undefined, now: number = Date.now(), zone?: string): JobsView {
  const j = rec(jobs);
  const list = Array.isArray(j.jobs) ? j.jobs : [];
  const rows: JobRow[] = list.map((raw) => {
    const r = rec(raw);
    const failed = (num(r.failures) ?? 0) > 0;
    const s = str(r.state);
    const state: JobState = failed ? 'failed' : s === 'running' || s === 'stopped' ? s : 'waiting';
    return {
      name: str(r.name),
      label: str(r.label) || str(r.name),
      group: KIND_GROUP[str(r.kind)] ?? 'Runs when needed',
      state,
      lastOk: whenText(firstTime(r.last_ok_at), now, zone),
      line: str(r.line),
    };
  });
  return { summary: str(j.summary), failed: num(j.failed_count) ?? rows.filter((r) => r.state === 'failed').length, rows };
}

// rulebook: RulebookRoutes.java:146-196 (summary), :274-305 (rule rows). Source names are Source.name() lower case.
const SOURCE_INFO: Record<string, { title: string; where: string; blurb: string }> = {
  builtin: { title: 'Built in', where: 'inside the WatchTower jar', blurb: 'Ships with this WatchTower. It changes only when you update WatchTower.' },
  official: { title: 'Official', where: 'watchtower/rulebook/current/', blurb: 'Newer rules from the WatchTower team, checked against their signature before use.' },
};

const BY_SOURCE: Record<string, string> = { builtin: 'built in', official: 'official' };

function rulebookView(rules: WireRulebookRules | undefined, book: WireRulebook | undefined): RulebookView {
  const b = rec(book);
  const sources: RulebookSource[] = (Array.isArray(b.sources) ? b.sources : []).map((raw) => {
    const s = rec(raw);
    const id = str(s.source);
    const info = SOURCE_INFO[id] ?? { title: id || 'Other', where: '', blurb: '' };
    const version = str(s.version);
    const messages = (Array.isArray(s.messages) ? s.messages : []).filter((x): x is string => typeof x === 'string' && x.length > 0);
    return {
      id,
      title: info.title,
      where: info.where,
      version: version || 'none',
      rules: num(s.rules) ?? 0,
      blurb: info.blurb,
      messages,
      flagged: messages.length > 0,
    };
  });
  const list = rec(rules).rules;
  let total: number;
  let running: number;
  let off: number;
  let newer: number;
  if (Array.isArray(list) && list.length > 0) {
    const rs = list.map(rec);
    total = rs.length;
    off = rs.filter((r) => r.on === false).length;
    newer = rs.filter((r) => r.on !== false && r.needs_newer === true).length;
    running = total - off - newer;
  } else {
    total = sources.reduce((a, s) => a + s.rules, 0);
    off = num(b.switched_off) ?? 0;
    newer = num(b.needs_newer) ?? 0;
    running = Math.max(0, total - off - newer);
  }
  return {
    headline: total > 0 ? `${running} of ${total} rules running` : 'No rulebook data yet',
    runningCount: running,
    totalCount: total,
    version: str(b.merged_version),
    sourceLine: sources.length > 0 ? `By source: ${sources.map((s) => `${s.rules} ${BY_SOURCE[s.id] ?? s.title.toLowerCase()}`).join(', ')}.` : '',
    stateLine: `By state: ${running} running, ${off} switched off, ${newer} needs a newer WatchTower.`,
    sources,
  };
}
