import { useMemo } from 'react';
import { Area, Bar, CartesianGrid, ComposedChart, Line, ReferenceLine, XAxis, YAxis } from 'recharts';
import {
  ChartContainer,
  ChartTooltip,
  type ChartConfig,
} from '@/components/ui/chart';
import { cn } from '@/lib/utils';
import { usePrefersReducedMotion } from '@/ui/motion';
import { barCategoryGapForPoints, barMaxSizeForPoints } from './series-bar-size';

export type SeriesTrack = {
  id: string;
  label: string;
  /** 0–1 samples */
  series: number[];
  color: string;
};

function slice(series: number[], points: number): number[] {
  return series.slice(-points);
}

function formatAxisTick(ms: number, windowMs?: number): string {
  const d = new Date(ms);
  if (isNaN(d.getTime())) return '';
  if (windowMs != null && windowMs > 24 * 60 * 60 * 1000) {
    return d.toLocaleDateString([], { month: 'short', day: 'numeric' });
  }
  return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', hour12: false });
}

function formatTooltipDateTime(ms: number, windowMs?: number): string {
  const d = new Date(ms);
  if (isNaN(d.getTime())) return '';
  const datePart = d.toLocaleDateString([], { month: 'short', day: 'numeric', year: 'numeric' });
  if (windowMs != null && windowMs <= 60 * 60 * 1000) {
    const timePart = d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false });
    return `${datePart} · ${timePart}`;
  }
  const timePart = d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', hour12: false });
  return `${datePart} · ${timePart}`;
}

function defaultFormatValue(value: number, unit?: string): string {
  const abs = Math.abs(value);
  let text: string;
  if (abs >= 100) text = value.toFixed(0);
  else if (abs >= 10) text = value.toFixed(1);
  else text = value.toFixed(2);
  return unit ? `${text} ${unit}` : text;
}

function niceCeil(max: number): number {
  if (max <= 0) return 1;
  const pad = max * 1.08;
  const mag = 10 ** Math.floor(Math.log10(pad));
  return Math.ceil(pad / mag) * mag;
}

function SeriesTooltipContent({
  active,
  payload,
  windowMs,
  config,
  tracks,
  formatAbs,
}: {
  active?: boolean;
  payload?: any[];
  windowMs?: number;
  config: ChartConfig;
  tracks: SeriesTrack[];
  formatAbs: (v: number, trackId: string) => string;
}) {
  if (!active || !payload || payload.length === 0) return null;

  const row = payload[0]?.payload as { at?: number; label?: string } | undefined;
  const at = row?.at;
  const header = at != null ? formatTooltipDateTime(at, windowMs) : row?.label;

  return (
    <div className="grid min-w-36 items-start gap-1.5 rounded-none border border-border bg-[color:var(--wt-bg1)] px-3 py-2 text-xs shadow-xl font-mono">
      {header ? (
        <div className="border-b border-border/80 pb-1 text-[0.7rem] font-bold text-foreground tracking-tight">
          {header}
        </div>
      ) : null}
      <div className="grid gap-1.5 pt-0.5">
        {payload
          .filter((item: any) => item.type !== 'none')
          .map((item: any, index: number) => {
            const trackId = String(item.dataKey ?? item.name);
            const track = tracks.find((t) => t.id === trackId);
            const color = track?.color || item.color || config[trackId]?.color || 'var(--primary)';
            const label = config[trackId]?.label || track?.label || trackId;
            const num = typeof item.value === 'number' ? item.value : Number(item.value);

            return (
              <div key={index} className="flex items-center justify-between gap-3 leading-none">
                <div className="flex items-center gap-1.5 min-w-0">
                  <span className="inline-block h-2 w-2 rounded-full shrink-0" style={{ backgroundColor: color }} />
                  <span className="text-[0.7rem] text-muted-foreground truncate">{label}</span>
                </div>
                <span className="font-mono text-[0.75rem] font-semibold tabular-nums text-foreground">
                  {formatAbs(Number.isFinite(num) ? num : 0, trackId)}
                </span>
              </div>
            );
          })}
      </div>
    </div>
  );
}

function renderCustomAxisTick(
  props: any,
  data: Array<Record<string, any>>,
  xLabels?: string[],
  windowMs?: number,
  n?: number
) {
  const { x, y, payload } = props;
  if (x == null || y == null || payload == null) return null;
  const stepIndex = payload.value;
  const row = data[stepIndex];
  if (!row) return null;

  const text =
    xLabels?.[stepIndex] ??
    (typeof row.at === 'number' ? formatAxisTick(row.at, windowMs) : String(row.label ?? ''));

  const isFirst = stepIndex === 0;
  const isLast = stepIndex === (n ? n - 1 : data.length - 1);
  const textAnchor = isFirst ? 'start' : isLast ? 'end' : 'middle';

  return (
    <text
      x={x}
      y={y + 8}
      textAnchor={textAnchor}
      fill="var(--muted-foreground)"
      fontSize={10}
      fontFamily="var(--font-mono, monospace)"
    >
      {text}
    </text>
  );
}

/** Shared Live/Overview time-series — shadcn Chart + Recharts, industrial (radius 0). */
export type SeriesReferenceLine = {
  y: number;
  label?: string;
  color?: string;
};

export function SeriesChart({
  tracks,
  points,
  mode = 'bar',
  className,
  title,
  yUnit,
  showGrid = false,
  /** Window length ending at now — builds X timestamps. */
  windowMs,
  /** Exact sample timestamp in ms for each point */
  timestampsMs,
  /** Explicit X labels (e.g. Overview 24h hours). Overrides windowMs. */
  xLabels,
  /** Absolute value when a sample is 1.0 (denormalize 0–1 series). */
  valueAtFull,
  /** Per-track override for valueAtFull. */
  valueAtFullByTrack,
  unit,
  formatValue,
  animate = false,
  yDomain,
  referenceLines,
}: {
  tracks: SeriesTrack[];
  points: number;
  mode?: 'bar' | 'line';
  className?: string;
  title?: string;
  yUnit?: string;
  showGrid?: boolean;
  windowMs?: number;
  timestampsMs?: number[];
  xLabels?: string[];
  valueAtFull?: number;
  valueAtFullByTrack?: Record<string, number>;
  unit?: string;
  formatValue?: (value: number, trackId: string) => string;
  animate?: boolean;
  yDomain?: [number, number];
  referenceLines?: SeriesReferenceLine[];
}) {
  const n = Math.max(1, points);
  const now = useMemo(() => Date.now(), []);
  const trackKey = tracks.map((t) => t.id).join('|');
  const scaleKey = JSON.stringify(valueAtFullByTrack ?? null);
  const reduced = usePrefersReducedMotion();
  const shouldAnimate = animate === true && !reduced;

  const data = useMemo(() => {
    const scaleFor = (trackId: string) =>
      valueAtFullByTrack?.[trackId] ?? valueAtFull ?? 1;
    const sliced = tracks.map((t) => slice(t.series, n));

    return Array.from({ length: n }, (_, i) => {
      const at =
        timestampsMs?.[i] ??
        (windowMs != null && n > 1
          ? now - ((n - 1 - i) * windowMs) / (n - 1)
          : now);
      const label =
        xLabels?.[i] ?? (windowMs != null ? formatAxisTick(at, windowMs) : String(i + 1));
      const row: Record<string, number | string> = { step: i, label, at };
      for (let ti = 0; ti < tracks.length; ti++) {
        const t = tracks[ti]!;
        const norm = sliced[ti]![i] ?? 0;
        row[t.id] = norm * scaleFor(t.id);
      }
      return row;
    });
  }, [tracks, n, windowMs, timestampsMs, xLabels, now, valueAtFull, scaleKey, trackKey]);

  const yMax = useMemo(() => {
    if (yDomain) return yDomain[1];
    let max = 0;
    for (const row of data) {
      for (const t of tracks) {
        const v = Number(row[t.id] ?? 0);
        if (v > max) max = v;
      }
    }
    if (referenceLines?.length) {
      for (const line of referenceLines) {
        if (line.y > max) max = line.y;
      }
    }
    return niceCeil(max);
  }, [data, tracks, yDomain, referenceLines]);

  const yMin = yDomain?.[0] ?? 0;

  const tickIndices = useMemo(() => {
    if (n <= 1) return [0];
    if (n <= 5) return Array.from({ length: n }, (_, i) => i);
    return [
      0,
      Math.round((n - 1) * 0.25),
      Math.round((n - 1) * 0.5),
      Math.round((n - 1) * 0.75),
      n - 1,
    ];
  }, [n]);

  const config = useMemo(() => {
    const cfg: ChartConfig = {};
    for (const t of tracks) {
      cfg[t.id] = { label: t.label, color: t.color };
    }
    return cfg;
  }, [tracks]);

  const formatAbs = (value: number, trackId: string) =>
    formatValue?.(value, trackId) ?? defaultFormatValue(value, unit);

  if (tracks.length === 0) return null;

  return (
    <div className={cn('flex w-full flex-col h-40', className)}>
      {title ? (
        <p className="m-0 mb-1 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
          {title}
        </p>
      ) : null}
      <ChartContainer
        config={config}
        className="aspect-auto h-full min-h-0 w-full"
        initialDimension={{ width: 480, height: 160 }}
      >
      <ComposedChart
        data={data}
        margin={{ top: 6, right: 12, left: 0, bottom: 4 }}
        barCategoryGap={barCategoryGapForPoints(n, windowMs)}
      >
        <CartesianGrid
          vertical={false}
          horizontal
          stroke="var(--border)"
          strokeDasharray="2 4"
          strokeOpacity={showGrid ? 0.85 : 0.55}
        />
        <XAxis
          dataKey="step"
          ticks={tickIndices}
          interval={0}
          tickLine={false}
          axisLine={{ stroke: 'var(--border)' }}
          tickMargin={6}
          tick={(props: any) => renderCustomAxisTick(props, data, xLabels, windowMs, n)}
        />
        <YAxis
          domain={[yMin, yMax]}
          width={yUnit ? 52 : 44}
          tickLine={false}
          axisLine={false}
          tickCount={4}
          tickMargin={4}
          tick={{
            fill: 'var(--muted-foreground)',
            fontSize: 10,
            fontFamily: 'var(--font-mono, monospace)',
          }}
          tickFormatter={(v: number) => {
            const abs = Math.abs(v);
            const core = abs >= 100 ? String(Math.round(v)) : abs >= 10 ? v.toFixed(1) : v.toFixed(2);
            if (!yUnit) return core;
            if (yUnit === '%') return `${core}%`;
            return `${core} ${yUnit}`;
          }}
        />
        <ChartTooltip
          cursor={{ fill: 'var(--muted)', opacity: 0.35 }}
          content={
            <SeriesTooltipContent
              windowMs={windowMs}
              config={config}
              tracks={tracks}
              formatAbs={formatAbs}
            />
          }
        />
        {referenceLines?.map((line) => (
          <ReferenceLine
            key={`${line.y}-${line.label ?? 'ref'}`}
            y={line.y}
            stroke={line.color ?? 'var(--wt-danger)'}
            strokeDasharray="3 3"
            label={
              line.label
                ? {
                    value: line.label,
                    fill: line.color ?? 'var(--wt-danger)',
                    fontSize: 10,
                    position: 'insideTopRight',
                    fontFamily: 'var(--font-mono, monospace)',
                  }
                : undefined
            }
          />
        ))}
        {mode === 'bar'
          ? tracks.map((t, idx) => (
              <Bar
                key={t.id}
                dataKey={t.id}
                fill={t.color || `var(--color-${t.id})`}
                radius={0}
                isAnimationActive={shouldAnimate}
                animationDuration={350}
                animationEasing="ease-out"
                maxBarSize={barMaxSizeForPoints(n, tracks.length, windowMs)}
                fillOpacity={idx === 0 ? 0.95 : 0.55}
              />
            ))
          : tracks.flatMap((t, idx) => [
              <Area
                key={`${t.id}-area`}
                type="linear"
                dataKey={t.id}
                fill={t.color || `var(--color-${t.id})`}
                fillOpacity={idx === 0 ? 0.18 : 0.1}
                stroke="none"
                isAnimationActive={shouldAnimate}
                animationDuration={350}
                animationEasing="ease-out"
              />,
              <Line
                key={`${t.id}-line`}
                type="linear"
                dataKey={t.id}
                stroke={t.color || `var(--color-${t.id})`}
                strokeWidth={2}
                dot={false}
                isAnimationActive={shouldAnimate}
                animationDuration={350}
                animationEasing="ease-out"
              />,
            ])}
      </ComposedChart>
      </ChartContainer>
    </div>
  );
}

export { LIVE_PRESET_MS as LIVE_WINDOW_MS } from '../../lib/live-buckets';

/** Map metric headline value onto last sample so series reads in real units. */
export function valueAtFullFromMetric(value: string, series: number[]): number {
  const headline = Number.parseFloat(value);
  if (!Number.isFinite(headline)) return 1;
  const last = series[series.length - 1] ?? 0;
  if (last < 0.001) return Math.max(headline, 1);
  return headline / last;
}
