import { ArrowDownRight, ArrowUpRight, Minus } from 'lucide-react';
import { Plate } from '@/components/Plate';
import { SeriesChart } from '@/components/charts/SeriesChart';
import { cn } from '@/lib/utils';
import {
  bucketDailyIntoWeeks,
  compareValueUnit,
  formatCompareLabel,
  formatCompareValue,
  invertDeltaKey,
  periodCompareWindowCopy,
  weekSeriesForKey,
  type PeriodCompareDailyRow,
  type PeriodCompareWindow,
} from './period-compare-utils';

export type PeriodCompareRow = {
  current?: number;
  prior?: number;
  delta?: number;
};

function isFiniteNumber(v: unknown): v is number {
  return typeof v === 'number' && Number.isFinite(v);
}

function compareTrend(key: string, delta: number): 'better' | 'worse' | 'flat' {
  if (delta === 0) return 'flat';
  const invert = invertDeltaKey(key);
  const worse = invert ? delta > 0 : delta < 0;
  const better = invert ? delta < 0 : delta > 0;
  if (worse) return 'worse';
  if (better) return 'better';
  return 'flat';
}

function trendInk(trend: 'better' | 'worse' | 'flat'): string {
  if (trend === 'better') return 'var(--wt-ok)';
  if (trend === 'worse') return 'var(--wt-danger)';
  return 'var(--wt-accent)';
}

function DeltaBadge({
  delta,
  trend,
  valueKey,
}: {
  delta: number;
  trend: 'better' | 'worse' | 'flat';
  valueKey: string;
}) {
  const Icon = delta === 0 ? Minus : delta > 0 ? ArrowUpRight : ArrowDownRight;
  return (
    <span
      className={cn(
        'inline-flex items-center gap-0.5 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] px-1.5 py-0.5 font-mono text-[0.62rem] font-semibold tabular-nums',
        trend === 'better' && 'text-[color:var(--wt-ok)]',
        trend === 'worse' && 'text-[color:var(--wt-danger)]',
        trend === 'flat' && 'text-muted-foreground',
      )}
    >
      <Icon size={11} aria-hidden />
      {delta === 0 ? '0' : formatCompareValue(valueKey, Math.abs(delta))}
    </span>
  );
}

function PeriodCompareCard({
  metricKey,
  row,
  windowRange,
  daily,
}: {
  metricKey: string;
  row: PeriodCompareRow;
  windowRange: PeriodCompareWindow;
  daily: PeriodCompareDailyRow[];
}) {
  const copy = periodCompareWindowCopy(windowRange);
  const current = isFiniteNumber(row.current) ? row.current : 0;
  const prior = isFiniteNumber(row.prior) ? row.prior : 0;
  const delta = isFiniteNumber(row.delta) ? row.delta : current - prior;
  const trend = compareTrend(metricKey, delta);
  const ink = trendInk(trend);
  const label = formatCompareLabel(metricKey);
  const unit = compareValueUnit(metricKey);

  const weeks = windowRange === '30d' ? bucketDailyIntoWeeks(daily) : [];
  const weekSeries = windowRange === '30d' ? weekSeriesForKey(metricKey, weeks) : null;
  const useWeeks = Boolean(weekSeries && weekSeries.length >= 2);
  const series = useWeeks ? weekSeries! : [prior, current];
  const xLabels = useWeeks ? weeks.map((week) => week.label) : [copy.prior, copy.now];
  const hint = useWeeks ? 'Weekly rollup · 4 weeks' : copy.hint;

  return (
    <Plate className="flex min-h-0 flex-col overflow-hidden bg-[color:var(--wt-bg1)]">
      <div className="flex items-center justify-between gap-3 border-b border-border px-3.5 py-2.5 bg-[color:var(--wt-bg3)]">
        <div className="min-w-0 flex flex-col justify-center">
          <div className="flex items-center gap-2">
            <span className="inline-block h-2 w-2 shrink-0" style={{ backgroundColor: ink }} aria-hidden />
            <h3 className="m-0 text-[0.875rem] font-bold text-foreground truncate">{label}</h3>
          </div>
          <p className="mt-0.5 m-0 text-[0.68rem] text-muted-foreground truncate">{hint}</p>
        </div>
        <div className="flex items-center gap-2.5 shrink-0">
          <p
            className="m-0 font-mono text-[1.65rem] font-extrabold tabular-nums leading-none tracking-tight"
            style={{ color: ink }}
          >
            {formatCompareValue(metricKey, current)}
            {unit ? <span className="ml-1 text-[0.7rem] font-normal text-muted-foreground">{unit}</span> : null}
          </p>
          <DeltaBadge delta={delta} trend={trend} valueKey={metricKey} />
        </div>
      </div>
      <div className="px-3.5 py-2.5">
        <SeriesChart
          tracks={[{ id: metricKey, label, series, color: ink }]}
          points={series.length}
          mode="bar"
          className="min-h-[8rem]"
          xLabels={xLabels}
          unit={unit}
        />
      </div>
    </Plate>
  );
}

export function PeriodCompareGrid({
  entries,
  windowRange,
  daily = [],
}: {
  entries: Array<[string, PeriodCompareRow]>;
  windowRange: PeriodCompareWindow;
  daily?: PeriodCompareDailyRow[];
}) {
  return (
    <div className="grid grid-cols-1 gap-3.5 md:grid-cols-2 lg:grid-cols-3 2xl:grid-cols-5">
      {entries.map(([key, row]) => (
        <PeriodCompareCard key={key} metricKey={key} row={row} windowRange={windowRange} daily={daily} />
      ))}
    </div>
  );
}
