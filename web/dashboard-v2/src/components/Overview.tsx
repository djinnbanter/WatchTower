import { useState, useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import { keys } from '../api/query-keys';
import NumberFlow from '@number-flow/react';
import { toneColor, HashMeter, ArcGauge } from './charts';
import { MetaLink } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import {
  Clock,
  FileText,
  HardDrive,
  AlertTriangle,
} from 'lucide-react';
import { wtSeverityBadge } from '@/lib/desk-chrome';
import {
  type IssueSeverity,
  type Tone,
} from '../fixtures';
import { useNav, type PageId } from '../nav';
import { DeskPage } from './layout/DeskPage';
import { DeskSignal, PageHeader } from './PageHero';
import { Plate } from './Plate';
import { asArray, asRecord, cn, str, timeAgo } from '@/lib/utils';
import { gradeLetter as resolveGradeLetter, resolveDeskServerName, scorecardTone, uptimeFromPayloads } from '@/lib/desk-status';
import { acksMapFromResponse, buildActiveItems, canonicalIssueParam, formatAge } from '@/features/issues/helpers';
import { browserTimeZone, formatInstantRange } from '@/lib/datetime';
import { normalizeProfile, sanePhaseSec } from '@/features/startup/profile';
import {
  formatDigestPeriod,
  parseDigestHistory,
  trendLabel,
  trendTone,
} from '@/features/insights/weekly-digest';
import { OnboardingChips } from '@/components/onboarding/OnboardingChips';
import { lowTpsCaptions } from '@/lib/save-pulse-caption';

const HEAD =
  'flex h-9 shrink-0 items-center border-b border-[color:var(--wt-line)] px-3.5 bg-[color:var(--wt-bg3)]';
const FOOT =
  'flex items-center justify-between border-t border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] px-4 py-2';
const STATUS_ERROR = 'Could not load server status';

function severityColor(s: IssueSeverity): string {
  if (s === 'critical') return 'var(--wt-danger)';
  if (s === 'warning') return 'var(--wt-warn)';
  return 'var(--wt-text-low)';
}

function isRecordPayload(v: unknown): v is Record<string, unknown> {
  return v != null && typeof v === 'object' && !Array.isArray(v);
}

function queryFailed(q: { isError: boolean; isSuccess: boolean; data: unknown }): boolean {
  return q.isError || (q.isSuccess && !isRecordPayload(q.data));
}

function restartTone(verdict: string): Tone {
  const v = verdict.toLowerCase();
  if (v === 'caution' || v === 'warn' || v === 'warning') return 'warn';
  if (v === 'ok' || v === 'safe' || v === 'good') return 'ok';
  if (v === 'danger' || v === 'critical') return 'danger';
  return 'default';
}

function fmtNum(v: unknown, digits?: number): string {
  if (v == null) return '';
  const n = typeof v === 'number' ? v : Number(v);
  if (!Number.isFinite(n)) return '';
  if (digits != null) return n.toFixed(digits);
  return String(Math.round(n));
}

function StatusStat({
  label,
  value,
  unit,
  captions,
  ink,
  display,
  tinted,
  onClick,
}: {
  label: string;
  value: string;
  unit?: string;
  captions?: Array<{ label: string; value: string }>;
  ink: string;
  display?: boolean;
  tinted?: boolean;
  onClick?: () => void;
}) {
  const body = (
    <>
      <span className="wt-meta block text-[0.62rem] text-muted-foreground">{label}</span>
      <span className="mt-2 flex min-w-0 items-baseline gap-1.5">
        <span
          className={cn(
            'leading-none tabular-nums',
            display ? 'wt-display text-[2.15rem]' : 'font-mono text-[1.65rem] font-bold',
          )}
          style={{ color: ink }}
        >
          {value}
        </span>
        {unit ? <span className="font-mono text-[0.7rem] text-muted-foreground">{unit}</span> : null}
      </span>
      {captions?.length ? (
        <span className="mt-2 flex flex-col gap-0.5">
          {captions.map((row) => (
            <span key={row.label} className="flex min-w-0 items-baseline justify-between gap-2 font-mono text-[0.62rem] leading-snug">
              <span className="text-muted-foreground shrink-0">{row.label}</span>
              <span className="truncate tabular-nums text-foreground">{row.value}</span>
            </span>
          ))}
        </span>
      ) : null}
    </>
  );
  const className = cn(
    'min-w-0 border px-3 py-3 text-left',
    tinted ? '' : 'border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]',
  );
  const style = tinted
    ? {
        backgroundColor: `color-mix(in srgb, ${ink} 10%, var(--wt-bg0))`,
        borderColor: `color-mix(in srgb, ${ink} 35%, var(--wt-line))`,
      }
    : undefined;
  if (!onClick) {
    return (
      <div className={className} style={style}>
        {body}
      </div>
    );
  }
  return (
    <button
      type="button"
      onClick={onClick}
      className={cn(className, 'cursor-pointer transition-colors hover:bg-[color:var(--wt-bg1)]')}
      style={style}
    >
      {body}
    </button>
  );
}
const BOOT_PHASE_COLORS: Record<string, string> = {
  registry: '#6B8CAE',
  registry_freeze: '#C9A227',
  datapack: '#D08B5B',
  datapack_loot: '#D08B5B',
  mod_init: '#C45C4A',
  mod_construct: '#C45C4A',
  common_setup: '#6B8CAE',
  world_load: '#5B8FD4',
  server_start: '#5B8FD4',
};

const BOOT_PHASE_FALLBACK_COLORS = ['#C45C4A', '#C9A227', '#6B8CAE', '#D08B5B', '#5B8FD4', 'var(--wt-ch-heap)'];

function bootPhaseColor(id: string, idx: number): string {
  return BOOT_PHASE_COLORS[id.toLowerCase()] ?? BOOT_PHASE_FALLBACK_COLORS[idx % BOOT_PHASE_FALLBACK_COLORS.length]!;
}

function worldDimColor(id: string, idx: number): string {
  const key = id.toLowerCase();
  if (key.includes('overworld')) return '#5B8FD4';
  if (key.includes('nether')) return '#C45C4A';
  if (key.includes('end')) return 'var(--wt-ch-heap)';
  return BOOT_PHASE_FALLBACK_COLORS[idx % BOOT_PHASE_FALLBACK_COLORS.length]!;
}

function formatBootSec(sec: number | null | undefined): string {
  if (sec == null || !Number.isFinite(sec)) return '—';
  if (sec >= 100) return `${Math.round(sec)}s`;
  if (sec >= 10) return `${sec.toFixed(1)}s`;
  return `${sec.toFixed(2)}s`;
}

function bootStatusTone(status: string): Tone {
  const s = status.toLowerCase();
  if (s === 'ok' || s === 'healthy') return 'ok';
  if (s === 'failed' || s === 'error') return 'danger';
  if (s === 'warnings' || s === 'warning') return 'warn';
  return 'default';
}

function bootStatusWord(status: string): string {
  const s = status.toLowerCase();
  if (s === 'ok' || s === 'healthy') return 'Clean boot';
  if (s === 'failed' || s === 'error') return 'Failed';
  if (s === 'warnings' || s === 'warning') return 'Warnings';
  if (s === 'unknown' || !s) return 'Incomplete';
  return status.replace(/_/g, ' ');
}

function formatBootDelta(direction: string, deltaSec: number | null): { label: string; tone: Tone } | null {
  if (deltaSec == null || !Number.isFinite(deltaSec)) return null;
  const abs = Math.abs(deltaSec);
  const mag = abs >= 100 ? `${Math.round(abs)}s` : `${abs.toFixed(1)}s`;
  const dir = direction.toLowerCase();
  if (dir === 'faster') return { label: `${mag} faster`, tone: 'ok' };
  if (dir === 'slower') return { label: `${mag} slower`, tone: 'warn' };
  if (dir === 'same') return { label: 'Same as last', tone: 'ok' };
  if (deltaSec > 0) return { label: `${mag} slower`, tone: 'warn' };
  if (deltaSec < 0) return { label: `${mag} faster`, tone: 'ok' };
  return { label: mag, tone: 'default' };
}

function digestGradeTone(gradeWord: string): Tone {
  const g = gradeWord.toLowerCase();
  if (g.includes('healthy') || g === 'ok') return 'ok';
  if (g.includes('degrad') || g.includes('warn')) return 'warn';
  if (g.includes('critical') || g.includes('fail')) return 'danger';
  return 'default';
}

/** Chunky emits H:MM:SS (hours can exceed 24). DH often already has a short string. */
function formatPregenEta(raw: string): string {
  if (!raw) return '';
  const m = raw.match(/^(\d+):(\d{2}):(\d{2})$/);
  if (!m) return raw;
  const hours = Number(m[1]);
  const mins = Number(m[2]);
  if (hours >= 48) {
    const days = Math.floor(hours / 24);
    const remH = hours % 24;
    return remH > 0 ? `~${days}d ${remH}h` : `~${days}d`;
  }
  if (hours >= 1) return mins > 0 ? `~${hours}h ${mins}m` : `~${hours}h`;
  if (mins > 0) return `~${mins}m`;
  return '<1m';
}

function PregenCompactNum({ value }: { value: number }) {
  return (
    <NumberFlow
      value={value}
      format={{ notation: 'compact', maximumFractionDigits: 1 }}
    />
  );
}

function humanizeDimId(id: string): string {
  const s = id.replace(/^minecraft:/, '').replace(/^the_/, '');
  if (s === 'overworld') return 'Overworld';
  if (s === 'nether') return 'Nether';
  if (s === 'end') return 'End';
  return s.replace(/_/g, ' ');
}

type PregenJobView = {
  id: 'chunky' | 'dh';
  label: string;
  status: 'active' | 'paused';
  pct: number | null;
  dim: string;
  chunks: number | null;
  total: number | null;
  cps: number | null;
  eta: string;
};

function parsePregenJob(raw: unknown, kind: 'chunky' | 'dh'): PregenJobView | null {
  const root = asRecord(raw);
  if (!Object.keys(root).length) return null;
  const last = asRecord(root.last);
  const paused = root.pregen_paused === true;
  const active = root.pregen_active === true || root.active === true;
  if (!active && !paused) return null;
  const pctRaw = last.pct ?? root.percent;
  const pct = pctRaw != null && Number.isFinite(Number(pctRaw)) ? Number(pctRaw) : null;
  const chunks = last.chunks != null && Number.isFinite(Number(last.chunks)) ? Number(last.chunks) : null;
  const total = last.total != null && Number.isFinite(Number(last.total)) ? Number(last.total) : null;
  const cpsRaw = last.cps ?? last.rate ?? root.cps_avg;
  const cps = cpsRaw != null && Number.isFinite(Number(cpsRaw)) ? Number(cpsRaw) : null;
  return {
    id: kind,
    label: kind === 'chunky' ? 'Chunky' : 'Distant Horizons',
    status: paused ? 'paused' : 'active',
    pct,
    dim: humanizeDimId(str(last.dimension)),
    chunks,
    total,
    cps,
    eta: str(last.eta),
  };
}

const STATUS_DRIVER_TABS: readonly PageId[] = [
  'crashes',
  'issues',
  'insights',
  'live',
  'spark',
  'mods',
  'logs',
  'session',
];

function asDriverTab(v: string): PageId | null {
  return (STATUS_DRIVER_TABS as readonly string[]).includes(v) ? (v as PageId) : null;
}

function driverTabLabel(tab: PageId): string {
  if (tab === 'crashes') return 'Crashes';
  if (tab === 'issues') return 'Issues';
  if (tab === 'insights') return 'Insights';
  if (tab === 'live') return 'Live';
  if (tab === 'spark') return 'Spark';
  if (tab === 'mods') return 'Mods';
  if (tab === 'logs') return 'Logs';
  if (tab === 'session') return 'Session';
  return 'Open';
}

type StatusDriver = {
  id: string;
  message: string;
  detail: string;
  tab: PageId | null;
};

function parseGradeReasonDrivers(raw: unknown): StatusDriver[] {
  if (!Array.isArray(raw)) return [];
  const out: StatusDriver[] = [];
  for (const item of raw) {
    if (typeof item === 'string' && item.trim()) {
      out.push({ id: `grade:${item}`, message: item.trim(), detail: '', tab: null });
      continue;
    }
    const rec = asRecord(item);
    const message = str(rec.message);
    if (!message) continue;
    out.push({
      id: `grade:${str(rec.code, message)}`,
      message,
      detail: '',
      tab: asDriverTab(str(rec.tab)),
    });
  }
  return out;
}

/**
 * Overview Console - Mastercrafted Industrial Ops Mission Desk.
 * Top Command Station (Server Status, Reboot Readiness),
 * 6-Channel Vitals Ribbon, and 2-Column Split Desk.
 */
export function Overview() {
  const { setPage, setRoute } = useNav();
  const [layoutMode, setLayoutMode] = useState<'incident' | 'steady'>('incident');
  const [storyOpen, setStoryOpen] = useState(true);
  const [contextOpen, setContextOpen] = useState(false);

  const metaQ = useQuery({ queryKey: keys.overviewMeta, queryFn: api.overviewMeta, retry: false });
  const opsQ = useQuery({ queryKey: keys.opsCache, queryFn: api.opsCache, retry: false });
  const liveQ = useQuery({ queryKey: keys.live, queryFn: api.live, refetchInterval: 5_000, retry: false });
  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false });
  const peekQ = useQuery({ queryKey: keys.issuesPeek, queryFn: api.issuesPeek, retry: false });
  const acksQ = useQuery({ queryKey: keys.issuesAcks, queryFn: api.issuesAcks, retry: false });
  const digestQ = useQuery({ queryKey: keys.weeklyDigest, queryFn: api.weeklyDigest, retry: false });

  const statusFailed = queryFailed(metaQ) || queryFailed(factsQ) || queryFailed(liveQ);

  const meta = metaQ.isSuccess ? asRecord(metaQ.data) : {};
  const facts = factsQ.isSuccess ? asRecord(factsQ.data) : {};
  const live = liveQ.isSuccess ? asRecord(liveQ.data) : {};

  const scorecard = asRecord(meta.scorecard);
  const performance = asRecord(scorecard.performance);
  const serverName = resolveDeskServerName(meta, facts);
  const gradeLetter = resolveGradeLetter(str(meta.health_grade), str(scorecard.grade));
  const gradeWord = str(scorecard.grade_word);
  const gradeTone = scorecardTone(str(scorecard.grade));
  const headline = str(scorecard.headline);
  const sub = str(performance.subtitle);
  const lowTps24h =
    performance.low_tps_minutes_24h != null && Number.isFinite(Number(performance.low_tps_minutes_24h))
      ? Number(performance.low_tps_minutes_24h)
      : null;
  const msptP95 =
    performance.mspt_p95_24h != null && Number.isFinite(Number(performance.mspt_p95_24h))
      ? Number(performance.mspt_p95_24h)
      : null;
  const crashUnreviewedRaw = asRecord(scorecard.crashes).unreviewed ?? asRecord(meta.crash_tldr).unreviewed;
  const crashUnreviewed =
    crashUnreviewedRaw != null && Number.isFinite(Number(crashUnreviewedRaw)) ? Number(crashUnreviewedRaw) : null;
  const hasStatusTiles = lowTps24h != null || msptP95 != null || crashUnreviewed != null;
  const showStatusSub = Boolean(sub && sub !== headline && !hasStatusTiles);
  const msptJitter =
    performance.mspt_jitter_max_24h != null && Number.isFinite(Number(performance.mspt_jitter_max_24h))
      ? Number(performance.mspt_jitter_max_24h)
      : null;
  const lowTps7d =
    performance.low_tps_minutes_7d != null && Number.isFinite(Number(performance.low_tps_minutes_7d))
      ? Number(performance.low_tps_minutes_7d)
      : null;
  const savePulse24h =
    performance.save_pulse_minutes_24h != null && Number.isFinite(Number(performance.save_pulse_minutes_24h))
      ? Number(performance.save_pulse_minutes_24h)
      : null;
  const crashLatestLabel =
    str(asRecord(scorecard.crashes).latest_label) || str(asRecord(meta.crash_tldr).label);
  const crashLatestAt = str(asRecord(scorecard.crashes).latest_at) || str(asRecord(meta.crash_tldr).at);

  const lastScan = metaQ.isSuccess ? timeAgo(str(meta.ops_cache_updated_at) || null) : '—';
  const uptime = uptimeFromPayloads(live, facts);

  const javaVersion = str(asRecord(facts.system).java_version);
  const loaderName = str(asRecord(facts.meta).loader);

  const attentionActive = useMemo(
    () =>
      buildActiveItems({
        peek: asRecord(peekQ.data),
        ops: asRecord(opsQ.data),
        facts: asRecord(factsQ.data),
        acks: acksMapFromResponse(acksQ.data),
        suppressedIds: new Set(),
      }),
    [peekQ.data, opsQ.data, factsQ.data, acksQ.data],
  );
  const issueCount = opsQ.isSuccess ? attentionActive.length : null;
  const opsFailed = opsQ.isError;
  const attentionQueue = attentionActive.slice(0, 5);
  const gradeInk = toneColor(gradeTone);
  const statusInk = statusFailed ? toneColor('default') : gradeInk;

  const latest = asRecord(live.latest);
  const heap = asRecord(latest.heap_mb);
  const liveReady = liveQ.isSuccess && !liveQ.isError;

  const tpsVal = liveReady && latest.tps != null ? Number(latest.tps).toFixed(1) : '';
  const msptVal = liveReady && latest.mspt != null ? String(Math.round(Number(latest.mspt))) : '';
  const playersVal = liveReady && latest.players_online != null ? String(latest.players_online) : '';
  const heapVal =
    liveReady && heap.used != null && heap.max != null
      ? String(Math.round((Number(heap.used) / (Number(heap.max) || 1)) * 100))
      : '';
  const cpuVal = liveReady && latest.host_cpu_pct != null ? String(Math.round(Number(latest.host_cpu_pct))) : '';
  const diskVal = liveReady && latest.disk_use_pct != null ? String(Math.round(Number(latest.disk_use_pct))) : '';
  const heapHint =
    liveReady && heap.used != null && heap.max != null
      ? `${(Number(heap.used) / 1024).toFixed(1)} / ${(Number(heap.max) / 1024).toFixed(1)} GB`
      : '';

  const tpsNum = tpsVal !== '' ? Number(latest.tps) : null;
  const msptNum = msptVal !== '' ? Number(latest.mspt) : null;
  const heapPct = heapVal !== '' ? Number(heapVal) : null;
  const cpuPct = cpuVal !== '' ? Number(cpuVal) : null;
  const diskPct = diskVal !== '' ? Number(latest.disk_use_pct) : null;

  const dynamicVitals: Array<{
    key: string;
    label: string;
    value: string;
    unit: string;
    tone: Tone;
    hint: string;
  }> = [
    {
      key: 'tps',
      label: 'TPS',
      value: tpsVal,
      unit: '',
      tone: tpsNum != null ? (tpsNum >= 19.5 ? 'ok' : tpsNum >= 18 ? 'warn' : 'danger') : 'default',
      hint: '',
    },
    {
      key: 'mspt',
      label: 'MSPT',
      value: msptVal,
      unit: 'ms',
      tone: msptNum != null ? (msptNum <= 40 ? 'ok' : msptNum <= 50 ? 'warn' : 'danger') : 'default',
      hint: '',
    },
    {
      key: 'players',
      label: 'Players',
      value: playersVal,
      unit: '',
      tone: 'default',
      hint: '',
    },
    {
      key: 'heap',
      label: 'Heap',
      value: heapVal,
      unit: '%',
      tone: heapPct != null && heapPct > 85 ? 'warn' : 'default',
      hint: heapHint,
    },
    {
      key: 'cpu',
      label: 'CPU',
      value: cpuVal,
      unit: '%',
      tone: cpuPct != null && cpuPct > 85 ? 'warn' : 'default',
      hint: '',
    },
    {
      key: 'disk',
      label: 'Disk',
      value: diskVal,
      unit: '%',
      tone: diskPct != null ? (diskPct > 85 ? 'danger' : diskPct > 70 ? 'warn' : 'ok') : 'default',
      hint: '',
    },
  ];

  const sampleSec = liveReady && latest.sample_interval_sec != null ? Number(latest.sample_interval_sec) : null;

  const safeRestart = asRecord(meta.safe_restart);
  const restartVerdict = str(safeRestart.verdict);
  const restartHeadline = str(safeRestart.headline);
  const restartSummary = str(safeRestart.summary);
  const restartReasons = asArray<Record<string, unknown>>(safeRestart.reasons);
  const hasRestart = Boolean(restartVerdict || restartHeadline || restartSummary || restartReasons.length > 0);
  const restartInk = toneColor(restartTone(restartVerdict));

  const hygiene = asRecord(meta.restart_hygiene);
  const quiet = asRecord(hygiene.quiet_window);
  const quietLabel =
    str(quiet.next_start_at) && str(quiet.next_end_at)
      ? formatInstantRange(str(quiet.next_start_at), str(quiet.next_end_at), browserTimeZone())
      : '';

  const lagTldr = asRecord(meta.lag_tldr);
  const lagTitle = str(lagTldr.label);
  const lagNarrative = str(lagTldr.narrative);
  const hasLag = Boolean(lagTitle || lagNarrative);
  const lagMetrics = asRecord(lagTldr.metrics);
  const lagMspt = lagMetrics.mspt != null ? fmtNum(lagMetrics.mspt) : '';
  const lagTps = lagMetrics.tps != null ? fmtNum(lagMetrics.tps, 1) : '';

  const digestRows = useMemo(() => parseDigestHistory(digestQ.data), [digestQ.data]);
  const latestDigest = digestRows[0] ?? null;
  const priorDigest = digestRows[1] ?? null;
  const digestGradeInk = toneColor(digestGradeTone(latestDigest?.gradeWord ?? ''));
  const digestTrend = trendTone(latestDigest?.gradeTrend ?? 'unknown');
  const digestTrendInk = toneColor(digestTrend === 'neutral' ? 'default' : digestTrend);
  const digestMsptInk = toneColor(
    latestDigest?.perfTrend === 'better' || latestDigest?.perfTrend === 'improved'
      ? 'ok'
      : latestDigest?.perfTrend === 'worse'
        ? 'danger'
        : 'default',
  );
  const digestDiskInk = toneColor(
    latestDigest?.diskGrowthGb == null
      ? 'default'
      : latestDigest.diskGrowthGb > 0
        ? 'warn'
        : latestDigest.diskGrowthGb < 0
          ? 'ok'
          : 'default',
  );
  const digestCrashInk = toneColor(latestDigest && latestDigest.crashCount > 0 ? 'warn' : 'ok');
  const digestModLine = latestDigest
    ? [
        latestDigest.modsAdded ? `+${latestDigest.modsAdded} added` : null,
        latestDigest.modsRemoved ? `−${latestDigest.modsRemoved} removed` : null,
        latestDigest.modsChanged ? `${latestDigest.modsChanged} changed` : null,
      ]
        .filter(Boolean)
        .join(' · ')
    : '';

  const bootProfile = useMemo(() => {
    const opsRec = opsQ.isSuccess ? asRecord(opsQ.data) : {};
    const fromOps = normalizeProfile(opsRec.startup_profile);
    if (fromOps) return fromOps;
    const factsRec = factsQ.isSuccess ? asRecord(factsQ.data) : {};
    return normalizeProfile(asRecord(asRecord(factsRec.optional).startup_profile));
  }, [opsQ.data, opsQ.isSuccess, factsQ.data, factsQ.isSuccess]);

  const bootPhases = bootProfile?.phases ?? [];
  const bootPhaseBudget = bootProfile
    ? bootProfile.wall_clock_sec ?? bootProfile.vanilla_done_sec ?? bootProfile.total_sec
    : null;
  const bootPhaseSum =
    bootPhases.reduce((sum, phase) => sum + (phase.sec ?? 0), 0) || bootProfile?.total_sec || 0;
  const bootSlowest = bootProfile?.slowest[0];
  const bootSlowestPhase = bootSlowest
    ? bootPhases.find((phase) => phase.id === bootSlowest.phase || phase.label === bootSlowest.phase)
    : undefined;
  const bootSlowestSec = bootSlowest ? sanePhaseSec(bootSlowest.sec, bootPhaseBudget) : null;
  const bootSlowestPct =
    bootSlowestSec != null && bootPhaseSum > 0
      ? Math.max(1, Math.round((bootSlowestSec / bootPhaseSum) * 100))
      : 0;
  const bootStatusInk = toneColor(bootStatusTone(bootProfile?.status ?? 'unknown'));
  const bootDelta = bootProfile?.compare
    ? formatBootDelta(bootProfile.compare.direction, bootProfile.compare.delta_sec)
    : null;
  const bootDoneAgo = bootProfile?.done_at ? timeAgo(bootProfile.done_at) : null;
  const bootWarningCount = bootProfile?.warning_event_count ?? 0;
  const bootErrorCount = bootProfile?.errors.length ?? 0;

  const worldGb = liveReady && latest.world_gb != null ? fmtNum(latest.world_gb, 1) : '';
  const dims = liveReady ? asArray<Record<string, unknown>>(latest.by_dimension) : [];
  const pregenJobs = liveReady
    ? ([parsePregenJob(live.chunky_pregen, 'chunky'), parsePregenJob(live.dh_pregen, 'dh')].filter(
        Boolean,
      ) as PregenJobView[])
    : [];
  const hasStorage = Boolean(diskVal || worldGb);
  const hasWorld = dims.length > 0 || pregenJobs.length > 0;
  const hasWorldStorage = hasStorage || hasWorld;
  const diskGaugeTone = diskPct != null ? (diskPct > 85 ? 'danger' : diskPct > 70 ? 'warn' : 'disk') : 'default';
  const dimEntries = dims.slice(0, 3).map((d, idx) => ({
    id: str(d.id, str(d.label, `dim-${idx}`)),
    label: str(d.label, str(d.id)),
    gb: d.gb != null && Number.isFinite(Number(d.gb)) ? Number(d.gb) : null,
  }));
  const dimTotalGb =
    dimEntries.reduce((sum, d) => sum + (d.gb ?? 0), 0) ||
    (worldGb && Number.isFinite(Number(worldGb)) ? Number(worldGb) : 0);

  const modCount =
    meta.running_mod_count != null && Number.isFinite(Number(meta.running_mod_count))
      ? String(meta.running_mod_count)
      : '';
  const sparkTldr = asRecord(meta.spark_tldr);
  const hasSpark = Object.keys(sparkTldr).length > 0;
  const sparkLine = hasSpark ? str(sparkTldr.label) || 'Spark companion' : '';

  const statusDrivers = useMemo(() => {
    const seen = new Set<string>();
    const out: StatusDriver[] = [];
    const push = (driver: StatusDriver) => {
      const key = driver.message.toLowerCase();
      if (!driver.message || seen.has(key) || out.length >= 3) return;
      seen.add(key);
      out.push(driver);
    };
    for (const driver of parseGradeReasonDrivers(scorecard.grade_reasons)) {
      if (driver.id === 'grade:unreviewed_crashes' && crashLatestLabel) {
        push({
          ...driver,
          detail: crashLatestAt ? `${crashLatestLabel} · ${timeAgo(crashLatestAt)}` : crashLatestLabel,
        });
        continue;
      }
      push(driver);
    }
    const foldedCrash = out.some((d) => d.id === 'grade:unreviewed_crashes');
    if (crashLatestLabel && !foldedCrash) {
      push({
        id: 'tldr:crash',
        message: crashLatestLabel,
        detail: crashLatestAt ? timeAgo(crashLatestAt) : '',
        tab: 'crashes',
      });
    }
    if (lagTitle) {
      push({ id: 'tldr:lag', message: lagTitle, detail: '', tab: 'issues' });
    }
    if (sparkLine) {
      push({ id: 'tldr:spark', message: sparkLine, detail: '', tab: 'spark' });
    }
    const logStale = asRecord(meta.log_stale_tldr);
    if (logStale.active === true) {
      const gap =
        logStale.gap_minutes != null && Number.isFinite(Number(logStale.gap_minutes))
          ? Math.round(Number(logStale.gap_minutes))
          : null;
      push({
        id: 'tldr:log-stale',
        message: gap != null ? `Log output stale · ${gap} min` : 'Log output stale',
        detail: '',
        tab: 'issues',
      });
    }
    return out;
  }, [
    crashLatestAt,
    crashLatestLabel,
    lagTitle,
    meta.log_stale_tldr,
    scorecard.grade_reasons,
    sparkLine,
  ]);

  return (
    <DeskPage>
      <PageHeader
        key="header"
        group="Monitor"
        title="Overview"
        sub={`${uptime || '—'} up · scanned ${lastScan}`}
        aside={
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              onClick={() => setLayoutMode('incident')}
              className={`border px-3 py-1 font-heading text-xs transition-colors cursor-pointer ${
                layoutMode === 'incident'
                  ? 'border-primary bg-primary/10 text-primary font-bold'
                  : 'border-border text-muted-foreground hover:bg-muted/30'
              }`}
            >
              Incident Mode
            </button>
            <button
              type="button"
              onClick={() => setLayoutMode('steady')}
              className={`border px-3 py-1 font-heading text-xs transition-colors cursor-pointer ${
                layoutMode === 'steady'
                  ? 'border-primary bg-primary/10 text-primary font-bold'
                  : 'border-border text-muted-foreground hover:bg-muted/30'
              }`}
            >
              Steady Mode
            </button>
          </div>
        }
      />

      <OnboardingChips />

      {layoutMode === 'incident' && storyOpen && hasLag && (
        <div key="incident-story" className="flex flex-wrap items-center justify-between gap-3 bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] px-4 py-3">
          <div className="flex items-center gap-3 min-w-0">
            <span className="h-2.5 w-2.5 rounded-full bg-[color:var(--wt-warn)] shrink-0" />
            <div className="min-w-0">
              <span className="font-heading text-xs font-bold text-foreground">
                {lagTitle}
              </span>
              {lagNarrative ? (
                <p className="font-mono text-xs text-muted-foreground truncate">
                  {lagNarrative}
                </p>
              ) : null}
            </div>
          </div>
          <div className="flex items-center gap-3 font-mono text-xs shrink-0">
            <MetaLink onClick={() => setPage('activity')} className="text-xs">
              Activity Timeline →
            </MetaLink>
            <MetaLink onClick={() => setPage('issues')} className="text-xs text-[color:var(--wt-warn)]">
              Triage Issue #01 →
            </MetaLink>
            <button
              type="button"
              onClick={() => setStoryOpen(false)}
              className="text-muted-foreground hover:text-foreground text-xs px-1 cursor-pointer"
            >
              ✕
            </button>
          </div>
        </div>
      )}

      {/* ========================================================================= */}
      {/* STATION 1: Top Command Station */}
      {/* ========================================================================= */}
      <div key="station-command" className="grid grid-cols-1 gap-4 lg:grid-cols-[minmax(0,7fr)_minmax(0,3fr)] lg:items-stretch">
        <Plate className="flex h-full flex-col overflow-hidden bg-[color:var(--wt-bg1)]">
          <div className="flex min-h-0 flex-1 flex-col">
            <div className={`${HEAD} justify-between gap-3`}>
              <div className="flex items-center gap-2 min-w-0">
                <span className="h-2 w-2 shrink-0" style={{ backgroundColor: statusInk }} />
                <span className="wt-meta text-xs font-bold text-foreground truncate">
                  Server Status{serverName ? ` · ${serverName}` : ''}
                </span>
              </div>
              {!statusFailed && gradeWord ? (
                <Badge
                  variant="outline"
                  className="wt-meta text-[0.65rem] px-2 py-0 uppercase font-semibold shrink-0"
                  style={{
                    color: gradeInk,
                    borderColor: `color-mix(in srgb, ${gradeInk} 35%, transparent)`,
                    backgroundColor: `color-mix(in srgb, ${gradeInk} 10%, transparent)`,
                  }}
                >
                  {gradeWord}
                </Badge>
              ) : null}
            </div>

            {statusFailed ? (
              <div className="p-6">
                <p className="m-0 font-mono text-xs text-muted-foreground">{STATUS_ERROR}</p>
              </div>
            ) : (
              <div className="flex flex-1 flex-col gap-4 p-4">
                {(headline || showStatusSub) && (
                  <div>
                    {headline ? (
                      <p className="m-0 font-semibold text-foreground text-sm leading-snug">{headline}</p>
                    ) : null}
                    {showStatusSub ? (
                      <p className="mt-0.5 m-0 text-[0.7rem] text-muted-foreground font-mono leading-snug">
                        {sub}
                      </p>
                    ) : null}
                  </div>
                )}

                <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                  <StatusStat
                    label="Health grade"
                    value={gradeLetter || '—'}
                    display
                    tinted
                    ink={gradeInk}
                    captions={[
                      ...(uptime ? [{ label: 'Uptime', value: uptime }] : []),
                      ...(modCount ? [{ label: 'Mods', value: modCount }] : []),
                    ]}
                  />
                  {lowTps24h != null ? (
                    <StatusStat
                      label="Low-TPS minutes (24h)"
                      value={fmtNum(lowTps24h)}
                      unit="min"
                      captions={lowTpsCaptions(lowTps7d, savePulse24h)}
                      ink={lowTps24h > 0 ? toneColor('warn') : toneColor('ok')}
                      onClick={() => setPage('insights')}
                    />
                  ) : null}
                  {msptP95 != null ? (
                    <StatusStat
                      label="Tick time p95"
                      value={fmtNum(msptP95)}
                      unit="ms"
                      captions={
                        msptJitter != null ? [{ label: 'Jitter', value: `${fmtNum(msptJitter, 0)} ms` }] : undefined
                      }
                      ink={msptP95 > 50 ? toneColor('danger') : msptP95 > 40 ? toneColor('warn') : toneColor('ok')}
                      onClick={() => setPage('insights')}
                    />
                  ) : null}
                  {crashUnreviewed != null ? (
                    <StatusStat
                      label="Open crashes"
                      value={fmtNum(crashUnreviewed)}
                      unit="open"
                      captions={
                        crashLatestAt ? [{ label: 'Latest', value: timeAgo(crashLatestAt) }] : undefined
                      }
                      ink={crashUnreviewed > 0 ? toneColor('warn') : toneColor('ok')}
                      onClick={() => setPage('crashes')}
                    />
                  ) : null}
                </div>

                {statusDrivers.length > 0 ? (
                  <ul className="m-0 flex list-none flex-col gap-1.5 p-0">
                    {statusDrivers.map((driver) => {
                      const inner = (
                        <>
                          <span className="flex min-w-0 items-start gap-2">
                            <span
                              className="mt-1.5 h-1.5 w-1.5 shrink-0"
                              style={{ backgroundColor: gradeInk }}
                            />
                            <span className="min-w-0">
                              <span className="block text-[0.72rem] leading-snug text-foreground">{driver.message}</span>
                              {driver.detail ? (
                                <span className="mt-0.5 block text-[0.62rem] leading-snug text-muted-foreground">
                                  {driver.detail}
                                </span>
                              ) : null}
                            </span>
                          </span>
                          {driver.tab ? (
                            <span className="wt-meta shrink-0 text-[0.58rem] text-[color:var(--wt-accent)]">
                              {driverTabLabel(driver.tab)} →
                            </span>
                          ) : null}
                        </>
                      );
                      const rowClass =
                        'flex w-full items-start justify-between gap-3 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-3 py-2 font-mono text-[0.68rem] text-muted-foreground';
                      return (
                        <li key={driver.id}>
                          {driver.tab ? (
                            <button
                              type="button"
                              onClick={() => setPage(driver.tab!)}
                              className={cn(rowClass, 'cursor-pointer text-left transition-colors hover:bg-[color:var(--wt-bg1)]')}
                            >
                              {inner}
                            </button>
                          ) : (
                            <div className={rowClass}>{inner}</div>
                          )}
                        </li>
                      );
                    })}
                  </ul>
                ) : null}
              </div>
            )}
          </div>

          <div className={FOOT}>
            <span className="font-mono text-[0.65rem] text-muted-foreground truncate mr-2">
              {[
                loaderName,
                javaVersion ? `Java ${javaVersion}` : '',
                lastScan && lastScan !== '—' ? `scanned ${lastScan}` : '',
              ]
                .filter(Boolean)
                .join(' · ')}
            </span>
            <MetaLink onClick={() => setPage('live')} className="text-xs shrink-0">
              Live vitals →
            </MetaLink>
          </div>
        </Plate>

        <Plate className="flex h-full flex-col overflow-hidden bg-[color:var(--wt-bg1)]">
          <div className="flex min-h-0 flex-1 flex-col">
            <div className={`${HEAD} justify-between gap-3`}>
              <div className="flex items-center gap-2 min-w-0">
                <span className="h-2 w-2 shrink-0" style={{ backgroundColor: restartInk }} />
                <span className="wt-meta text-xs font-bold text-foreground truncate">Reboot Readiness & Posture</span>
              </div>
              {restartVerdict ? (
                <Badge
                  variant="outline"
                  className="wt-meta text-[0.65rem] px-2 py-0 uppercase font-semibold shrink-0"
                  style={{
                    color: restartInk,
                    borderColor: `color-mix(in srgb, ${restartInk} 35%, transparent)`,
                    backgroundColor: `color-mix(in srgb, ${restartInk} 10%, transparent)`,
                  }}
                >
                  {restartVerdict}
                </Badge>
              ) : null}
            </div>

            {hasRestart ? (
              <div className="flex flex-1 flex-col gap-4 p-4">
                <div className="flex items-start justify-between gap-4">
                  <p
                    className="m-0 min-w-0 wt-display text-[clamp(1.35rem,2vw,1.75rem)] leading-tight"
                    style={{ color: restartInk }}
                  >
                    {restartHeadline || restartVerdict}
                  </p>
                  {uptime ? (
                    <div className="shrink-0 text-right">
                      <span className="wt-meta block text-[0.58rem] text-muted-foreground">Uptime</span>
                      <span className="font-mono text-sm font-semibold tabular-nums text-foreground">{uptime}</span>
                    </div>
                  ) : null}
                </div>

                {restartSummary ? (
                  <p className="m-0 text-xs leading-relaxed text-muted-foreground font-mono">
                    {restartSummary}
                  </p>
                ) : null}

                {restartReasons.length > 0 ? (
                  <ul className="m-0 grid list-none grid-cols-1 gap-1.5 p-0">
                    {restartReasons.map((r) => (
                      <DeskSignal
                        key={str(r.label)}
                        title={str(r.label)}
                        detail={str(r.detail)}
                        toneColor={restartInk}
                      />
                    ))}
                  </ul>
                ) : null}
              </div>
            ) : (
              <div className="p-6 text-center text-muted-foreground font-mono text-xs">
                {statusFailed ? STATUS_ERROR : ''}
              </div>
            )}
          </div>

          <div className={FOOT}>
            <span className="wt-meta text-[0.65rem] text-[color:var(--wt-accent)] truncate mr-2">
              {quietLabel ? `Quiet window ${quietLabel}` : ''}
            </span>
            <MetaLink onClick={() => setPage('issues')} className="text-xs shrink-0">
              Open Fix queue →
            </MetaLink>
          </div>
        </Plate>
      </div>

      {/* ========================================================================= */}
      {/* STATION 2: Live Telemetry Vitals Ribbon (6 Channels) */}
      {/* ========================================================================= */}
      <Plate key="station-vitals" className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className={`${HEAD} justify-between gap-3`}>
          <p className="wt-meta m-0 text-xs text-foreground font-bold">Live Telemetry Vitals</p>
          <span className="font-mono text-xs text-muted-foreground">
            {sampleSec != null && Number.isFinite(sampleSec) ? `Streaming at ${sampleSec}s resolution` : ''}
          </span>
        </div>

        <div className="grid grid-cols-2 divide-y sm:grid-cols-3 sm:divide-y-0 lg:grid-cols-6 divide-[color:var(--wt-line)] divide-x bg-[color:var(--wt-bg1)]">
          {dynamicVitals.map((v) => {
            const ink = toneColor(v.tone);
            return (
              <button
                key={v.key}
                type="button"
                onClick={() => setPage('live')}
                className="@container cursor-pointer bg-[color:var(--wt-bg1)] px-3 py-3 text-left transition-colors duration-150 hover:bg-[color:var(--wt-bg0)] sm:px-4 sm:py-4"
              >
                <div className="flex items-center justify-between gap-2">
                  <p className="wt-meta m-0 text-[0.65rem] text-muted-foreground">{v.label}</p>
                  <span className="h-2 w-2 rounded-full shrink-0" style={{ backgroundColor: ink }} />
                </div>
                <p
                  className="mt-2 m-0 font-mono font-bold tabular-nums leading-none tracking-tight text-[length:clamp(1.85rem,22cqw,3.35rem)]"
                  style={{ color: ink }}
                >
                  {v.value}
                  {v.value && v.unit ? (
                    <span className="ml-1 align-baseline font-normal text-muted-foreground text-[length:clamp(0.7rem,6cqw,0.95rem)]">
                      {v.unit}
                    </span>
                  ) : null}
                </p>
                {v.hint ? (
                  <p className="mt-2 m-0 text-[0.68rem] text-muted-foreground truncate font-mono">{v.hint}</p>
                ) : (
                  <p className="mt-2 m-0 text-[0.68rem] text-muted-foreground truncate font-mono">&nbsp;</p>
                )}
              </button>
            );
          })}
        </div>
      </Plate>

      {/* ========================================================================= */}
      {/* STATION 3: 2-Column Split Desk (7/5 Grid) */}
      {/* ========================================================================= */}
      <div key="station-split" className="grid gap-6 lg:grid-cols-12">
        <div className="space-y-6 lg:col-span-7">
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={`${HEAD} justify-between gap-3`}>
              <div className="flex items-center gap-2 min-w-0">
                <HardDrive className="h-3.5 w-3.5 text-primary shrink-0" />
                <span className="wt-meta text-xs text-foreground font-bold">World & Storage</span>
                {pregenJobs.length > 0 ? (
                  <Badge
                    variant="outline"
                    className={cn('text-[0.62rem] font-semibold shrink-0', wtSeverityBadge('ok', 'text-[0.62rem]'))}
                  >
                    {pregenJobs
                      .map(
                        (job) =>
                          `${job.id === 'chunky' ? 'Chunky' : 'DH'}${
                            job.pct != null ? ` ${Math.round(job.pct)}%` : ''
                          }`,
                      )
                      .join(' · ')}
                  </Badge>
                ) : null}
              </div>
              <MetaLink onClick={() => setPage('insights')} className="text-xs shrink-0">
                Open Treemap →
              </MetaLink>
            </div>
            {hasWorldStorage ? (
              <button
                type="button"
                onClick={() => setPage('insights')}
                className="w-full cursor-pointer p-4 space-y-4 text-left transition-colors hover:bg-[color:var(--wt-bg0)]"
              >
                <div className="grid gap-4 sm:grid-cols-[9.5rem_1fr] items-center">
                  {diskPct != null ? (
                    <ArcGauge
                      value={diskPct}
                      max={100}
                      label="Host disk"
                      unit="%"
                      tone={diskGaugeTone}
                      size={148}
                      className="mx-auto shrink-0"
                    />
                  ) : worldGb ? (
                    <div className="mx-auto text-center">
                      <span className="wt-meta text-[0.65rem] text-muted-foreground block">World footprint</span>
                      <span className="text-xl font-bold text-foreground font-mono tabular-nums leading-none">
                        {worldGb} GB
                      </span>
                    </div>
                  ) : null}

                  <div className="min-w-0 space-y-3">
                    {diskPct != null && worldGb ? (
                      <div className="flex items-end justify-between gap-3">
                        <div>
                          <span className="wt-meta text-[0.65rem] text-muted-foreground block">World footprint</span>
                          <span className="font-mono text-lg font-bold text-foreground tabular-nums leading-none">
                            {worldGb} GB
                          </span>
                        </div>
                        {dimTotalGb > 0 ? (
                          <div className="text-right">
                            <span className="wt-meta text-[0.65rem] text-muted-foreground block">Dimensions</span>
                            <span className="font-mono text-sm font-bold text-foreground">
                              {dimTotalGb.toFixed(1)} GB
                            </span>
                          </div>
                        ) : null}
                      </div>
                    ) : null}

                    {dimEntries.length > 0 && dimTotalGb > 0 ? (
                      <div className="space-y-2">
                        <div className="flex items-center justify-between font-mono text-[0.65rem] text-muted-foreground">
                          <span>Dimension split</span>
                          <span>{dimEntries.length} dims</span>
                        </div>
                        <div
                          className="flex h-4 w-full overflow-hidden border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]"
                          aria-label="Dimension storage split"
                        >
                          {dimEntries.map((dim, idx) => {
                            const pct = dim.gb != null ? (dim.gb / dimTotalGb) * 100 : 0;
                            if (pct <= 0) return null;
                            return (
                              <span
                                key={dim.id}
                                title={`${dim.label}: ${dim.gb?.toFixed(1)} GB`}
                                style={{
                                  width: `${pct}%`,
                                  backgroundColor: worldDimColor(dim.id, idx),
                                }}
                                className="h-full border-r border-black/20 last:border-r-0"
                              />
                            );
                          })}
                        </div>
                        <div
                          className={cn(
                            'grid border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]',
                            dimEntries.length === 1
                              ? 'grid-cols-1'
                              : dimEntries.length === 2
                                ? 'grid-cols-2'
                                : 'grid-cols-3',
                          )}
                        >
                          {dimEntries.map((dim, idx) => {
                            const share =
                              dim.gb != null && dimTotalGb > 0
                                ? Math.round((dim.gb / dimTotalGb) * 100)
                                : 0;
                            const ink = worldDimColor(dim.id, idx);
                            return (
                              <div
                                key={dim.id}
                                className={cn(
                                  'min-w-0 px-2.5 py-2',
                                  idx < dimEntries.length - 1 && 'border-r border-[color:var(--wt-line)]',
                                )}
                              >
                                <div className="flex items-center gap-1.5 min-w-0">
                                  <span
                                    className="h-1.5 w-1.5 shrink-0"
                                    style={{ backgroundColor: ink }}
                                  />
                                  <span className="wt-meta text-[0.58rem] text-muted-foreground truncate">
                                    {dim.label}
                                  </span>
                                </div>
                                <p
                                  className="mt-1 m-0 font-mono text-[0.95rem] font-bold tabular-nums leading-none tracking-tight"
                                  style={{ color: ink }}
                                >
                                  {dim.gb != null ? (
                                    <>
                                      <NumberFlow
                                        value={dim.gb}
                                        format={{ maximumFractionDigits: 1, minimumFractionDigits: 1 }}
                                      />
                                      <span className="ml-0.5 text-[0.68rem] font-semibold text-muted-foreground">
                                        GB
                                      </span>
                                    </>
                                  ) : (
                                    '—'
                                  )}
                                </p>
                                <span className="mt-1.5 block font-mono text-[0.58rem] text-muted-foreground">
                                  {share}% of world
                                </span>
                              </div>
                            );
                          })}
                        </div>
                      </div>
                    ) : null}
                  </div>
                </div>

                {pregenJobs.length > 0 ? (
                  <div className="space-y-3 border-t border-[color:var(--wt-line)] pt-3">
                    {pregenJobs.map((job) => {
                      const ink =
                        job.status === 'paused'
                          ? 'var(--wt-warn)'
                          : job.id === 'dh'
                            ? 'var(--wt-ok)'
                            : 'var(--wt-accent)';
                      const chunksLeft =
                        job.chunks != null && job.total != null
                          ? Math.max(0, job.total - job.chunks)
                          : null;
                      const etaLabel = formatPregenEta(job.eta);
                      return (
                        <div key={job.id} className="space-y-1.5">
                          <div className="flex items-center justify-between gap-2 font-mono text-[0.68rem]">
                            <div className="flex min-w-0 items-center gap-2">
                              <span className="font-semibold text-foreground">{job.label}</span>
                              <Badge
                                variant="outline"
                                className={cn(
                                  'text-[0.58rem] uppercase px-1.5 py-0 font-semibold shrink-0',
                                  job.status === 'paused' ? wtSeverityBadge('warn', 'text-[0.58rem]') : wtSeverityBadge('ok', 'text-[0.58rem]'),
                                )}
                              >
                                {job.status}
                              </Badge>
                              {job.dim ? (
                                <span className="truncate text-muted-foreground">{job.dim}</span>
                              ) : null}
                            </div>
                            {job.pct != null ? (
                              <span className="shrink-0 font-semibold" style={{ color: ink }}>
                                {job.pct.toFixed(1)}%
                              </span>
                            ) : null}
                          </div>
                          <HashMeter
                            value={job.pct ?? 0}
                            ink={ink}
                            trackClassName="h-2.5"
                            aria-label={`${job.label} pregen progress`}
                          />
                          <div className="grid grid-cols-3 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
                            <div className="min-w-0 border-r border-[color:var(--wt-line)] px-2.5 py-2">
                              <span className="wt-meta block text-[0.58rem] text-muted-foreground">Chunks</span>
                              <p className="mt-1 m-0 font-mono text-[0.95rem] font-bold tabular-nums leading-none tracking-tight">
                                {job.chunks != null ? (
                                  <>
                                    <span style={{ color: ink }}>
                                      <PregenCompactNum value={job.chunks} />
                                    </span>
                                    {job.total != null ? (
                                      <span className="text-[0.7rem] font-semibold text-muted-foreground">
                                        {' / '}
                                        <PregenCompactNum value={job.total} />
                                      </span>
                                    ) : null}
                                  </>
                                ) : (
                                  <span className="text-muted-foreground">—</span>
                                )}
                              </p>
                              {chunksLeft != null ? (
                                <span className="mt-1.5 block font-mono text-[0.58rem] text-muted-foreground truncate">
                                  <PregenCompactNum value={chunksLeft} /> left
                                </span>
                              ) : null}
                            </div>
                            <div className="min-w-0 border-r border-[color:var(--wt-line)] px-2.5 py-2">
                              <span className="wt-meta block text-[0.58rem] text-muted-foreground">Rate</span>
                              <p className="mt-1 m-0 font-mono text-[0.95rem] font-bold tabular-nums leading-none tracking-tight text-foreground">
                                {job.cps != null ? (
                                  <>
                                    <NumberFlow
                                      value={job.cps}
                                      format={{
                                        maximumFractionDigits: job.cps >= 100 ? 0 : 1,
                                        minimumFractionDigits: job.cps >= 100 ? 0 : 1,
                                      }}
                                    />
                                    <span className="ml-0.5 text-[0.68rem] font-semibold text-muted-foreground">/s</span>
                                  </>
                                ) : (
                                  <span className="text-muted-foreground">—</span>
                                )}
                              </p>
                              {job.status === 'active' ? (
                                <span className="mt-1.5 flex items-center gap-1 font-mono text-[0.58rem] text-muted-foreground">
                                  <span
                                    className="h-1.5 w-1.5 shrink-0 rounded-full wt-beacon"
                                    style={{ backgroundColor: ink }}
                                  />
                                  live pace
                                </span>
                              ) : (
                                <span className="mt-1.5 block font-mono text-[0.58rem] text-muted-foreground">
                                  {job.status === 'paused' ? 'held' : 'chunks/s'}
                                </span>
                              )}
                            </div>
                            <div
                              className="min-w-0 px-2.5 py-2"
                              style={{
                                backgroundColor: `color-mix(in srgb, ${ink} 10%, var(--wt-bg0))`,
                              }}
                            >
                              <span className="wt-meta block text-[0.58rem] text-muted-foreground">ETA</span>
                              <p
                                className="mt-1 m-0 font-mono text-[0.95rem] font-bold tabular-nums leading-none tracking-tight"
                                style={{ color: ink }}
                              >
                                {etaLabel || '—'}
                              </p>
                              <span className="mt-1.5 block font-mono text-[0.58rem] text-muted-foreground">
                                remaining
                              </span>
                            </div>
                          </div>
                        </div>
                      );
                    })}
                  </div>
                ) : null}
              </button>
            ) : (
              <div className="p-4">
                <p className="m-0 font-mono text-xs text-muted-foreground">
                  World and storage trends live on Insights.{' '}
                  <MetaLink onClick={() => setPage('insights')} className="text-xs">
                    Open Insights →
                  </MetaLink>
                </p>
              </div>
            )}
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={`${HEAD} justify-between gap-3`}>
              <div className="flex items-center gap-2">
                <span className="wt-meta text-xs text-foreground font-bold">Attention Queue</span>
                {opsFailed ? (
                  <Badge variant="outline" className="font-mono text-[0.65rem] text-muted-foreground">
                    —
                  </Badge>
                ) : issueCount != null ? (
                  <Badge variant="outline" className="font-mono text-[0.65rem] text-muted-foreground">
                    {issueCount} Items Pending
                  </Badge>
                ) : null}
              </div>
              <MetaLink onClick={() => setPage('issues')} className="text-xs">
                Manage Issues →
              </MetaLink>
            </div>
            <div className="divide-y divide-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
              {opsFailed ? (
                <div className="p-6 text-center text-muted-foreground font-mono text-xs">
                  —
                </div>
              ) : issueCount === 0 ? (
                <div className="p-6 text-center text-muted-foreground font-mono text-xs">
                  No open issues
                </div>
              ) : attentionQueue.length === 0 ? null : (
                attentionQueue.map((iss, idx) => (
                  <div
                    key={iss.key}
                    className="p-3.5 flex items-center justify-between gap-3 hover:bg-[color:var(--wt-bg0)] transition-colors"
                  >
                    <div className="flex items-center gap-3 min-w-0">
                      <span className="font-mono text-xs font-bold text-muted-foreground shrink-0">
                        #{idx + 1}
                      </span>
                      <span
                        className="h-2 w-2 shrink-0"
                        style={{ backgroundColor: severityColor(iss.severity) }}
                      />
                      <div className="min-w-0">
                        <p className="m-0 text-xs font-semibold text-foreground truncate">{iss.title}</p>
                        <p className="m-0 text-[0.68rem] text-muted-foreground font-mono truncate">
                          {iss.severity}
                          {formatAge(iss.when) ? ` · ${formatAge(iss.when)}` : ''}
                          {iss.steps[0] ? ` · ${iss.steps[0]}` : ''}
                        </p>
                      </div>
                    </div>
                    <MetaLink
                      onClick={() => setRoute({ tab: 'issues', view: 'active', issue: canonicalIssueParam(iss) })}
                      className="text-xs shrink-0 font-mono"
                    >
                      Triage →
                    </MetaLink>
                  </div>
                ))
              )}
            </div>
          </Plate>

          {hasLag ? (
            <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
              <div className={`${HEAD} justify-between gap-3`}>
                <div className="flex items-center gap-2">
                  <AlertTriangle size={14} className="text-[color:var(--wt-warn)] shrink-0" />
                  <span className="wt-meta text-xs text-foreground font-bold">
                    Incident Dossier{lagTitle ? ` · ${lagTitle}` : ''}
                  </span>
                </div>
                <Badge variant="outline" className={cn('font-mono text-[0.65rem]', wtSeverityBadge('warn', 'text-[0.65rem]'))}>
                  Under Observation
                </Badge>
              </div>
              <div className="p-4 space-y-3 font-mono text-xs">
                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-1.5">
                  {(lagMspt || lagTps) && (
                    <div className="flex justify-between font-semibold">
                      {lagMspt ? <span className="text-foreground">MSPT {lagMspt}ms</span> : <span />}
                      {lagTps ? <span className="text-[color:var(--wt-warn)]">TPS {lagTps}</span> : null}
                    </div>
                  )}
                  {lagNarrative ? (
                    <p className="text-muted-foreground text-xs leading-relaxed">
                      {lagNarrative}
                    </p>
                  ) : null}
                </div>

                <div className="flex items-center justify-between pt-1">
                  <MetaLink onClick={() => setPage('spark')} className="text-xs">
                    Inspect Spark Call Tree →
                  </MetaLink>
                  <MetaLink onClick={() => setPage('activity')} className="text-xs">
                    View Timeline Log →
                  </MetaLink>
                </div>
              </div>
            </Plate>
          ) : null}
        </div>

        <div className="space-y-6 lg:col-span-5">
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={`${HEAD} justify-between gap-3`}>
              <div className="flex items-center gap-2 min-w-0">
                <FileText className="h-3.5 w-3.5 text-primary shrink-0" />
                <span className="wt-meta text-xs text-foreground font-bold">Weekly Ops Digest</span>
                {latestDigest ? (
                  <Badge
                    variant="outline"
                    className="wt-meta text-[0.62rem] px-1.5 py-0 uppercase font-semibold shrink-0"
                    style={{
                      color: digestGradeInk,
                      borderColor: `color-mix(in srgb, ${digestGradeInk} 35%, transparent)`,
                      backgroundColor: `color-mix(in srgb, ${digestGradeInk} 10%, transparent)`,
                    }}
                  >
                    {latestDigest.gradeWord}
                  </Badge>
                ) : null}
              </div>
              <MetaLink
                onClick={() => setRoute({ tab: 'insights', view: 'digest', panel: undefined })}
                className="text-xs shrink-0"
              >
                View Report →
              </MetaLink>
            </div>
            {latestDigest ? (
              <button
                type="button"
                onClick={() => setRoute({ tab: 'insights', view: 'digest', panel: undefined })}
                className="w-full cursor-pointer p-4 space-y-3 text-left transition-colors hover:bg-[color:var(--wt-bg0)]"
              >
                <div className="flex items-end justify-between gap-3">
                  <div>
                    <span className="wt-meta text-[0.65rem] text-muted-foreground block">
                      {formatDigestPeriod(latestDigest)}
                    </span>
                    <span
                      className="text-xl font-bold font-mono tabular-nums leading-none"
                      style={{ color: digestGradeInk }}
                    >
                      {latestDigest.gradeWord}
                    </span>
                  </div>
                  <div className="text-right space-y-1">
                    <span
                      className="font-mono text-[0.68rem] font-bold block"
                      style={{ color: digestTrendInk }}
                    >
                      {trendLabel(latestDigest.gradeTrend)}
                    </span>
                    {latestDigest.generatedAt ? (
                      <span className="font-mono text-[0.65rem] text-muted-foreground block">
                        {timeAgo(latestDigest.generatedAt)}
                      </span>
                    ) : null}
                  </div>
                </div>

                <div className="grid grid-cols-3 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
                  <div className="min-w-0 border-r border-[color:var(--wt-line)] px-2.5 py-2">
                    <span className="wt-meta text-[0.58rem] text-muted-foreground block">Crashes</span>
                    <p
                      className="mt-1 m-0 font-mono text-[0.95rem] font-bold tabular-nums leading-none tracking-tight"
                      style={{ color: digestCrashInk }}
                    >
                      <NumberFlow value={latestDigest.crashCount} />
                    </p>
                    <span className="mt-1.5 block font-mono text-[0.58rem] text-muted-foreground truncate">
                      {latestDigest.crashTopMod
                        ? latestDigest.crashTopMod
                        : latestDigest.crashCount === 0
                          ? 'none'
                          : priorDigest
                            ? `was ${priorDigest.crashCount} last week`
                            : 'this week'}
                    </span>
                  </div>
                  <div className="min-w-0 border-r border-[color:var(--wt-line)] px-2.5 py-2">
                    <span className="wt-meta text-[0.58rem] text-muted-foreground block">Disk growth</span>
                    <p
                      className="mt-1 m-0 font-mono text-[0.95rem] font-bold tabular-nums leading-none tracking-tight"
                      style={{ color: digestDiskInk }}
                    >
                      {latestDigest.diskGrowthGb != null ? (
                        <>
                          {latestDigest.diskGrowthGb > 0 ? '+' : ''}
                          <NumberFlow
                            value={latestDigest.diskGrowthGb}
                            format={{ maximumFractionDigits: 1, minimumFractionDigits: 1 }}
                          />
                          <span className="ml-0.5 text-[0.68rem] font-semibold text-muted-foreground">GB</span>
                        </>
                      ) : (
                        '—'
                      )}
                    </p>
                    <span className="mt-1.5 block font-mono text-[0.58rem] text-muted-foreground truncate">
                      {priorDigest?.diskGrowthGb != null
                        ? `was ${priorDigest.diskGrowthGb > 0 ? '+' : ''}${priorDigest.diskGrowthGb.toFixed(1)} last week`
                        : '7d estimate'}
                    </span>
                  </div>
                  <div
                    className="min-w-0 px-2.5 py-2"
                    style={{
                      backgroundColor: `color-mix(in srgb, ${digestMsptInk} 10%, var(--wt-bg0))`,
                    }}
                  >
                    <span className="wt-meta text-[0.58rem] text-muted-foreground block">MSPT trend</span>
                    <p
                      className="mt-1 m-0 font-mono text-[0.95rem] font-bold tabular-nums leading-none tracking-tight"
                      style={{ color: digestMsptInk }}
                    >
                      {latestDigest.msptDeltaPct != null ? (
                        <>
                          {latestDigest.msptDeltaPct > 0 ? '+' : ''}
                          <NumberFlow value={Math.round(latestDigest.msptDeltaPct)} />
                          <span className="ml-0.5 text-[0.68rem] font-semibold text-muted-foreground">%</span>
                        </>
                      ) : (
                        '—'
                      )}
                    </p>
                    <span className="mt-1.5 block font-mono text-[0.58rem] text-muted-foreground truncate">
                      {trendLabel(latestDigest.perfTrend).toLowerCase()}
                    </span>
                  </div>
                </div>

                <div className="flex flex-wrap items-center justify-between gap-2 font-mono text-[0.68rem] border-t border-[color:var(--wt-line)] pt-2.5">
                  <span className="text-muted-foreground min-w-0 truncate">
                    {digestModLine ? (
                      <>
                        Mods{' '}
                        <span className="text-foreground font-semibold">{digestModLine}</span>
                      </>
                    ) : (
                      'No mod jar changes'
                    )}
                  </span>
                  {latestDigest.daysUntilFull != null && Number.isFinite(latestDigest.daysUntilFull) ? (
                    <span className="text-muted-foreground shrink-0">
                      Runway ≈{' '}
                      <span className="text-foreground font-semibold">
                        {Math.round(latestDigest.daysUntilFull)} days
                      </span>
                    </span>
                  ) : null}
                </div>

                {latestDigest.topAction ? (
                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 space-y-1">
                    <span className="wt-meta text-[0.62rem] text-[color:var(--wt-accent)] font-bold block">
                      Do this next
                    </span>
                    <p className="m-0 font-mono text-xs text-muted-foreground line-clamp-2 leading-relaxed">
                      {latestDigest.topAction.message}
                    </p>
                  </div>
                ) : null}

                {latestDigest.summary ? (
                  <p className="m-0 font-mono text-[0.68rem] text-muted-foreground line-clamp-2 leading-relaxed">
                    {latestDigest.summary}
                  </p>
                ) : null}
              </button>
            ) : digestQ.isError ? (
              <div className="p-4">
                <p className="m-0 font-mono text-xs text-muted-foreground">Could not load weekly digest.</p>
              </div>
            ) : (
              <div className="p-4">
                <p className="m-0 font-mono text-xs text-muted-foreground">
                  No weekly digest yet.{' '}
                  <MetaLink
                    onClick={() => setRoute({ tab: 'insights', view: 'digest', panel: undefined })}
                    className="text-xs"
                  >
                    Open Insights →
                  </MetaLink>
                </p>
              </div>
            )}
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={`${HEAD} justify-between gap-3`}>
              <div className="flex items-center gap-2 min-w-0">
                <Clock className="h-3.5 w-3.5 text-primary shrink-0" />
                <span className="wt-meta text-xs text-foreground font-bold">Boot Profile</span>
                {bootProfile ? (
                  <Badge
                    variant="outline"
                    className="wt-meta text-[0.62rem] px-1.5 py-0 uppercase font-semibold shrink-0"
                    style={{
                      color: bootStatusInk,
                      borderColor: `color-mix(in srgb, ${bootStatusInk} 35%, transparent)`,
                      backgroundColor: `color-mix(in srgb, ${bootStatusInk} 10%, transparent)`,
                    }}
                  >
                    {bootStatusWord(bootProfile.status)}
                  </Badge>
                ) : null}
              </div>
              <MetaLink onClick={() => setPage('startup')} className="text-xs">
                Open Startup →
              </MetaLink>
            </div>
            {bootProfile ? (
              <button
                type="button"
                onClick={() => setPage('startup')}
                className="w-full cursor-pointer p-4 space-y-3 text-left transition-colors hover:bg-[color:var(--wt-bg0)]"
              >
                <div className="flex items-end justify-between gap-3">
                  <div>
                    <span className="wt-meta text-[0.65rem] text-muted-foreground block">Last boot</span>
                    <span className="text-xl font-bold text-foreground font-mono tabular-nums leading-none">
                      {formatBootSec(bootProfile.total_sec)}
                    </span>
                  </div>
                  <div className="text-right space-y-1">
                    {bootDelta ? (
                      <span
                        className={cn(
                          'font-mono text-[0.68rem] font-bold block',
                          bootDelta.tone === 'warn'
                            ? 'text-[color:var(--wt-warn)]'
                            : bootDelta.tone === 'ok'
                              ? 'text-[color:var(--wt-ok)]'
                              : 'text-muted-foreground',
                        )}
                      >
                        {bootDelta.label}
                      </span>
                    ) : null}
                    {bootDoneAgo ? (
                      <span className="font-mono text-[0.65rem] text-muted-foreground block">
                        {bootDoneAgo}
                      </span>
                    ) : null}
                  </div>
                </div>

                {bootPhases.length > 0 ? (
                  <div className="space-y-2">
                    <div
                      className="flex h-4 w-full overflow-hidden border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]"
                      aria-label="Boot phase timeline"
                    >
                      {bootPhases.map((phase, idx) => {
                        const sec = sanePhaseSec(phase.sec, bootPhaseBudget);
                        const pct = sec != null && bootPhaseSum > 0 ? (sec / bootPhaseSum) * 100 : 0;
                        if (pct <= 0) return null;
                        return (
                          <span
                            key={phase.id}
                            title={`${phase.label}: ${formatBootSec(sec)}`}
                            style={{
                              width: `${pct}%`,
                              backgroundColor: bootPhaseColor(phase.id, idx),
                            }}
                            className="h-full border-r border-black/20 last:border-r-0"
                          />
                        );
                      })}
                    </div>

                    <div className="grid grid-cols-2 gap-1.5">
                      {bootPhases.slice(0, 4).map((phase, idx) => {
                        const sec = sanePhaseSec(phase.sec, bootPhaseBudget);
                        const pct =
                          sec != null && bootPhaseSum > 0 ? Math.round((sec / bootPhaseSum) * 100) : 0;
                        return (
                          <div
                            key={phase.id}
                            className="flex items-center gap-1.5 min-w-0 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-2 py-1"
                          >
                            <span
                              className="h-2 w-2 rounded-full shrink-0"
                              style={{ backgroundColor: bootPhaseColor(phase.id, idx) }}
                            />
                            <span className="font-mono text-[0.62rem] text-muted-foreground truncate">
                              {phase.label}
                            </span>
                            <span className="font-mono text-[0.62rem] text-foreground font-semibold ml-auto shrink-0">
                              {pct > 0 ? `${pct}%` : '—'}
                            </span>
                          </div>
                        );
                      })}
                    </div>
                  </div>
                ) : null}

                <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[color:var(--wt-line)] pt-2.5 font-mono text-[0.68rem]">
                  {bootSlowestPhase ? (
                    <span className="text-muted-foreground min-w-0 truncate">
                      Slowest:{' '}
                      <span className="text-foreground font-semibold">{bootSlowestPhase.label}</span>
                      {bootSlowestSec != null ? ` · ${formatBootSec(bootSlowestSec)}` : ''}
                      {bootSlowestPct > 0 ? ` (${bootSlowestPct}%)` : ''}
                    </span>
                  ) : (
                    <span className="text-muted-foreground">Phase breakdown on Startup</span>
                  )}
                  {(bootWarningCount > 0 || bootErrorCount > 0) && (
                    <span className="text-[color:var(--wt-warn)] font-semibold shrink-0">
                      {bootWarningCount > 0 ? `${bootWarningCount} warning${bootWarningCount === 1 ? '' : 's'}` : ''}
                      {bootWarningCount > 0 && bootErrorCount > 0 ? ' · ' : ''}
                      {bootErrorCount > 0 ? `${bootErrorCount} error pattern${bootErrorCount === 1 ? '' : 's'}` : ''}
                    </span>
                  )}
                </div>
              </button>
            ) : (
              <div className="p-4">
                <p className="m-0 font-mono text-xs text-muted-foreground">
                  No boot profile captured yet.{' '}
                  <MetaLink onClick={() => setPage('startup')} className="text-xs">
                    Open Startup →
                  </MetaLink>
                </p>
              </div>
            )}
          </Plate>
        </div>
      </div>

      {/* ========================================================================= */}
      {/* STATION 4: Context accordion — links, not fixture series */}
      {/* ========================================================================= */}
      <Plate key="station-context" className="bg-[color:var(--wt-bg1)]">
        <button
          type="button"
          className="flex w-full cursor-pointer items-center justify-between gap-3 px-5 py-4 text-left transition-colors duration-200 hover:bg-[color:var(--wt-bg0)] md:px-6"
          aria-expanded={contextOpen}
          onClick={() => setContextOpen((o) => !o)}
        >
          <span>
            <span className="wt-meta text-xs text-foreground font-bold">More Technical Context</span>
            <span className="mt-1 block font-mono text-xs text-muted-foreground">
              24h load, world footprint, and player roster
            </span>
          </span>
          <span className="wt-meta text-xs text-primary font-bold">
            {contextOpen ? 'Hide ▲' : 'Show ▼'}
          </span>
        </button>

        {contextOpen && (
          <div className="grid gap-px border-t border-[color:var(--wt-line)] bg-[color:var(--wt-line)] lg:grid-cols-3">
            <div className="bg-[color:var(--wt-bg1)] p-5 space-y-2">
              <p className="wt-meta text-xs text-muted-foreground">Load · 24h</p>
              <p className="m-0 font-mono text-xs text-muted-foreground">
                Load curves live on Insights.
              </p>
              <MetaLink onClick={() => setPage('insights')} className="text-xs">
                Open Insights →
              </MetaLink>
            </div>

            <div className="bg-[color:var(--wt-bg1)] p-5 space-y-2">
              <p className="wt-meta text-xs text-muted-foreground">World & Storage</p>
              <p className="m-0 font-mono text-xs text-muted-foreground">
                World and backup footprint live on Insights.
              </p>
              <MetaLink onClick={() => setPage('insights')} className="text-xs">
                Open Insights →
              </MetaLink>
            </div>

            <div className="bg-[color:var(--wt-bg1)] p-5 space-y-2">
              <p className="wt-meta text-xs text-muted-foreground">Online Players</p>
              <p className="m-0 font-mono text-xs text-muted-foreground">
                Player roster lives on Session.
              </p>
              <MetaLink onClick={() => setPage('session')} className="text-xs">
                Open Session →
              </MetaLink>
            </div>
          </div>
        )}
      </Plate>

      <footer className="px-0.5 pb-2">
        <p className="wt-meta m-0 text-xs text-muted-foreground">
          Advisory only · does not restart the host or mutate world files
          {modCount ? ` · ${modCount} mods` : ''}
          {sparkLine ? ` · Spark ${sparkLine}` : ''}
        </p>
      </footer>
    </DeskPage>
  );
}
