import type { WireConfigAudit, WireOpsCache } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { NOT_REPORTED } from '../../kit/vitalFormat';
import { axisTop, changeText, columnAria, historyAria, miniAxisTop, miniChartAria, rn, sayPart, trendText } from './board';
import { median } from './usual';
import { buildWarningCards } from './warningCards';
import type { StartupWarningCards } from './warningCards';

export type StartupPhaseId =
  | 'construct'
  | 'registry_freeze'
  | 'common_setup'
  | 'datapack_load'
  | 'server_start';

export type StartupPhaseDef = {
  id: StartupPhaseId;
  defaultLabel: string;
  marker: string;
  what: string;
  color: string;
};

export const STARTUP_PHASES: readonly StartupPhaseDef[] = [
  {
    id: 'construct',
    defaultLabel: 'Mod construction',
    marker: 'ModLauncher starting',
    what: "NeoForge finds every mod jar and runs each mod's own setup code. More mods, and mods with many mixins, make this part longer.",
    color: 'var(--ph-1)',
  },
  {
    id: 'registry_freeze',
    defaultLabel: 'Registry freeze',
    marker: 'Freezing registries',
    what: "Every block, item and entity from every mod goes into the game's lists, then the lists are locked so nothing else can be added.",
    color: 'var(--ph-2)',
  },
  {
    id: 'common_setup',
    defaultLabel: 'Common setup',
    marker: 'Common setup',
    what: 'Each mod runs the setup it shares between server and client: its config files, its network messages and its links to other mods.',
    color: 'var(--ph-3)',
  },
  {
    id: 'datapack_load',
    defaultLabel: 'Datapack / loot load',
    marker: 'Loading datapacks',
    what: 'Recipes, loot tables, tags and datapacks are read and checked. A recipe file that will not parse is logged here.',
    color: 'var(--ph-4)',
  },
  {
    id: 'server_start',
    defaultLabel: 'Server start',
    marker: 'Starting Minecraft server on',
    what: 'The world opens and the spawn area is prepared. This part ends when the log prints Done.',
    color: 'var(--ph-5)',
  },
] as const;

const PHASE_ALIASES: Record<string, StartupPhaseId> = {
  construct: 'construct',
  mod_construct: 'construct',
  mod_init: 'construct',
  registry_freeze: 'registry_freeze',
  registry: 'registry_freeze',
  common_setup: 'common_setup',
  datapack_load: 'datapack_load',
  datapack: 'datapack_load',
  datapack_loot: 'datapack_load',
  server_start: 'server_start',
  world_load: 'server_start',
};

const PHASE_BY_ID = new Map<StartupPhaseId, StartupPhaseDef>(STARTUP_PHASES.map((p) => [p.id, p]));
const UNCLEAN_STOP_TYPES = new Set(['abnormal_stop', 'crash_report', 'oom', 'kernel_oom', 'reboot']);
const SAME_BOOT_MS = 120_000;
const BOOT_HISTORY_CAP = 12;

export type LastStopInfo = {
  kind: 'clean' | 'unclean' | 'unknown';
  detail: string;
  when?: string;
};

export type StartupKpi = {
  id: 'start' | 'usual' | 'change' | 'status';
  label: string;
  value: string;
  unit: string;
  note: string;
  tone: 'neutral' | 'needs' | 'serious' | 'good';
};

export type StartupErrorRow = {
  modId: string;
  kind: string;
  blocking: boolean;
  title: string;
  detail: string;
};

export type StartupWarningRow = {
  id: string;
  title: string;
  modId: string | null;
  detail: string;
  count: number | null;
  countText: string;
  sample: string | null;
  href: string;
};

export type StartupBootSummary = {
  index: number;
  shortLabel: string;
  fullDateLabel: string;
  doneAtClock: string;
  totalSec: number;
  status: string;
  isSelected: boolean;
};

export type StartupPhaseSegment = {
  id: StartupPhaseId;
  label: string;
  sec: number;
  secText: string;
  sharePct: number;
  isSelected: boolean;
  ariaLabel: string;
};

export type SelectedPartDossier = {
  id: StartupPhaseId;
  label: string;
  rankLabel: string;
  secText: string;
  shareText: string;
  windowText: string;
  what: string;
  markerNote: string;
  stats: Array<{ label: string; value: string; note: string }>;
  usualSec: number | null;
  /** DeskStartup: the sentence under the one part chart. */
  trend: string;
  chartTitle: string;
  chart: {
    top: number;
    labels: [string, string, string];
    /** One bar per start; the label is set only on the first, the last and the picked start. */
    bars: Array<{ label: string; heightPct: number; picked: boolean }>;
    usualPct: number | null;
    aria: string;
  };
  logLabel: string;
  logHref: string;
};

export type HistoryColumn = {
  index: number;
  dayText: string;
  subText: string;
  totalText: string;
  heightPct: number;
  /** `picked` lights the part the owner chose; every other part is drawn in the one quiet fill. */
  parts: Array<{ id: StartupPhaseId; sec: number; picked: boolean }>;
  aria: string;
  isSelected: boolean;
};

export type StartupView = {
  hasData: boolean;
  status: string;
  statusLabel: string;
  statusTone: 'good' | 'needs' | 'serious' | 'neutral';
  isLatest: boolean;
  activeBootIndex: number;
  latestBootIndex: number;
  bootCount: number;
  headline: string;
  subline: string;
  whenNote: string;
  kpis: StartupKpi[];
  lastStop: LastStopInfo;
  errors: StartupErrorRow[];
  configLaunchAudit: { status: string; label: string; href: string } | null;
  modernFixNote: string | null;
  doneNote: string | null;
  historyChart: {
    hasHistory: boolean;
    heading: string;
    columns: HistoryColumn[];
    axis: { top: number; labels: [string, string, string] };
    /** The usual start as a percent of the axis, for the dashed line. */
    usualPct: number | null;
    usualKey: string | null;
    series: Array<{ key: StartupPhaseId; label: string; picked: boolean }>;
    table: { caption: string; heads: string[]; rows: string[][] };
    usualTotalSec: number | null;
    ariaLabel: string;
  };
  breakdown: {
    title: string;
    totalSec: number | null;
    startClockLabel: string;
    doneClockLabel: string;
    segments: StartupPhaseSegment[];
    selectedPart: SelectedPartDossier | null;
  };
  showLastStop: boolean;
  showConfigAudit: boolean;
  warnings: {
    showRows: boolean;
    /** Warning lines logged during the latest start. 0 for an older start, which keeps no warning lines. */
    total: number;
    countSummary: string;
    emptyMessage: string;
    /** Under the list: "No mod failed to load." when the profile sent no mod error. */
    footer: string | null;
    rows: StartupWarningRow[];
    /** B2: per-mod cards, the top line, and the fallback for a server that sends no per-mod totals. */
    cards: StartupWarningCards;
    /** Mods the server counted warnings for; null when it sent no per-mod totals. */
    modCount: number | null;
  };
};

type RawStartupProfile = NonNullable<WireOpsCache['startup_profile']>;

type NormalizedBoot = {
  doneAt: string | null;
  totalSec: number;
  status: string;
  phaseSecs: Partial<Record<StartupPhaseId, number>>;
  phaseLabels: Partial<Record<StartupPhaseId, string>>;
};

function canonicalPhaseId(raw: unknown): StartupPhaseId | null {
  if (typeof raw !== 'string') return null;
  return PHASE_ALIASES[raw.trim().toLowerCase()] ?? null;
}

function round1(n: number): number {
  const r = Math.round(n * 10) / 10;
  return r === 0 ? 0 : r;
}

function fmt1(n: number): string {
  return round1(n).toFixed(1);
}

function plural1(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`;
}

function fmtSec(n: number): string {
  return `${fmt1(n)} s`;
}

function finiteNonNeg(v: unknown): number | null {
  if (typeof v !== 'number' || !Number.isFinite(v) || v < 0) return null;
  return v;
}

function sanePhaseSec(raw: unknown, budget: number | null): number | null {
  const n = finiteNonNeg(raw);
  if (n === null) return null;
  if (budget !== null && budget > 0 && n > budget * 2) return null;
  return n;
}

function zonedFormat(ms: number, timeZone: string | undefined, opts: Intl.DateTimeFormatOptions): string {
  try {
    return new Intl.DateTimeFormat('en-GB', { ...opts, timeZone }).format(ms);
  } catch {
    return new Intl.DateTimeFormat('en-GB', opts).format(ms);
  }
}

function formatDayKey(ms: number, timeZone: string | undefined): string {
  return zonedFormat(ms, timeZone, { year: 'numeric', month: '2-digit', day: '2-digit' });
}

function formatShortDate(ms: number, timeZone: string | undefined): string {
  return zonedFormat(ms, timeZone, { day: 'numeric', month: 'short' });
}

function formatFullDate(ms: number, timeZone: string | undefined): string {
  return zonedFormat(ms, timeZone, { weekday: 'short', day: 'numeric', month: 'short' });
}

function formatLongDate(ms: number, timeZone: string | undefined): string {
  return zonedFormat(ms, timeZone, { weekday: 'long', day: 'numeric', month: 'short' });
}

function formatHm(ms: number, timeZone: string | undefined): string {
  return zonedFormat(ms, timeZone, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
}

function formatHms(ms: number, timeZone: string | undefined): string {
  // The board rounds a clock to the nearest second, Intl cuts it off.
  return zonedFormat(Math.round(ms / 1000) * 1000, timeZone, { hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' });
}

function formatWeekdayDay(ms: number, timeZone: string | undefined): string {
  return zonedFormat(ms, timeZone, { weekday: 'short', day: 'numeric' });
}

function bootStartMs(doneAt?: string | null, totalSec?: number | null): number | null {
  if (!doneAt) return null;
  const done = Date.parse(doneAt);
  if (!Number.isFinite(done)) return null;
  const sec = typeof totalSec === 'number' && Number.isFinite(totalSec) && totalSec >= 0 ? totalSec : 0;
  return done - sec * 1000;
}

export function lastStopBeforeBoot(
  ops?: WireOpsCache | null,
  bootDoneAt?: string | null,
  totalSec?: number | null,
): LastStopInfo {
  const profile = ops?.startup_profile;
  // Java writes the server_start event at the Done line (LogScanner.java:485-494), so it is matched
  // against the boot's done time, not its start (a 142 s boot would never sit inside SAME_BOOT_MS).
  const start = bootStartMs(bootDoneAt ?? profile?.done_at, 0);
  if (start === null) {
    return { kind: 'unknown', detail: 'Previous stop is not reported.' };
  }
  const rawEvents = ops?.activity?.events;
  if (!Array.isArray(rawEvents) || rawEvents.length === 0) {
    return { kind: 'unknown', detail: 'Previous stop is not in the recent activity feed.' };
  }
  const events = rawEvents
    .map((e) => ({ e, ms: Date.parse(e?.time ?? '') }))
    .filter((x) => Number.isFinite(x.ms))
    .sort((a, b) => b.ms - a.ms);

  const startIdx = events.findIndex((x) => x.e.type === 'server_start');
  if (startIdx < 0) {
    return { kind: 'unknown', detail: 'Previous stop is not in the recent activity feed.' };
  }
  if (Math.abs(events[startIdx]!.ms - start) > SAME_BOOT_MS) {
    return { kind: 'unknown', detail: 'Previous stop is not in the recent activity feed.' };
  }
  for (const item of events.slice(startIdx + 1)) {
    const type = item.e.type;
    if (type === 'server_start') break;
    if (type === 'clean_stop') {
      return {
        kind: 'clean',
        detail: item.e.detail?.trim() || 'Previous server run stopped cleanly.',
        when: item.e.time,
      };
    }
    if (UNCLEAN_STOP_TYPES.has(type)) {
      return {
        kind: 'unclean',
        detail: item.e.detail?.trim() || 'Previous server run ended unexpectedly.',
        when: item.e.time,
      };
    }
  }
  return { kind: 'unknown', detail: 'Previous stop is not in the recent activity feed.' };
}

function statusWord(status: string): string {
  const s = status.trim().toLowerCase();
  if (s === 'ok' || s === 'healthy') return 'Clean';
  if (s === 'warnings' || s === 'warning') return 'Warnings';
  if (s === 'failed' || s === 'error') return 'Failed';
  return 'Unknown';
}

function statusToneFor(status: string, hasBlockingError: boolean): 'good' | 'needs' | 'serious' | 'neutral' {
  if (hasBlockingError) return 'serious';
  const s = status.trim().toLowerCase();
  if (s === 'ok' || s === 'healthy') return 'good';
  if (s === 'failed' || s === 'error') return 'serious';
  if (s === 'warnings' || s === 'warning') return 'needs';
  return 'neutral';
}

function rankText(rankIdx: number, total: number): string {
  if (total === 5) {
    const names = ['Longest of 5', '2nd longest of 5', '3rd longest of 5', '4th longest of 5', 'Shortest of 5'];
    return names[rankIdx] ?? `${rankIdx + 1} of 5`;
  }
  return `${rankIdx + 1} of ${total}`;
}

function extractPhases(
  rawPhases: RawStartupProfile['phases'] | undefined,
  budget: number | null,
): {
  phaseSecs: Partial<Record<StartupPhaseId, number>>;
  phaseLabels: Partial<Record<StartupPhaseId, string>>;
} {
  const phaseSecs: Partial<Record<StartupPhaseId, number>> = {};
  const phaseLabels: Partial<Record<StartupPhaseId, string>> = {};
  if (!Array.isArray(rawPhases)) return { phaseSecs, phaseLabels };
  for (const ph of rawPhases) {
    const id = canonicalPhaseId(ph?.id ?? ph?.label);
    if (!id) continue;
    const sec = sanePhaseSec(ph?.sec, budget);
    if (sec === null) continue;
    phaseSecs[id] = round1(sec);
    if (typeof ph?.label === 'string' && ph.label.trim()) {
      phaseLabels[id] = ph.label.trim();
    }
  }
  return { phaseSecs, phaseLabels };
}

function pickProfile(ops?: WireOpsCache | null): RawStartupProfile | null {
  const fromOps = ops?.startup_profile;
  if (fromOps && typeof fromOps === 'object' && Object.keys(fromOps).length > 0) {
    return fromOps;
  }
  return null;
}

function normalizeBoots(profile: RawStartupProfile | null): NormalizedBoot[] {
  if (!profile) return [];
  const topTotal = finiteNonNeg(profile.total_sec);
  const topWall = finiteNonNeg(profile.wall_clock_sec);
  const topVanilla = finiteNonNeg(profile.vanilla_done_sec);
  const topBudget = topWall ?? topVanilla ?? topTotal;
  const topPhases = extractPhases(profile.phases, topBudget);

  const rawHistory = Array.isArray(profile.boot_history) ? profile.boot_history : [];
  const parsedHistory: NormalizedBoot[] = [];
  for (const entry of rawHistory.slice(-BOOT_HISTORY_CAP)) {
    const total = finiteNonNeg(entry?.total_sec);
    if (total === null) continue;
    const { phaseSecs, phaseLabels } = extractPhases(entry?.phases, total);
    parsedHistory.push({
      doneAt: typeof entry?.done_at === 'string' && entry.done_at.trim() ? entry.done_at.trim() : null,
      totalSec: round1(total),
      status: typeof entry?.status === 'string' && entry.status.trim() ? entry.status.trim() : 'unknown',
      phaseSecs,
      phaseLabels,
    });
  }

  if (parsedHistory.length > 0) {
    const last = parsedHistory[parsedHistory.length - 1]!;
    if (Object.keys(last.phaseSecs).length === 0 && Object.keys(topPhases.phaseSecs).length > 0) {
      last.phaseSecs = { ...topPhases.phaseSecs };
      last.phaseLabels = { ...topPhases.phaseLabels };
    }
    return parsedHistory;
  }

  if (topTotal !== null) {
    const rows: NormalizedBoot[] = [];
    const delta = profile.compare_to_last_boot?.delta_sec;
    if (typeof delta === 'number' && Number.isFinite(delta)) {
      const prev = round1(topTotal - delta);
      if (prev >= 0) {
        rows.push({
          doneAt: null,
          totalSec: prev,
          status: 'unknown',
          phaseSecs: {},
          phaseLabels: {},
        });
      }
    }
    rows.push({
      doneAt: typeof profile.done_at === 'string' && profile.done_at.trim() ? profile.done_at.trim() : null,
      totalSec: round1(topTotal),
      status: typeof profile.status === 'string' && profile.status.trim() ? profile.status.trim() : 'unknown',
      phaseSecs: topPhases.phaseSecs,
      phaseLabels: topPhases.phaseLabels,
    });
    return rows;
  }

  return [];
}

function resolveWarningHref(rawLink: unknown): string {
  if (rawLink === 'mods') return hrefFor('mods');
  if (rawLink === 'configs') return hrefFor('insights', { view: 'configs' });
  return hrefFor('logs');
}

function humanAuditStatus(status: string): string {
  const s = status.trim().toLowerCase();
  if (s === 'fine' || s === 'ok') return 'Fine';
  if (s === 'consider' || s === 'warn' || s === 'warnings') return 'Worth checking';
  if (s === 'missing') return 'Missing config';
  return status.replace(/_/g, ' ');
}

export function buildStartupView(
  input: {
    ops?: WireOpsCache;
    configAudit?: WireConfigAudit;
    selectedBootIndex?: number;
    selectedPhaseId?: string;
  },
  timeZone?: string,
): StartupView {
  const profile = pickProfile(input.ops);
  const boots = normalizeBoots(profile);
  const bootCount = boots.length;
  const latestBootIndex = Math.max(0, bootCount - 1);
  const hasExplicitIndex =
    typeof input.selectedBootIndex === 'number' &&
    Number.isInteger(input.selectedBootIndex) &&
    input.selectedBootIndex >= 0 &&
    input.selectedBootIndex < bootCount;
  const activeBootIndex = hasExplicitIndex ? input.selectedBootIndex! : latestBootIndex;
  const isLatest = bootCount === 0 || activeBootIndex === latestBootIndex;
  const selectedBoot = bootCount > 0 ? boots[activeBootIndex]! : null;

  const rawErrors = Array.isArray(profile?.errors) ? profile!.errors! : [];
  const errors: StartupErrorRow[] = rawErrors.map((e) => ({
    modId: typeof e?.mod_id === 'string' && e.mod_id.trim() ? e.mod_id.trim() : 'unknown',
    kind: typeof e?.kind === 'string' ? e.kind.trim() : '',
    blocking: e?.blocking === true,
    title: typeof e?.title === 'string' && e.title.trim() ? e.title.trim() : 'Mod error during start',
    detail: typeof e?.detail === 'string' ? e.detail.trim() : '',
  }));
  const hasBlockingError = errors.some((e) => e.blocking);

  const rawWarnings = Array.isArray(profile?.warnings) ? profile!.warnings! : [];
  const warningRows: StartupWarningRow[] = rawWarnings.map((w, idx) => {
    const sample = typeof w?.sample === 'string' && w.sample.trim() ? w.sample.trim() : null;
    const count =
      typeof w?.count === 'number' && Number.isFinite(w.count) && w.count > 0
        ? Math.round(w.count)
        : sample
          ? 1
          : null;
    return {
      id: typeof w?.id === 'string' && w.id.trim() ? w.id.trim() : `warning-${idx}`,
      title: typeof w?.title === 'string' && w.title.trim() ? w.title.trim() : 'Startup warning',
      modId: typeof w?.mod_id === 'string' && w.mod_id.trim() ? w.mod_id.trim() : null,
      detail: typeof w?.detail === 'string' ? w.detail.trim() : '',
      count,
      countText: count !== null ? `${count} ${count === 1 ? 'time' : 'times'}` : '',
      sample,
      href: resolveWarningHref(w?.link),
    };
  });

  const rawWarningEvents = finiteNonNeg(profile?.warning_event_count);
  const warningEventCount = Math.max(
    rawWarningEvents !== null ? Math.round(rawWarningEvents) : 0,
    warningRows.reduce((sum, w) => sum + (w.count ?? 1), 0),
  );

  // "Kinds" counts distinct warning kinds, not sample lines: the server keeps up to 24 lines of one kind.
  const kindCount = new Set(warningRows.map((w) => w.id)).size;
  const rawModCount = finiteNonNeg(profile?.warning_mod_count);
  const listedMods = Array.isArray(profile?.warning_mods) ? profile!.warning_mods!.length : 0;
  const warningModCount = Math.max(rawModCount !== null ? Math.round(rawModCount) : 0, listedMods) || null;
  const warningSpread = warningModCount !== null ? plural1(warningModCount, 'mod', 'mods') : plural1(kindCount, 'kind', 'kinds');
  const warningCards = buildWarningCards({
    profile,
    modLog: input.ops?.mod_log_errors,
    events: warningEventCount,
    samples: warningRows.map((w) => w.sample).filter((s): s is string => Boolean(s)),
  });

  const status = selectedBoot?.status ?? (typeof profile?.status === 'string' && profile.status ? profile.status : 'unknown');
  const statusLabel = statusWord(status);
  const statusTone = statusToneFor(status, isLatest && hasBlockingError);

  const dayCounts = new Map<string, number>();
  for (const b of boots) {
    const ms = b.doneAt ? Date.parse(b.doneAt) : NaN;
    if (Number.isFinite(ms)) {
      const dk = formatDayKey(ms, timeZone);
      dayCounts.set(dk, (dayCounts.get(dk) ?? 0) + 1);
    }
  }

  const bootSummaries: StartupBootSummary[] = boots.map((b, idx) => {
    const ms = b.doneAt ? Date.parse(b.doneAt) : NaN;
    const valid = Number.isFinite(ms);
    const dk = valid ? formatDayKey(ms, timeZone) : '';
    const dupDay = valid && (dayCounts.get(dk) ?? 0) > 1;
    const shortDate = valid ? formatShortDate(ms, timeZone) : `Boot ${idx + 1}`;
    const clock = valid ? formatHm(ms, timeZone) : '';
    return {
      index: idx,
      shortLabel: valid ? (dupDay ? `${shortDate} ${clock}` : shortDate) : `Boot ${idx + 1}`,
      fullDateLabel: valid ? formatFullDate(ms, timeZone) : `Boot ${idx + 1}`,
      doneAtClock: clock || NOT_REPORTED,
      totalSec: b.totalSec,
      status: b.status,
      isSelected: idx === activeBootIndex,
    };
  });

  const otherBoots = boots.filter((_, idx) => idx !== activeBootIndex);
  const usualTotalSec = median(otherBoots.map((b) => b.totalSec));

  const usualPhaseSecs: Partial<Record<StartupPhaseId, number>> = {};
  for (const def of STARTUP_PHASES) {
    const vals = otherBoots.map((b) => b.phaseSecs[def.id]).filter((v): v is number => typeof v === 'number');
    const med = median(vals);
    if (med !== null) usualPhaseSecs[def.id] = med;
  }

  // Determine active phases for the selected boot
  const activePhaseList = selectedBoot
    ? STARTUP_PHASES.filter((def) => typeof selectedBoot.phaseSecs[def.id] === 'number')
    : [];
  const phaseSum = activePhaseList.reduce((acc, def) => acc + (selectedBoot?.phaseSecs[def.id] ?? 0), 0);
  const denom = phaseSum > 0 ? phaseSum : selectedBoot?.totalSec ?? 0;

  const phaseDeltas = activePhaseList
    .map((def) => {
      const cur = selectedBoot?.phaseSecs[def.id];
      const usual = usualPhaseSecs[def.id];
      if (typeof cur !== 'number' || typeof usual !== 'number') return null;
      const label = selectedBoot?.phaseLabels[def.id] ?? def.defaultLabel;
      return { id: def.id, label, delta: round1(cur - usual) };
    })
    .filter((x): x is { id: StartupPhaseId; label: string; delta: number } => x !== null);

  const biggestDeltaPhase =
    phaseDeltas.length > 0
      ? phaseDeltas.reduce((best, cur) => (Math.abs(cur.delta) > Math.abs(best.delta) ? cur : best))
      : null;

  // Pick the part: the one asked for, else the one that moved most (DeskStartup opens on it), else the slowest.
  const requestedPhase = canonicalPhaseId(input.selectedPhaseId);
  let activePhaseId: StartupPhaseId | null =
    requestedPhase && activePhaseList.some((p) => p.id === requestedPhase) ? requestedPhase : null;
  if (!activePhaseId && biggestDeltaPhase && Math.abs(biggestDeltaPhase.delta) >= 3) {
    activePhaseId = biggestDeltaPhase.id;
  }
  if (!activePhaseId && activePhaseList.length > 0) {
    if (isLatest && Array.isArray(profile?.slowest) && profile!.slowest!.length > 0) {
      const slowId = canonicalPhaseId(profile!.slowest![0]?.phase);
      if (slowId && activePhaseList.some((p) => p.id === slowId)) activePhaseId = slowId;
    }
    if (!activePhaseId && selectedBoot) {
      activePhaseId = activePhaseList.reduce((best, cur) =>
        (selectedBoot.phaseSecs[cur.id] ?? 0) > (selectedBoot.phaseSecs[best.id] ?? 0) ? cur : best,
      ).id;
    }
  }

  const totalDelta =
    selectedBoot && usualTotalSec !== null ? round1(selectedBoot.totalSec - usualTotalSec) : null;

  // Headline and subline (honest to server data only)
  const selectedSummary = bootSummaries[activeBootIndex];
  let headline = 'No startup timing recorded yet.';
  let subline = 'WatchTower records start phases from latest.log when the server boots.';
  if (selectedBoot) {
    const doneMs = selectedBoot.doneAt ? Date.parse(selectedBoot.doneAt) : NaN;
    const bootLead = isLatest
      ? 'The last start took '
      : `The start on ${Number.isFinite(doneMs) ? formatLongDate(doneMs, timeZone) : selectedSummary?.fullDateLabel ?? 'that boot'} took `;
    const took = `${bootLead}${rn(selectedBoot.totalSec)} s`;
    if (usualTotalSec === null) {
      headline = `${took}.`;
    } else if (totalDelta !== null && Math.abs(totalDelta) < 3) {
      headline = `${took}, about the same as the usual ${rn(usualTotalSec)} s.`;
    } else if (totalDelta !== null) {
      const dir = totalDelta > 0 ? 'over' : 'under';
      const driver =
        biggestDeltaPhase && Math.abs(biggestDeltaPhase.delta) >= 3
          ? `, mostly ${sayPart(biggestDeltaPhase.id, biggestDeltaPhase.label)}.`
          : '.';
      headline = `${took}, ${rn(Math.abs(totalDelta))} s ${dir} the usual ${rn(usualTotalSec)} s${driver}`;
    }

    if (isLatest) {
      const parts: string[] = [];
      if (biggestDeltaPhase && Math.abs(biggestDeltaPhase.delta) >= 3) {
        parts.push(
          `${biggestDeltaPhase.label} ran ${fmt1(Math.abs(biggestDeltaPhase.delta))} s ${biggestDeltaPhase.delta > 0 ? 'over' : 'under'} its usual.`,
        );
      }
      if (hasBlockingError) {
        const count = errors.filter((e) => e.blocking).length;
        parts.push(`${count} blocking mod ${count === 1 ? 'error' : 'errors'} affected startup.`);
      } else if (warningEventCount > 0) {
        parts.push(
          `${warningEventCount.toLocaleString('en-GB')} ${warningEventCount === 1 ? 'warning' : 'warnings'} logged across ${warningSpread}, and no mod failed to load.`,
        );
      } else {
        parts.push('No warnings or mod errors were logged during this start.');
      }
      const others = phaseDeltas.filter((p) => p.id !== biggestDeltaPhase?.id);
      if (
        biggestDeltaPhase &&
        Math.abs(biggestDeltaPhase.delta) >= 3 &&
        others.length > 0 &&
        others.every((p) => Math.abs(p.delta) < 1)
      ) {
        parts.push('Every other part is within a second of usual.');
      }
      subline = parts.join(' ');
    } else {
      const stateText =
        selectedBoot.status === 'warnings'
          ? 'This start logged warnings.'
          : selectedBoot.status === 'failed'
            ? 'This start failed.'
            : 'This start was clean.';
      subline = `${stateText} Pick another start in the chart below, or go back to the latest.`;
    }
  }

  // 4 KPIs
  const same = totalDelta !== null && Math.abs(totalDelta) < 1;
  const changeKpiValue =
    totalDelta === null ? NOT_REPORTED : same ? 'same' : `${totalDelta > 0 ? '+' : '−'}${fmt1(Math.abs(totalDelta))}`;
  const changeKpiUnit = totalDelta !== null && !same ? 's' : '';
  const kpis: StartupKpi[] = selectedBoot
    ? [
        {
          id: 'start',
          label: isLatest ? 'Last start' : 'This start',
          value: fmt1(selectedBoot.totalSec),
          unit: 's',
          note: selectedBoot.doneAt
            ? `Done at ${selectedSummary?.doneAtClock}, ${selectedSummary?.fullDateLabel}`
            : 'Done time not reported',
          tone: 'neutral',
        },
        {
          id: 'usual',
          label: 'Usual',
          value: usualTotalSec !== null ? fmt1(usualTotalSec) : NOT_REPORTED,
          unit: usualTotalSec !== null ? 's' : '',
          note:
            otherBoots.length > 0
              ? `Middle value of the other ${otherBoots.length} ${otherBoots.length === 1 ? 'start' : 'starts'}`
              : 'Needs at least 2 starts',
          tone: 'neutral',
        },
        {
          id: 'change',
          label: 'Change',
          value: changeKpiValue,
          unit: changeKpiUnit,
          note:
            biggestDeltaPhase && Math.abs(biggestDeltaPhase.delta) >= 3
              ? `Mostly ${biggestDeltaPhase.label.toLowerCase()}`
              : usualTotalSec !== null
                ? 'No single part stands out'
                : 'No baseline start yet',
          tone: totalDelta !== null && totalDelta >= 3 ? 'needs' : 'neutral',
        },
        isLatest
          ? {
              id: 'status',
              label: 'Warnings',
              value: warningEventCount.toLocaleString('en-GB'),
              unit: '',
              note: `${warningSpread}, ${errors.length} mod ${errors.length === 1 ? 'error' : 'errors'}`,
              tone: hasBlockingError ? 'serious' : warningEventCount > 0 ? 'needs' : 'good',
            }
          : {
              id: 'status',
              label: 'Ended as',
              value: statusLabel,
              unit: '',
              note: 'Warning lines kept for the latest start only',
              tone: selectedBoot.status === 'failed' ? 'serious' : selectedBoot.status === 'warnings' ? 'needs' : 'neutral',
            },
      ]
    : [
        { id: 'start', label: 'Last start', value: NOT_REPORTED, unit: '', note: 'No boot timing yet', tone: 'neutral' },
        { id: 'usual', label: 'Usual', value: NOT_REPORTED, unit: '', note: 'Needs at least 2 starts', tone: 'neutral' },
        { id: 'change', label: 'Change', value: NOT_REPORTED, unit: '', note: 'No baseline start yet', tone: 'neutral' },
        { id: 'status', label: 'Warnings', value: warningEventCount.toLocaleString('en-GB'), unit: '', note: `${errors.length} mod ${errors.length === 1 ? 'error' : 'errors'}`, tone: hasBlockingError ? 'serious' : 'neutral' },
      ];

  // Breakdown segments
  const segments: StartupPhaseSegment[] = activePhaseList.map((def) => {
    const sec = selectedBoot!.phaseSecs[def.id] ?? 0;
    const label = selectedBoot!.phaseLabels[def.id] ?? def.defaultLabel;
    const sharePct = denom > 0 ? Math.round((sec / denom) * 100) : 0;
    return {
      id: def.id,
      label,
      sec,
      secText: fmtSec(sec),
      sharePct,
      isSelected: def.id === activePhaseId,
      ariaLabel: `${label}, ${fmt1(sec)} seconds, ${sharePct} percent of the start`,
    };
  });

  // Selected part dossier
  const usualSecOf = (id: StartupPhaseId) => usualPhaseSecs[id] ?? null;
  const labelOfBoot = (idx: number) => bootSummaries[idx]!.fullDateLabel;
  let selectedPart: SelectedPartDossier | null = null;
  if (selectedBoot && activePhaseId) {
    const def = PHASE_BY_ID.get(activePhaseId)!;
    const label = selectedBoot.phaseLabels[activePhaseId] ?? def.defaultLabel;
    const sec = selectedBoot.phaseSecs[activePhaseId] ?? 0;
    const sharePct = denom > 0 ? Math.round((sec / denom) * 100) : 0;
    const rankedIds = [...activePhaseList]
      .sort((a, b) => (selectedBoot.phaseSecs[b.id] ?? 0) - (selectedBoot.phaseSecs[a.id] ?? 0))
      .map((p) => p.id);
    const rankIdx = Math.max(0, rankedIds.indexOf(activePhaseId));

    let offsetSec = 0;
    for (const p of activePhaseList) {
      if (p.id === activePhaseId) break;
      offsetSec += selectedBoot.phaseSecs[p.id] ?? 0;
    }
    const bootStart = bootStartMs(selectedBoot.doneAt, selectedBoot.totalSec);
    const windowText =
      bootStart !== null
        ? `Ran ${formatHms(bootStart + offsetSec * 1000, timeZone)} to ${formatHms(bootStart + (offsetSec + sec) * 1000, timeZone)}, from ${fmtSec(offsetSec)} to ${fmtSec(offsetSec + sec)} into the start.`
        : `From ${fmtSec(offsetSec)} to ${fmtSec(offsetSec + sec)} into the start.`;
    const logLabel =
      bootStart !== null ? `Open the log at ${formatHms(bootStart + offsetSec * 1000, timeZone)}` : 'Open the log';

    const usualSec = usualSecOf(activePhaseId);
    const deltaSec = usualSec !== null ? round1(sec - usualSec) : null;

    const phaseSamples = boots
      .map((b, idx) => {
        const val = b.phaseSecs[activePhaseId];
        return typeof val === 'number' ? { idx, val, label: labelOfBoot(idx) } : null;
      })
      .filter((x): x is { idx: number; val: number; label: string } => x !== null);

    const fastest = phaseSamples.length
      ? phaseSamples.reduce((best, cur) => (cur.val < best.val ? cur : best))
      : null;
    const slowest = phaseSamples.length
      ? phaseSamples.reduce((best, cur) => (cur.val > best.val ? cur : best))
      : null;

    const values = boots.map((b) => (typeof b.phaseSecs[activePhaseId] === 'number' ? b.phaseSecs[activePhaseId]! : null));
    const top = miniAxisTop(Math.max(0, ...phaseSamples.map((x) => x.val)));
    const lastIdx = boots.length - 1;
    const bars = values.map((v, idx) => ({
      label: idx === 0 || idx === lastIdx || idx === activeBootIndex ? labelOfBoot(idx) : '',
      heightPct: v === null ? 0 : Math.min(100, (v / top) * 100),
      picked: idx === activeBootIndex,
    }));

    selectedPart = {
      id: activePhaseId,
      label,
      rankLabel: rankText(rankIdx, activePhaseList.length),
      secText: fmtSec(sec),
      shareText: `${sharePct}% of this start`,
      windowText,
      what: def.what,
      markerNote: `WatchTower spots this part by the first log line with \u2018${def.marker}\u2019.`,
      stats: [
        { label: isLatest ? 'Last start' : 'This start', value: fmtSec(sec), note: selectedSummary?.fullDateLabel ?? NOT_REPORTED },
        {
          label: 'Usual',
          value: usualSec !== null ? fmtSec(usualSec) : NOT_REPORTED,
          note: deltaSec !== null ? `${changeText(deltaSec)} now` : 'No baseline yet',
        },
        {
          label: 'Fastest',
          value: fastest ? fmtSec(fastest.val) : NOT_REPORTED,
          note: fastest ? fastest.label : NOT_REPORTED,
        },
        {
          label: 'Slowest',
          value: slowest ? fmtSec(slowest.val) : NOT_REPORTED,
          note: slowest ? slowest.label : NOT_REPORTED,
        },
      ],
      usualSec,
      trend: trendText({ values, labels: bootSummaries.map((b) => b.fullDateLabel), active: activeBootIndex, usual: usualSec }),
      chartTitle: `${label}, last ${boots.length} ${boots.length === 1 ? 'start' : 'starts'}`,
      chart: {
        top,
        labels: [String(top), String(top / 2), '0'],
        bars,
        usualPct: usualSec !== null ? Math.min(100, (usualSec / top) * 100) : null,
        aria: miniChartAria(
          label,
          phaseSamples.map((x) => ({ label: x.label, sec: x.val })),
          usualSec,
        ),
      },
      logLabel,
      logHref: hrefFor('logs'),
    };
  }

  // History columns: one stacked column per start, drawn on a 50 s axis.
  const usedPhases = STARTUP_PHASES.filter((def) => boots.some((b) => typeof b.phaseSecs[def.id] === 'number'));
  const axisMax = axisTop(Math.max(0, ...boots.map((b) => b.totalSec)));
  const pickedLabel = activePhaseId
    ? (selectedBoot?.phaseLabels[activePhaseId] ?? PHASE_BY_ID.get(activePhaseId)!.defaultLabel)
    : null;
  const endingWord = (status: string): string => {
    const st = status.trim().toLowerCase();
    if (st === 'warnings' || st === 'warning') return 'warnings';
    if (st === 'failed' || st === 'error') return 'failed';
    if (st === 'ok' || st === 'healthy') return 'clean';
    return '';
  };
  const columns: HistoryColumn[] = boots.map((b, idx) => {
    const ms = b.doneAt ? Date.parse(b.doneAt) : NaN;
    const valid = Number.isFinite(ms);
    const dupDay = valid && (dayCounts.get(formatDayKey(ms, timeZone)) ?? 0) > 1;
    const day = valid ? `${formatWeekdayDay(ms, timeZone)}${dupDay ? ` ${formatHm(ms, timeZone)}` : ''}` : `Boot ${idx + 1}`;
    const phaseSec = activePhaseId ? b.phaseSecs[activePhaseId] : undefined;
    return {
      index: idx,
      dayText: day,
      subText: endingWord(b.status),
      totalText: fmt1(b.totalSec),
      heightPct: Math.min(100, (b.totalSec / axisMax) * 100),
      parts: usedPhases
        .map((def) => ({
          id: def.id,
          sec: b.phaseSecs[def.id] ?? 0,
          picked: def.id === activePhaseId,
        }))
        .filter((p) => p.sec > 0),
      aria: columnAria({
        label: bootSummaries[idx]!.fullDateLabel,
        doneClock: valid ? bootSummaries[idx]!.doneAtClock : '',
        total: b.totalSec,
        status: b.status,
        partLabel: typeof phaseSec === 'number' ? pickedLabel : null,
        partSec: typeof phaseSec === 'number' ? phaseSec : null,
      }),
      isSelected: idx === activeBootIndex,
    };
  });
  const historySeries = usedPhases.map((def) => ({
    key: def.id,
    label: selectedBoot?.phaseLabels[def.id] ?? def.defaultLabel,
    picked: def.id === activePhaseId,
  }));
  const historyTable = {
    caption: `Last ${boots.length} ${boots.length === 1 ? 'start' : 'starts'}, seconds in each part`,
    heads: ['Start', ...historySeries.map((x) => x.label), 'Total'],
    rows: boots.map((b, idx) => [
      bootSummaries[idx]!.fullDateLabel,
      ...usedPhases.map((def) => (typeof b.phaseSecs[def.id] === 'number' ? fmtSec(b.phaseSecs[def.id]!) : NOT_REPORTED)),
      fmtSec(b.totalSec),
    ]),
  };

  // Done / ModernFix notes (latest boot only)
  const vanillaDoneSec = finiteNonNeg(profile?.vanilla_done_sec);
  const wallClockSec = finiteNonNeg(profile?.wall_clock_sec);
  const modernFixSec = finiteNonNeg(profile?.modernfix_sec);
  let doneNote: string | null = null;
  if (isLatest && selectedBoot && vanillaDoneSec !== null) {
    const sourceLabel =
      typeof profile?.total_source === 'string' && profile.total_source.trim()
        ? profile.total_source.trim().replace(/_/g, ' ')
        : 'startup log';
    if (wallClockSec !== null && Math.abs(wallClockSec - selectedBoot.totalSec) >= 0.5) {
      doneNote = `The Minecraft Done line reports ${fmtSec(vanillaDoneSec)}. WatchTower measured ${fmtSec(selectedBoot.totalSec)} via ${sourceLabel}, and ${fmtSec(wallClockSec)} wall clock.`;
    } else if (Math.abs(selectedBoot.totalSec - vanillaDoneSec) >= 0.5) {
      doneNote = `The Minecraft Done line reports ${fmtSec(vanillaDoneSec)}. WatchTower measured ${fmtSec(selectedBoot.totalSec)} from the full startup sequence.`;
    } else {
      doneNote = `The Minecraft Done line reports ${fmtSec(vanillaDoneSec)}, matching the ${fmtSec(selectedBoot.totalSec)} measured total.`;
    }
  }
  const modernFixNote =
    isLatest && modernFixSec !== null ? `ModernFix time after Done: ${fmtSec(modernFixSec)}.` : null;

  // Config launch audit teaser from live /api/config-audit
  let configLaunchAudit: { status: string; label: string; href: string } | null = null;
  const auditStatus = input.configAudit?.status;
  if (typeof auditStatus === 'string' && auditStatus.trim() && auditStatus.trim().toLowerCase() !== 'disabled') {
    configLaunchAudit = {
      status: auditStatus.trim(),
      label: humanAuditStatus(auditStatus),
      href: hrefFor('insights', { view: 'configs' }),
    };
  }

  const selectedBootStart = selectedBoot ? bootStartMs(selectedBoot.doneAt, selectedBoot.totalSec) : null;
  const selectedBootDone = selectedBoot?.doneAt ? Date.parse(selectedBoot.doneAt) : NaN;
  const startClockLabel =
    selectedBootStart !== null ? `${formatHms(selectedBootStart, timeZone)} first log line` : 'Start';
  const doneClockLabel =
    Number.isFinite(selectedBootDone) ? `Done at ${formatHms(selectedBootDone, timeZone)}` : 'Done';

  const lastStop = lastStopBeforeBoot(input.ops, profile?.done_at, profile?.total_sec);

  const showLastStop = isLatest && lastStop.kind === 'unclean';
  const showConfigAudit = isLatest && configLaunchAudit !== null && configLaunchAudit.status.trim().toLowerCase() !== 'fine';

  return {
    hasData: Boolean(profile && (bootCount > 0 || status !== 'unknown' || warningRows.length > 0 || errors.length > 0)),
    status,
    statusLabel,
    statusTone,
    isLatest,
    activeBootIndex,
    latestBootIndex,
    bootCount,
    headline,
    subline,
    whenNote: 'measured from the first log line to Done',
    kpis,
    lastStop,
    errors,
    configLaunchAudit,
    modernFixNote,
    doneNote,
    historyChart: {
      hasHistory: boots.length > 0 && historySeries.length > 0,
      heading: boots.length === 1 ? 'Last start' : `Last ${boots.length} starts`,
      columns,
      axis: { top: axisMax, labels: [`${axisMax} s`, `${axisMax / 2} s`, '0'] },
      usualPct: usualTotalSec !== null ? Math.min(100, (usualTotalSec / axisMax) * 100) : null,
      usualKey: usualTotalSec !== null ? `Usual, ${fmtSec(usualTotalSec)}` : null,
      series: historySeries,
      table: historyTable,
      usualTotalSec,
      ariaLabel:
        boots.length > 0
          ? historyAria(
              boots.map((b, i) => ({ label: bootSummaries[i]!.fullDateLabel, total: b.totalSec })),
              pickedLabel,
            )
          : 'No startup history recorded yet.',
    },
    breakdown: {
      title: selectedBoot
        ? `Where the ${fmtSec(selectedBoot.totalSec)} went, ${selectedSummary?.fullDateLabel ?? ''}`.trim()
        : 'Where the start time went',
      totalSec: selectedBoot ? selectedBoot.totalSec : null,
      startClockLabel,
      doneClockLabel,
      segments,
      selectedPart,
    },
    showLastStop,
    showConfigAudit,
    warnings: {
      showRows: isLatest,
      total: isLatest ? warningEventCount : 0,
      countSummary: isLatest
        ? `${warningEventCount.toLocaleString('en-GB')} ${warningEventCount === 1 ? 'warning' : 'warnings'}, ${errors.length} mod ${errors.length === 1 ? 'error' : 'errors'}`
        : 'latest start only',
      emptyMessage: isLatest
        ? 'No warnings were logged during this start.'
        : `WatchTower keeps the warning lines for the latest start only. This start ended as: ${
            status === 'warnings'
              ? 'with warnings'
              : status === 'failed'
                ? 'with errors'
                : status === 'ok'
                  ? 'clean'
                  : 'with an unknown outcome'
          }.`,
      footer: isLatest && warningRows.length > 0 && errors.length === 0 ? 'No mod failed to load.' : null,
      rows: isLatest ? warningRows : [],
      cards: warningCards,
      modCount: warningModCount,
    },
  };
}

export type StartupTabId = 'start' | 'warnings';

/** ?tab=startup&view=warnings opens the Warnings tab. Anything else, including old links to Startup, opens This start. */
export function startupViewParam(search: string): StartupTabId {
  return new URLSearchParams(search).get('view')?.trim().toLowerCase() === 'warnings' ? 'warnings' : 'start';
}

export function startupTabs(warningTotal: number): Array<{ id: StartupTabId; label: string }> {
  return [
    { id: 'start', label: 'This start' },
    { id: 'warnings', label: warningTotal > 0 ? `Warnings (${warningTotal.toLocaleString('en-US')})` : 'Warnings' },
  ];
}
