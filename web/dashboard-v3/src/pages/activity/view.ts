import type { WireActivity } from '../../api/wire.gen';
import { hrefFor, type PageId } from '../../app/pages';
import type { BarTone } from '../../kit/charts/boardChartsView';

export type ActivityRange = '24h' | '7d' | '30d';

export function rangeToHours(r: ActivityRange): 24 | 168 | 720 {
  if (r === '24h') return 24;
  if (r === '30d') return 720;
  return 168;
}

export type ActivityKind =
  | 'crashes'
  | 'problems'
  | 'changes'
  | 'server'
  | 'players'
  | 'commands'
  | 'backups';

export const ACTIVITY_KIND_ORDER: readonly ActivityKind[] = [
  'crashes',
  'problems',
  'changes',
  'server',
  'players',
  'commands',
  'backups',
];

export const DEFAULT_SELECTED_KINDS: Record<ActivityKind, boolean> = {
  crashes: true,
  problems: true,
  changes: true,
  server: true,
  players: false,
  commands: false,
  backups: false,
};

export type ActivityRow = {
  id: string;
  time: string;
  clock: string;
  dayKey: string;
  kind: ActivityKind;
  tag: string;
  tone: 'serious' | 'needs' | 'ink' | 'mute';
  title: string;
  note?: string;
  right?: string;
  monoTitle?: boolean;
  who?: string;
  lines: string[];
  sourceText: string;
  href?: string;
  linkLabel?: string;
  incidentId?: string;
};

export type IncidentStoryCard = {
  id: string;
  startedAt: string;
  endedAt: string;
  spanText: string;
  domains: string[];
  narrative: string;
  ruleMatches: string[];
  events: {
    type: string;
    at: string;
    clock: string;
    detail: string;
    href?: string;
    linkLabel?: string;
    incidentId?: string;
  }[];
};

export type ActivityDayBucket = {
  dayKey: string;
  label: string;
  /** The heading the board draws: "Today · Sat 31 Oct", "Wed 28 Oct". */
  name: string;
  /** Whole days before today, 0 for today; NaN-free (a large number for an unknown day). */
  daysAgo: number;
  totalByKind: Record<ActivityKind, number>;
  rows: ActivityRow[];
  routineRows: ActivityRow[];
  routineSummary: string;
};

export type DailyBar = {
  dayKey: string;
  label: string;
  fullLabel: string;
  total: number;
} & Record<ActivityKind, number>;

export type KindToggle = {
  kind: ActivityKind;
  label: string;
  tag: string;
  count: number;
  checked: boolean;
  fill: string;
  borderColor: string;
};

export type ActivityView = {
  headline: string;
  subline: string;
  kindToggles: KindToggle[];
  dailyBars: DailyBar[];
  playersList: string[];
  days: ActivityDayBucket[];
  stories: IncidentStoryCard[];
  anyKindSelected: boolean;
  hasVisibleRows: boolean;
  activeDayLabel?: string;
};

export type ActivityViewOptions = {
  range: ActivityRange;
  selectedKinds: Record<ActivityKind, boolean>;
  query: string;
  player: string;
  dayKey: string | null;
  foldSessions: boolean;
};

type WireEvent = WireActivity['events'][number];

const KIND_META: Record<
  ActivityKind,
  { label: string; tag: string; tone: ActivityRow['tone']; fill: string; borderColor: string; one: string; many: string }
> = {
  crashes: {
    label: 'Crashes',
    tag: 'Crash',
    tone: 'serious',
    fill: 'var(--act-crash)',
    borderColor: 'var(--act-crash)',
    one: 'crash',
    many: 'crashes',
  },
  problems: {
    label: 'Problems',
    tag: 'Problem',
    tone: 'needs',
    fill: 'var(--act-problem)',
    borderColor: 'var(--act-problem)',
    one: 'problem',
    many: 'problems',
  },
  changes: {
    label: 'Mod and config changes',
    tag: 'Change',
    tone: 'ink',
    fill: 'var(--act-change)',
    borderColor: 'var(--act-change)',
    one: 'change',
    many: 'changes',
  },
  server: {
    label: 'Starts and stops',
    tag: 'Server',
    tone: 'ink',
    fill: 'var(--act-server)',
    borderColor: 'var(--act-border)',
    one: 'start or stop',
    many: 'starts and stops',
  },
  players: {
    label: 'Players',
    tag: 'Player',
    tone: 'mute',
    fill: 'var(--act-player)',
    borderColor: 'var(--act-border)',
    one: 'session',
    many: 'sessions',
  },
  commands: {
    label: 'Commands',
    tag: 'Command',
    tone: 'mute',
    fill: 'var(--act-command)',
    borderColor: 'var(--act-border)',
    one: 'command',
    many: 'commands',
  },
  backups: {
    label: 'Backups',
    tag: 'Backup',
    tone: 'mute',
    fill: 'var(--act-backup)',
    borderColor: 'var(--act-border)',
    one: 'backup',
    many: 'backups',
  },
};

const CHANGE_TYPES = new Set([
  'mod_jar_added',
  'mod_jar_removed',
  'mod_jar_updated',
  'mod_disabled',
  'mod_enabled',
  'config_changed',
]);

const PROBLEM_TYPES = new Set(['lag_incident', 'tick_lag', 'performance_spike', 'join_rejected']);
const SERVER_TYPES = new Set(['server_start', 'server_stop', 'clean_stop', 'restart_scheduled']);
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const DOW = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];

function plural(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`;
}

function emptyKindCounts(): Record<ActivityKind, number> {
  return { crashes: 0, problems: 0, changes: 0, server: 0, players: 0, commands: 0, backups: 0 };
}

function formatParts(ms: number, timeZone: string | undefined, opts: Intl.DateTimeFormatOptions): Intl.DateTimeFormatPart[] {
  try {
    return new Intl.DateTimeFormat('en-GB', { ...opts, timeZone }).formatToParts(ms);
  } catch {
    return new Intl.DateTimeFormat('en-GB', opts).formatToParts(ms);
  }
}

function partVal(parts: Intl.DateTimeFormatPart[], type: Intl.DateTimeFormatPartTypes): string {
  return parts.find((p) => p.type === type)?.value ?? '';
}

function zonedDayKey(ms: number, timeZone?: string): string {
  if (!Number.isFinite(ms)) return 'unknown';
  const parts = formatParts(ms, timeZone, { year: 'numeric', month: '2-digit', day: '2-digit' });
  const y = partVal(parts, 'year');
  const m = partVal(parts, 'month');
  const d = partVal(parts, 'day');
  return y && m && d ? `${y}-${m}-${d}` : 'unknown';
}

function clockHHMM(ms: number, timeZone?: string): string {
  if (!Number.isFinite(ms)) return '??:??';
  const parts = formatParts(ms, timeZone, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
  const h = partVal(parts, 'hour');
  const m = partVal(parts, 'minute');
  return h && m ? `${h}:${m}` : '??:??';
}

function dayEpochFromKey(dayKey: string): number {
  const [y, m, d] = dayKey.split('-').map(Number);
  if (!y || !m || !d) return Number.NaN;
  return Date.UTC(y, m - 1, d);
}

function formatShortDate(dayKey: string, includeYear = false): string {
  const [y, m, d] = dayKey.split('-').map(Number);
  if (!y || !m || !d || m < 1 || m > 12) return 'Time unknown';
  const base = `${d} ${MONTHS[m - 1]}`;
  return includeYear ? `${base} ${y}` : base;
}

function formatAxisLabel(dayKey: string, range: ActivityRange): { label: string; fullLabel: string } {
  const ms = dayEpochFromKey(dayKey);
  if (!Number.isFinite(ms)) return { label: dayKey, fullLabel: dayKey };
  const dt = new Date(ms);
  const dow = DOW[dt.getUTCDay()] ?? '';
  const dom = dt.getUTCDate();
  const mon = MONTHS[dt.getUTCMonth()] ?? '';
  return {
    label: range === '7d' ? `${dow} ${dom}` : `${dom} ${mon}`,
    fullLabel: `${dow} ${dom} ${mon}`,
  };
}

function dayLabelFor(dayKey: string, todayKey: string): string {
  if (dayKey === 'unknown') return 'Time unknown';
  const dayUtc = dayEpochFromKey(dayKey);
  const todayUtc = dayEpochFromKey(todayKey);
  if (!Number.isFinite(dayUtc) || !Number.isFinite(todayUtc)) return formatShortDate(dayKey);
  const back = Math.round((todayUtc - dayUtc) / 86_400_000);
  if (back <= 0) return 'Today';
  if (back === 1) return 'Yesterday';
  if (back <= 6) return `This week, ${formatShortDate(dayKey)}`;
  const sameYear = dayKey.slice(0, 4) === todayKey.slice(0, 4);
  return formatShortDate(dayKey, !sameYear);
}

function weekdayDate(dayKey: string, todayKey: string): string {
  const ms = dayEpochFromKey(dayKey);
  if (!Number.isFinite(ms)) return formatShortDate(dayKey);
  const dt = new Date(ms);
  const sameYear = dayKey.slice(0, 4) === todayKey.slice(0, 4);
  const base = `${DOW[dt.getUTCDay()] ?? ''} ${dt.getUTCDate()} ${MONTHS[dt.getUTCMonth()] ?? ''}`;
  return sameYear ? base : `${base} ${dt.getUTCFullYear()}`;
}

/** DeskActivity day heading: "Today · Sat 31 Oct", "Yesterday · Fri 30 Oct", then "Wed 28 Oct". */
function dayNameFor(dayKey: string, todayKey: string): string {
  if (dayKey === 'unknown') return 'Time unknown';
  const dayUtc = dayEpochFromKey(dayKey);
  const todayUtc = dayEpochFromKey(todayKey);
  const back = Number.isFinite(dayUtc) && Number.isFinite(todayUtc) ? Math.round((todayUtc - dayUtc) / 86_400_000) : 99;
  const lead = back <= 0 ? 'Today · ' : back === 1 ? 'Yesterday · ' : '';
  return lead + weekdayDate(dayKey, todayKey);
}

function daysBefore(dayKey: string, todayKey: string): number {
  const dayUtc = dayEpochFromKey(dayKey);
  const todayUtc = dayEpochFromKey(todayKey);
  if (!Number.isFinite(dayUtc) || !Number.isFinite(todayUtc)) return 9999;
  return Math.max(0, Math.round((todayUtc - dayUtc) / 86_400_000));
}

function formatDuration(totalMinutes: number): string {
  const mins = Math.max(0, Math.round(totalMinutes));
  if (mins < 60) return `${mins}m`;
  const h = Math.floor(mins / 60);
  const m = mins % 60;
  return `${h}h ${String(m).padStart(2, '0')}m`;
}

function whoFromSessionEvent(ev: WireEvent): string {
  const explicit = ev.player?.trim();
  if (explicit) return explicit;
  const cleaned = (ev.detail ?? '')
    .replace(/\s+(joined|left)\s+the\s+game$/i, '')
    .trim();
  return cleaned || 'Unknown player';
}

function evidenceLinesOf(ev: WireEvent): string[] {
  if (!Array.isArray(ev.evidence)) return [];
  const out: string[] = [];
  for (const item of ev.evidence) {
    const q = item?.quote?.trim();
    if (q) out.push(q);
  }
  return out;
}

function sourceTextFor(ev: WireEvent): string {
  const evidenceFile = Array.isArray(ev.evidence) ? ev.evidence.find((e) => e?.file)?.file : undefined;
  if (ev.source === 'dashboard') return 'Recorded by WatchTower';
  if (ev.source === 'report') return evidenceFile ? `From ${evidenceFile}` : 'From crash or report log';
  if (ev.source === 'scan') {
    if (ev.path) return 'Found by folder scan';
    return evidenceFile ? `From ${evidenceFile}` : 'From latest.log';
  }
  return ev.source?.trim() ? `Source: ${ev.source.trim()}` : 'Not reported';
}

function classifyKind(type: string): ActivityKind {
  if (type === 'crash' || type === 'oom' || type === 'external_kill' || type.includes('crash')) return 'crashes';
  if (PROBLEM_TYPES.has(type)) return 'problems';
  if (CHANGE_TYPES.has(type)) return 'changes';
  if (SERVER_TYPES.has(type)) return 'server';
  if (type === 'player_join' || type === 'player_leave') return 'players';
  if (type === 'command') return 'commands';
  if (type === 'backup_job') return 'backups';
  return 'server';
}

function rowLinkFor(ev: WireEvent, kind: ActivityKind): { href?: string; linkLabel?: string } {
  if (kind === 'crashes') return { href: hrefFor('crashes', { view: 'review' }), linkLabel: 'Open Crashes' };
  if (ev.type === 'tick_lag') return { href: hrefFor('live'), linkLabel: 'Open Live' };
  if (ev.type === 'lag_incident' || ev.type === 'performance_spike') {
    return { href: hrefFor('issues'), linkLabel: 'Open Issues' };
  }
  if (ev.type === 'join_rejected') return { href: hrefFor('players'), linkLabel: 'Open Players' };
  if (kind === 'changes') return { href: hrefFor('mods'), linkLabel: 'Open Mods' };
  if (ev.type === 'server_start') return { href: hrefFor('startup'), linkLabel: 'Open Startup' };
  if (ev.type === 'restart_scheduled') return { href: hrefFor('overview'), linkLabel: 'Open Overview' };
  if (kind === 'players') return { href: hrefFor('players'), linkLabel: 'Open Players' };
  if (kind === 'commands') return { href: hrefFor('logs'), linkLabel: 'Open Logs' };
  if (kind === 'backups') return { href: hrefFor('backups'), linkLabel: 'Open Backups' };
  return {};
}

function titleAndNoteFor(ev: WireEvent, kind: ActivityKind): { title: string; note?: string; monoTitle?: boolean } {
  const detail = ev.detail?.trim() ?? '';
  const path = ev.path?.trim() ?? '';

  if (ev.type === 'tick_lag') {
    const behind = typeof ev.ms_behind === 'number' && Number.isFinite(ev.ms_behind)
      ? `Server fell ${(ev.ms_behind / 1000).toFixed(1)} s behind`
      : detail || 'Server fell behind';
    return {
      title: behind,
      note: 'tick time over the 50 ms budget',
    };
  }
  if (ev.type === 'lag_incident') {
    return { title: detail || 'Lag spike captured' };
  }
  if (ev.type === 'mod_jar_added') {
    return {
      title: `Added ${detail || path || 'mod jar'}`,
      note: ev.source === 'scan' ? 'found by folder scan' : ev.source === 'dashboard' ? 'done in WatchTower' : undefined,
    };
  }
  if (ev.type === 'mod_jar_removed') {
    return {
      title: `Removed ${detail || path || 'mod jar'}`,
      note: ev.source === 'scan' ? 'found by folder scan' : ev.source === 'dashboard' ? 'done in WatchTower' : undefined,
    };
  }
  if (ev.type === 'mod_jar_updated') {
    return {
      title: `Updated ${detail || path || 'mod jar'}`,
      note: ev.source === 'scan' ? 'found by folder scan' : ev.source === 'dashboard' ? 'done in WatchTower' : undefined,
    };
  }
  if (ev.type === 'mod_disabled') return { title: detail || `Disabled ${path || 'mod'}` };
  if (ev.type === 'mod_enabled') return { title: detail || `Enabled ${path || 'mod'}` };
  if (ev.type === 'config_changed') {
    return {
      title: `Config changed: ${detail || path || 'config file'}`,
      note: ev.source === 'scan' ? 'found by folder scan' : ev.source === 'dashboard' ? 'done in WatchTower' : undefined,
    };
  }
  if (ev.type === 'command') {
    return {
      title: detail || 'Server command',
      note: ev.player?.trim() ? `by ${ev.player.trim()}` : undefined,
      monoTitle: true,
    };
  }
  if (ev.type === 'clean_stop' || ev.type === 'server_stop') {
    // Java writes detail "Stopping server" (LogScanner.java:506); the board's words are the title.
    return { title: 'Server stopped cleanly' };
  }
  if (ev.type === 'restart_scheduled') {
    const rest = detail.replace(/^\[[^\]]*\]\s*/, '').trim();
    return {
      title: 'Restart warning sent to players',
      note: rest ? rest.charAt(0).toLowerCase() + rest.slice(1) : undefined,
    };
  }
  if (ev.type === 'server_start') {
    return { title: detail || 'Server started' };
  }
  if (ev.type === 'oom') {
    return { title: detail || 'Out of memory: Java heap space' };
  }
  if (kind === 'crashes') {
    return { title: detail || 'Crash report written' };
  }
  if (kind === 'backups') {
    return { title: detail || 'Backup job' };
  }
  return { title: detail || ev.type.replace(/_/g, ' ') || 'Event' };
}

function buildRowFromEvent(ev: WireEvent, idx: number, timeZone?: string): ActivityRow {
  const kind = classifyKind(ev.type);
  const meta = KIND_META[kind];
  const ms = Date.parse(ev.time);
  const clock = clockHHMM(ms, timeZone);
  const dayKey = zonedDayKey(ms, timeZone);
  const { title, note, monoTitle } = titleAndNoteFor(ev, kind);
  const evLines = evidenceLinesOf(ev);
  const detail = ev.detail?.trim() ?? '';
  const lines = evLines.length > 0 ? evLines : detail && detail !== title ? [detail] : [];
  const { href, linkLabel } = rowLinkFor(ev, kind);

  return {
    id: `${ev.time || 'unknown'}-${ev.type || 'event'}-${idx}`,
    time: ev.time || '',
    clock,
    dayKey,
    kind,
    tag: meta.tag,
    tone: meta.tone,
    title,
    note,
    monoTitle,
    who: ev.player?.trim() || undefined,
    lines,
    sourceText: sourceTextFor(ev),
    href,
    linkLabel,
    incidentId: ev.incident_id?.trim() || undefined,
  };
}

export function pairPlayerSessions(
  events: WireActivity['events'],
  nowIso?: string,
  opts: { foldSessions?: boolean; timeZone?: string } = {},
): ActivityRow[] {
  const foldSessions = opts.foldSessions ?? true;
  const timeZone = opts.timeZone;
  const nowMs = nowIso ? Date.parse(nowIso) : Number.NaN;

  const sessionEvents = events
    .map((ev, idx) => ({ ev, idx, ms: Date.parse(ev.time) }))
    .filter(({ ev }) => ev.type === 'player_join' || ev.type === 'player_leave');

  sessionEvents.sort((a, b) => {
    const aValid = Number.isFinite(a.ms);
    const bValid = Number.isFinite(b.ms);
    if (aValid && bValid && a.ms !== b.ms) return a.ms - b.ms;
    if (aValid !== bValid) return aValid ? -1 : 1;
    if (a.ev.type !== b.ev.type) return a.ev.type === 'player_join' ? -1 : 1;
    return a.idx - b.idx;
  });

  if (!foldSessions) {
    return sessionEvents.map(({ ev, idx, ms }) => {
      const who = whoFromSessionEvent(ev);
      const isJoin = ev.type === 'player_join';
      const evLines = evidenceLinesOf(ev);
      return {
        id: `${ev.time || 'unknown'}-${ev.type}-${idx}`,
        time: ev.time || '',
        clock: clockHHMM(ms, timeZone),
        dayKey: zonedDayKey(ms, timeZone),
        kind: 'players',
        tag: KIND_META.players.tag,
        tone: KIND_META.players.tone,
        title: `${who} ${isJoin ? 'joined' : 'left'}`,
        who,
        lines: evLines.length > 0 ? evLines : ev.detail ? [ev.detail] : [],
        sourceText: sourceTextFor(ev),
        href: hrefFor('players'),
        linkLabel: 'Open Players',
      };
    });
  }

  const out: ActivityRow[] = [];
  const openByPlayer = new Map<string, { ev: WireEvent; ms: number; idx: number }>();

  for (const item of sessionEvents) {
    const who = whoFromSessionEvent(item.ev);
    if (item.ev.type === 'player_join') {
      const prev = openByPlayer.get(who);
      if (prev) {
        const evLines = evidenceLinesOf(prev.ev);
        out.push({
          id: `${prev.ev.time || 'unknown'}-join-open-${prev.idx}`,
          time: prev.ev.time || '',
          clock: clockHHMM(prev.ms, timeZone),
          dayKey: zonedDayKey(prev.ms, timeZone),
          kind: 'players',
          tag: KIND_META.players.tag,
          tone: KIND_META.players.tone,
          title: `${who} joined`,
          note: 'no leave recorded',
          who,
          lines: evLines.length > 0 ? evLines : prev.ev.detail ? [prev.ev.detail] : [],
          sourceText: sourceTextFor(prev.ev),
          href: hrefFor('players'),
          linkLabel: 'Open Players',
        });
      }
      openByPlayer.set(who, item);
      continue;
    }

    const started = openByPlayer.get(who);
    if (started) {
      openByPlayer.delete(who);
      const startClock = clockHHMM(started.ms, timeZone);
      const endClock = clockHHMM(item.ms, timeZone);
      const hasRange = Number.isFinite(started.ms) && Number.isFinite(item.ms);
      const durText = hasRange ? formatDuration((item.ms - started.ms) / 60_000) : undefined;
      const lines = [
        ...(evidenceLinesOf(started.ev).length ? evidenceLinesOf(started.ev) : started.ev.detail ? [started.ev.detail] : []),
        ...(evidenceLinesOf(item.ev).length ? evidenceLinesOf(item.ev) : item.ev.detail ? [item.ev.detail] : []),
      ];
      out.push({
        id: `${item.ev.time || 'unknown'}-session-${started.idx}-${item.idx}`,
        time: item.ev.time || started.ev.time || '',
        clock: endClock,
        dayKey: zonedDayKey(item.ms, timeZone),
        kind: 'players',
        tag: KIND_META.players.tag,
        tone: KIND_META.players.tone,
        title: `${who} played ${startClock} to ${endClock}`,
        right: durText,
        who,
        lines,
        sourceText: sourceTextFor(item.ev),
        href: hrefFor('players'),
        linkLabel: 'Open Players',
      });
    } else {
      const evLines = evidenceLinesOf(item.ev);
      out.push({
        id: `${item.ev.time || 'unknown'}-leave-${item.idx}`,
        time: item.ev.time || '',
        clock: clockHHMM(item.ms, timeZone),
        dayKey: zonedDayKey(item.ms, timeZone),
        kind: 'players',
        tag: KIND_META.players.tag,
        tone: KIND_META.players.tone,
        title: `${who} left`,
        who,
        lines: evLines.length > 0 ? evLines : item.ev.detail ? [item.ev.detail] : [],
        sourceText: sourceTextFor(item.ev),
        href: hrefFor('players'),
        linkLabel: 'Open Players',
      });
    }
  }

  for (const [who, started] of openByPlayer.entries()) {
    const startClock = clockHHMM(started.ms, timeZone);
    const hasSoFar = Number.isFinite(nowMs) && Number.isFinite(started.ms) && nowMs >= started.ms;
    const note = hasSoFar ? `${formatDuration((nowMs - started.ms) / 60_000)} so far` : undefined;
    const evLines = evidenceLinesOf(started.ev);
    out.push({
      id: `${started.ev.time || 'unknown'}-open-${started.idx}`,
      time: started.ev.time || '',
      clock: startClock,
      dayKey: zonedDayKey(started.ms, timeZone),
      kind: 'players',
      tag: KIND_META.players.tag,
      tone: KIND_META.players.tone,
      title: `${who} on since ${startClock}`,
      note,
      right: 'on now',
      who,
      lines: evLines.length > 0 ? evLines : started.ev.detail ? [started.ev.detail] : [],
      sourceText: sourceTextFor(started.ev),
      href: hrefFor('players'),
      linkLabel: 'Open Players',
    });
  }

  return out;
}

const STORY_LINK_MAP: Record<string, { page: PageId; label: string; extra?: Record<string, string> }> = {
  crashes: { page: 'crashes', label: 'Open Crashes', extra: { view: 'review' } },
  startup: { page: 'startup', label: 'Open Startup' },
  issues: { page: 'issues', label: 'Open Issues' },
  logs: { page: 'logs', label: 'Open Logs' },
  mods: { page: 'mods', label: 'Open Mods' },
  'mods.changes': { page: 'mods', label: 'Open Mods Changes', extra: { view: 'changes' } },
  backups: { page: 'backups', label: 'Open Backups' },
  live: { page: 'live', label: 'Open Live' },
  players: { page: 'players', label: 'Open Players' },
  session: { page: 'players', label: 'Open Players' },
  insights: { page: 'insights', label: 'Open Insights' },
  'insights.world': { page: 'insights', label: 'Open World pressure', extra: { view: 'world' } },
  overview: { page: 'overview', label: 'Open Overview' },
};

function storyEventLink(tabLink?: string, file?: string, incidentId?: string): { href?: string; linkLabel?: string } {
  const key = tabLink?.trim().toLowerCase() ?? '';
  const target = key ? STORY_LINK_MAP[key] : undefined;
  if (target) {
    const extra = { ...target.extra };
    if (target.page === 'crashes' && file?.trim()) {
      extra.group = file.trim();
    }
    return { href: hrefFor(target.page, extra), linkLabel: target.label };
  }
  if (incidentId?.trim()) {
    return { href: hrefFor('issues'), linkLabel: 'Open Issues' };
  }
  return {};
}

function buildStories(
  rawStories: WireActivity['incident_stories'] | undefined,
  todayKey: string,
  timeZone?: string,
): IncidentStoryCard[] {
  if (!Array.isArray(rawStories)) return [];
  return rawStories.map((st, idx) => {
    const startMs = st.started_at ? Date.parse(st.started_at) : Number.NaN;
    const endMs = st.ended_at ? Date.parse(st.ended_at) : Number.NaN;
    const startDay = zonedDayKey(startMs, timeZone);
    const startClock = Number.isFinite(startMs) ? clockHHMM(startMs, timeZone) : '';
    const endClock = Number.isFinite(endMs) ? clockHHMM(endMs, timeZone) : '';
    const dayPrefix = startDay !== 'unknown' ? `${dayLabelFor(startDay, todayKey)}, ` : '';
    const spanText =
      startClock && endClock
        ? `${dayPrefix}${startClock} to ${endClock}`
        : startClock
          ? `${dayPrefix}${startClock}`
          : 'Not reported';

    const events = Array.isArray(st.events)
      ? st.events.map((ev) => {
          const evMs = ev.at ? Date.parse(ev.at) : Number.NaN;
          const { href, linkLabel } = storyEventLink(ev.tab_link, ev.file, ev.incident_id);
          return {
            type: ev.type?.trim() || 'event',
            at: ev.at?.trim() || '',
            clock: Number.isFinite(evMs) ? clockHHMM(evMs, timeZone) : '??:??',
            detail: ev.detail?.trim() || 'Not reported',
            href,
            linkLabel,
            incidentId: ev.incident_id?.trim() || undefined,
          };
        })
      : [];

    return {
      id: st.id?.trim() || `story-${idx}`,
      startedAt: st.started_at?.trim() || '',
      endedAt: st.ended_at?.trim() || '',
      spanText,
      domains: Array.isArray(st.domains) ? st.domains.filter((d): d is string => typeof d === 'string' && d.trim() !== '') : [],
      narrative: st.narrative?.trim() || 'Not reported',
      ruleMatches: Array.isArray(st.rule_matches)
        ? st.rule_matches.filter((r): r is string => typeof r === 'string' && r.trim() !== '')
        : [],
      events,
    };
  });
}

function rowMatchesQuery(row: ActivityRow, q: string): boolean {
  if (!q) return true;
  const hay = [row.title, row.note ?? '', row.who ?? '', row.tag, row.sourceText, ...row.lines]
    .join(' ')
    .toLowerCase();
  return hay.includes(q);
}

export function summarizeDayRows(
  rows: ActivityRow[],
  foldSessions = true,
): { text: string; tone: 'serious' | 'needs' | 'neutral' } {
  if (rows.length === 0) {
    return { text: 'nothing of the picked types', tone: 'neutral' };
  }
  const counts = emptyKindCounts();
  for (const r of rows) counts[r.kind] += 1;

  const parts: string[] = [];
  for (const kind of ACTIVITY_KIND_ORDER) {
    const n = counts[kind];
    if (n === 0) continue;
    if (kind === 'players' && !foldSessions) {
      parts.push(plural(n, 'join or leave', 'joins and leaves'));
    } else {
      parts.push(plural(n, KIND_META[kind].one, KIND_META[kind].many));
    }
  }
  const tone = counts.crashes > 0 ? 'serious' : counts.problems > 0 ? 'needs' : 'neutral';
  return { text: parts.join(' · '), tone };
}

function buildRoutineSummary(rows: ActivityRow[], selectedKinds: Record<ActivityKind, boolean>, foldSessions: boolean): string {
  const counts = emptyKindCounts();
  const routinePlayers = new Set<string>();
  for (const r of rows) {
    counts[r.kind] += 1;
    if (r.kind === 'players' && r.who) routinePlayers.add(r.who);
  }
  const parts: string[] = [];
  for (const kind of ACTIVITY_KIND_ORDER) {
    if (selectedKinds[kind] || counts[kind] === 0) continue;
    if (kind === 'players') {
      const label = foldSessions
        ? plural(counts.players, 'session', 'sessions')
        : plural(counts.players, 'join or leave', 'joins and leaves');
      parts.push(routinePlayers.size > 0 ? `${label} by ${plural(routinePlayers.size, 'player', 'players')}` : label);
    } else {
      parts.push(plural(counts[kind], KIND_META[kind].one, KIND_META[kind].many));
    }
  }
  return parts.length > 0 ? `Also this day: ${parts.join(', ')}` : '';
}

function compareRowsDesc(a: ActivityRow, b: ActivityRow): number {
  const am = Date.parse(a.time);
  const bm = Date.parse(b.time);
  const aValid = Number.isFinite(am);
  const bValid = Number.isFinite(bm);
  if (aValid && bValid && am !== bm) return bm - am;
  if (aValid !== bValid) return aValid ? -1 : 1;
  return ACTIVITY_KIND_ORDER.indexOf(a.kind) - ACTIVITY_KIND_ORDER.indexOf(b.kind);
}

export function buildActivityView(
  data: WireActivity | undefined,
  opts: ActivityViewOptions,
  now: Date,
  timeZone?: string,
): ActivityView {
  const events = Array.isArray(data?.events) ? data.events : [];
  const todayKey = zonedDayKey(now.getTime(), timeZone);
  const nowIso = now.toISOString();

  const sessionRows = pairPlayerSessions(events, nowIso, {
    foldSessions: opts.foldSessions,
    timeZone,
  });
  const otherRows = events
    .map((ev, idx) => ({ ev, idx }))
    .filter(({ ev }) => ev.type !== 'player_join' && ev.type !== 'player_leave' && ev.type !== 'config_resaved')
    .map(({ ev, idx }) => buildRowFromEvent(ev, idx, timeZone));

  const allRows = [...sessionRows, ...otherRows].sort(compareRowsDesc);

  const playerSet = new Set<string>();
  for (const r of allRows) {
    if (r.who) playerSet.add(r.who);
  }
  const playersList = [...playerSet].sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));

  const q = opts.query.trim().toLowerCase();
  const whoFilter = opts.player.trim();
  const dayFilter = opts.dayKey?.trim() || null;

  const matchesNonKindFilters = (r: ActivityRow): boolean => {
    if (whoFilter && r.who !== whoFilter) return false;
    if (dayFilter && r.dayKey !== dayFilter) return false;
    if (q && !rowMatchesQuery(r, q)) return false;
    return true;
  };

  const preKindRows = allRows.filter(matchesNonKindFilters);

  const kindCounts = emptyKindCounts();
  for (const r of preKindRows) kindCounts[r.kind] += 1;
  const kindToggles: KindToggle[] = ACTIVITY_KIND_ORDER.map((kind) => ({
    kind,
    label: KIND_META[kind].label,
    tag: KIND_META[kind].tag,
    count: kindCounts[kind],
    checked: Boolean(opts.selectedKinds[kind]),
    fill: KIND_META[kind].fill,
    borderColor: KIND_META[kind].borderColor,
  }));

  const anyKindSelected = ACTIVITY_KIND_ORDER.some((k) => Boolean(opts.selectedKinds[k]));

  // Daily bars (oldest-first for 7d or 30d, empty for 24h), filtered by player/query and selectedKinds.
  const nDays = opts.range === '7d' ? 7 : opts.range === '30d' ? 30 : 0;
  const dailyBars: DailyBar[] = [];
  if (nDays > 0) {
    const byDay = new Map<string, Record<ActivityKind, number>>();
    for (const r of allRows) {
      if (whoFilter && r.who !== whoFilter) continue;
      if (r.dayKey === 'unknown') continue;
      let bucket = byDay.get(r.dayKey);
      if (!bucket) {
        bucket = emptyKindCounts();
        byDay.set(r.dayKey, bucket);
      }
      bucket[r.kind] += 1;
    }
    const todayUtc = dayEpochFromKey(todayKey);
    for (let offset = nDays - 1; offset >= 0; offset--) {
      const utc = todayUtc - offset * 86_400_000;
      const dt = new Date(utc);
      const dayKey = `${dt.getUTCFullYear()}-${String(dt.getUTCMonth() + 1).padStart(2, '0')}-${String(dt.getUTCDate()).padStart(2, '0')}`;
      const counts = byDay.get(dayKey) ?? emptyKindCounts();
      const { label, fullLabel } = formatAxisLabel(dayKey, opts.range);
      let total = 0;
      for (const k of ACTIVITY_KIND_ORDER) {
        if (opts.selectedKinds[k]) total += counts[k];
      }
      dailyBars.push({
        dayKey,
        label,
        fullLabel,
        total,
        ...counts,
      });
    }
  }

  // Group preKindRows by dayKey, newest day first, Time unknown last.
  const dayMap = new Map<string, ActivityRow[]>();
  for (const r of preKindRows) {
    const list = dayMap.get(r.dayKey);
    if (list) list.push(r);
    else dayMap.set(r.dayKey, [r]);
  }
  const dayKeys = [...dayMap.keys()].sort((a, b) => {
    if (a === 'unknown' && b === 'unknown') return 0;
    if (a === 'unknown') return 1;
    if (b === 'unknown') return -1;
    return b.localeCompare(a);
  });

  const days: ActivityDayBucket[] = dayKeys.map((dk) => {
    const items = (dayMap.get(dk) ?? []).slice().sort(compareRowsDesc);
    const totalByKind = emptyKindCounts();
    const rows: ActivityRow[] = [];
    const routineRows: ActivityRow[] = [];
    for (const item of items) {
      totalByKind[item.kind] += 1;
      if (opts.selectedKinds[item.kind]) rows.push(item);
      else routineRows.push(item);
    }
    return {
      dayKey: dk,
      label: dayLabelFor(dk, todayKey),
      name: dayNameFor(dk, todayKey),
      daysAgo: daysBefore(dk, todayKey),
      totalByKind,
      rows,
      routineRows,
      routineSummary: buildRoutineSummary(routineRows, opts.selectedKinds, opts.foldSessions),
    };
  });

  // Headline and subline over the window's unfiltered events.
  const winLabel =
    opts.range === '24h' ? 'In the last 24 hours' : opts.range === '7d' ? 'In the last 7 days' : 'In the last 30 days';
  const windowPlayers = new Set<string>();
  const foldedForCounts = opts.foldSessions
    ? sessionRows
    : pairPlayerSessions(events, nowIso, { foldSessions: true, timeZone });
  for (const r of allRows) {
    if (r.kind === 'players' && r.who) windowPlayers.add(r.who);
  }
  const nPlayers = windowPlayers.size;
  const nSessions = foldedForCounts.length;
  const nStarts = events.filter((e) => e.type === 'server_start').length;
  const problemRows = allRows.filter((r) => r.kind === 'crashes' || r.kind === 'problems').sort(compareRowsDesc);
  const nProblems = problemRows.length;

  const headline = `${winLabel}: ${plural(nPlayers, 'player', 'players')}, ${plural(nSessions, 'session', 'sessions')}, ${
    nStarts ? plural(nStarts, 'start', 'starts') : 'no starts'
  } and ${nProblems ? plural(nProblems, 'problem', 'problems') : 'no problems'}.`;

  const subParts: string[] = [];
  if (problemRows.length > 0) {
    const newest = problemRows[0]!;
    const whenWord =
      newest.dayKey === todayKey
        ? `today ${newest.clock}`
        : dayLabelFor(newest.dayKey, todayKey) === 'Yesterday'
          ? `yesterday ${newest.clock}`
          : `${formatShortDate(newest.dayKey)} ${newest.clock}`;
    const keepInitial = /[A-Z0-9]/.test(newest.title.charAt(1));
    const lowered = keepInitial ? newest.title : newest.title.charAt(0).toLowerCase() + newest.title.slice(1);
    subParts.push(`Newest problem: ${lowered}, ${whenWord}.`);
  }
  const outsideChanges = allRows.filter(
    (r) => r.kind === 'changes' && r.note === 'found by folder scan',
  );
  if (outsideChanges.length > 0) {
    const first = outsideChanges[0]!;
    const sameDay = outsideChanges.every((r) => r.dayKey === first.dayKey);
    const latestDate = formatShortDate(first.dayKey);
    subParts.push(
      outsideChanges.length === 1
        ? `One folder change on ${latestDate} happened outside WatchTower.`
        : sameDay
          ? `${outsideChanges.length} folder changes on ${latestDate} happened outside WatchTower.`
          : `${outsideChanges.length} folder changes (latest ${latestDate}) happened outside WatchTower.`,
    );
  }
  if (subParts.length === 0) {
    subParts.push(
      events.length === 0
        ? 'No activity recorded in this window.'
        : 'No crashes or lag problems recorded in this window.',
    );
  }

  return {
    headline,
    subline: subParts.join(' '),
    kindToggles,
    dailyBars,
    playersList,
    days,
    stories: buildStories(data?.incident_stories, todayKey, timeZone),
    anyKindSelected,
    hasVisibleRows: preKindRows.length > 0,
    activeDayLabel: dayFilter ? weekdayDate(dayFilter, todayKey) : undefined,
  };
}

/** Board rule: a day opens by default when filtering, for today, or for a day in the last week that has picked rows. */
export function dayOpenByDefault(day: Pick<ActivityDayBucket, 'daysAgo' | 'rows'>, filtering: boolean): boolean {
  return filtering || day.daysAgo === 0 || (day.rows.length > 0 && day.daysAgo <= 6);
}

export type DayColumnData = {
  id: string;
  label: string;
  name: string;
  parts: { id: ActivityKind; value: number; tone: BarTone }[];
};

const KIND_TONE: Record<ActivityKind, BarTone> = {
  crashes: 'act-crash',
  problems: 'act-problem',
  changes: 'act-change',
  server: 'act-server',
  players: 'act-player',
  commands: 'act-command',
  backups: 'act-backup',
};

/** Spoken lead of the Pick a day strip (DeskActivity strip.aria). */
export const STRIP_LEAD = 'Events per day of the picked types, oldest first';

/**
 * Columns for the day picker. Parts run bottom to top in the board's reversed type order
 * (backups first, crashes last, so crashes sit on top). A 30 day strip names every fifth day only.
 */
export function buildDayColumns(
  bars: DailyBar[],
  range: ActivityRange,
  selectedKinds: Record<ActivityKind, boolean>,
): DayColumnData[] {
  if (range === '24h') return [];
  const bottomUp = [...ACTIVITY_KIND_ORDER].reverse().filter((k) => selectedKinds[k]);
  return bars.map((b, i) => {
    const daysAgo = bars.length - 1 - i;
    const dom = Number(b.dayKey.slice(8, 10));
    const label = range === '7d' ? b.label : daysAgo % 5 === 0 ? String(dom) : '';
    return {
      id: b.dayKey,
      label,
      name: b.fullLabel,
      parts: bottomUp.filter((k) => b[k] > 0).map((k) => ({ id: k, value: b[k], tone: KIND_TONE[k] })),
    };
  });
}

/** DeskActivity "Only <who>'s activity" button text. */
export function onlyWhoLabel(who: string): string {
  return `Only ${who}’s activity`;
}

/** The Settings Audit log link; `panel=` is the canonical Settings param. */
export const AUDIT_HREF = hrefFor('settings', { panel: 'audit' });

/** Footer sentence before the Audit log link (DeskActivity). */
export const FOOTER_NOTE =
  'WatchTower reads this from latest.log and from scans of the mods and config folders. Commands show when the log records them. Sign-ins and changes made in the dashboard are in';
