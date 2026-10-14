import { useState, useMemo, startTransition } from 'react';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import { keys, invalidate } from '../api/query-keys';
import { useDashboardTimezone } from '@/app/timezone';
import {
  mapBusyQuiet,
  mapDailySeries,
  mapHourOfWeekToGrid,
  mapIncidents,
  mapModDiff,
  mapPlayerBins,
  mapStorageTreeInputs,
  mapSummary,
  mapTakeaways,
  mapWorldPressure,
  type WorldDimMapped,
} from '../lib/insights-map';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { DeskScheduleHeatmap } from './charts/DeskScheduleHeatmap';
import { StorageTreemap } from '../features/insights/panels/storage-treemap';
import { buildStorageTreemapTree } from '../features/insights/panels/storage-treemap-tree';
import { HashMeter, SeriesChart, MetricChartPlate } from './charts';
import { MetaButton, MetaLink } from '@/components/ui/desk';
import '../features/insights/insights.css';
import { Badge } from '@/components/ui/badge';
import {
  Cpu,
  Copy,
  Check,
  Zap,
  Clock,
  RefreshCw,
  Sliders,
  HardDrive,
  Globe,
  Activity,
  Users,
  FileText,
  Boxes,
  TrendingUp,
  TrendingDown,
  AlertTriangle,
  Layers,
  Search,
  Terminal,
  ShieldAlert,
  Gauge as GaugeIcon,
  Download,
  Moon,
} from 'lucide-react';
import { parseDigestHistory } from '../features/insights/weekly-digest';
import { PeriodCompareGrid } from '../features/insights/period-compare-grid';
import { HeroTabNav } from '@/ui/patterns';
import { asArray, asRecord, cn, str } from '@/lib/utils';
import { isPageReady, useNav, type PageId } from '../nav';
import { wtRowHighlight, wtSegmentToggle, wtSeverityBadge, WT_INK } from '@/lib/desk-chrome';
import { DiskFillProjectionChart } from '@/components/charts/DiskFillProjectionChart';

const HEAD = 'flex h-9 shrink-0 items-center justify-between border-b border-[color:var(--wt-line)] px-3.5 bg-[color:var(--wt-bg3)]';
const FOOT = 'flex h-9 shrink-0 items-center justify-between border-t border-[color:var(--wt-line)] px-3.5 bg-[color:var(--wt-bg3)]';

function isFiniteNumber(v: unknown): v is number {
  return typeof v === 'number' && Number.isFinite(v);
}

function finiteText(v: number | undefined, digits?: number): string {
  if (!isFiniteNumber(v)) return '—';
  return digits != null ? v.toFixed(digits) : String(v);
}

const INK_TPS = WT_INK.tps;
const INK_MSPT = WT_INK.mspt;
const INK_HEAP = WT_INK.heap;
const INK_CPU = WT_INK.cpu;
const DAY_MS = 24 * 60 * 60 * 1000;

type DailyChartBar = { name: string; label?: string; value: number };

function dailyChartProps(id: string, label: string, bars: DailyChartBar[], color: string) {
  return {
    tracks: [{ id, label, series: bars.map((b) => b.value), color }],
    points: Math.max(1, bars.length),
    xLabels: bars.map((b) => b.name),
    timestampsMs: bars.flatMap((b) => {
      if (!b.label) return [];
      const ms = new Date(b.label).getTime();
      return Number.isFinite(ms) ? [ms] : [];
    }),
  };
}

function InsightsWindowErrorPlate() {
  return (
    <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
      <div className="p-6 font-mono text-sm text-foreground">Could not load insights for this window</div>
    </Plate>
  );
}

function InsightsEmptyPlate({ children }: { children: string }) {
  return (
    <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
      <div className="p-6 font-mono text-xs text-muted-foreground">{children}</div>
    </Plate>
  );
}

export const INSIGHTS_NAV = [
  { id: 'overview', label: 'Overview', icon: TrendingUp },
  { id: 'schedule', label: 'Schedule', icon: Clock },
  { id: 'load', label: 'Load', icon: Users },
  { id: 'incidents', label: 'Incidents', icon: Activity },
  { id: 'configs', label: 'Configs', icon: Sliders },
  { id: 'mod-changes', label: 'Mod changes', icon: Boxes },
  { id: 'world', label: 'World', icon: Globe },
  { id: 'storage', label: 'Storage', icon: HardDrive },
  { id: 'digest', label: 'Digest', icon: FileText },
] as const;

export type InsightsNavId = (typeof INSIGHTS_NAV)[number]['id'];

const OMIT_HEAP_FLAGS_KEY = 'wt.insights.omitHeapFlags';

function loadOmitHeapFlags(): boolean {
  try {
    return localStorage.getItem(OMIT_HEAP_FLAGS_KEY) === '1';
  } catch {
    return false;
  }
}

function stripHeapFlags(flags: string): string {
  return flags
    .split(/\s+/)
    .filter((tok) => tok && !/^-Xm[sx]/i.test(tok))
    .join(' ')
    .trim();
}

function configVerdictBucket(verdict: string): 'consider' | 'fine' | 'other' {
  if (verdict.includes('consider')) return 'consider';
  if (verdict.includes('fine') || verdict.includes('ok')) return 'fine';
  return 'other';
}

function formatWhen(isoOrEpoch: unknown): string {
  if (isoOrEpoch == null || isoOrEpoch === '') return 'Recent';
  let ms: number;
  if (typeof isoOrEpoch === 'number') {
    ms = isoOrEpoch > 1e12 ? isoOrEpoch : isoOrEpoch * 1000;
  } else {
    const raw = String(isoOrEpoch);
    if (/^\d+$/.test(raw)) {
      const n = Number(raw);
      ms = n > 1e12 ? n : n * 1000;
    } else {
      ms = Date.parse(raw);
    }
  }
  if (!Number.isFinite(ms) || ms <= 0) return 'Recent';
  const diff = Date.now() - ms;
  const mins = Math.round(diff / 60_000);
  if (mins < 1) return 'just now';
  if (mins < 60) return `${mins}m ago`;
  const hrs = Math.round(mins / 60);
  if (hrs < 48) return `${hrs}h ago`;
  const days = Math.round(hrs / 24);
  if (days < 14) return `${days}d ago`;
  return new Date(ms).toLocaleDateString(undefined, {
    month: 'short',
    day: 'numeric',
  });
}

type WorldDimCountKey =
  | 'entities'
  | 'items'
  | 'living'
  | 'loadedChunks'
  | 'spawnChunks'
  | 'forcedChunks'
  | 'modForcedChunks'
  | 'players';

function sumDimField(dims: WorldDimMapped[], key: WorldDimCountKey): number | undefined {
  const vals: number[] = [];
  for (const d of dims) {
    const v = d[key];
    if (isFiniteNumber(v)) vals.push(v);
  }
  if (!vals.length) return undefined;
  return vals.reduce((s, n) => s + n, 0);
}

function countText(v: number | undefined): string {
  if (!isFiniteNumber(v)) return '—';
  return v.toLocaleString();
}

function entityTypeLabel(type: string): string {
  const leaf = type.includes(':') ? type.slice(type.lastIndexOf(':') + 1) : type;
  return leaf.replace(/_/g, ' ') || type;
}

function formatModSize(sizeBytes: number | undefined): string {
  if (!isFiniteNumber(sizeBytes)) return '';
  return ` (${(sizeBytes / (1024 * 1024)).toFixed(1)} MB)`;
}

/** Chunk Load Stack Bar Component */
function ChunkLoadBar({
  loaded,
  spawn,
  vanilla,
  mod,
}: {
  loaded: number;
  spawn: number;
  vanilla: number;
  mod: number;
}) {
  const forcedTotal = spawn + vanilla + mod;
  if (forcedTotal === 0) {
    return (
      <div className="space-y-1.5 font-mono text-xs">
        <div className="flex items-center justify-between text-[0.68rem] text-muted-foreground">
          <span>Chunk Loading Model</span>
          <span className="text-[color:var(--wt-ok)] font-semibold">Standard Dynamic</span>
        </div>
        <div className="h-2 w-full border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] overflow-hidden">
          <div className="h-full bg-[color:color-mix(in_srgb,var(--wt-ok)_30%,transparent)] w-full" />
        </div>
        <span className="text-[0.65rem] text-muted-foreground block">
          0 forced tickets · Chunks load and unload dynamically based on player proximity
        </span>
      </div>
    );
  }

  const keptPct = (forcedTotal / Math.max(loaded, 1)) * 100;
  const isFlagged = forcedTotal >= 8 && keptPct >= 5;

  const sW = (spawn / loaded) * 100;
  const vW = (vanilla / loaded) * 100;
  const mW = (mod / loaded) * 100;

  return (
    <div className="space-y-1.5 font-mono text-xs">
      <div className="flex items-center justify-between text-[0.68rem] text-muted-foreground">
        <span>Force-Load Ticket Envelope</span>
        {isFlagged ? (
          <Badge variant="outline" className="text-[0.6rem] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] text-[color:var(--wt-warn)] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)]">
            {keptPct.toFixed(1)}% force-kept
          </Badge>
        ) : (
          <span className="text-[0.65rem] text-[color:var(--wt-ok)] font-semibold">{keptPct.toFixed(1)}% forced ({forcedTotal} tickets)</span>
        )}
      </div>

      <div className="flex h-2.5 w-full overflow-hidden border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
        {spawn > 0 && <span style={{ width: `${sW}%` }} className="bg-[color:color-mix(in_srgb,var(--wt-ok)_80%,transparent)]" title={`Spawn Chunks: ${spawn}`} />}
        {vanilla > 0 && <span style={{ width: `${vW}%` }} className="bg-sky-500/80" title={`/forceload: ${vanilla}`} />}
        {mod > 0 && <span style={{ width: `${mW}%` }} className="bg-[color:color-mix(in_srgb,var(--wt-warn)_80%,transparent)]" title={`Mod Tickets: ${mod}`} />}
        <span style={{ width: `${Math.max(0, 100 - (sW + vW + mW))}%` }} className="bg-[color:var(--wt-bg2)]" title={`Player Dynamic: ${loaded - forcedTotal}`} />
      </div>

      <div className="flex items-center justify-between text-[0.65rem] text-muted-foreground">
        <span className="flex items-center gap-1"><span className="h-1.5 w-1.5 rounded-full bg-[color:var(--wt-ok)]" /> Spawn ({spawn})</span>
        <span className="flex items-center gap-1"><span className="h-1.5 w-1.5 rounded-full bg-sky-400" /> /forceload ({vanilla})</span>
        <span className="flex items-center gap-1"><span className="h-1.5 w-1.5 rounded-full bg-[color:var(--wt-warn)]" /> Mod Tickets ({mod})</span>
      </div>
    </div>
  );
}

/** Proportional Entity Mix Bar Component */
function EntityMixBar({
  segments,
}: {
  segments: Array<{ name: string; value: number; fill: string }>;
}) {
  const total = segments.reduce((sum, s) => sum + s.value, 0);

  return (
    <div className="space-y-2 font-mono text-xs">
      <div className="flex justify-between text-[0.68rem] text-muted-foreground">
        <span>ENTITY MIX BREAKDOWN</span>
        <span className="text-foreground font-semibold">{total.toLocaleString()} total</span>
      </div>

      {/* Segmented Proportion Bar */}
      <div className="flex h-2.5 w-full overflow-hidden border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
        {segments.map((s) => {
          const pct = total > 0 ? (s.value / total) * 100 : 0;
          return (
            <span
              key={s.name}
              style={{ width: `${pct}%`, backgroundColor: s.fill }}
              className="h-full transition-all"
              title={`${s.name}: ${s.value} (${pct.toFixed(0)}%)`}
            />
          );
        })}
      </div>

      {/* 2x2 Category Grid */}
      <div className="grid grid-cols-2 gap-1.5 text-[0.7rem]">
        {segments.map((s) => (
          <div key={s.name} className="flex items-center justify-between border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-2 py-1">
            <div className="flex items-center gap-1.5 min-w-0">
              <span className="h-1.5 w-1.5 rounded-full shrink-0" style={{ backgroundColor: s.fill }} />
              <span className="text-muted-foreground truncate">{s.name}</span>
            </div>
            <span className="font-bold text-foreground shrink-0 ml-1">{s.value}</span>
          </div>
        ))}
      </div>
    </div>
  );
}

/** Baseline Compare Bars Component (Current vs Quiet vs Busy vs Peak) */
function CompareBars({
  now,
  quiet,
  busy,
  peak,
  ready,
}: {
  now?: number;
  quiet?: number;
  busy?: number;
  peak?: number;
  ready?: boolean;
}) {
  if (!ready) {
    return (
      <p className="m-0 font-mono text-xs text-muted-foreground">
        Baseline comparison is not ready.
      </p>
    );
  }

  const finite = [now, quiet, busy, peak].filter(isFiniteNumber);
  const max = Math.max(...finite, 1);

  return (
    <div className="space-y-2 font-mono text-xs">
      <span className="wt-meta text-[0.65rem] text-muted-foreground block">ENTITY BASELINE COMPARISON</span>

      <div className="space-y-1.5 text-[0.68rem]">
        {([
          ['Current Entities', now, 'font-bold text-foreground', 'bg-primary'],
          ['Quiet Hours (p95)', quiet, 'text-[color:var(--wt-ok)] font-semibold', 'bg-[color:color-mix(in_srgb,var(--wt-ok)_70%,transparent)]'],
          ['Busy Hours (p95)', busy, 'text-[color:var(--wt-warn)] font-semibold', 'bg-[color:color-mix(in_srgb,var(--wt-warn)_70%,transparent)]'],
          ['Window Peak', peak, 'text-muted-foreground font-semibold', 'bg-muted-foreground/40'],
        ] as const).map(([label, value, numClass, barClass]) => (
          <div key={label} className="space-y-0.5">
            <div className="flex justify-between items-center text-muted-foreground">
              <span>{label}</span>
              <span className={numClass}>{countText(value)}</span>
            </div>
            <div className="h-1.5 w-full bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)]">
              <div
                style={{ width: isFiniteNumber(value) ? `${(value / max) * 100}%` : '0%' }}
                className={`h-full ${barClass}`}
              />
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}

/**
 * Insights Console — Flat 9-Tab Industrial Architecture with Full Forensic Data Depth.
 */
export function Insights() {
  const queryClient = useQueryClient();
  const { params, setRoute, setPage } = useNav();

  const [windowRange, setWindowRange] = useState<'7d' | '30d'>('7d');
  const [copiedCurrentFlags, setCopiedCurrentFlags] = useState(false);
  const [copiedMissingFlags, setCopiedMissingFlags] = useState(false);
  const [copiedRecommended, setCopiedRecommended] = useState(false);
  const [copiedZgc, setCopiedZgc] = useState(false);
  const [copiedDigest, setCopiedDigest] = useState(false);
  const [omitHeapFlags, setOmitHeapFlagsState] = useState(loadOmitHeapFlags);
  const [modFilter, setModFilter] = useState<'all' | 'added' | 'removed' | 'updated'>('all');
  const [digestGenerated, setDigestGenerated] = useState(false);

  // Configs Tab Filter State
  const [configPropFilter, setConfigPropFilter] = useState<'all' | 'consider' | 'fine'>('all');
  const [configSearch, setConfigSearch] = useState<string>('');

  // World Tab Specific State: Selected Dimension & Entity Search/Filter
  const [selectedDimensionId, setSelectedDimensionId] = useState<string>('minecraft:overworld');
  const [entitySearch, setEntitySearch] = useState<string>('');

  const setOmitHeapFlags = (v: boolean) => {
    setOmitHeapFlagsState(v);
    try {
      localStorage.setItem(OMIT_HEAP_FLAGS_KEY, v ? '1' : '0');
    } catch {
      /* ignore */
    }
  };

  // Direct 9 Tab Resolver
  const activeTabId = useMemo<InsightsNavId>(() => {
    const v = params.view;
    const p = params.panel;
    if (v === 'patterns') {
      if (p === 'schedule') return 'schedule';
      if (p === 'load') return 'load';
      if (p === 'incidents') return 'incidents';
      return 'overview';
    }
    const match = INSIGHTS_NAV.find((n) => n.id === v);
    return (match?.id as InsightsNavId) || 'overview';
  }, [params.view, params.panel]);

  const selectTab = (tabId: InsightsNavId) => {
    startTransition(() => {
      if (tabId === 'overview') {
        setRoute({ tab: 'insights', view: 'patterns', panel: 'overview' });
      } else if (tabId === 'schedule' || tabId === 'load' || tabId === 'incidents') {
        setRoute({ tab: 'insights', view: 'patterns', panel: tabId });
      } else {
        setRoute({ tab: 'insights', view: tabId, panel: undefined });
      }
    });
  };

  const { resolvedZone } = useDashboardTimezone();

  // Live TanStack Query hooks
  const perfQ = useQuery({
    queryKey: keys.performanceDashboard(windowRange),
    queryFn: () => api.performanceDashboard(windowRange),
    retry: false,
  });

  const opsQ = useQuery({
    queryKey: keys.opsCache,
    queryFn: api.opsCache,
    staleTime: 10000,
    retry: false,
  });

  const digestQ = useQuery({
    queryKey: keys.weeklyDigest,
    queryFn: api.weeklyDigest,
    staleTime: 30000,
    retry: false,
  });

  const factsQ = useQuery({
    queryKey: keys.facts,
    queryFn: api.facts,
    retry: false,
  });

  const liveQ = useQuery({
    queryKey: keys.live,
    queryFn: api.live,
    retry: false,
  });

  const configAuditQ = useQuery({
    queryKey: keys.configAudit,
    queryFn: api.configAudit,
    retry: false,
  });

  const digestGenMutation = useMutation({
    mutationFn: api.weeklyDigestGenerate,
    onSuccess: () => {
      setDigestGenerated(true);
      setTimeout(() => setDigestGenerated(false), 2500);
      for (const queryKey of invalidate.afterDigestGenerate) {
        void queryClient.invalidateQueries({ queryKey });
      }
    },
  });

  const dash = (perfQ.data as Record<string, unknown> | undefined) ?? {};
  const ops = (opsQ.data as Record<string, unknown> | undefined) ?? {};
  const facts = (factsQ.data as Record<string, unknown> | undefined) ?? {};
  const live = (liveQ.data as Record<string, unknown> | undefined) ?? {};

  const summaryMapped = useMemo(() => mapSummary(dash, windowRange), [dash, windowRange]);
  const dailyMapped = useMemo(() => mapDailySeries(dash), [dash]);
  const takeaways = useMemo(() => mapTakeaways(dash), [dash]);
  const heatmapMapped = useMemo(
    () => mapHourOfWeekToGrid(dash.hour_of_week, resolvedZone),
    [dash, resolvedZone],
  );
  const busyQuiet = useMemo(
    () => mapBusyQuiet(dash.busy_quiet, resolvedZone),
    [dash, resolvedZone],
  );
  const binsMapped = useMemo(() => mapPlayerBins(dash), [dash]);
  const incidents = useMemo(() => mapIncidents(dash), [dash]);

  const jvmFacts = asRecord(asRecord(facts.optional).jvm_health);
  const jvmLive = asRecord(asRecord(asRecord(live.latest).jvm_health_live));
  const jvm = Object.keys(jvmFacts).length ? jvmFacts : jvmLive;
  const currentFlags = str(jvm.current_flags);
  const recommendedFlags = Array.isArray(jvm.recommended_flags)
    ? jvm.recommended_flags.map((f) => String(f)).join(' ')
    : str(jvm.recommended_flags);
  const zgcFlags = str(jvm.optional_zgc_flags);
  const missingFlagList = asArray(jvm.missing_flags).map(String);
  const missingFlags = missingFlagList.join(' ');
  const shownCurrentFlags = omitHeapFlags ? stripHeapFlags(currentFlags) : currentFlags;
  const shownRecommendedFlags = omitHeapFlags ? stripHeapFlags(recommendedFlags) : recommendedFlags;
  const shownZgcFlags = omitHeapFlags ? stripHeapFlags(zgcFlags) : zgcFlags;
  const flagsCoverage = asRecord(jvm.flags_coverage);
  const coverageMatched = isFiniteNumber(flagsCoverage.matched) ? flagsCoverage.matched : undefined;
  const coverageExpected = isFiniteNumber(flagsCoverage.expected) ? flagsCoverage.expected : undefined;
  const coveragePct =
    coverageMatched != null && coverageExpected != null && coverageExpected > 0
      ? (coverageMatched / coverageExpected) * 100
      : undefined;
  const javaMajor = isFiniteNumber(jvm.java_major) ? jvm.java_major : undefined;
  const jvmAdvice = str(jvm.advice);
  const jvmVerdict = str(jvm.verdict);
  const jvmProfile = str(jvm.flags_profile);
  const jvmBaseline = str(jvm.baseline_name);
  const liveLatest = asRecord(live.latest);
  const gcPausePct = isFiniteNumber(jvm.gc_pause_pct_of_wall)
    ? jvm.gc_pause_pct_of_wall
    : isFiniteNumber(liveLatest.gc_pause_pct)
      ? liveLatest.gc_pause_pct
      : undefined;

  const ram = asRecord(dash.ram_sizing);
  const ramXmx = isFiniteNumber(ram.xmx_gb) ? ram.xmx_gb : undefined;
  const ramHost = isFiniteNumber(ram.host_mem_gb) ? ram.host_mem_gb : undefined;
  const ramPeak = isFiniteNumber(ram.heap_used_gb_peak) ? ram.heap_used_gb_peak : undefined;
  const ramHeadroom = isFiniteNumber(ram.headroom_gb) ? ram.headroom_gb : undefined;
  const ramOutside = isFiniteNumber(ram.outside_headroom_gb) ? ram.outside_headroom_gb : undefined;
  const ramVerdict = str(ram.verdict);
  const ramAdvice = str(ram.advice);
  const ramAllocatedPct =
    ramXmx != null && ramHost != null && ramHost > 0 ? (ramXmx / ramHost) * 100 : undefined;
  const ramPeakSharePct =
    ramPeak != null && ramXmx != null && ramXmx > 0 ? (ramPeak / ramXmx) * 100 : undefined;

  const modIssuesBlock = asRecord(ops.mod_issues);
  const modIssuesActive = isFiniteNumber(modIssuesBlock.active_count) ? modIssuesBlock.active_count : undefined;
  const configLikeCount = asArray<Record<string, unknown>>(modIssuesBlock.entries).filter((m) =>
    /config|recipe|registry/i.test(str(m.top_category)),
  ).length;

  const configProperties = useMemo(() => {
    return asArray<Record<string, unknown>>(asRecord(configAuditQ.data).properties).map((p, i) => ({
      key: str(p.key, String(i)),
      title: str(p.title, str(p.key)),
      value: p.value != null ? str(p.value) : '',
      recommended: str(p.recommended),
      verdict: str(p.verdict),
      detail: str(p.detail),
    }));
  }, [configAuditQ.data]);
  const configConsiderCount = configProperties.filter((p) => configVerdictBucket(p.verdict) === 'consider').length;
  const configFineCount = configProperties.filter((p) => configVerdictBucket(p.verdict) === 'fine').length;
  const keyOpportunity = configProperties.find((p) => configVerdictBucket(p.verdict) === 'consider');

  const diurnalSeries = useMemo(() => {
    if (!heatmapMapped.ok) return { hours: [] as string[], msptAvg: [] as number[] };
    const hours: string[] = [];
    const msptAvg: number[] = [];
    for (let h = 0; h < 24; h += 1) {
      const vals: number[] = [];
      for (let d = 0; d < 7; d += 1) {
        const v = heatmapMapped.mspt[d]?.[h];
        if (isFiniteNumber(v)) vals.push(v);
      }
      if (!vals.length) continue;
      hours.push(`${String(h).padStart(2, '0')}:00`);
      msptAvg.push(vals.reduce((s, n) => s + n, 0) / vals.length);
    }
    return { hours, msptAvg };
  }, [heatmapMapped]);

  const modChanges = useMemo(() => mapModDiff(ops), [ops]);
  const filteredModChanges = useMemo(() => {
    if (modFilter === 'all') return modChanges;
    return modChanges.filter((m) => m.kind === modFilter);
  }, [modChanges, modFilter]);

  const worldMapped = useMemo(() => mapWorldPressure(ops, dash), [ops, dash]);
  const world = worldMapped.ok ? worldMapped.world : undefined;
  const worldDims = world?.dimensions ?? [];
  const selectedWorldDim = worldDims.find((d) => d.id === selectedDimensionId) ?? worldDims[0];
  const worldClassifiers = world?.classifiers ?? [];
  const worldAllNormal = worldMapped.ok && worldClassifiers.length === 0;
  const selectedDimClassifiers = worldClassifiers.filter(
    (c) => selectedWorldDim && (c.dimension === selectedWorldDim.id || c.dimension === selectedWorldDim.label),
  );
  const totalEntities = sumDimField(worldDims, 'entities');
  const totalItems = sumDimField(worldDims, 'items');
  const totalLiving = sumDimField(worldDims, 'living');
  const totalLoadedChunks = sumDimField(worldDims, 'loadedChunks');
  const totalSpawnChunks = sumDimField(worldDims, 'spawnChunks');
  const totalForcedChunks = sumDimField(worldDims, 'forcedChunks');
  const totalModForcedChunks = sumDimField(worldDims, 'modForcedChunks');
  const forcedTicketTotal =
    totalForcedChunks != null || totalModForcedChunks != null
      ? (totalForcedChunks ?? 0) + (totalModForcedChunks ?? 0)
      : undefined;
  const forcedPct =
    forcedTicketTotal != null && totalLoadedChunks != null && totalLoadedChunks > 0
      ? (forcedTicketTotal / totalLoadedChunks) * 100
      : undefined;

  const filteredTopTypes = useMemo(() => {
    const types = selectedWorldDim?.topTypes ?? [];
    const q = entitySearch.trim().toLowerCase();
    if (!q) return types;
    return types.filter(
      (t) => t.type.toLowerCase().includes(q) || entityTypeLabel(t.type).toLowerCase().includes(q),
    );
  }, [selectedWorldDim, entitySearch]);

  const itemCount = selectedWorldDim?.items;
  const livingCount = selectedWorldDim?.living;
  const entityMix = [
    ...(isFiniteNumber(itemCount) ? [{ name: 'Items', value: itemCount, fill: '#f59e0b' }] : []),
    ...(isFiniteNumber(livingCount) ? [{ name: 'Living', value: livingCount, fill: '#34d399' }] : []),
  ];

  const storageMapped = useMemo(
    () => mapStorageTreeInputs(live, facts, ops),
    [live, facts, ops],
  );
  const storageTreemapTree = useMemo(
    () => (storageMapped.ok ? buildStorageTreemapTree(storageMapped.input) : null),
    [storageMapped],
  );
  const storageTotalGb = storageMapped.ok ? storageMapped.input.totalGb : undefined;
  const diskProjection = useMemo(() => {
    const fromDash = asRecord(dash.disk_projection);
    if (Object.keys(fromDash).length) return fromDash;
    const fromFacts = asRecord(asRecord(facts.optional).disk_projection);
    return Object.keys(fromFacts).length ? fromFacts : null;
  }, [dash, facts]);
  const diskProjSeries = asArray<Record<string, unknown>>(diskProjection?.history).length
    ? asArray<Record<string, unknown>>(diskProjection?.history)
    : asArray<Record<string, unknown>>(diskProjection?.series);
  const diskProjChartHistory = diskProjSeries.flatMap((row) => {
    const diskPct = isFiniteNumber(row.diskPct)
      ? row.diskPct
      : isFiniteNumber(row.disk_pct)
        ? row.disk_pct
        : isFiniteNumber(row.disk_use_pct)
          ? row.disk_use_pct
          : undefined;
    const day = str(row.day);
    const date = str(row.date);
    if (!day || !isFiniteNumber(diskPct)) return [];
    return [{ day, date: date || day, diskPct }];
  });
  const diskProjDays = diskProjection != null ? (isFiniteNumber(diskProjection.days_until_full) ? diskProjection.days_until_full : undefined) : undefined;
  const diskProjPct = diskProjection != null ? (isFiniteNumber(diskProjection.disk_use_pct) ? diskProjection.disk_use_pct : undefined) : undefined;

  const digestRows = useMemo(() => parseDigestHistory(digestQ.data), [digestQ.data]);
  const latestDigest = digestRows[0];

  const copyMarkdownSummary = () => {
    if (!latestDigest) return;
    const disk =
      latestDigest.diskGrowthGb != null && Number.isFinite(latestDigest.diskGrowthGb)
        ? `+${latestDigest.diskGrowthGb.toFixed(1)} GB`
        : '—';
    const generated = latestDigest.generatedAt
      ? new Date(latestDigest.generatedAt).toLocaleDateString()
      : 'Weekly';
    const md = `### WatchTower Weekly Ops Digest (${generated})
- **Health Grade:** ${latestDigest.gradeWord || '—'}
- **Crash Reports:** ${latestDigest.crashCount} crashes
- **Disk Growth:** ${disk}
- **Summary:** ${latestDigest.summary}
`;
    void navigator.clipboard.writeText(md);
    setCopiedDigest(true);
    setTimeout(() => setCopiedDigest(false), 2000);
  };

  const filteredConfigProps = useMemo(() => {
    const q = configSearch.toLowerCase();
    return configProperties.filter((p) => {
      const bucket = configVerdictBucket(p.verdict);
      const matchFilter = configPropFilter === 'all' || bucket === configPropFilter;
      const matchSearch = q === '' || p.title.toLowerCase().includes(q) || p.key.toLowerCase().includes(q);
      return matchFilter && matchSearch;
    });
  }, [configProperties, configPropFilter, configSearch]);

  const summary = summaryMapped.ok ? summaryMapped.summary : undefined;
  const compareEntries = summary ? Object.entries(summary.compare) : [];
  const playerBins = binsMapped.ok ? binsMapped.bins : [];
  const dailyRows = dailyMapped.ok ? dailyMapped.rows : [];
  const dailyTpsBars = dailyRows.flatMap((d) =>
    isFiniteNumber(d.tps) ? [{ name: d.day, label: d.date, value: d.tps }] : [],
  );
  const dailyMsptBars = dailyRows.flatMap((d) =>
    isFiniteNumber(d.mspt) ? [{ name: d.day, label: d.date, value: d.mspt }] : [],
  );
  const dailyHeapBars = dailyRows.flatMap((d) =>
    isFiniteNumber(d.heap) ? [{ name: d.day, label: d.date, value: d.heap }] : [],
  );
  const dailyCpuBars = dailyRows.flatMap((d) =>
    isFiniteNumber(d.cpu) ? [{ name: d.day, label: d.date, value: d.cpu }] : [],
  );
  const meanHeap = dailyHeapBars.length
    ? dailyHeapBars.reduce((s, r) => s + r.value, 0) / dailyHeapBars.length
    : undefined;
  const meanCpu = dailyCpuBars.length
    ? dailyCpuBars.reduce((s, r) => s + r.value, 0) / dailyCpuBars.length
    : undefined;
  const dailyWindowMs = (windowRange === '30d' ? 30 : 7) * DAY_MS;
  const dailyTpsChart = dailyTpsBars.length ? dailyChartProps('tps', 'TPS', dailyTpsBars, INK_TPS) : null;
  const dailyMsptChart = dailyMsptBars.length ? dailyChartProps('mspt', 'MSPT', dailyMsptBars, INK_MSPT) : null;
  const dailyHeapChart = dailyHeapBars.length ? dailyChartProps('heap', 'Heap', dailyHeapBars, INK_HEAP) : null;
  const dailyCpuChart = dailyCpuBars.length ? dailyChartProps('cpu', 'CPU', dailyCpuBars, INK_CPU) : null;
  const insightsTabItems = useMemo(
    () =>
      INSIGHTS_NAV.map((t) => {
        const Icon = t.icon;
        return {
          id: t.id,
          label: (
            <>
              <Icon size={13} className="wt-hero-tab__icon" aria-hidden />
              {t.label}
            </>
          ),
        };
      }),
    [],
  );

  const worstLagBin = playerBins.reduce<(typeof playerBins)[number] | undefined>((best, b) => {
    if (!isFiniteNumber(b.avgMspt)) return best;
    if (!best || !isFiniteNumber(best.avgMspt) || b.avgMspt > best.avgMspt) return b;
    return best;
  }, undefined);
  const usualBin = playerBins.reduce<(typeof playerBins)[number] | undefined>((best, b) => {
    const score = isFiniteNumber(b.share) ? b.share : isFiniteNumber(b.minutes) ? b.minutes : undefined;
    if (score == null) return best;
    const bestScore = best
      ? (isFiniteNumber(best.share) ? best.share : isFiniteNumber(best.minutes) ? best.minutes : undefined)
      : undefined;
    if (bestScore == null || score > bestScore) return b;
    return best;
  }, undefined);
  const dipBin = playerBins.reduce<(typeof playerBins)[number] | undefined>((best, b) => {
    if (!isFiniteNumber(b.avgTps)) return best;
    if (!best || !isFiniteNumber(best.avgTps) || b.avgTps < best.avgTps) return b;
    return best;
  }, undefined);
  const loadMsptSeries = playerBins.filter((b) => isFiniteNumber(b.avgMspt));

  return (
    <DeskPage>
      {/* 1. Page Header with Lookback Window Switcher */}
      <PageHeader
        group="Monitor"
        title="Insights"
        sub="Long-range performance rollups, 7x24 schedule patterns, storage runway, JVM audits, and weekly digest."
        aside={
          <div className="flex items-center gap-1.5 font-mono text-xs">
            <span className="text-muted-foreground mr-1">Lookback:</span>
            <button
              type="button"
              onClick={() => setWindowRange('7d')}
              className={wtSegmentToggle(windowRange === '7d')}
            >
              7 Days
            </button>
            <button
              type="button"
              onClick={() => setWindowRange('30d')}
              className={wtSegmentToggle(windowRange === '30d')}
            >
              30 Days
            </button>
          </div>
        }
      />

      <div className="overflow-x-auto">
        <HeroTabNav
          layoutGroupId="insights-section"
          aria-label="Insights sections"
          items={insightsTabItems}
          value={activeTabId}
          onChange={(id) => selectTab(id as InsightsNavId)}
          stretch
          embedded
          size="sm"
          scroll
        />
      </div>

      {/* ========================================================================= */}
      {/* TAB 1: OVERVIEW */}
      {/* ========================================================================= */}
      {activeTabId === 'overview' && (
        <div className="space-y-6">
          {perfQ.isError ? (
            <InsightsWindowErrorPlate />
          ) : (
            <>
          {!summary ? (
            <InsightsEmptyPlate>No overview summary for this window.</InsightsEmptyPlate>
          ) : (
            <>
          <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
            <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-3 font-mono">
              <span className="wt-meta text-[0.65rem] text-muted-foreground block">AVG TPS</span>
              <span className="wt-display text-2xl text-[color:var(--wt-ok)] tabular-nums">{finiteText(summary.tpsAvg, 2)}</span>
              <span className="text-[0.65rem] text-muted-foreground block">Target 20.0 TPS</span>
            </div>
            <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-3 font-mono">
              <span className="wt-meta text-[0.65rem] text-muted-foreground block">MSPT P95</span>
              <span className="wt-display text-2xl text-foreground tabular-nums">{isFiniteNumber(summary.msptP95) ? `${finiteText(summary.msptP95, 1)}ms` : '—'}</span>
              <span className="text-[0.65rem] text-muted-foreground block">50ms Budget</span>
            </div>
            <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-3 font-mono">
              <span className="wt-meta text-[0.65rem] text-muted-foreground block">LOW-TPS MINUTES</span>
              <span className="wt-display text-2xl text-[color:var(--wt-ok)] tabular-nums">{finiteText(summary.lowTpsMin)}</span>
              <span className="text-[0.65rem] text-muted-foreground block">Zero sub-18 dips</span>
            </div>
            <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-3 font-mono">
              <span className="wt-meta text-[0.65rem] text-muted-foreground block">PEAK PLAYERS</span>
              <span className="wt-display text-2xl text-primary tabular-nums">{finiteText(summary.playersPeak)}</span>
              <span className="text-[0.65rem] text-muted-foreground block">Highest concurrency</span>
            </div>
          </div>

          <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-xs">
            <div>
              <span className="text-[0.65rem] text-muted-foreground block">Sample Coverage</span>
              <span className="font-bold text-foreground tabular-nums">{isFiniteNumber(summary.sampleMinutes) ? `${summary.sampleMinutes.toLocaleString()} min` : '—'}</span>
            </div>
            <div>
              <span className="text-[0.65rem] text-muted-foreground block">Sticky Episodes</span>
              <span className="font-bold text-foreground tabular-nums">{isFiniteNumber(summary.stickyCount) ? `${summary.stickyCount} flagged` : '—'}</span>
            </div>
            <div>
              <span className="text-[0.65rem] text-muted-foreground block">Outlier Minutes</span>
              <span className="font-bold text-foreground tabular-nums">{isFiniteNumber(summary.outlierCount) ? `${summary.outlierCount} minutes` : '—'}</span>
            </div>
            <div>
              <span className="text-[0.65rem] text-muted-foreground block">Related Events</span>
              <span className="font-bold text-foreground tabular-nums">{isFiniteNumber(summary.relatedCount) ? `${summary.relatedCount} linked` : '—'}</span>
            </div>
          </div>
            </>
          )}

          <div className="space-y-3">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <Activity size={14} className="text-primary" />
                <h3 className="m-0 font-mono text-xs font-bold text-foreground uppercase tracking-wider">
                  Daily Average Telemetry ({windowRange === '30d' ? 'Past 30 Days' : 'Past 7 Days'})
                </h3>
              </div>
              <span className="font-mono text-[0.68rem] text-muted-foreground">
                Aggregated daily mean values across 24-hour tick cycles
              </span>
            </div>

            {!dailyMapped.ok ? (
              <InsightsEmptyPlate>No daily series for this window.</InsightsEmptyPlate>
            ) : (
            <div className="grid grid-cols-1 md:grid-cols-2 2xl:grid-cols-4 gap-3.5">
              {dailyTpsChart ? (
                <MetricChartPlate
                  label="Daily Avg TPS"
                  hint="20.0 target · daily mean"
                  value={finiteText(summary?.tpsAvg, 2)}
                  unit="TPS"
                  ink={INK_TPS}
                  tracks={dailyTpsChart.tracks}
                  points={dailyTpsChart.points}
                  xLabels={dailyTpsChart.xLabels}
                  timestampsMs={dailyTpsChart.timestampsMs}
                  windowMs={dailyWindowMs}
                  chartUnit="TPS"
                  yDomain={[18, 20.5]}
                  referenceLines={[{ y: 20, label: 'Target', color: INK_TPS }]}
                  chartClassName="min-h-[12rem]"
                />
              ) : (
                <InsightsEmptyPlate>No TPS samples.</InsightsEmptyPlate>
              )}

              {dailyMsptChart ? (
                <MetricChartPlate
                  label="Daily Avg MSPT"
                  hint={`50ms budget · ${windowRange} window`}
                  value={isFiniteNumber(summary?.msptP95) ? finiteText(summary.msptP95, 1) : '—'}
                  unit="ms P95"
                  ink={INK_MSPT}
                  tracks={dailyMsptChart.tracks}
                  points={dailyMsptChart.points}
                  xLabels={dailyMsptChart.xLabels}
                  timestampsMs={dailyMsptChart.timestampsMs}
                  windowMs={dailyWindowMs}
                  chartUnit="ms"
                  yDomain={[0, 60]}
                  referenceLines={[{ y: 50, label: '50ms budget', color: 'var(--wt-danger)' }]}
                  chartClassName="min-h-[12rem]"
                />
              ) : (
                <InsightsEmptyPlate>No MSPT samples.</InsightsEmptyPlate>
              )}

              {dailyHeapChart ? (
                <MetricChartPlate
                  label="Daily Avg Heap"
                  hint="JVM heap · daily mean"
                  value={finiteText(meanHeap, 1)}
                  unit="GB"
                  ink={INK_HEAP}
                  tracks={dailyHeapChart.tracks}
                  points={dailyHeapChart.points}
                  xLabels={dailyHeapChart.xLabels}
                  timestampsMs={dailyHeapChart.timestampsMs}
                  windowMs={dailyWindowMs}
                  chartUnit="GB"
                  yDomain={[0, 8.5]}
                  chartClassName="min-h-[12rem]"
                />
              ) : (
                <InsightsEmptyPlate>No heap samples.</InsightsEmptyPlate>
              )}

              {dailyCpuChart ? (
                <MetricChartPlate
                  label="Daily Avg CPU"
                  hint="Host cores · daily mean"
                  value={finiteText(meanCpu, 0)}
                  unit="%"
                  ink={INK_CPU}
                  tracks={dailyCpuChart.tracks}
                  points={dailyCpuChart.points}
                  xLabels={dailyCpuChart.xLabels}
                  timestampsMs={dailyCpuChart.timestampsMs}
                  windowMs={dailyWindowMs}
                  chartUnit="%"
                  yDomain={[0, 100]}
                  chartClassName="min-h-[12rem]"
                />
              ) : (
                <InsightsEmptyPlate>No CPU samples.</InsightsEmptyPlate>
              )}
            </div>
            )}
          </div>

          {compareEntries.length ? (
          <div className="space-y-3">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2">
                <TrendingUp size={14} className="text-primary" />
                <h3 className="m-0 font-mono text-xs font-bold text-foreground uppercase tracking-wider">
                  Period Compare ({windowRange === '30d' ? 'Past 4 Weeks' : 'Past 7 Days'})
                </h3>
              </div>
              <span className="font-mono text-[0.68rem] text-muted-foreground">
                {windowRange === '30d' ? 'This 4 weeks vs prior 4 weeks' : 'This week vs last week'}
              </span>
            </div>
            <PeriodCompareGrid
              entries={compareEntries}
              windowRange={windowRange}
              daily={dailyRows}
            />
          </div>
          ) : (
            <InsightsEmptyPlate>No period compare for this window.</InsightsEmptyPlate>
          )}

          <div className="grid gap-6 lg:grid-cols-12">
            <div className="space-y-6 lg:col-span-7">
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <FileText className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">Actionable Takeaways</h3>
                  </div>
                  <span className="font-mono text-xs text-muted-foreground">{takeaways.length} insights</span>
                </div>
                <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
                  {takeaways.length ? takeaways.map((t) => (
                    <div key={t.id} className="p-3 space-y-1 hover:bg-[color:var(--wt-bg0)] transition-colors">
                      <div className="flex items-center justify-between">
                        <span className="font-bold text-foreground">{t.title}</span>
                        <Badge variant="outline" className={cn(
                          'text-[0.62rem] uppercase font-bold',
                          t.severity === 'ok'
                            ? wtSeverityBadge('ok', 'text-[0.62rem]')
                            : t.severity === 'warn'
                              ? wtSeverityBadge('warn', 'text-[0.62rem]')
                              : wtSeverityBadge('info', 'text-[0.62rem]'),
                        )}>
                          {t.severity}
                        </Badge>
                      </div>
                      <p className="text-[0.7rem] text-muted-foreground leading-relaxed m-0">{t.detail}</p>
                    </div>
                  )) : (
                    <div className="p-3 font-mono text-xs text-muted-foreground">No takeaways for this window.</div>
                  )}
                </div>
              </Plate>
            </div>

            <div className="space-y-6 lg:col-span-5">
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <h3 className="m-0 font-heading text-xs font-bold text-foreground">Metric Correlations (Pearson r)</h3>
                </div>
                <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
                  {incidents.correlations.length ? incidents.correlations.map((c) => (
                    <div key={c.id} className="p-3 space-y-1 hover:bg-[color:var(--wt-bg0)] transition-colors">
                      <div className="flex justify-between items-center">
                        <span className="font-bold text-foreground">{c.label}</span>
                        <Badge variant="outline" className="text-[0.68rem] text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] font-mono font-bold tabular-nums">
                          r = {finiteText(c.r, 2)}
                        </Badge>
                      </div>
                      <p className="text-[0.7rem] text-muted-foreground leading-relaxed m-0">{c.detail}</p>
                    </div>
                  )) : (
                    <div className="p-3 font-mono text-xs text-muted-foreground">No correlations for this window.</div>
                  )}
                </div>
              </Plate>
            </div>
          </div>
            </>
          )}
        </div>
      )}

      {activeTabId === 'schedule' && (
        <div className="space-y-6">
          {perfQ.isError ? (
            <InsightsWindowErrorPlate />
          ) : (
            <>
          <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
            <div>
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <Zap className="h-3.5 w-3.5 text-[color:var(--wt-warn)] shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">Peak Load Windows (Busy Hours)</h3>
                  </div>
                  <Badge variant="outline" className="text-[0.65rem] text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)] font-semibold">
                    Highest Concurrency
                  </Badge>
                </div>
                <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
                  {busyQuiet.busy.length ? busyQuiet.busy.map((h, i) => {
                    const isBusiest = i === 0;
                    const playerPct = isFiniteNumber(h.avgPlayers) ? Math.min(100, (h.avgPlayers / Math.max(h.maxPlayers ?? h.avgPlayers, 1)) * 100) : 0;
                    return (
                      <div
                        key={`${h.rank}-${h.hour}`}
                        className={cn(
                          'p-3.5 flex items-center justify-between transition-colors',
                          isBusiest
                            ? wtRowHighlight('warn')
                            : 'hover:bg-[color:var(--wt-bg0)]'
                        )}
                      >
                        <div className="flex items-center gap-3">
                          <span className={cn('font-bold text-sm', isBusiest ? 'text-[color:var(--wt-warn)] font-extrabold text-base' : 'text-[color:var(--wt-warn)] opacity-80')}>
                            #{h.rank}
                          </span>
                          <div>
                            <div className="flex items-center gap-2">
                              <p className="font-bold text-foreground text-sm m-0">{h.hour} {resolvedZone}</p>
                              {isBusiest && (
                                <Badge variant="outline" className="text-[0.58rem] uppercase font-bold text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_20%,transparent)] px-1 py-0">
                                  Busiest Overall
                                </Badge>
                              )}
                            </div>
                            <p className="text-[0.68rem] text-muted-foreground m-0">{h.label}</p>
                          </div>
                        </div>
                        <div className="text-right space-y-1">
                          <span className="font-bold text-foreground tabular-nums block">
                            {finiteText(h.avgPlayers, 1)} avg{isFiniteNumber(h.maxPlayers) ? ` (${h.maxPlayers} max)` : ''}
                          </span>
                          <div className="w-28 h-1.5 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] ml-auto overflow-hidden">
                            <div style={{ width: `${playerPct}%` }} className="h-full bg-[color:var(--wt-warn)]" />
                          </div>
                          <span className="block text-[0.65rem] text-muted-foreground tabular-nums">
                            {isFiniteNumber(h.avgMspt) ? `${finiteText(h.avgMspt, 1)}ms MSPT` : '—'}
                          </span>
                        </div>
                      </div>
                    );
                  }) : (
                    <div className="p-3.5 font-mono text-xs text-muted-foreground">No peak hours for this window.</div>
                  )}
                </div>
              </Plate>
            </div>

            <div>
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <Moon className="h-3.5 w-3.5 text-[color:var(--wt-ok)] shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">Quiet Maintenance Windows</h3>
                  </div>
                  <Badge variant="outline" className="text-[0.65rem] text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)] font-semibold">
                    Safe Restart Slot
                  </Badge>
                </div>
                <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
                  {busyQuiet.quiet.length ? busyQuiet.quiet.map((h, i) => {
                    const isQuietest = i === 0;
                    const quietScale = Math.max(
                      0,
                      ...busyQuiet.quiet.map((q) => (isFiniteNumber(q.avgPlayers) ? q.avgPlayers : 0)),
                    );
                    const playerPct = isFiniteNumber(h.avgPlayers) && quietScale > 0
                      ? Math.min(100, (h.avgPlayers / quietScale) * 100)
                      : 0;
                    return (
                      <div
                        key={`${h.rank}-${h.hour}`}
                        className={cn(
                          'p-3.5 flex items-center justify-between transition-colors',
                          isQuietest
                            ? wtRowHighlight('ok')
                            : 'hover:bg-[color:var(--wt-bg0)]'
                        )}
                      >
                        <div className="flex items-center gap-3">
                          <span className={cn('font-bold text-sm', isQuietest ? 'text-[color:var(--wt-ok)] font-extrabold text-base' : 'text-[color:var(--wt-ok)] opacity-80')}>
                            #{h.rank}
                          </span>
                          <div>
                            <div className="flex items-center gap-2">
                              <p className="font-bold text-foreground text-sm m-0">{h.hour} {resolvedZone}</p>
                              {isQuietest && (
                                <Badge variant="outline" className="text-[0.58rem] uppercase font-bold text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_20%,transparent)] px-1 py-0">
                                  Quietest Overall
                                </Badge>
                              )}
                            </div>
                            <p className="text-[0.68rem] text-muted-foreground m-0">{h.label}</p>
                          </div>
                        </div>
                        <div className="text-right space-y-1">
                          <span className="font-bold text-[color:var(--wt-ok)] tabular-nums block">{finiteText(h.avgPlayers, 1)} avg</span>
                          <div className="w-28 h-1.5 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] ml-auto overflow-hidden">
                            <div style={{ width: `${playerPct}%` }} className="h-full bg-[color:var(--wt-ok)]" />
                          </div>
                          <span className="block text-[0.65rem] text-muted-foreground tabular-nums">
                            {isFiniteNumber(h.avgMspt) ? `${finiteText(h.avgMspt, 1)}ms MSPT` : '—'}
                          </span>
                        </div>
                      </div>
                    );
                  }) : (
                    <div className="p-3.5 font-mono text-xs text-muted-foreground">No quiet hours for this window.</div>
                  )}
                </div>
              </Plate>
            </div>
          </div>

          {!heatmapMapped.ok ? (
            <InsightsEmptyPlate>No hour-of-week heatmap for this window.</InsightsEmptyPlate>
          ) : (
            <>
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Activity className="h-3.5 w-3.5 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  1. MSPT Tick Latency Matrix · 7x24 (Mon–Sun × 24h {resolvedZone})
                </h3>
              </div>
              <Badge variant="outline" className="font-mono text-xs text-foreground">
                50ms Budget Scale
              </Badge>
            </div>
            <div className="p-4">
              <DeskScheduleHeatmap mode="mspt" values={heatmapMapped.mspt} zoneLabel={resolvedZone} />
            </div>
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Zap className="h-3.5 w-3.5 text-[color:var(--wt-ok)] shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  2. TPS Tick Rate Stability Matrix · 7x24 (Mon–Sun × 24h {resolvedZone})
                </h3>
              </div>
              <Badge variant="outline" className="font-mono text-xs text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))]">
                20.0 Target Rate
              </Badge>
            </div>
            <div className="p-4">
              <DeskScheduleHeatmap mode="tps" values={heatmapMapped.tps} zoneLabel={resolvedZone} />
            </div>
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Users className="h-3.5 w-3.5 text-sky-400 shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  3. Player Concurrency Matrix · 7x24 (Mon–Sun × 24h {resolvedZone})
                </h3>
              </div>
              <Badge variant="outline" className="font-mono text-xs text-sky-400 border-sky-500/40">
                Players
              </Badge>
            </div>
            <div className="p-4">
              <DeskScheduleHeatmap mode="players" values={heatmapMapped.players} zoneLabel={resolvedZone} />
            </div>
          </Plate>
            </>
          )}

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Clock className="h-3.5 w-3.5 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  24-Hour Diurnal MSPT Composite Curve (00:00 to 23:00 {resolvedZone})
                </h3>
              </div>
              <span className="font-mono text-xs text-muted-foreground">Hours with samples only</span>
            </div>
            <div className="p-4">
              {diurnalSeries.hours.length ? (
                <SeriesChart
                  className="h-44"
                  points={diurnalSeries.hours.length}
                  mode="line"
                  xLabels={diurnalSeries.hours}
                  valueAtFull={50}
                  unit=" ms"
                  formatValue={(v) => `${v.toFixed(1)} ms`}
                  tracks={[
                    {
                      id: 'diurnal-mspt',
                      label: 'Diurnal MSPT',
                      series: diurnalSeries.msptAvg,
                      color: 'var(--wt-warn, #e0a458)',
                    },
                  ]}
                />
              ) : (
                <p className="m-0 font-mono text-xs text-muted-foreground">No sampled hours to plot.</p>
              )}
            </div>
          </Plate>
            </>
          )}
        </div>
      )}

      {activeTabId === 'load' && (
        <div className="space-y-6">
          {perfQ.isError ? (
            <InsightsWindowErrorPlate />
          ) : !binsMapped.ok ? (
            <InsightsEmptyPlate>No load bands for this window.</InsightsEmptyPlate>
          ) : (
            <>
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-3">
            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <GaugeIcon className="h-3.5 w-3.5 text-[color:var(--wt-warn)] shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      LAG IS WORST WITH
                    </span>
                  </div>
                  <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)] text-[color:var(--wt-warn)] border font-semibold shrink-0">
                    Peak Load
                  </Badge>
                </div>
                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="wt-display text-2xl text-foreground">
                      {worstLagBin?.band ? `${worstLagBin.band} Online` : '—'}
                    </span>
                    <span className="font-mono text-xs font-bold text-[color:var(--wt-warn)] tabular-nums">
                      {isFiniteNumber(worstLagBin?.avgMspt) ? `${finiteText(worstLagBin.avgMspt, 1)}ms MSPT` : '—'}
                    </span>
                  </div>
                  <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                    Highest average tick time among player bands in this window.
                  </p>
                  {isFiniteNumber(worstLagBin?.avgMspt) ? (
                  <div className="space-y-1 font-mono text-xs">
                    <div className="flex justify-between text-muted-foreground text-[0.68rem]">
                      <span>Tick Budget Usage</span>
                      <span>{finiteText(worstLagBin.avgMspt, 1)}ms / 50ms Budget</span>
                    </div>
                    <HashMeter value={Math.min(100, (worstLagBin.avgMspt / 50) * 100)} ink="var(--wt-warn)" trackClassName="h-2 border border-border" />
                  </div>
                  ) : null}
                </div>
              </div>
              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground">Impact vs 50ms budget</span>
                <span className="font-mono text-[0.65rem] text-[color:var(--wt-warn)] font-bold">Monitored</span>
              </div>
            </Plate>

            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <Clock className="h-3.5 w-3.5 text-primary shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      SERVER USUALLY HAS
                    </span>
                  </div>
                  <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-primary/40 bg-primary/10 text-primary border font-semibold shrink-0">
                    Dominant Band
                  </Badge>
                </div>
                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="wt-display text-2xl text-foreground">
                      {usualBin?.band ? `${usualBin.band} Online` : '—'}
                    </span>
                    <span className="font-mono text-xs font-bold text-[color:var(--wt-ok)] tabular-nums">
                      {isFiniteNumber(usualBin?.share) ? `${finiteText(usualBin.share, 0)}% of Time` : '—'}
                    </span>
                  </div>
                  <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                    {isFiniteNumber(usualBin?.minutes)
                      ? `${usualBin.minutes.toLocaleString()} sampled minutes in this concurrency band.`
                      : 'Dominant concurrency band by share of sampled time.'}
                  </p>
                  {isFiniteNumber(usualBin?.share) ? (
                  <div className="space-y-1 font-mono text-xs">
                    <div className="flex justify-between text-muted-foreground text-[0.68rem]">
                      <span>Time Share in Window</span>
                      <span>{finiteText(usualBin.share, 0)}%</span>
                    </div>
                    <HashMeter value={usualBin.share} ink="var(--wt-ok)" trackClassName="h-2 border border-border" />
                  </div>
                  ) : null}
                </div>
              </div>
              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground">Primary Operating Band</span>
                <span className="font-mono text-[0.65rem] text-[color:var(--wt-ok)] font-bold">Stable</span>
              </div>
            </Plate>

            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <TrendingDown className="h-3.5 w-3.5 text-[color:var(--wt-warn)] shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      TICK RATE DIPS WITH
                    </span>
                  </div>
                  <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)] text-[color:var(--wt-ok)] border font-semibold shrink-0">
                    Lowest TPS band
                  </Badge>
                </div>
                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="wt-display text-2xl text-foreground">
                      {dipBin?.band ? `${dipBin.band} Online` : '—'}
                    </span>
                    <span className="font-mono text-xs font-bold text-[color:var(--wt-ok)] tabular-nums">
                      {isFiniteNumber(dipBin?.avgTps) ? `${finiteText(dipBin.avgTps, 1)} Avg TPS` : '—'}
                    </span>
                  </div>
                  <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                    Lowest average tick rate among player bands in this window.
                  </p>
                  <div className="grid grid-cols-2 gap-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-xs">
                    <div>
                      <span className="text-muted-foreground text-[0.65rem] block">Outlier Minutes</span>
                      <span className="font-bold text-foreground tabular-nums">{finiteText(dipBin?.outliers)}</span>
                    </div>
                    <div>
                      <span className="text-muted-foreground text-[0.65rem] block">Avg MSPT</span>
                      <span className="font-bold text-[color:var(--wt-ok)] tabular-nums">{isFiniteNumber(dipBin?.avgMspt) ? `${finiteText(dipBin.avgMspt, 1)}ms` : '—'}</span>
                    </div>
                  </div>
                </div>
              </div>
              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground">From player bins</span>
                <span className="font-mono text-[0.65rem] text-[color:var(--wt-ok)] font-bold">Mapped</span>
              </div>
            </Plate>
          </div>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Users className="h-3.5 w-3.5 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Concurrency Load Bands & Resource Scaling Table ({playerBins.length} Bands)
                </h3>
              </div>
              <MetaButton
                type="button"
                onClick={() => {
                  const csv = `Band,Minutes,SharePct,AvgMspt,AvgTps,AvgHeapGb,AvgCpuPct,Outliers\n${playerBins.map((b) => `${b.band},${b.minutes ?? ''},${b.share ?? ''},${b.avgMspt ?? ''},${b.avgTps ?? ''},${b.avgHeap ?? ''},${b.avgCpu ?? ''},${b.outliers ?? ''}`).join('\n')}`;
                  const blob = new Blob([csv], { type: 'text/csv' });
                  const url = URL.createObjectURL(blob);
                  const a = document.createElement('a');
                  a.href = url;
                  a.download = `watchtower-load-scaling-${windowRange}.csv`;
                  a.click();
                  URL.revokeObjectURL(url);
                }}
                className="text-xs py-1 px-2.5 font-mono"
              >
                <Download size={12} className="inline mr-1" />
                Export CSV Telemetry
              </MetaButton>
            </div>
            <div className="p-4 overflow-x-auto">
              <table className="w-full text-left font-mono text-xs">
                <thead>
                  <tr className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] text-muted-foreground text-[0.68rem] uppercase">
                    <th className="py-2 px-3 font-semibold">Player Band</th>
                    <th className="py-2 px-2 font-semibold">Sample Time</th>
                    <th className="py-2 px-2 font-semibold">Share %</th>
                    <th className="py-2 px-3 font-semibold">Avg MSPT (Budget: 50ms)</th>
                    <th className="py-2 px-2 font-semibold">Avg TPS</th>
                    <th className="py-2 px-2 font-semibold">Avg Heap</th>
                    <th className="py-2 px-2 font-semibold">Avg CPU</th>
                    <th className="py-2 px-2 font-semibold">Outliers</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-[color:var(--wt-line)]">
                  {playerBins.map((b) => (
                    <tr key={b.band} className="hover:bg-[color:var(--wt-bg0)] transition-colors">
                      <td className="py-3 px-3 font-bold text-foreground">{b.band} online</td>
                      <td className="py-3 px-2 text-muted-foreground tabular-nums">{isFiniteNumber(b.minutes) ? `${b.minutes.toLocaleString()} min` : '—'}</td>
                      <td className="py-3 px-2 text-muted-foreground tabular-nums">{isFiniteNumber(b.share) ? `${b.share}%` : '—'}</td>
                      <td className="py-3 px-3">
                        <div className="space-y-1">
                          <div className="flex justify-between items-center text-[0.7rem]">
                            <span className="font-bold text-foreground tabular-nums">{isFiniteNumber(b.avgMspt) ? `${finiteText(b.avgMspt, 1)}ms` : '—'}</span>
                            <span className="text-[0.65rem] text-muted-foreground tabular-nums">{isFiniteNumber(b.avgMspt) ? `${((b.avgMspt / 50) * 100).toFixed(0)}%` : '—'}</span>
                          </div>
                          <div className="w-32 h-1.5 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)]">
                            <div
                              style={{ width: isFiniteNumber(b.avgMspt) ? `${Math.min(100, (b.avgMspt / 50) * 100)}%` : '0%' }}
                              className={cn('h-full', isFiniteNumber(b.avgMspt) && b.avgMspt >= 45 ? 'bg-[color:var(--wt-warn)]' : 'bg-[color:var(--wt-ok)]')}
                            />
                          </div>
                        </div>
                      </td>
                      <td className="py-3 px-2">
                        <Badge variant="outline" className="text-[0.65rem] text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] tabular-nums">
                          {finiteText(b.avgTps, 1)}
                        </Badge>
                      </td>
                      <td className="py-3 px-2 text-muted-foreground tabular-nums">{isFiniteNumber(b.avgHeap) ? `${finiteText(b.avgHeap, 1)} GB` : '—'}</td>
                      <td className="py-3 px-2 text-muted-foreground tabular-nums">{isFiniteNumber(b.avgCpu) ? `${b.avgCpu}%` : '—'}</td>
                      <td className="py-3 px-2 text-[color:var(--wt-warn)] font-bold tabular-nums">{finiteText(b.outliers)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Plate>

          <div className="grid gap-6 lg:grid-cols-12">
            <div className="lg:col-span-7">
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <Activity className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                      MSPT Scaling Across Concurrency Tiers
                    </h3>
                  </div>
                  <span className="font-mono text-xs text-muted-foreground">50ms Budget Line</span>
                </div>
                <div className="p-4 space-y-3 font-mono text-xs">
                  {loadMsptSeries.length ? (
                    <SeriesChart
                      className="h-44"
                      points={loadMsptSeries.length}
                      mode="line"
                      xLabels={loadMsptSeries.map((b) => b.band)}
                      valueAtFull={50}
                      unit=" ms"
                      formatValue={(v) => `${v.toFixed(1)} ms`}
                      tracks={[
                        {
                          id: 'mspt-band',
                          label: 'Avg MSPT',
                          series: loadMsptSeries.map((b) => b.avgMspt as number),
                          color: 'var(--wt-warn, #e0a458)',
                        },
                      ]}
                    />
                  ) : (
                    <p className="m-0 font-mono text-xs text-muted-foreground">No MSPT samples across bands.</p>
                  )}
                </div>
              </Plate>
            </div>

            <div className="space-y-6 lg:col-span-5">
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <Cpu className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                      Resource Pressure Forensics
                    </h3>
                  </div>
                  <Badge variant="outline" className="text-xs text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))]">Mapped</Badge>
                </div>
                <div className="p-4 space-y-3 font-mono text-xs">
                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-2">
                    <div className="flex justify-between items-center">
                      <span className="text-muted-foreground">Heap by band:</span>
                      <span className="font-bold text-foreground tabular-nums">{finiteText(usualBin?.avgHeap, 1)} GB</span>
                    </div>
                    <span className="text-[0.65rem] text-muted-foreground block">
                      Average heap in the dominant player band
                    </span>
                  </div>

                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-2">
                    <div className="flex justify-between items-center">
                      <span className="text-muted-foreground">CPU by band:</span>
                      <span className="font-bold text-foreground tabular-nums">{isFiniteNumber(usualBin?.avgCpu) ? `${usualBin.avgCpu}%` : '—'}</span>
                    </div>
                    {isFiniteNumber(usualBin?.avgCpu) ? (
                      <HashMeter value={usualBin.avgCpu} ink="var(--wt-ok)" trackClassName="h-1.5" />
                    ) : null}
                    <span className="text-[0.65rem] text-muted-foreground block">
                      Average host CPU in the dominant player band
                    </span>
                  </div>

                  <div className="flex justify-between items-center text-[0.68rem] pt-1">
                    <span className="text-muted-foreground">Pearson Correlation: —</span>
                    <MetaLink onClick={() => setPage('live')} className="text-xs">
                      Open Live Telemetry →
                    </MetaLink>
                  </div>
                </div>
              </Plate>
            </div>
          </div>
            </>
          )}
        </div>
      )}

      {/* ========================================================================= */}
      {/* TAB 4: INCIDENTS */}
      {/* ========================================================================= */}
      {activeTabId === 'incidents' && (
        <div className="space-y-6">
          {perfQ.isError ? (
            <InsightsWindowErrorPlate />
          ) : incidents.empty ? (
            <InsightsEmptyPlate>No incidents in this window.</InsightsEmptyPlate>
          ) : (
            <>
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Activity className="h-3.5 w-3.5 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Sticky Lag Episodes Dossier ({incidents.sticky.length})
                </h3>
              </div>
              <MetaLink onClick={() => setPage('issues')} className="text-xs">
                Open Issues Desk →
              </MetaLink>
            </div>
            <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
              {incidents.sticky.length ? incidents.sticky.map((e, i) => (
                <div key={`${e.startedAt}-${i}`} className="p-4 space-y-2 hover:bg-[color:var(--wt-bg0)] transition-colors">
                  <div className="flex items-center justify-between">
                    <div className="flex items-center gap-2.5">
                      <span className="h-2 w-2 rounded-full bg-[color:var(--wt-warn)] shrink-0" />
                      <span className="font-bold text-foreground">{e.narrative}</span>
                    </div>
                    <Badge variant="outline" className="text-[0.65rem] text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] tabular-nums">
                      {isFiniteNumber(e.peakMspt) ? `${finiteText(e.peakMspt, 1)}ms Peak MSPT` : '—'}
                    </Badge>
                  </div>
                  <div className="grid grid-cols-2 gap-2 text-[0.7rem] text-muted-foreground pt-1">
                    <div>Duration: <span className="font-semibold text-foreground tabular-nums">{isFiniteNumber(e.durationMin) ? `${finiteText(e.durationMin)} minutes` : '—'}</span></div>
                    <div>Started: <span className="font-semibold text-foreground">{formatWhen(e.startedAt)}</span></div>
                  </div>
                </div>
              )) : (
                <div className="p-3 font-mono text-xs text-muted-foreground">No sticky lag episodes in this window.</div>
              )}
            </div>
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                Outlier Minutes Forensic Log ({incidents.outliers.length})
              </h3>
            </div>
            <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
              {incidents.outliers.length ? incidents.outliers.map((o, idx) => (
                <div key={`${o.ts}-${idx}`} className="p-3 flex items-center justify-between hover:bg-[color:var(--wt-bg0)] transition-colors">
                  <div>
                    <span className="font-bold text-foreground">{formatWhen(o.ts)}</span>
                    <span className="text-[0.68rem] text-muted-foreground block">{o.reason.replace(/_/g, ' ') || '—'}</span>
                  </div>
                  <div className="text-right">
                    <span className="font-bold text-[color:var(--wt-warn)] tabular-nums">{isFiniteNumber(o.msptAvg) ? `${finiteText(o.msptAvg, 1)}ms MSPT` : '—'}</span>
                    <span className="block text-[0.68rem] text-muted-foreground tabular-nums">
                      {isFiniteNumber(o.playersMax) ? `${finiteText(o.playersMax)} players` : '—'}
                      {isFiniteNumber(o.memUsedGbAvg) ? ` · ${finiteText(o.memUsedGbAvg, 1)} GB RAM` : ''}
                    </span>
                  </div>
                </div>
              )) : (
                <div className="p-3 font-mono text-xs text-muted-foreground">No outlier minutes in this window.</div>
              )}
            </div>
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <h3 className="m-0 font-heading text-xs font-bold text-foreground">Metric Correlations (Pearson r)</h3>
            </div>
            <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
              {incidents.correlations.length ? incidents.correlations.map((c) => (
                <div key={c.id} className="p-3 space-y-1 hover:bg-[color:var(--wt-bg0)] transition-colors">
                  <div className="flex justify-between items-center">
                    <span className="font-bold text-foreground">{c.label}</span>
                    <Badge variant="outline" className="text-[0.68rem] text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] font-mono font-bold tabular-nums">
                      r = {finiteText(c.r, 2)}
                    </Badge>
                  </div>
                  <p className="text-[0.7rem] text-muted-foreground leading-relaxed m-0">{c.detail}</p>
                </div>
              )) : (
                <div className="p-3 font-mono text-xs text-muted-foreground">No correlations for this window.</div>
              )}
            </div>
          </Plate>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <h3 className="m-0 font-heading text-xs font-bold text-foreground">Related Events ({incidents.related.length})</h3>
            </div>
            <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
              {incidents.related.length ? incidents.related.map((e, i) => (
                <div key={`${e.ts}-${i}`} className="p-3 flex items-center justify-between gap-3 hover:bg-[color:var(--wt-bg0)] transition-colors">
                  <div className="min-w-0">
                    <span className="font-bold text-foreground block">{e.title}</span>
                    <span className="text-[0.7rem] text-muted-foreground leading-relaxed">{e.detail}</span>
                    <span className="block text-[0.65rem] text-muted-foreground pt-1">{formatWhen(e.ts)}</span>
                  </div>
                  {e.tabLink && isPageReady(e.tabLink as PageId) ? (
                    <MetaLink onClick={() => setPage(e.tabLink as PageId)} className="text-xs shrink-0">
                      Open →
                    </MetaLink>
                  ) : null}
                </div>
              )) : (
                <div className="p-3 font-mono text-xs text-muted-foreground">No related events in this window.</div>
              )}
            </div>
          </Plate>
            </>
          )}
        </div>
      )}

      {/* ========================================================================= */}
      {/* TAB 5: CONFIGS (3-SECTION INDUSTRIAL CONFIGS & JVM COMMAND DESK) */}
      {/* ========================================================================= */}
      {activeTabId === 'configs' && (
        configAuditQ.isError ? (
          <InsightsWindowErrorPlate />
        ) : (
        <div className="space-y-6">
          {/* Station 1: 3-Pillar Command Header */}
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-3">
            {/* Pillar 1: JVM Health & G1GC Baseline */}
            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <Cpu className="h-3.5 w-3.5 text-primary shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      JVM HEALTH & BASELINE
                    </span>
                  </div>
                  <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)] text-[color:var(--wt-warn)] border font-semibold shrink-0">
                    {jvmVerdict.replace(/_/g, ' ').toUpperCase() || '—'}
                  </Badge>
                </div>

                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <h4 className="font-heading text-sm font-bold text-foreground truncate">
                      {javaMajor != null ? `Java ${javaMajor}` : '—'}
                    </h4>
                    <span className="font-mono text-xs text-[color:var(--wt-ok)] font-semibold tabular-nums">
                      {gcPausePct != null ? `${finiteText(gcPausePct, 1)}% GC Pause` : '—'}
                    </span>
                  </div>

                  <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                    {jvmAdvice || '—'}
                  </p>

                  <div className="space-y-1 font-mono text-xs">
                    <div className="flex justify-between text-muted-foreground text-[0.68rem]">
                      <span>Aikar Baseline Coverage</span>
                      <span className="text-[color:var(--wt-ok)] font-semibold tabular-nums">
                        {coverageMatched != null && coverageExpected != null
                          ? coverageExpected > 0
                            ? `${Math.round(coveragePct ?? 0)}% (${coverageMatched}/${coverageExpected} flags)`
                            : `${coverageMatched} matched`
                          : '—'}
                      </span>
                    </div>
                    {coveragePct != null ? (
                      <HashMeter value={coveragePct} ink="var(--wt-ok)" trackClassName="h-2 border border-border" />
                    ) : null}
                  </div>
                </div>
              </div>

              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground">
                  {jvmProfile ? `Profile: ${jvmProfile}` : '—'}
                  {jvmBaseline ? ` · ${jvmBaseline}` : ''}
                </span>
                <span className="font-mono text-[0.65rem] text-[color:var(--wt-ok)] font-bold">
                  {jvmVerdict.replace(/_/g, ' ') || '—'}
                </span>
              </div>
            </Plate>

            {/* Pillar 2: RAM Sizing & Allocation Envelope */}
            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <Sliders className="h-3.5 w-3.5 text-primary shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      RAM SIZING & ENVELOPE
                    </span>
                  </div>
                  <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)] text-[color:var(--wt-ok)] border font-semibold shrink-0">
                    {ramVerdict.replace(/_/g, ' ').toUpperCase() || '—'}
                  </Badge>
                </div>

                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="font-mono text-xl font-bold text-foreground tabular-nums">
                      {ramXmx != null && ramHost != null
                        ? `${finiteText(ramXmx, 1)} GB / ${finiteText(ramHost, 1)} GB Host`
                        : ramXmx != null
                          ? `${finiteText(ramXmx, 1)} GB`
                          : '—'}
                    </span>
                    <span className="font-mono text-xs font-bold text-[color:var(--wt-ok)] tabular-nums">
                      {ramAllocatedPct != null ? `${Math.round(ramAllocatedPct)}% Allocated` : '—'}
                    </span>
                  </div>

                  <div className="space-y-1 font-mono text-xs">
                    <div className="flex justify-between text-muted-foreground text-[0.68rem]">
                      <span>Host Memory Envelope</span>
                      <span>
                        {ramOutside != null ? `${finiteText(ramOutside, 1)} GB OS & Off-Heap Free` : '—'}
                      </span>
                    </div>
                    {ramAllocatedPct != null ? (
                      <HashMeter value={ramAllocatedPct} ink="var(--wt-ok)" trackClassName="h-2 border border-border" />
                    ) : null}
                  </div>

                  <div className="grid grid-cols-2 gap-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-xs">
                    <div>
                      <span className="text-muted-foreground text-[0.65rem] block">Peak Heap in Window</span>
                      <span className="font-bold text-foreground tabular-nums">
                        {ramPeak != null
                          ? ramPeakSharePct != null
                            ? `${finiteText(ramPeak, 1)} GB (${finiteText(ramPeakSharePct, 1)}%)`
                            : `${finiteText(ramPeak, 1)} GB`
                          : '—'}
                      </span>
                    </div>
                    <div>
                      <span className="text-muted-foreground text-[0.65rem] block">Headroom Remaining</span>
                      <span className="font-bold text-[color:var(--wt-ok)] tabular-nums">
                        {ramHeadroom != null ? `${finiteText(ramHeadroom, 1)} GB Headroom` : '—'}
                      </span>
                    </div>
                  </div>
                </div>
              </div>

              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground truncate">
                  {ramAdvice || '—'}
                </span>
                <span className="font-mono text-[0.65rem] text-[color:var(--wt-ok)] font-bold">
                  {ramVerdict.replace(/_/g, ' ') || '—'}
                </span>
              </div>
            </Plate>

            {/* Pillar 3: Launch Properties Audit */}
            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <Terminal className="h-3.5 w-3.5 text-primary shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      LAUNCH PROPERTIES AUDIT
                    </span>
                  </div>
                  <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)] text-[color:var(--wt-warn)] border font-semibold shrink-0">
                    {configFineCount} OK · {configConsiderCount} CONSIDER
                  </Badge>
                </div>

                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <h4 className="font-heading text-sm font-bold text-foreground truncate">
                      server.properties Health
                    </h4>
                    {keyOpportunity ? (
                      <span className="font-mono text-xs text-[color:var(--wt-warn)] font-semibold truncate">
                        {keyOpportunity.title || keyOpportunity.key}
                      </span>
                    ) : null}
                  </div>

                  <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                    {configProperties.length} properties audited against modern dedicated server baselines. {configConsiderCount} performance opportunities detected for high disk I/O.
                  </p>

                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-[0.7rem] space-y-1">
                    {keyOpportunity ? (
                      <div className="flex justify-between text-muted-foreground">
                        <span>Key Opportunity:</span>
                        <span className="text-[color:var(--wt-warn)] font-semibold">
                          {keyOpportunity.key}={keyOpportunity.value || '—'}
                        </span>
                      </div>
                    ) : null}
                    <div className="flex justify-between text-muted-foreground">
                      <span>Mod Config Errors:</span>
                      <span className="text-[color:var(--wt-ok)] font-semibold">
                        {modIssuesActive != null
                          ? `${modIssuesActive} active${configLikeCount ? ` (${configLikeCount} config-like)` : ''}`
                          : '—'}
                      </span>
                    </div>
                  </div>
                </div>
              </div>

              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground">{configProperties.length} properties verified</span>
                <span className="font-mono text-[0.65rem] text-primary hover:underline cursor-pointer" onClick={() => setConfigPropFilter('consider')}>
                  View {configConsiderCount} Suggestions →
                </span>
              </div>
            </Plate>
          </div>

          {/* Station 2: Interactive 3-Way JVM Flags Comparator */}
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Sliders className="h-3.5 w-3.5 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Interactive 3-Way JVM Flags Comparator (Aikar & ZGC)
                </h3>
              </div>
              <div className="flex items-center gap-3">
                <label className="flex items-center gap-1.5 font-mono text-xs text-muted-foreground cursor-pointer">
                  <input
                    type="checkbox"
                    checked={omitHeapFlags}
                    onChange={(e) => setOmitHeapFlags(e.target.checked)}
                    className="cursor-pointer"
                  />
                  <span>Omit -Xms / -Xmx (Panel-managed RAM)</span>
                </label>
                {coverageMatched != null && coverageExpected != null ? (
                  <Badge variant="outline" className="text-[0.65rem] text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))]">
                    {coverageExpected > 0
                      ? `${Math.round((coverageMatched / coverageExpected) * 100)}% Coverage (${coverageMatched}/${coverageExpected})`
                      : `${coverageMatched} matched`}
                  </Badge>
                ) : null}
              </div>
            </div>

            <div className="p-4 grid grid-cols-1 lg:grid-cols-3 gap-4 font-mono text-xs">
              {/* Panel 1: Current Live JVM Flags */}
              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 flex flex-col justify-between space-y-3">
                <div className="space-y-2">
                  <div className="flex items-center justify-between">
                    <span className="font-bold text-foreground">1. Current Live JVM Args</span>
                    <Badge variant="outline" className="text-[0.6rem] text-muted-foreground">
                      From RuntimeMXBean
                    </Badge>
                  </div>
                  {currentFlags ? (
                    <pre className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-2.5 text-[0.7rem] text-muted-foreground whitespace-pre-wrap leading-relaxed max-h-48 overflow-y-auto">
                      {shownCurrentFlags}
                    </pre>
                  ) : (
                    <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-2.5 text-[0.7rem] text-muted-foreground min-h-[4rem]" />
                  )}
                </div>
                <MetaButton
                  type="button"
                  onClick={() => {
                    void navigator.clipboard.writeText(shownCurrentFlags);
                    setCopiedCurrentFlags(true);
                    setTimeout(() => setCopiedCurrentFlags(false), 2000);
                  }}
                  className="w-full text-xs py-1.5 font-mono"
                >
                  {copiedCurrentFlags ? <Check size={12} className="inline mr-1" /> : <Copy size={12} className="inline mr-1" />}
                  {copiedCurrentFlags ? 'Copied Current Args!' : 'Copy Current Args'}
                </MetaButton>
              </div>

              {/* Panel 2: Missing Gaps & Fixes */}
              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 flex flex-col justify-between space-y-3">
                <div className="space-y-2">
                  <div className="flex items-center justify-between">
                    <span className="font-bold text-foreground">2. Missing Gaps & Fixes</span>
                    {missingFlagList.length ? (
                      <Badge variant="outline" className="text-[0.6rem] text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)]">
                        {missingFlagList.length} Flags to Add
                      </Badge>
                    ) : null}
                  </div>
                  {missingFlags ? (
                    <pre className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-2.5 text-[0.7rem] text-muted-foreground whitespace-pre-wrap leading-relaxed max-h-48 overflow-y-auto">
                      {missingFlags}
                    </pre>
                  ) : (
                    <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-2.5 text-[0.7rem] text-muted-foreground min-h-[4rem]" />
                  )}
                </div>
                <MetaButton
                  type="button"
                  onClick={() => {
                    void navigator.clipboard.writeText(missingFlags);
                    setCopiedMissingFlags(true);
                    setTimeout(() => setCopiedMissingFlags(false), 2000);
                  }}
                  className="w-full text-xs py-1.5 font-mono text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)]"
                >
                  {copiedMissingFlags ? <Check size={12} className="inline mr-1" /> : <Copy size={12} className="inline mr-1" />}
                  {copiedMissingFlags ? 'Copied Missing Flags!' : 'Copy Missing Flags'}
                </MetaButton>
              </div>

              {/* Panel 3: Full Recommended Set & ZGC */}
              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 flex flex-col justify-between space-y-3">
                <div className="space-y-2">
                  <div className="flex items-center justify-between">
                    <span className="font-bold text-foreground">3. Full Recommended Paste Set</span>
                    <Badge variant="outline" className="text-[0.6rem] text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))]">
                      Aikar G1GC Full
                    </Badge>
                  </div>
                  {recommendedFlags ? (
                    <pre className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-2.5 text-[0.7rem] text-muted-foreground whitespace-pre-wrap leading-relaxed max-h-48 overflow-y-auto">
                      {shownRecommendedFlags}
                    </pre>
                  ) : (
                    <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-2.5 text-[0.7rem] text-muted-foreground min-h-[4rem]" />
                  )}
                </div>
                <div className="flex gap-2">
                  <MetaButton
                    type="button"
                    onClick={() => {
                      void navigator.clipboard.writeText(shownRecommendedFlags);
                      setCopiedRecommended(true);
                      setTimeout(() => setCopiedRecommended(false), 2000);
                    }}
                    className="flex-1 text-xs py-1.5 font-mono bg-primary text-primary-foreground font-bold"
                  >
                    {copiedRecommended ? <Check size={12} className="inline mr-1" /> : <Copy size={12} className="inline mr-1" />}
                    {copiedRecommended ? 'Copied Full Set!' : 'Copy Full Set'}
                  </MetaButton>
                  {zgcFlags ? (
                    <MetaButton
                      type="button"
                      onClick={() => {
                        void navigator.clipboard.writeText(shownZgcFlags);
                        setCopiedZgc(true);
                        setTimeout(() => setCopiedZgc(false), 2000);
                      }}
                      className="text-xs py-1.5 px-2 font-mono"
                      title="Copy Generational ZGC Flags (Java 21+)"
                    >
                      {copiedZgc ? <Check size={12} /> : 'ZGC'}
                    </MetaButton>
                  ) : null}
                </div>
              </div>
            </div>
          </Plate>

          {/* Station 3: 2-Column Lower Desk (7 / 5 Grid) */}
          <div className="grid gap-6 lg:grid-cols-12">
            {/* Left Column (7 cols): Full 15-Property server.properties Audit Table */}
            <div className="space-y-4 lg:col-span-7">
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <Terminal className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                      server.properties Launch Audit ({filteredConfigProps.length} Properties)
                    </h3>
                  </div>
                  <div className="flex items-center gap-1 font-mono text-xs">
                    {(['all', 'consider', 'fine'] as const).map((filter) => (
                      <button
                        key={filter}
                        type="button"
                        onClick={() => setConfigPropFilter(filter)}
                        className={cn(
                          'px-2 py-0.5 border text-[0.65rem] uppercase font-bold transition-all cursor-pointer',
                          configPropFilter === filter
                            ? 'border-primary bg-primary/10 text-primary'
                            : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]'
                        )}
                      >
                        {filter === 'all' ? `All (${configProperties.length})` : filter === 'consider' ? `Consider (${configConsiderCount})` : `Optimal (${configFineCount})`}
                      </button>
                    ))}
                  </div>
                </div>

                <div className="p-3 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)]">
                  <div className="relative">
                    <Search size={13} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
                    <input
                      type="text"
                      value={configSearch}
                      onChange={(e) => setConfigSearch(e.target.value)}
                      placeholder="Search properties (e.g. view-distance, sync-chunk-writes)..."
                      className="w-full bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] pl-8 pr-3 py-1 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:outline-none focus:border-primary"
                    />
                  </div>
                </div>

                {configProperties.length === 0 ? (
                  <InsightsEmptyPlate>
                    No server.properties in the latest ops scan yet. They show up here after WatchTower reads the file.
                  </InsightsEmptyPlate>
                ) : filteredConfigProps.length === 0 ? (
                  <InsightsEmptyPlate>No properties match this filter.</InsightsEmptyPlate>
                ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left font-mono text-xs">
                    <thead>
                      <tr className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] text-muted-foreground text-[0.65rem] uppercase">
                        <th className="py-2 px-3 font-semibold">Property</th>
                        <th className="py-2 px-2 font-semibold">Current</th>
                        <th className="py-2 px-2 font-semibold">Recommended</th>
                        <th className="py-2 px-3 font-semibold">Operational Rationale</th>
                        <th className="py-2 px-2 font-semibold">Status</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[color:var(--wt-line)]">
                      {filteredConfigProps.map((p) => {
                        const fine = configVerdictBucket(p.verdict) === 'fine';
                        return (
                        <tr key={p.key} className="hover:bg-[color:var(--wt-bg0)] transition-colors">
                          <td className="py-2.5 px-3">
                            <span className="font-bold text-foreground block">{p.title}</span>
                            <span className="text-[0.65rem] text-muted-foreground">{p.key}</span>
                          </td>
                          <td className="py-2.5 px-2 font-bold text-foreground">{p.value || '—'}</td>
                          <td className="py-2.5 px-2 text-muted-foreground">{p.recommended || '—'}</td>
                          <td className="py-2.5 px-3 text-[0.68rem] text-muted-foreground leading-relaxed">{p.detail}</td>
                          <td className="py-2.5 px-2">
                            <Badge
                              variant="outline"
                              className={cn(
                                'text-[0.6rem] uppercase font-bold px-1.5 py-0',
                                fine ? 'text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)]' : 'text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)]'
                              )}
                            >
                              {p.verdict.replace(/_/g, ' ') || '—'}
                            </Badge>
                          </td>
                        </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
                )}
              </Plate>
            </div>

            {/* Right Column (5 cols): RAM Sizing Forensics & Spark Companion */}
            <div className="space-y-6 lg:col-span-5">
              {/* 1. RAM Sizing Forensics */}
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <HardDrive className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">RAM Sizing Forensics</h3>
                  </div>
                  <Badge variant="outline" className="text-xs text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))]">
                    {ramVerdict.replace(/_/g, ' ') || '—'}
                  </Badge>
                </div>
                <div className="p-4 space-y-3 font-mono text-xs">
                  <div className="space-y-1">
                    <div className="flex justify-between text-muted-foreground text-[0.68rem]">
                      <span>Host Memory Allocation</span>
                      <span>
                        {ramXmx != null && ramHost != null
                          ? `${finiteText(ramXmx, 1)} GB / ${finiteText(ramHost, 1)} GB Total Host`
                          : '—'}
                      </span>
                    </div>
                    {ramAllocatedPct != null ? (
                      <HashMeter value={ramAllocatedPct} ink="var(--wt-ok)" trackClassName="h-2 border border-border" />
                    ) : null}
                  </div>

                  <div className="grid grid-cols-2 gap-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 text-[0.7rem]">
                    <div>
                      <span className="text-muted-foreground block">Peak Heap Used:</span>
                      <span className="font-bold text-foreground tabular-nums">
                        {ramPeak != null
                          ? ramPeakSharePct != null
                            ? `${finiteText(ramPeak, 1)} GB (${finiteText(ramPeakSharePct, 1)}%)`
                            : `${finiteText(ramPeak, 1)} GB`
                          : '—'}
                      </span>
                    </div>
                    <div>
                      <span className="text-muted-foreground block">GC Pause Wall Time:</span>
                      <span className="font-bold text-[color:var(--wt-ok)] tabular-nums">
                        {gcPausePct != null ? `${finiteText(gcPausePct, 1)}%` : '—'}
                      </span>
                    </div>
                    <div>
                      <span className="text-muted-foreground block">Outside Heap:</span>
                      <span className="font-bold text-foreground tabular-nums">
                        {ramOutside != null ? `${finiteText(ramOutside, 1)} GB (OS + Off-Heap)` : '—'}
                      </span>
                    </div>
                    <div>
                      <span className="text-muted-foreground block">Sizing Verdict:</span>
                      <span className="font-bold text-[color:var(--wt-ok)]">
                        {ramVerdict.replace(/_/g, ' ') || '—'}
                      </span>
                    </div>
                  </div>

                  {ramAdvice ? (
                    <p className="text-[0.7rem] text-muted-foreground leading-relaxed m-0">
                      {ramAdvice}
                    </p>
                  ) : null}
                </div>
              </Plate>

              {/* 2. Spark Profiler Companion Callout */}
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <FileText className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">Spark Profiler Linkage</h3>
                  </div>
                  <MetaLink onClick={() => setPage('spark')} className="text-xs">
                    Open Spark →
                  </MetaLink>
                </div>
                <div className="p-4 space-y-3 font-mono text-xs">
                  <p className="text-[0.72rem] text-muted-foreground leading-relaxed m-0">
                    The audit above uses fixed production baselines. Run a Spark capture during active lag spikes to calculate adaptive JVM flag recommendations based on live thread allocation rates.
                  </p>
                  <MetaButton
                    type="button"
                    onClick={() => setPage('spark')}
                    className="w-full text-xs py-1.5 bg-primary/10 text-primary border-primary/40 font-bold"
                  >
                    Inspect Spark Technical Telemetry →
                  </MetaButton>
                </div>
              </Plate>

              {/* 3. Config-Like Mod Issues Triage */}
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <ShieldAlert className="h-3.5 w-3.5 text-[color:var(--wt-warn)] shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">Mod Config & Log Health</h3>
                  </div>
                  <Badge variant="outline" className="text-[0.6rem] text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))]">
                    {modIssuesActive != null ? `${modIssuesActive} active` : '—'}
                  </Badge>
                </div>
                <div className="p-4 space-y-2 font-mono text-xs">
                  <p className="text-[0.72rem] text-muted-foreground leading-relaxed m-0">
                    {modIssuesActive != null
                      ? `${modIssuesActive} mod log issue${modIssuesActive === 1 ? '' : 's'} in the last scan${configLikeCount ? ` · ${configLikeCount} config-like` : ''}.`
                      : '—'}
                  </p>
                  <div className="pt-2 border-t border-[color:var(--wt-line)] flex justify-between items-center text-[0.68rem]">
                    <span className="text-muted-foreground">Log Scan: logs/latest.log</span>
                    <MetaLink onClick={() => setPage('mods')} className="text-xs">
                      Inspect Mod Log Errors →
                    </MetaLink>
                  </div>
                </div>
              </Plate>
            </div>
          </div>
        </div>
        )
      )}

      {/* ========================================================================= */}
      {/* TAB 6: MOD CHANGES */}
      {/* ========================================================================= */}
      {activeTabId === 'mod-changes' && (
        opsQ.isError ? (
          <InsightsWindowErrorPlate />
        ) : (
        <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
          <div className={HEAD}>
            <div className="flex items-center gap-2">
              <Boxes className="h-3.5 w-3.5 text-primary shrink-0" />
              <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                Mod Changes Timeline ({filteredModChanges.length})
              </h3>
            </div>
            <div className="flex items-center gap-1 font-mono text-xs">
              {(['all', 'added', 'removed', 'updated'] as const).map((f) => (
                <button
                  key={f}
                  type="button"
                  onClick={() => setModFilter(f)}
                  className={cn(
                    'px-2 py-0.5 border text-[0.68rem] uppercase font-bold transition-all cursor-pointer',
                    modFilter === f
                      ? 'border-primary bg-[color:var(--wt-accent-soft)] text-primary'
                      : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]'
                  )}
                >
                  {f}
                </button>
              ))}
            </div>
          </div>
          <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
            {filteredModChanges.length ? filteredModChanges.map((m) => (
              <div key={m.id} className="p-3.5 flex items-center justify-between hover:bg-[color:var(--wt-bg0)] transition-colors">
                <div className="flex items-center gap-3">
                  <Badge
                    variant="outline"
                    className={cn(
                      'text-[0.62rem] uppercase font-bold px-1.5 py-0',
                      m.kind === 'added' ? 'text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)]' : m.kind === 'removed' ? 'text-rose-400 border-rose-500/40 bg-rose-500/10' : 'text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)]'
                    )}
                  >
                    {m.kind}
                  </Badge>
                  <div>
                    <p className="font-bold text-foreground">{m.name}</p>
                    <p className="text-[0.68rem] text-muted-foreground">
                      Version: {m.version || '—'} · {m.jar}{formatModSize(m.sizeBytes)}
                    </p>
                  </div>
                </div>
                <span className="text-muted-foreground text-[0.7rem]">{formatWhen(m.mtime)}</span>
              </div>
            )) : (
              <div className="p-6 font-mono text-xs text-muted-foreground">No mod changes in this window.</div>
            )}
          </div>
        </Plate>
        )
      )}

      {/* ========================================================================= */}
      {/* TAB 7: WORLD (TABBED DIMENSION COMMAND CENTER WITH SEARCHABLE ENTITY DIRECTORY) */}
      {/* ========================================================================= */}
      {activeTabId === 'world' && (
        opsQ.isError ? (
          <InsightsWindowErrorPlate />
        ) : !worldMapped.ok ? (
          <InsightsEmptyPlate>No world pressure data.</InsightsEmptyPlate>
        ) : (
        <div className="space-y-6">
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-3">
            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <Globe className="h-3.5 w-3.5 text-primary shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      WORLD PRESSURE
                    </span>
                  </div>
                  <Badge variant="outline" className={cn(
                    'wt-meta text-[0.65rem] px-2 py-0 border font-semibold shrink-0',
                    worldAllNormal
                      ? 'border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)] text-[color:var(--wt-ok)]'
                      : 'border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)] text-[color:var(--wt-warn)]',
                  )}>
                    {worldAllNormal
                      ? 'ALL NORMAL'
                      : (worldClassifiers[0]?.kind || '—').replace(/_/g, ' ').toUpperCase()}
                  </Badge>
                </div>

                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="wt-display text-2xl text-foreground">
                      {worldDims.length} DIM{worldDims.length === 1 ? '' : 'S'} LOADED
                    </span>
                    <span className="font-mono text-xs font-bold text-foreground tabular-nums">
                      {countText(totalLoadedChunks)} Chunks
                    </span>
                  </div>

                  <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                    {worldAllNormal
                      ? 'No classifiers on this scan.'
                      : (worldClassifiers[0]?.headline || worldClassifiers[0]?.detail || '—')}
                  </p>

                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-[0.7rem] space-y-1">
                    <div className="flex justify-between text-muted-foreground">
                      <span>Total Entities:</span>
                      <span className="text-foreground font-semibold tabular-nums">
                        {countText(totalEntities)}
                        {isFiniteNumber(totalLiving) || isFiniteNumber(totalItems)
                          ? ` (${countText(totalLiving)} living · ${countText(totalItems)} items)`
                          : ''}
                      </span>
                    </div>
                    <div className="flex justify-between text-muted-foreground">
                      <span>Classifiers:</span>
                      <span className="text-foreground font-semibold">{worldClassifiers.length}</span>
                    </div>
                  </div>
                </div>
              </div>

              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground">
                  {world?.learning ? 'Learning quiet hours' : 'World scan'}
                </span>
                <MetaLink onClick={() => setPage('spark')} className="text-xs">
                  Inspect in Spark →
                </MetaLink>
              </div>
            </Plate>

            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <Layers className="h-3.5 w-3.5 text-primary shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      FORCELOAD ENVELOPE
                    </span>
                  </div>
                  <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)] text-[color:var(--wt-ok)] border font-semibold shrink-0">
                    {forcedPct != null ? `${forcedPct.toFixed(1)}% FORCED` : '—'}
                  </Badge>
                </div>

                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="font-mono text-xl font-bold text-foreground tabular-nums">
                      {forcedTicketTotal != null ? `${countText(forcedTicketTotal)} Forced Chunks` : '—'}
                    </span>
                    <span className="font-mono text-xs font-bold text-foreground tabular-nums">
                      {countText(totalLoadedChunks)} loaded
                    </span>
                  </div>

                  <div className="space-y-1 font-mono text-xs">
                    <div className="flex justify-between text-muted-foreground text-[0.68rem]">
                      <span>Forced vs loaded</span>
                      <span>
                        {countText(forcedTicketTotal)} / {countText(totalLoadedChunks)}
                      </span>
                    </div>
                    {forcedPct != null ? (
                      <HashMeter
                        value={Math.min(100, forcedPct)}
                        ink="var(--wt-ok)"
                        trackClassName="h-2 border border-border"
                      />
                    ) : (
                      <span className="text-muted-foreground">—</span>
                    )}
                  </div>

                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-[0.7rem] space-y-1">
                    <div className="flex justify-between text-muted-foreground">
                      <span>Spawn chunks:</span>
                      <span className="text-foreground font-semibold">{countText(totalSpawnChunks)}</span>
                    </div>
                    <div className="flex justify-between text-muted-foreground">
                      <span>Mod tickets:</span>
                      <span className="text-foreground font-semibold">{countText(totalModForcedChunks)}</span>
                    </div>
                  </div>
                </div>
              </div>

              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground">Force-load tickets</span>
                <span className="font-mono text-[0.65rem] text-foreground font-bold">
                  {countText(totalForcedChunks)} vanilla
                </span>
              </div>
            </Plate>

            <Plate className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
              <div>
                <div className={HEAD}>
                  <div className="flex items-center gap-2 min-w-0">
                    <Clock className="h-3.5 w-3.5 text-primary shrink-0" />
                    <span className="wt-meta text-xs font-bold text-foreground truncate">
                      POLLER CADENCE
                    </span>
                  </div>
                  <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-primary/40 bg-primary/10 text-primary border font-semibold shrink-0">
                    {world?.pollInterval || '—'}
                  </Badge>
                </div>

                <div className="p-4 space-y-3">
                  <div className="flex items-baseline justify-between gap-2">
                    <span className="font-mono text-xl font-bold text-foreground">
                      {world?.pollInterval || '—'}
                    </span>
                  </div>

                  {world?.pollInterval ? (
                    <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                      WatchTower polls world chunks and entity counts every {world.pollInterval}.
                    </p>
                  ) : null}

                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-[0.7rem] space-y-1">
                    <div className="flex justify-between text-muted-foreground">
                      <span>Scanned:</span>
                      <span className="text-foreground font-semibold">{world?.scannedAt ? formatWhen(world.scannedAt) : '—'}</span>
                    </div>
                    <div className="flex justify-between text-muted-foreground">
                      <span>Census:</span>
                      <span className="text-foreground font-semibold">{world?.censusAt ? formatWhen(world.censusAt) : '—'}</span>
                    </div>
                  </div>
                </div>
              </div>

              <div className={FOOT}>
                <span className="font-mono text-[0.65rem] text-muted-foreground">World Observer</span>
                <MetaLink onClick={() => setPage('sources')} className="text-xs">
                  Inspect Sources →
                </MetaLink>
              </div>
            </Plate>
          </div>

          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className="flex flex-wrap items-center justify-between border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] p-2">
              <div className="flex items-center gap-1.5">
                {worldDims.map((dim) => {
                  const isSelected = selectedWorldDim?.id === dim.id;
                  return (
                    <button
                      key={dim.id}
                      type="button"
                      onClick={() => {
                        setSelectedDimensionId(dim.id);
                        setEntitySearch('');
                      }}
                      className={cn(
                        'flex items-center gap-2 px-3 py-2 font-heading text-xs transition-all cursor-pointer border',
                        isSelected
                          ? 'border-primary bg-primary text-primary-foreground font-bold'
                          : 'border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] text-muted-foreground hover:bg-[color:var(--wt-bg2)] hover:text-foreground'
                      )}
                    >
                      <Globe size={13} />
                      <span>{dim.label || dim.id || '—'}</span>
                      <span className={cn('font-mono text-[0.65rem] px-1.5 py-0.2 border tabular-nums', isSelected ? 'bg-black/20 text-primary-foreground border-white/20' : 'bg-[color:var(--wt-bg0)] text-muted-foreground border-[color:var(--wt-line)]')}>
                        {countText(dim.loadedChunks)} ch · {countText(dim.entities)} ent
                      </span>
                    </button>
                  );
                })}
              </div>

              <div className="flex items-center gap-2">
                <Badge variant="outline" className={cn(
                  'text-[0.65rem] uppercase font-bold',
                  selectedDimClassifiers.length || !worldAllNormal
                    ? 'text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)]'
                    : 'text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)]',
                )}>
                  {worldAllNormal
                    ? 'Status: ALL NORMAL'
                    : selectedDimClassifiers[0]?.kind?.replace(/_/g, ' ') || worldClassifiers[0]?.kind?.replace(/_/g, ' ') || '—'}
                </Badge>
                <MetaLink onClick={() => setPage('spark')} className="text-xs">
                  Inspect in Spark →
                </MetaLink>
              </div>
            </div>

            <div className="p-4 grid gap-6 lg:grid-cols-12">
              <div className="space-y-4 lg:col-span-7">
                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      <Users className="h-4 w-4 text-primary shrink-0" />
                      <h4 className="m-0 font-heading text-xs font-bold text-foreground">
                        {selectedWorldDim?.label || '—'} Entity Directory ({countText(selectedWorldDim?.entities)} Total Entities)
                      </h4>
                    </div>
                    <span className="font-mono text-[0.68rem] text-muted-foreground tabular-nums">
                      Showing {filteredTopTypes.length} entity types
                    </span>
                  </div>

                  <div className="flex flex-wrap items-center gap-2">
                    <div className="relative flex-1 min-w-[12rem]">
                      <Search size={13} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
                      <input
                        type="text"
                        value={entitySearch}
                        onChange={(e) => setEntitySearch(e.target.value)}
                        placeholder="Search entity types (e.g. zombie, cow, item)..."
                        className="w-full bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] pl-8 pr-3 py-1 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:outline-none focus:border-primary"
                      />
                    </div>
                  </div>

                  <div className="overflow-x-auto border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
                    <table className="w-full text-left font-mono text-xs">
                      <thead>
                        <tr className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] text-muted-foreground text-[0.65rem] uppercase">
                          <th className="py-2 px-3 font-semibold">Entity Type</th>
                          <th className="py-2 px-2 font-semibold">Count</th>
                          <th className="py-2 px-2 font-semibold">Share %</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-[color:var(--wt-line)]">
                        {filteredTopTypes.length > 0 ? (
                          filteredTopTypes.map((ent) => {
                            const share =
                              isFiniteNumber(ent.count) && isFiniteNumber(selectedWorldDim?.entities) && selectedWorldDim.entities > 0
                                ? `${((ent.count / selectedWorldDim.entities) * 100).toFixed(1)}%`
                                : '—';
                            return (
                              <tr key={ent.type} className="hover:bg-[color:var(--wt-bg0)] transition-colors">
                                <td className="py-2 px-3">
                                  <span className="font-bold text-foreground block">{entityTypeLabel(ent.type)}</span>
                                  <span className="text-[0.65rem] text-muted-foreground">{ent.type || '—'}</span>
                                </td>
                                <td className="py-2 px-2 font-bold text-foreground tabular-nums">{countText(ent.count)}</td>
                                <td className="py-2 px-2 text-muted-foreground tabular-nums">{share}</td>
                              </tr>
                            );
                          })
                        ) : (
                          <tr>
                            <td colSpan={3} className="py-6 text-center text-muted-foreground text-xs font-mono">
                              No entity types matching filter &quot;{entitySearch || 'all'}&quot;
                            </td>
                          </tr>
                        )}
                      </tbody>
                    </table>
                  </div>
                </div>
              </div>

              <div className="space-y-4 lg:col-span-5">
                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-3">
                  <div className="flex items-center justify-between">
                    <span className="wt-meta text-xs font-bold text-foreground">CHUNK LOADING FORENSICS</span>
                    <span className="font-mono text-xs font-bold text-foreground tabular-nums">
                      {countText(selectedWorldDim?.loadedChunks)} Loaded
                    </span>
                  </div>
                  {selectedWorldDim &&
                  isFiniteNumber(selectedWorldDim.loadedChunks) &&
                  isFiniteNumber(selectedWorldDim.spawnChunks) &&
                  isFiniteNumber(selectedWorldDim.forcedChunks) &&
                  isFiniteNumber(selectedWorldDim.modForcedChunks) ? (
                    <ChunkLoadBar
                      loaded={selectedWorldDim.loadedChunks}
                      spawn={selectedWorldDim.spawnChunks}
                      vanilla={selectedWorldDim.forcedChunks}
                      mod={selectedWorldDim.modForcedChunks}
                    />
                  ) : (
                    <span className="font-mono text-xs text-muted-foreground">—</span>
                  )}
                </div>

                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3">
                  {entityMix.length ? (
                    <EntityMixBar segments={entityMix} />
                  ) : (
                    <span className="font-mono text-xs text-muted-foreground">—</span>
                  )}
                </div>

                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3">
                  <CompareBars
                    now={selectedWorldDim?.entities}
                    quiet={world?.compare?.quiet}
                    busy={world?.compare?.busy}
                    peak={world?.compare?.peak}
                    ready={world?.compare?.ready}
                  />
                </div>

                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-2 font-mono text-xs">
                  <div className="flex items-center gap-2">
                    <AlertTriangle className="h-3.5 w-3.5 text-[color:var(--wt-warn)] shrink-0" />
                    <span className="font-bold text-foreground">Operational Diagnosis</span>
                  </div>
                  <p className="text-[0.72rem] text-muted-foreground leading-relaxed m-0">
                    {worldAllNormal
                      ? 'ALL NORMAL'
                      : (selectedDimClassifiers[0]?.detail || selectedDimClassifiers[0]?.headline || worldClassifiers[0]?.detail || '—')}
                  </p>
                  <div className="flex justify-between items-center text-[0.68rem] pt-2 border-t border-[color:var(--wt-line)]">
                    <span className="text-muted-foreground font-mono">{selectedWorldDim?.id || '—'}</span>
                    <MetaLink onClick={() => setPage('spark')} className="text-xs">
                      Inspect Dimension in Spark →
                    </MetaLink>
                  </div>
                </div>
              </div>
            </div>
          </Plate>

          {world && world.chunkWrite.length > 0 ? (
            <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
              <div className={HEAD}>
                <div className="flex items-center gap-2">
                  <Layers className="h-3.5 w-3.5 text-primary shrink-0" />
                  <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                    Chunk-write / pregen
                  </h3>
                </div>
              </div>
              <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs">
                {world.chunkWrite.map((c, i) => (
                  <div key={`${c.kind}-${c.dimension}-${i}`} className="p-3.5 space-y-1">
                    <div className="flex items-center justify-between gap-2">
                      <span className="font-bold text-foreground">{c.headline || c.kind || '—'}</span>
                      <Badge variant="outline" className="text-[0.62rem] uppercase font-bold text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))]">
                        {(c.kind || '—').replace(/_/g, ' ')}
                      </Badge>
                    </div>
                    <p className="m-0 text-[0.72rem] text-muted-foreground">{c.detail || '—'}</p>
                    <span className="text-[0.65rem] text-muted-foreground">{c.dimension || '—'}</span>
                  </div>
                ))}
              </div>
            </Plate>
          ) : null}
        </div>
        )
      )}

      {activeTabId === 'storage' && (
        (factsQ.isError || liveQ.isError || opsQ.isError) && !storageMapped.ok ? (
          <InsightsWindowErrorPlate />
        ) : !storageMapped.ok || !storageTreemapTree ? (
          <InsightsEmptyPlate>No storage data.</InsightsEmptyPlate>
        ) : (
        <div className="space-y-6">
          <div className={cn('grid gap-6', diskProjection ? 'lg:grid-cols-12' : '')}>
            <div className={diskProjection ? 'lg:col-span-7' : ''}>
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <HardDrive className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                      Zoomable D3 Storage Hierarchy Treemap
                    </h3>
                  </div>
                  <span className="font-mono text-xs text-muted-foreground font-semibold tabular-nums">
                    {isFiniteNumber(storageTotalGb) ? `${storageTotalGb.toFixed(1)} GB` : '—'}
                  </span>
                </div>
                <div className="p-4">
                  <StorageTreemap tree={storageTreemapTree} />
                </div>
              </Plate>
            </div>

            {diskProjection ? (
              <div className="space-y-6 lg:col-span-5">
                <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                  <div className={HEAD}>
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                      Disk Fill Runway Forecast
                    </h3>
                    <Badge variant="outline" className="font-mono text-xs text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))]">
                      {diskProjDays != null ? `~${diskProjDays.toFixed(1)} Days Left` : '—'}
                    </Badge>
                  </div>
                  <div className="p-4 space-y-3">
                    {diskProjChartHistory.length &&
                    isFiniteNumber(diskProjDays) &&
                    isFiniteNumber(diskProjPct) ? (
                      <DiskFillProjectionChart
                        history={diskProjChartHistory}
                        daysUntilFull={diskProjDays}
                        diskPct={diskProjPct}
                        className="h-44"
                      />
                    ) : null}
                    <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 font-mono text-xs space-y-1">
                      <div className="flex justify-between text-muted-foreground">
                        <span>Current Disk Use:</span>
                        <span className="font-bold text-foreground tabular-nums">
                          {diskProjPct != null ? `${diskProjPct.toFixed(0)}%` : '—'}
                        </span>
                      </div>
                      <div className="flex justify-between text-muted-foreground">
                        <span>Projected Saturation:</span>
                        <span className="font-bold text-[color:var(--wt-warn)]">
                          {str(diskProjection.message) || (diskProjDays != null ? `≈${diskProjDays.toFixed(1)} days until full` : '—')}
                        </span>
                      </div>
                      {str(diskProjection.driver_hint) ? (
                        <div className="flex justify-between text-muted-foreground">
                          <span>Driver:</span>
                          <span className="font-bold text-foreground">{str(diskProjection.driver_hint)}</span>
                        </div>
                      ) : null}
                    </div>
                  </div>
                </Plate>
              </div>
            ) : null}
          </div>
        </div>
        )
      )}

      {activeTabId === 'digest' && (
        <div className="space-y-6">
          {digestQ.isError ? (
            <InsightsWindowErrorPlate />
          ) : digestRows.length === 0 ? (
            <InsightsEmptyPlate>No weekly digest yet.</InsightsEmptyPlate>
          ) : (
          <div className="grid gap-6 lg:grid-cols-12">
            <div className="space-y-6 lg:col-span-7">
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <FileText className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                      Weekly Ops Digest · {latestDigest?.id || '—'}
                    </h3>
                  </div>
                  <Badge variant="outline" className="wt-meta text-xs text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-ok)_10%,transparent)]">
                    {latestDigest?.gradeWord || '—'}
                  </Badge>
                </div>

                <div className="p-4 space-y-4 font-mono text-xs">
                  <div className="grid grid-cols-3 gap-2 text-center">
                    <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5">
                      <span className="wt-meta text-[0.62rem] text-muted-foreground block">CRASHES</span>
                      <span className="font-bold text-[color:var(--wt-ok)] text-sm tabular-nums">{latestDigest?.crashCount ?? '—'}</span>
                    </div>
                    <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5">
                      <span className="wt-meta text-[0.62rem] text-muted-foreground block">DISK GROWTH</span>
                      <span className="font-bold text-[color:var(--wt-warn)] text-sm tabular-nums">
                        {latestDigest?.diskGrowthGb != null && Number.isFinite(latestDigest.diskGrowthGb)
                          ? `+${latestDigest.diskGrowthGb.toFixed(1)} GB`
                          : '—'}
                      </span>
                    </div>
                    <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5">
                      <span className="wt-meta text-[0.62rem] text-muted-foreground block">MOD CHANGES</span>
                      <span className="font-bold text-foreground text-sm tabular-nums">
                        {(latestDigest?.modsChanged ?? 0) + (latestDigest?.modsAdded ?? 0) + (latestDigest?.modsRemoved ?? 0)} updates
                      </span>
                    </div>
                  </div>

                  <p className="text-muted-foreground leading-relaxed">
                    {latestDigest?.summary || '—'}
                  </p>

                  {latestDigest?.topAction && (
                    <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 space-y-2">
                      <div className="flex items-center gap-2">
                        <AlertTriangle className="h-3.5 w-3.5 text-[color:var(--wt-warn)] shrink-0" />
                        <span className="font-bold text-foreground">Top Recommended Ops Action</span>
                      </div>
                      <p className="text-[0.72rem] text-muted-foreground leading-relaxed m-0">
                        {latestDigest.topAction.message || '—'}
                      </p>
                      {latestDigest.topAction.tabLink && isPageReady(latestDigest.topAction.tabLink as PageId) ? (
                        <MetaLink onClick={() => setPage(latestDigest.topAction!.tabLink as PageId)} className="text-xs">
                          Resolve in {latestDigest.topAction.tabLink} Desk →
                        </MetaLink>
                      ) : null}
                    </div>
                  )}
                </div>
              </Plate>
            </div>

            <div className="space-y-6 lg:col-span-5">
              <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
                <div className={HEAD}>
                  <div className="flex items-center gap-2">
                    <FileText className="h-3.5 w-3.5 text-primary shrink-0" />
                    <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                      Discord / Markdown Export
                    </h3>
                  </div>
                </div>
                <div className="p-4 space-y-3 font-mono text-xs">
                  <MetaButton
                    type="button"
                    disabled={!latestDigest}
                    onClick={copyMarkdownSummary}
                    className="w-full text-xs py-2 bg-primary text-primary-foreground font-bold"
                  >
                    {copiedDigest ? <Check size={13} className="inline mr-1.5" /> : <Copy size={13} className="inline mr-1.5" />}
                    {copiedDigest ? 'Copied Markdown Summary!' : 'Copy Discord Summary'}
                  </MetaButton>

                  <MetaButton
                    type="button"
                    disabled={digestGenMutation.isPending}
                    onClick={() => digestGenMutation.mutate()}
                    className="w-full text-xs py-2"
                  >
                    <RefreshCw size={13} className={cn('inline mr-1.5', digestGenMutation.isPending && 'animate-spin')} />
                    {digestGenerated ? 'Digest Generated ✓' : digestGenMutation.isPending ? 'Generating...' : 'Generate Fresh Digest Now'}
                  </MetaButton>
                </div>
              </Plate>
            </div>
          </div>
          )}

          {digestRows.length === 0 ? (
            <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
              <div className={HEAD}>
                <div className="flex items-center gap-2">
                  <FileText className="h-3.5 w-3.5 text-primary shrink-0" />
                  <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                    Discord / Markdown Export
                  </h3>
                </div>
              </div>
              <div className="p-4 space-y-3 font-mono text-xs">
                <MetaButton
                  type="button"
                  disabled
                  onClick={copyMarkdownSummary}
                  className="w-full text-xs py-2 bg-primary text-primary-foreground font-bold"
                >
                  <Copy size={13} className="inline mr-1.5" />
                  Copy Discord Summary
                </MetaButton>
                <MetaButton
                  type="button"
                  disabled={digestGenMutation.isPending}
                  onClick={() => digestGenMutation.mutate()}
                  className="w-full text-xs py-2"
                >
                  <RefreshCw size={13} className={cn('inline mr-1.5', digestGenMutation.isPending && 'animate-spin')} />
                  {digestGenerated ? 'Digest Generated ✓' : digestGenMutation.isPending ? 'Generating...' : 'Generate Fresh Digest Now'}
                </MetaButton>
              </div>
            </Plate>
          ) : (
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <h3 className="m-0 font-heading text-xs font-bold text-foreground">Digest History Archive</h3>
            </div>
            <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
              {digestRows.map((d) => (
                <div key={d.id || d.generatedAt} className="p-3.5 flex items-center justify-between hover:bg-[color:var(--wt-bg0)] transition-colors">
                  <div className="flex items-center gap-3">
                    <Badge variant="outline" className={cn(
                      'text-xs font-bold',
                      d.gradeTrend === 'worse' ? 'text-rose-400 border-rose-500/40' : 'text-[color:var(--wt-ok)] border-[color:color-mix(in_srgb,var(--wt-ok)_40%,var(--wt-line))]',
                    )}>
                      {d.gradeWord || '—'}
                    </Badge>
                    <div>
                      <p className="font-bold text-foreground">{d.generatedAt ? formatWhen(d.generatedAt) : '—'}</p>
                      <p className="text-[0.68rem] text-muted-foreground">{d.topAction?.message || d.summary || '—'}</p>
                    </div>
                  </div>
                  <span className="text-[0.7rem] text-muted-foreground tabular-nums">
                    {d.diskGrowthGb != null && Number.isFinite(d.diskGrowthGb) ? `+${d.diskGrowthGb.toFixed(1)} GB growth` : '—'}
                    {' · '}
                    {d.crashCount} crashes
                  </span>
                </div>
              ))}
            </div>
          </Plate>
          )}
        </div>
      )}

      {/* Clean Technical Footer */}
      <footer className="px-0.5 pb-2">
        <p className="wt-meta m-0 text-xs text-muted-foreground">
          Advisory only · insights computed continuously from ops-cache telemetry and weekly rollups
        </p>
      </footer>
    </DeskPage>
  );
}
