import { useDeferredValue, useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import { keys } from '../api/query-keys';
import { toBklitRows, type SampleSeriesMap } from '../ui/charts/adapters';
import {
  type LiveMetric,
  type LiveSeries,
  type Tone,
} from '../fixtures';
import {
  LIVE_PRESETS,
  LIVE_PRESET_MS,
  LIVE_VIEWPORT_TICK_MS,
  canSlideLive,
  liveChartMaxPoints,
  resolveChartWindow,
  sliceAndBucket,
  mapGaugeField,
  mapChannel,
  mapOpsSignals,
  type LiveWindowSelection,
  type MappedNum,
} from '../lib/live-buckets.ts';
import { useNav } from '../nav';
import {
  SeriesChart,
  HashMeter,
  ArcGauge,
  toneColor,
  MetricChartPlate,
  ChartModeToggle,
  type ChartMode,
} from './charts';
import { MetaButton, MetaLink } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import { cn, asRecord } from '@/lib/utils';
import { Plate } from './Plate';
import { PageHeader } from './PageHero';
import { DeskPage } from './layout/DeskPage';
import {
  Calendar,
  CalendarDays,
  RotateCcw,
} from 'lucide-react';

function slice(series: number[], points: number): number[] {
  return series.slice(-points);
}

type BklitRow = ReturnType<typeof toBklitRows>[number];

function metricFromChannel(
  id: string,
  label: string,
  group: LiveMetric['group'],
  unit: string,
  field: string,
  rows: BklitRow[],
  ink: string,
  tone: Tone,
  headline: string,
  hint = '',
  valueFormat?: (n: number) => string,
): LiveMetric | null {
  const mapped = mapChannel(rows, field);
  if (!mapped.ok) return null;
  const last = [...mapped.values].reverse().find((v) => v != null);
  const value =
    headline || (last == null ? '—' : valueFormat ? valueFormat(last) : String(last));
  return {
    id,
    label,
    group,
    unit,
    value,
    tone,
    hint,
    kpi: true,
    series: [
      {
        id,
        label,
        series: mapped.values.map((v) => (v == null ? Number.NaN : v)),
        ink,
        tone,
      },
    ],
  };
}

function EmptyChartPlate() {
  return (
    <Plate className="flex min-h-[12rem] items-center justify-center p-6 font-mono text-sm text-muted-foreground">
      No samples for this channel
    </Plate>
  );
}

function ChartSlot({
  metric,
  points,
  windowMs,
  timestampsMs,
}: {
  metric: LiveMetric | null;
  points: number;
  windowMs: number;
  timestampsMs?: number[];
}) {
  if (!metric) return <EmptyChartPlate />;
  return (
    <ChartCard
      metric={metric}
      points={points}
      windowMs={windowMs}
      timestampsMs={timestampsMs}
    />
  );
}

function pad2(n: number): string {
  return String(n).padStart(2, '0');
}

function toDatetimeLocalValue(date: Date): string {
  if (isNaN(date.getTime())) return '';
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}T${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

function formatWindowSpan(ms: number): string {
  const minute = 60_000;
  const hour = 60 * minute;
  const day = 24 * hour;
  if (ms < hour) return `${Math.max(1, Math.round(ms / minute))}m span`;
  if (ms < day) {
    const hours = (ms / hour).toFixed(1);
    return `${hours.endsWith('.0') ? hours.slice(0, -2) : hours}h span`;
  }
  const days = (ms / day).toFixed(1);
  return `${days.endsWith('.0') ? days.slice(0, -2) : days}d span`;
}

function seriesInk(t: LiveSeries): string {
  if (t.ink) return t.ink;
  if (t.tone === 'default') return 'var(--wt-text-mid)';
  return toneColor(t.tone);
}

function toTracks(tracks: LiveSeries[]) {
  return tracks.map((t) => ({
    id: t.id,
    label: t.label,
    series: t.series,
    color: seriesInk(t),
  }));
}

function diskUsedTotalGb(latest: Record<string, unknown>): { used: number; total: number } | null {
  const total = mapGaugeField(latest, 'disk_total_gb');
  const free = mapGaugeField(latest, 'disk_free_gb');
  const pct = mapGaugeField(latest, 'disk_use_pct');
  if (total.ok && total.value > 0 && free.ok) {
    return { used: Math.max(0, total.value - free.value), total: total.value };
  }
  if (total.ok && total.value > 0 && pct.ok) {
    return { used: total.value * (pct.value / 100), total: total.value };
  }
  if (free.ok && pct.ok && pct.value > 0 && pct.value < 100) {
    const derived = free.value / (1 - pct.value / 100);
    return { used: Math.max(0, derived - free.value), total: derived };
  }
  return null;
}

function GaugeSlot({
  label,
  mapped,
  max,
  unit,
  tone,
  hint,
}: {
  label: string;
  mapped: MappedNum;
  max: number;
  unit?: string;
  tone: 'tps' | 'ok' | 'warn' | 'danger' | 'players' | 'heap' | 'disk' | 'cpu';
  hint?: string;
}) {
  return (
    <div className="flex w-[9rem] shrink-0 flex-col items-center">
      {mapped.ok ? (
        <ArcGauge value={mapped.value} max={max} label={label} unit={unit} tone={tone} size={138} />
      ) : (
        <>
          <p className="m-0 wt-meta text-[0.65rem] text-muted-foreground">{label}</p>
          <p className="m-0 font-mono text-lg text-muted-foreground">—</p>
        </>
      )}
      <p className="mt-1 m-0 min-h-[1.85rem] w-full px-0.5 wt-meta text-[0.65rem] leading-tight text-muted-foreground text-center tabular-nums">
        {hint || '\u00a0'}
      </p>
    </div>
  );
}

function ChartCard({
  metric,
  points,
  windowMs,
  timestampsMs,
}: {
  metric: LiveMetric;
  points: number;
  windowMs: number;
  timestampsMs?: number[];
}) {
  const ink = seriesInk(metric.series[0] ?? { id: '', label: '', series: [], tone: metric.tone });
  return (
    <MetricChartPlate
      label={metric.label}
      hint={metric.hint}
      value={metric.value}
      unit={metric.unit}
      ink={ink}
      tracks={toTracks(metric.series)}
      points={points}
      windowMs={windowMs}
      timestampsMs={timestampsMs}
      chartUnit={metric.unit || undefined}
    />
  );
}

const CH_TPS = 'var(--wt-ch-tps)';
const CH_MSPT = 'var(--wt-ch-mspt)';
const CH_HEAP = 'var(--wt-ch-heap)';
const CH_PLAYERS = 'var(--wt-ch-players)';
const CH_CPU = 'var(--wt-ch-cpu)';
const CH_RAM = 'var(--wt-ch-heap)';
const CH_DISK = 'var(--wt-ch-disk)';
const CH_DISK_READ = '#3D9B8F'; // Teal
const CH_DISK_WRITE = '#B85C38'; // Rust
const CH_NET_RX = '#4C8EC7'; // Sapphire
const CH_NET_TX = '#C47A2C'; // Copper
const CH_THERMAL_HOT = '#E05A3C'; // Hot Die Coral
const CH_THERMAL_COOL = '#6A9A8B'; // Intake Sage

const DISK_USED = '#E6B422';
const DISK_READ = CH_DISK_READ;
const DISK_WRITE = CH_DISK_WRITE;
const DISK_HEAD = 'flex h-9 shrink-0 items-center border-b border-[color:var(--wt-line)] px-3.5 bg-[color:var(--wt-bg3)]';
const DISK_FOOT = 'h-10 shrink-0 border-t border-[color:var(--wt-line)]';

function DiskRing({ pct }: { pct: number }) {
  return <ArcGauge value={pct} max={100} label="used" unit="%" ink={DISK_USED} size={118} />;
}

function DiskIoPane({
  label,
  ink,
  value,
  unit,
  series,
  points,
  windowMs,
  timestampsMs,
}: {
  label: string;
  ink: string;
  value: string;
  unit: string;
  series: number[];
  points: number;
  windowMs: number;
  timestampsMs?: number[];
}) {
  const trackId = label.toLowerCase().replace(/\s+/g, '_');
  return (
    <div className="flex min-h-0 flex-col bg-[color:var(--wt-bg1)]">
      <div className={`${DISK_HEAD} justify-between gap-2`}>
        <p className="wt-meta m-0 text-[0.65rem] font-medium" style={{ color: ink }}>{label}</p>
        <p className="m-0 font-mono text-[0.95rem] font-semibold tabular-nums leading-none" style={{ color: ink }}>
          {value}<span className="ml-1 text-[0.6rem] font-normal text-muted-foreground">{unit}</span>
        </p>
      </div>
      <div className="flex min-h-[7rem] flex-1 flex-col px-3.5 py-2.5">
        <SeriesChart tracks={[{ id: trackId, label, series, color: ink }]} points={points} mode="bar" className="min-h-[7rem] flex-1" windowMs={windowMs} timestampsMs={timestampsMs} unit={unit} />
      </div>
    </div>
  );
}

function NetworkLinkPane({
  metric,
  points,
  windowMs,
  direction,
  timestampsMs,
}: {
  metric: LiveMetric;
  points: number;
  windowMs: number;
  direction: 'rx' | 'tx';
  timestampsMs?: number[];
}) {
  const [mode, setMode] = useState<ChartMode>('bar');
  const ink = direction === 'rx' ? CH_NET_RX : CH_NET_TX;
  const track = metric.series[0];
  const samples = track ? slice(track.series, points) : [];
  const nowNorm = samples[samples.length - 1] ?? 0;
  const peakNorm = Math.max(...samples, 0.01);
  const fill = Math.min(1, nowNorm / peakNorm);
  return (
    <div className="flex min-h-0 flex-col bg-[color:var(--wt-bg1)]">
      <div className="flex items-center justify-between gap-3 border-b border-[color:var(--wt-line)] px-3.5 py-2.5 shrink-0 bg-[color:var(--wt-bg3)]">
        <div className="min-w-0 flex flex-col justify-center">
          <div className="flex items-center gap-2">
            <span className="inline-block h-2 w-2 rounded-full shrink-0" style={{ backgroundColor: ink }} />
            <h3 className="m-0 text-[0.875rem] font-bold text-[color:var(--wt-text)] truncate">{metric.label}</h3>
          </div>
        </div>
        <div className="flex items-center gap-3 shrink-0">
          <p className="m-0 font-mono text-[1.65rem] font-extrabold tabular-nums leading-none tracking-tight" style={{ color: ink }}>
            {metric.value}<span className="ml-0.5 text-[0.7rem] font-normal text-[color:var(--wt-text-low)]">{metric.unit}</span>
          </p>
          <ChartModeToggle mode={mode} onChange={setMode} ink={ink} />
        </div>
      </div>
      <div className="border-b border-border px-3.5 py-2.5">
        <HashMeter value={fill * 100} ink={ink} trackClassName="h-2.5" />
      </div>
      <div className="flex flex-1 flex-col px-3.5 py-2.5">
        <SeriesChart tracks={toTracks(metric.series)} points={points} mode={mode} className="min-h-[8rem]" windowMs={windowMs} timestampsMs={timestampsMs} unit={metric.unit} />
      </div>
    </div>
  );
}

function ThermalSensorPane({
  metric,
  points,
  windowMs,
  celsius,
  minC,
  maxC,
  ink,
  vibe,
  timestampsMs,
}: {
  metric: LiveMetric;
  points: number;
  windowMs: number;
  celsius: number | null;
  minC: number;
  maxC: number;
  ink: string;
  vibe: string;
  timestampsMs?: number[];
}) {
  const [mode, setMode] = useState<ChartMode>('line');
  const tracks: LiveSeries[] = metric.series.map((s: any) => ({ ...s, ink }));
  return (
    <div className="flex h-full min-h-0 flex-col bg-[color:var(--wt-bg1)]">
      <div className="flex items-center justify-between gap-3 border-b border-border px-3.5 py-2.5 bg-[color:var(--wt-bg3)] shrink-0">
        <div className="min-w-0 flex flex-col justify-center">
          <div className="flex items-center gap-2">
            <span className="inline-block h-2 w-2 rounded-full shrink-0" style={{ backgroundColor: ink }} />
            <h3 className="m-0 text-[0.875rem] font-bold text-foreground truncate">{vibe}</h3>
          </div>
          <p className="mt-0.5 m-0 text-[0.68rem] text-muted-foreground truncate">{metric.hint} · {minC}–{maxC}°C</p>
        </div>
        <div className="flex items-center gap-3 shrink-0">
          <p className="m-0 font-mono text-[1.65rem] font-extrabold tabular-nums leading-none tracking-tight" style={{ color: ink }}>
            {celsius != null ? (
              <>
                {celsius}<span className="ml-0.5 text-[0.7rem] font-normal text-muted-foreground">°C</span>
              </>
            ) : (
              <span className="text-muted-foreground">—</span>
            )}
          </p>
          <ChartModeToggle mode={mode} onChange={setMode} ink={ink} />
        </div>
      </div>
      <div className="flex min-h-0 flex-1 flex-col px-3.5 py-2.5">
        <SeriesChart tracks={toTracks(tracks)} points={points} mode={mode} className="min-h-[9rem] flex-1" windowMs={windowMs} timestampsMs={timestampsMs} unit="°C" />
      </div>
    </div>
  );
}

function ThermalDeltaPane({ packageC, ambientC }: { packageC: number; ambientC: number }) {
  const delta = packageC - ambientC;
  const deltaLabel = delta.toFixed(1);
  const scaleMin = Math.floor((ambientC - 8) / 10) * 10;
  const scaleMax = Math.ceil((packageC + 10) / 10) * 10;
  const span = Math.max(1, scaleMax - scaleMin);
  const pct = (c: number) => Math.min(100, Math.max(0, ((c - scaleMin) / span) * 100));
  return (
    <div className="flex h-full min-h-0 flex-col bg-[color:var(--wt-bg1)]">
      <div className="flex items-center justify-between gap-3 border-b border-[color:var(--wt-line)] px-3.5 py-2.5 shrink-0 bg-[color:var(--wt-bg3)]">
        <div className="min-w-0 flex flex-1 flex-col justify-center">
          <div className="flex min-w-0 items-center gap-2">
            <span className="inline-block h-2 w-2 shrink-0 rounded-full" style={{ backgroundColor: CH_THERMAL_HOT }} />
            <h3 className="m-0 truncate text-[0.875rem] font-bold text-foreground">Package rise</h3>
          </div>
          <p className="m-0 mt-0.5 truncate text-[0.68rem] text-muted-foreground">Die heat above room air</p>
        </div>
        <p
          className="m-0 shrink-0 font-mono text-[1.65rem] font-extrabold tabular-nums leading-none tracking-tight"
          style={{ color: CH_THERMAL_HOT }}
        >
          +{deltaLabel}
          <span className="ml-0.5 text-[0.7rem] font-normal text-muted-foreground">°C</span>
        </p>
      </div>
      <div className="flex flex-1 flex-col justify-center gap-3 px-3.5 py-3">
        <div>
          <div className="mb-1 flex items-baseline justify-between gap-2">
            <p className="m-0 wt-meta text-[0.65rem]" style={{ color: CH_THERMAL_HOT }}>Package</p>
            <p className="m-0 font-mono text-[0.75rem] font-semibold tabular-nums" style={{ color: CH_THERMAL_HOT }}>
              {packageC.toFixed(1)}°C
            </p>
          </div>
          <HashMeter value={pct(packageC)} ink={CH_THERMAL_HOT} trackClassName="h-2.5" />
        </div>
        <div>
          <div className="mb-1 flex items-baseline justify-between gap-2">
            <p className="m-0 wt-meta text-[0.65rem]" style={{ color: CH_THERMAL_COOL }}>Ambient</p>
            <p className="m-0 font-mono text-[0.75rem] font-semibold tabular-nums" style={{ color: CH_THERMAL_COOL }}>
              {ambientC.toFixed(1)}°C
            </p>
          </div>
          <HashMeter value={pct(ambientC)} ink={CH_THERMAL_COOL} trackClassName="h-2.5" />
        </div>
      </div>
    </div>
  );
}

export function Live() {
  const { setPage } = useNav();
  const [windowId, setWindowId] = useState<LiveWindowSelection>('1h');
  const [customRange, setCustomRange] = useState<{ start: Date; end: Date } | null>(null);
  const [showCustomBar, setShowCustomBar] = useState(false);
  const [liveOn, setLiveOn] = useState(false);
  const [clockMs, setClockMs] = useState(() => Date.now());
  const deferredWindowId = useDeferredValue(windowId);
  const deferredCustomRange = useDeferredValue(customRange);
  const chartsPending = windowId !== deferredWindowId || customRange !== deferredCustomRange;

  const liveQ = useQuery({
    queryKey: keys.live,
    queryFn: api.live,
    refetchInterval: 5000,
    staleTime: 5000,
    retry: false,
  });

  const samplesQ = useQuery({
    queryKey: keys.samples('live-history', '30d'),
    queryFn: () => api.samples(43200, 10000),
    refetchInterval: 30000,
    staleTime: 30000,
    retry: false,
  });

  const opsQ = useQuery({
    queryKey: keys.opsCache,
    queryFn: api.opsCache,
    refetchInterval: 30000,
    staleTime: 30000,
    retry: false,
  });

  const liveData = asRecord(liveQ.data);
  const opsData = asRecord(opsQ.data);
  const rawSamples = (samplesQ.data as SampleSeriesMap) || {};
  const latest = asRecord(liveData.latest);
  const thermalData = asRecord(liveData.thermal);

  const tpsG = mapGaugeField(latest, 'tps');
  const msptG = mapGaugeField(latest, 'mspt');
  const playersG = mapGaugeField(latest, 'players_online');
  const heapUsedG = mapGaugeField(latest, 'heap_mb.used');
  const heapMaxG = mapGaugeField(latest, 'heap_mb.max');
  const diskG = mapGaugeField(latest, 'disk_use_pct');
  const diskRunwayG = mapGaugeField(latest, 'disk_runway_days');
  const cpuG = mapGaugeField(latest, 'host_cpu_pct');
  const cpuCoresG = mapGaugeField(latest, 'cpu_cores_used');
  const cpuLimitG = mapGaugeField(latest, 'cpu_limit_cores');
  const pkgG = mapGaugeField(thermalData, 'package_c');
  const ambG = mapGaugeField(thermalData, 'ambient_c');
  const maxPlayersG = mapGaugeField(latest, 'max_players');
  const maxPlayers = maxPlayersG.ok && maxPlayersG.value > 0 ? Math.round(maxPlayersG.value) : 20;
  const diskGb = diskUsedTotalGb(latest);

  const heapPctG: MappedNum =
    heapUsedG.ok && heapMaxG.ok && heapMaxG.value > 0
      ? { ok: true, value: Math.round((heapUsedG.value / heapMaxG.value) * 100) }
      : { ok: false };

  const playersHint = playersG.ok ? `${Math.round(playersG.value)} / ${maxPlayers}` : undefined;
  const heapHint =
    heapUsedG.ok && heapMaxG.ok
      ? `${Math.round(heapUsedG.value)} / ${Math.round(heapMaxG.value)}MB`
      : undefined;
  const diskHint = diskGb
    ? `${diskGb.used.toFixed(1)} / ${diskGb.total.toFixed(1)} GB`
    : diskRunwayG.ok
      ? `~${Math.round(diskRunwayG.value)}d runway`
      : undefined;
  const cpuHint =
    cpuCoresG.ok && cpuLimitG.ok
      ? `${cpuCoresG.value.toFixed(2)} / ${cpuLimitG.value} cores`
      : undefined;

  const tpsTone: 'tps' | 'warn' | 'danger' =
    tpsG.ok && tpsG.value >= 19.5 ? 'tps' : tpsG.ok && tpsG.value >= 18 ? 'warn' : 'danger';
  const msptTone: 'ok' | 'warn' | 'danger' =
    msptG.ok && msptG.value <= 40 ? 'ok' : msptG.ok && msptG.value <= 50 ? 'warn' : 'danger';
  const heapTone: 'ok' | 'heap' | 'danger' =
    heapPctG.ok && heapPctG.value > 85 ? 'danger' : heapPctG.ok && heapPctG.value > 70 ? 'heap' : 'ok';
  const diskTone: 'ok' | 'warn' | 'danger' | 'disk' =
    diskG.ok && diskG.value > 85 ? 'danger' : diskG.ok && diskG.value > 70 ? 'warn' : 'disk';
  const cpuTone: 'ok' | 'warn' | 'danger' | 'cpu' =
    cpuG.ok && cpuG.value > 85 ? 'danger' : cpuG.ok && cpuG.value > 70 ? 'warn' : 'cpu';
  // Parse true time series from samples fixture (capped to 10,000 points)
  const rows = useMemo(() => {
    if (!samplesQ.data) return [];
    return toBklitRows(rawSamples, undefined, { take: 10000 });
  }, [rawSamples, samplesQ.data]);

  const dataMin = rows[0]?.date;
  const dataMax = rows[rows.length - 1]?.date;

  const slideOn = canSlideLive(windowId, liveOn);

  useEffect(() => {
    if (!slideOn) return;
    const id = window.setInterval(() => setClockMs(Date.now()), LIVE_VIEWPORT_TICK_MS);
    return () => window.clearInterval(id);
  }, [slideOn]);

  const chartWindow = useMemo(
    () =>
      resolveChartWindow({
        rows,
        windowId: deferredWindowId,
        customRange: deferredCustomRange,
        liveOn,
        clockMs,
      }),
    [rows, deferredWindowId, deferredCustomRange, liveOn, clockMs],
  );

  const effectiveWindowMs = useMemo(() => {
    if (!chartWindow) return LIVE_PRESET_MS['1h'];
    return Math.max(60_000, chartWindow.end.getTime() - chartWindow.start.getTime());
  }, [chartWindow]);

  const activeWindowRows = useMemo(() => {
    if (!chartWindow || rows.length === 0) return [];
    return sliceAndBucket(rows, chartWindow, liveChartMaxPoints(effectiveWindowMs));
  }, [rows, chartWindow, effectiveWindowMs]);

  const dynamicMetrics = useMemo(() => {
    const r = activeWindowRows;
    const tpsHead = tpsG.ok ? tpsG.value.toFixed(2) : '';
    const msptHead = msptG.ok ? msptG.value.toFixed(1) : '';
    const heapHead = heapUsedG.ok ? String(Math.round(heapUsedG.value)) : '';
    const playersHead = playersG.ok ? String(Math.round(playersG.value)) : '';
    const cpuHead = cpuG.ok ? String(Math.round(cpuG.value)) : '';
    const diskHead = diskG.ok ? String(Math.round(diskG.value)) : '';

    const tpsMetricTone: Tone =
      tpsG.ok && tpsG.value >= 19.5 ? 'ok' : tpsG.ok && tpsG.value >= 18 ? 'warn' : 'danger';
    const msptMetricTone: Tone =
      msptG.ok && msptG.value <= 45 ? 'ok' : msptG.ok && msptG.value <= 50 ? 'warn' : 'danger';
    const heapMetricTone: Tone =
      heapPctG.ok && heapPctG.value > 85 ? 'warn' : 'ok';
    const diskMetricTone: Tone =
      diskG.ok && diskG.value > 85 ? 'danger' : 'ok';
    const cpuMetricTone: Tone = cpuG.ok && cpuG.value > 80 ? 'warn' : 'ok';

    return {
      tps: metricFromChannel(
        'tps',
        'TPS',
        'game',
        '',
        'tps',
        r,
        CH_TPS,
        tpsMetricTone,
        tpsHead,
        'Target 20.0 · Continuous tick stream',
        (n) => n.toFixed(2),
      ),
      mspt: metricFromChannel(
        'mspt',
        'MSPT',
        'game',
        'ms',
        'mspt',
        r,
        CH_MSPT,
        msptMetricTone,
        msptHead,
        'Tick budget 50ms',
        (n) => n.toFixed(1),
      ),
      heap_mb: metricFromChannel(
        'heap_mb',
        'Heap',
        'game',
        'MB',
        'heap_mb',
        r,
        CH_HEAP,
        heapMetricTone,
        heapHead,
        heapHint ?? (heapPctG.ok && heapMaxG.ok ? `${heapPctG.value}% of ${Math.round(heapMaxG.value)}MB` : ''),
        (n) => String(Math.round(n)),
      ),
      players: metricFromChannel(
        'players',
        'Players',
        'game',
        '',
        'players',
        r,
        CH_PLAYERS,
        'info',
        playersHead,
        playersHint ?? '',
        (n) => String(Math.round(n)),
      ),
      host_cpu_pct: metricFromChannel(
        'host_cpu_pct',
        'Host CPU',
        'host',
        '%',
        'host_cpu',
        r,
        CH_CPU,
        cpuMetricTone,
        cpuHead,
        cpuHint ?? '',
        (n) => String(Math.round(n)),
      ),
      mem_used_gb: metricFromChannel(
        'mem_used_gb',
        'RAM used',
        'host',
        'GB',
        'mem_used_gb',
        r,
        CH_RAM,
        'info',
        '',
        'System resident memory',
        (n) => n.toFixed(1),
      ),
      disk_use_pct: metricFromChannel(
        'disk_use_pct',
        'Disk use',
        'host',
        '%',
        'disk_use_pct',
        r,
        CH_DISK,
        diskMetricTone,
        diskHead,
        diskHint ?? '',
        (n) => String(Math.round(n)),
      ),
      disk_read: metricFromChannel(
        'disk_read',
        'Read',
        'host',
        'MB/s',
        'disk_read_mb_s',
        r,
        CH_DISK_READ,
        'ok',
        '',
        'I/O read throughput',
        (n) => n.toFixed(1),
      ),
      disk_write: metricFromChannel(
        'disk_write',
        'Write',
        'host',
        'MB/s',
        'disk_write_mb_s',
        r,
        CH_DISK_WRITE,
        'warn',
        '',
        'I/O write throughput',
        (n) => n.toFixed(1),
      ),
      net_rx_mbps: metricFromChannel(
        'net_rx_mbps',
        'Net RX (In)',
        'network',
        'Mbps',
        'net_rx_mbps',
        r,
        CH_NET_RX,
        'info',
        '',
        'Incoming player traffic',
        (n) => n.toFixed(1),
      ),
      net_tx_mbps: metricFromChannel(
        'net_tx_mbps',
        'Net TX (Out)',
        'network',
        'Mbps',
        'net_tx_mbps',
        r,
        CH_NET_TX,
        'warn',
        '',
        'Outgoing world broadcast',
        (n) => n.toFixed(1),
      ),
      thermal_package: metricFromChannel(
        'thermal_package',
        'CPU Die Heat',
        'thermal',
        '°C',
        'thermal_package',
        r,
        CH_THERMAL_HOT,
        'warn',
        pkgG.ok ? String(Math.round(pkgG.value)) : '',
        'Package junction temp',
        (n) => String(Math.round(n)),
      ),
      thermal_ambient: metricFromChannel(
        'thermal_ambient',
        'Room Intake',
        'thermal',
        '°C',
        'thermal_ambient',
        r,
        CH_THERMAL_COOL,
        'ok',
        ambG.ok ? String(Math.round(ambG.value)) : '',
        'Chassis intake temp',
        (n) => String(Math.round(n)),
      ),
    };
  }, [
    activeWindowRows,
    tpsG,
    msptG,
    playersG,
    heapUsedG,
    heapMaxG,
    heapPctG,
    diskG,
    diskRunwayG,
    cpuG,
    cpuCoresG,
    cpuLimitG,
    pkgG,
    ambG,
    heapHint,
    playersHint,
    diskHint,
    cpuHint,
  ]);

  const liveSignals = useMemo(() => mapOpsSignals(opsData), [opsData]);

  const chunky = asRecord(liveData.chunky_pregen);
  const dh = asRecord(liveData.dh_pregen);
  const chunkyLast = asRecord(chunky.last);
  const chunkyPctG = mapGaugeField(chunkyLast, 'pct');
  const dhLast = asRecord(dh.last);
  const dhPctG = mapGaugeField(dhLast, 'pct');
  const dhPctAltG = mapGaugeField(dh, 'percent');
  const dhPctResolved = dhPctG.ok ? dhPctG : dhPctAltG;
  const showChunky = Boolean(chunky.pregen_active || chunky.active || chunky.percent || chunkyLast.pct);
  const showDh = Boolean(dh.pregen_active || dh.active || dh.percent || dhLast.pct);
  const displayPoints = activeWindowRows.length;

  const timestampsMs = useMemo(() => {
    if (activeWindowRows.length === 0) return undefined;
    return activeWindowRows.map((r) => r.date.getTime());
  }, [activeWindowRows]);

  return (
    <DeskPage>
      <PageHeader
        group="Monitor"
        title="Live Feed & Real-Time Telemetry"
        sub="Real-time 1s engine polling, tick gauges, JVM memory pressure, host I/O, network bandwidth, and thermal sensors."
        aside={
          <div className="flex flex-wrap items-center gap-3">
            <p className="wt-meta inline-flex items-center gap-1.5 text-muted-foreground text-xs">
              <span aria-hidden className="inline-block h-1.5 w-1.5 rounded-full bg-[color:var(--wt-ok)]" />
              1s tick · poll 5s
            </p>
            <div className="flex flex-wrap gap-1">
              {LIVE_PRESETS.map((w) => {
                const on = windowId === w.id;
                return (
                  <button
                    key={w.id}
                    type="button"
                    onClick={() => {
                      setWindowId(w.id);
                      setCustomRange(null);
                      setShowCustomBar(false);
                      if (!canSlideLive(w.id, true)) setLiveOn(false);
                    }}
                    className={cn(
                      'border px-2.5 py-0.5 wt-meta text-xs transition-colors',
                      on ? 'border-foreground/60 bg-muted text-foreground font-semibold' : 'border-border text-muted-foreground hover:bg-muted/40'
                    )}
                  >
                    {w.label}
                  </button>
                );
              })}
              <button
                type="button"
                disabled={!canSlideLive(windowId, true)}
                aria-pressed={slideOn}
                title={
                  canSlideLive(windowId, true)
                    ? 'Follow wall-clock now'
                    : 'Live slide is only available for 5m, 15m, and 1h'
                }
                onClick={() => {
                  if (!canSlideLive(windowId, true)) return;
                  setLiveOn((v) => !v);
                }}
                className={cn(
                  'border px-2.5 py-0.5 wt-meta text-xs transition-colors',
                  slideOn
                    ? 'border-foreground/60 bg-muted text-foreground font-semibold'
                    : 'border-border text-muted-foreground hover:bg-muted/40',
                  !canSlideLive(windowId, true) && 'opacity-40 pointer-events-none',
                )}
              >
                Live
              </button>
              <button
                type="button"
                onClick={() => {
                  if (windowId === 'custom') {
                    setShowCustomBar(!showCustomBar);
                  } else {
                    setWindowId('custom');
                    setShowCustomBar(true);
                    setLiveOn(false);
                    if (!customRange && rows.length > 0) {
                      const end = rows[rows.length - 1]!.date;
                      const start = new Date(end.getTime() - 24 * 60 * 60 * 1000);
                      setCustomRange({ start, end });
                    }
                  }
                }}
                className={cn(
                  'border px-2.5 py-0.5 wt-meta text-xs transition-colors flex items-center gap-1.5',
                  windowId === 'custom'
                    ? 'border-foreground/60 bg-muted text-foreground font-semibold'
                    : 'border-border text-muted-foreground hover:bg-muted/40'
                )}
              >
                <CalendarDays size={12} />
                <span>Custom</span>
              </button>
            </div>
          </div>
        }
      />

      {/* Custom Window Date Range Bar */}
      {(showCustomBar || windowId === 'custom') && (
        <Plate key="custom-range" className="p-2.5 bg-[color:var(--wt-bg1)] border-border flex flex-wrap items-center justify-between gap-3 text-xs font-mono">
          <div className="flex flex-wrap items-center gap-3">
            <div className="flex items-center gap-1.5 text-muted-foreground">
              <Calendar size={13} className="text-foreground" />
              <span className="font-semibold text-foreground">Range:</span>
            </div>
            <label className="flex items-center gap-1.5 text-muted-foreground">
              <span>From:</span>
              <input
                type="datetime-local"
                className="border border-border bg-background px-2 py-0.5 text-foreground font-mono text-xs rounded-none focus:outline-none focus:border-foreground"
                value={customRange ? toDatetimeLocalValue(customRange.start) : (dataMax ? toDatetimeLocalValue(new Date(dataMax.getTime() - 24 * 3600 * 1000)) : '')}
                min={dataMin ? toDatetimeLocalValue(dataMin) : undefined}
                max={dataMax ? toDatetimeLocalValue(dataMax) : undefined}
                onChange={(e) => {
                  const val = e.target.value;
                  if (!val) return;
                  const newStart = new Date(val);
                  const currEnd = customRange?.end ?? dataMax ?? new Date();
                  if (newStart.getTime() < currEnd.getTime()) {
                    setWindowId('custom');
                    setCustomRange({ start: newStart, end: currEnd });
                    setLiveOn(false);
                  }
                }}
              />
            </label>
            <label className="flex items-center gap-1.5 text-muted-foreground">
              <span>To:</span>
              <input
                type="datetime-local"
                className="border border-border bg-background px-2 py-0.5 text-foreground font-mono text-xs rounded-none focus:outline-none focus:border-foreground"
                value={customRange ? toDatetimeLocalValue(customRange.end) : (dataMax ? toDatetimeLocalValue(dataMax) : '')}
                min={dataMin ? toDatetimeLocalValue(dataMin) : undefined}
                max={dataMax ? toDatetimeLocalValue(dataMax) : undefined}
                onChange={(e) => {
                  const val = e.target.value;
                  if (!val) return;
                  const newEnd = new Date(val);
                  const currStart = customRange?.start ?? (dataMax ? new Date(dataMax.getTime() - 24 * 3600 * 1000) : new Date());
                  if (newEnd.getTime() > currStart.getTime()) {
                    setWindowId('custom');
                    setCustomRange({ start: currStart, end: newEnd });
                    setLiveOn(false);
                  }
                }}
              />
            </label>
            {customRange && (
              <span className="border border-border bg-muted/40 px-1.5 py-0.5 text-foreground font-mono text-[0.68rem] uppercase">
                {formatWindowSpan(customRange.end.getTime() - customRange.start.getTime())}
              </span>
            )}
          </div>
          <div className="flex items-center gap-2">
            <MetaButton
              type="button"
              onClick={() => {
                if (dataMax) {
                  setWindowId('custom');
                  setCustomRange({
                    start: new Date(dataMax.getTime() - 3 * 24 * 3600 * 1000),
                    end: dataMax,
                  });
                  setLiveOn(false);
                }
              }}
              className="text-[0.68rem] px-2 py-0.5"
            >
              Last 3 Days
            </MetaButton>
            <MetaButton
              type="button"
              onClick={() => {
                if (dataMax) {
                  setWindowId('custom');
                  setCustomRange({
                    start: new Date(dataMax.getTime() - 14 * 24 * 3600 * 1000),
                    end: dataMax,
                  });
                  setLiveOn(false);
                }
              }}
              className="text-[0.68rem] px-2 py-0.5"
            >
              Last 14 Days
            </MetaButton>
            <button
              type="button"
              onClick={() => {
                setWindowId('1h');
                setCustomRange(null);
                setShowCustomBar(false);
                setLiveOn(false);
              }}
              className="text-muted-foreground hover:text-foreground p-1 transition-colors"
              title="Reset to 1h preset"
            >
              <RotateCcw size={13} />
            </button>
          </div>
        </Plate>
      )}

      {liveQ.isError ? (
        <Plate className="p-6 font-mono text-sm text-foreground">Could not load live gauges</Plate>
      ) : (
        <Plate className="p-4 sm:p-5 bg-[color:var(--wt-bg1)] border-border">
          <div className="flex w-full flex-wrap items-start justify-center gap-x-1 gap-y-3 sm:gap-x-2">
            <GaugeSlot label="TPS" mapped={tpsG} max={20} tone={tpsTone} hint="Target 20.0" />
            <GaugeSlot label="MSPT" mapped={msptG} max={50} unit="ms" tone={msptTone} hint="Budget 50ms" />
            <GaugeSlot label="Players" mapped={playersG} max={maxPlayers} tone="players" hint={playersHint} />
            <GaugeSlot label="Heap" mapped={heapPctG} max={100} unit="%" tone={heapTone} hint={heapHint} />
            <GaugeSlot label="Disk" mapped={diskG} max={100} unit="%" tone={diskTone} hint={diskHint} />
            <GaugeSlot label="Host CPU" mapped={cpuG} max={100} unit="%" tone={cpuTone} hint={cpuHint} />
          </div>
        </Plate>
      )}

      {samplesQ.isError ? (
        <Plate className="p-6 font-mono text-sm text-foreground">Could not load live history</Plate>
      ) : (
        <>
      {/* SECTION 1: GAME VITALS CHARTS (4 CHARTS) */}
      <section
        aria-labelledby="live-game-vitals"
        aria-busy={chartsPending}
        className={cn('flex flex-col gap-2.5', chartsPending && 'pointer-events-none opacity-70')}
      >
        <div className="px-0.5">
          <h2 id="live-game-vitals" className="wt-display text-[clamp(1.05rem,2vw,1.25rem)] text-foreground tracking-tight">
            Game Vitals & Tick Stream
          </h2>
          <p className="mt-0.5 text-xs text-muted-foreground font-mono">Primary tick health, MSPT load, heap memory curves, and concurrent player counts ({windowId === 'custom' ? 'custom' : windowId} window).</p>
        </div>
        <div className="grid gap-2.5 md:grid-cols-2 2xl:grid-cols-4">
          <ChartSlot metric={dynamicMetrics.tps} points={displayPoints} windowMs={effectiveWindowMs} timestampsMs={timestampsMs} />
          <ChartSlot metric={dynamicMetrics.mspt} points={displayPoints} windowMs={effectiveWindowMs} timestampsMs={timestampsMs} />
          <ChartSlot metric={dynamicMetrics.heap_mb} points={displayPoints} windowMs={effectiveWindowMs} timestampsMs={timestampsMs} />
          <ChartSlot metric={dynamicMetrics.players} points={displayPoints} windowMs={effectiveWindowMs} timestampsMs={timestampsMs} />
        </div>
      </section>

      {/* SECTION 2: HOST RESOURCES & STORAGE CHARTS (4 CHARTS + DISK GAUGE) */}
      <section
        aria-labelledby="live-host-storage"
        aria-busy={chartsPending}
        className={cn('flex flex-col gap-2.5', chartsPending && 'pointer-events-none opacity-70')}
      >
        <div className="px-0.5">
          <h2 id="live-host-storage" className="wt-display text-[clamp(1.05rem,2vw,1.25rem)] text-foreground tracking-tight">
            Host Resources & Storage I/O
          </h2>
          <p className="mt-0.5 text-xs text-muted-foreground font-mono">Dedicated core utilization, resident RAM footprint, disk volume fill, and real-time read/write latency.</p>
        </div>
        <div className="grid gap-2.5 md:grid-cols-2">
          <ChartSlot metric={dynamicMetrics.host_cpu_pct} points={displayPoints} windowMs={effectiveWindowMs} timestampsMs={timestampsMs} />
          <ChartSlot metric={dynamicMetrics.mem_used_gb} points={displayPoints} windowMs={effectiveWindowMs} timestampsMs={timestampsMs} />
        </div>
        <Plate className="grid gap-px overflow-hidden bg-[color:var(--wt-line)] md:grid-cols-3">
          <div className="flex min-h-0 flex-col bg-[color:var(--wt-bg1)]">
            <div className={DISK_HEAD}>
              <p className="wt-meta m-0 text-[0.65rem] font-medium" style={{ color: DISK_USED }}>
                Disk Runway & Fill
              </p>
            </div>
            <div className="flex min-h-[7rem] flex-1 items-center justify-center px-3 py-2.5">
              {diskG.ok ? (
                <DiskRing pct={Math.round(diskG.value)} />
              ) : (
                <p className="m-0 font-mono text-lg text-muted-foreground">—</p>
              )}
            </div>
            <div className={`${DISK_FOOT} grid grid-cols-2 gap-px bg-[color:var(--wt-line)]`}>
              <div className="flex h-full flex-col items-center justify-center bg-[color:var(--wt-bg1)] px-2">
                <p className="wt-meta m-0 text-[0.6rem] text-muted-foreground">Free</p>
                <p className="mt-0.5 m-0 font-mono text-[0.85rem] font-semibold tabular-nums leading-none text-foreground">
                  {diskG.ok ? `${100 - Math.round(diskG.value)}%` : '—'}
                </p>
              </div>
              <div className="flex h-full flex-col items-center justify-center bg-[color:var(--wt-bg1)] px-2">
                <p className="wt-meta m-0 text-[0.6rem] text-muted-foreground">Runway</p>
                <p className="mt-0.5 m-0 font-mono text-[0.85rem] font-semibold tabular-nums leading-none text-foreground">
                  {diskRunwayG.ok ? `~${Math.round(diskRunwayG.value)}d` : '—'}
                </p>
              </div>
            </div>
          </div>
          {dynamicMetrics.disk_read ? (
            <DiskIoPane
              label="Disk Read"
              ink={DISK_READ}
              value={dynamicMetrics.disk_read.value}
              unit="MB/s"
              series={dynamicMetrics.disk_read.series[0]?.series ?? []}
              points={displayPoints}
              windowMs={effectiveWindowMs}
              timestampsMs={timestampsMs}
            />
          ) : (
            <div className="flex min-h-[10rem] items-center justify-center bg-[color:var(--wt-bg1)] font-mono text-sm text-muted-foreground">
              No samples for this channel
            </div>
          )}
          {dynamicMetrics.disk_write ? (
            <DiskIoPane
              label="Disk Write"
              ink={DISK_WRITE}
              value={dynamicMetrics.disk_write.value}
              unit="MB/s"
              series={dynamicMetrics.disk_write.series[0]?.series ?? []}
              points={displayPoints}
              windowMs={effectiveWindowMs}
              timestampsMs={timestampsMs}
            />
          ) : (
            <div className="flex min-h-[10rem] items-center justify-center bg-[color:var(--wt-bg1)] font-mono text-sm text-muted-foreground">
              No samples for this channel
            </div>
          )}
        </Plate>
      </section>

      {/* SECTION 3: NETWORK BANDWIDTH (2 CHARTS) */}
      <section
        aria-labelledby="live-network"
        aria-busy={chartsPending}
        className={cn('flex flex-col gap-2.5', chartsPending && 'pointer-events-none opacity-70')}
      >
        <div className="px-0.5">
          <h2 id="live-network" className="wt-display text-[clamp(1.05rem,2vw,1.25rem)] text-foreground tracking-tight">
            Interface Bandwidth
          </h2>
          <p className="mt-0.5 text-xs text-muted-foreground font-mono">RX incoming player packets and TX outgoing world broadcast throughput.</p>
        </div>
        <Plate className="grid gap-px overflow-hidden bg-[color:var(--wt-line)] md:grid-cols-2">
          {dynamicMetrics.net_rx_mbps ? (
            <NetworkLinkPane
              metric={dynamicMetrics.net_rx_mbps}
              points={displayPoints}
              windowMs={effectiveWindowMs}
              direction="rx"
              timestampsMs={timestampsMs}
            />
          ) : (
            <div className="flex min-h-[12rem] items-center justify-center bg-[color:var(--wt-bg1)] font-mono text-sm text-muted-foreground">
              No samples for this channel
            </div>
          )}
          {dynamicMetrics.net_tx_mbps ? (
            <NetworkLinkPane
              metric={dynamicMetrics.net_tx_mbps}
              points={displayPoints}
              windowMs={effectiveWindowMs}
              direction="tx"
              timestampsMs={timestampsMs}
            />
          ) : (
            <div className="flex min-h-[12rem] items-center justify-center bg-[color:var(--wt-bg1)] font-mono text-sm text-muted-foreground">
              No samples for this channel
            </div>
          )}
        </Plate>
      </section>

      {/* SECTION 4: THERMAL SENSORS (3 INSTRUMENT PANES) */}
      <section
        aria-labelledby="live-thermal"
        aria-busy={chartsPending}
        className={cn('flex flex-col gap-2.5', chartsPending && 'pointer-events-none opacity-70')}
      >
        <div className="px-0.5">
          <h2 id="live-thermal" className="wt-display text-[clamp(1.05rem,2vw,1.25rem)] text-foreground tracking-tight">
            Thermal Sensors & Heat Dissipation
          </h2>
          <p className="mt-0.5 text-xs text-muted-foreground font-mono">CPU die junction temperature vs chassis intake ambient.</p>
        </div>
        <Plate className={cn('grid gap-px overflow-hidden bg-[color:var(--wt-line)]', pkgG.ok && ambG.ok ? 'lg:grid-cols-3' : 'lg:grid-cols-2')}>
          {dynamicMetrics.thermal_package ? (
            <ThermalSensorPane
              metric={dynamicMetrics.thermal_package}
              points={displayPoints}
              windowMs={effectiveWindowMs}
              celsius={pkgG.ok ? Math.round(pkgG.value) : null}
              minC={30}
              maxC={100}
              ink={CH_THERMAL_HOT}
              vibe="Chip die heat"
              timestampsMs={timestampsMs}
            />
          ) : (
            <div className="flex min-h-[12rem] items-center justify-center bg-[color:var(--wt-bg1)] font-mono text-sm text-muted-foreground">
              No samples for this channel
            </div>
          )}
          {dynamicMetrics.thermal_ambient ? (
            <ThermalSensorPane
              metric={dynamicMetrics.thermal_ambient}
              points={displayPoints}
              windowMs={effectiveWindowMs}
              celsius={ambG.ok ? Math.round(ambG.value) : null}
              minC={10}
              maxC={50}
              ink={CH_THERMAL_COOL}
              vibe="Room intake"
              timestampsMs={timestampsMs}
            />
          ) : (
            <div className="flex min-h-[12rem] items-center justify-center bg-[color:var(--wt-bg1)] font-mono text-sm text-muted-foreground">
              No samples for this channel
            </div>
          )}
          {pkgG.ok && ambG.ok ? (
            <ThermalDeltaPane packageC={pkgG.value} ambientC={ambG.value} />
          ) : null}
        </Plate>
      </section>
        </>
      )}

      {(showChunky || showDh) && (
        <section aria-label="World background jobs" className="space-y-2">
          <div className="px-0.5 flex items-center gap-2 wt-meta text-xs text-muted-foreground">
            World Background Chunk Generation
          </div>
          <div className="grid gap-3 sm:grid-cols-2">
            {showChunky && (
              <Plate className="p-3.5 bg-[color:var(--wt-bg1)] space-y-2 font-mono text-xs">
                <div className="flex items-center justify-between">
                  <span className="font-bold text-foreground">Chunky Pregenerator</span>
                  <Badge variant="outline" className="text-[0.6rem] border-primary text-primary">Active</Badge>
                </div>
                {chunkyPctG.ok ? (
                  <div className="space-y-1">
                    <div className="flex justify-between text-[0.68rem] text-muted-foreground">
                      <span>Overworld Progress</span>
                      <span className="text-foreground font-bold">{chunkyPctG.value.toFixed(1)}%</span>
                    </div>
                    <HashMeter value={chunkyPctG.value} ink="var(--wt-accent)" trackClassName="h-2" />
                  </div>
                ) : null}
              </Plate>
            )}
            {showDh && (
              <Plate className="p-3.5 bg-[color:var(--wt-bg1)] space-y-2 font-mono text-xs">
                <div className="flex items-center justify-between">
                  <span className="font-bold text-foreground">Distant Horizons LOD Generator</span>
                  <Badge variant="outline" className="text-[0.6rem] border-[color:var(--wt-ok)] text-[color:var(--wt-ok)]">Idle</Badge>
                </div>
                {dhPctResolved.ok ? (
                  <div className="space-y-1">
                    <div className="flex justify-between text-[0.68rem] text-muted-foreground">
                      <span>LOD Level 4 Cache</span>
                      <span className="text-foreground font-bold">{dhPctResolved.value.toFixed(1)}%</span>
                    </div>
                    <HashMeter value={dhPctResolved.value} ink="var(--wt-ok)" trackClassName="h-2" />
                  </div>
                ) : null}
              </Plate>
            )}          </div>
        </section>
      )}

      {liveSignals.length > 0 && (
        <section aria-label="Takeaways" className="flex flex-col gap-2.5">
          <div className="px-0.5 flex items-center justify-between">
            <h2 className="wt-display text-[clamp(1.05rem,2vw,1.25rem)] text-foreground tracking-tight">
              Active Takeaways & Incident Signals ({liveSignals.length})
            </h2>
            <MetaLink onClick={() => setPage('issues')} className="text-xs">
              Open Fix Queue →
            </MetaLink>
          </div>
          <div className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
            {liveSignals.map((s) => (
              <Plate key={s.id} className="p-3 bg-[color:var(--wt-bg1)] space-y-1">
                <div className="flex items-center justify-between">
                  <span className="font-bold text-xs text-foreground">{s.title}</span>
                  <Badge
                    variant="outline"
                    className="text-[0.6rem] uppercase"
                    style={{ color: toneColor(s.tone), borderColor: `color-mix(in srgb, ${toneColor(s.tone)} 35%, transparent)` }}
                  >
                    {s.tone}
                  </Badge>
                </div>
                {s.detail && <p className="text-[0.7rem] text-muted-foreground">{s.detail}</p>}
              </Plate>
            ))}
          </div>
        </section>
      )}

      <footer className="px-0.5 pb-2">
        <p className="wt-meta m-0 text-[0.65rem] text-muted-foreground">
          Advisory telemetry only · does not mutate or restart server · 1s continuous streaming rate
        </p>
      </footer>
    </DeskPage>
  );
}
