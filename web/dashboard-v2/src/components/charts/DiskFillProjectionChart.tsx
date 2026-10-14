import { useMemo } from 'react';
import {
  ComposedChart,
  Line,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip as RechartsTooltip,
} from 'recharts';
import { ChartContainer } from '@/components/ui/chart';
import { cn } from '@/lib/utils';

export interface DiskFillProjectionChartProps {
  history: { day: string; date: string; diskPct: number }[];
  daysUntilFull: number;
  diskPct: number;
  historyDays?: number;
  className?: string;
}

export function DiskFillProjectionChart({
  history,
  daysUntilFull,
  diskPct,
  historyDays = 7,
  className,
}: DiskFillProjectionChartProps) {
  const chartData = useMemo(() => {
    const hist = (history || []).map((h) => ({
      label: h.day,
      date: h.date,
      historical: h.diskPct,
      projected: undefined as number | undefined,
    }));

    const last = hist[hist.length - 1] || { label: 'Today', date: '2026-08-17', historical: diskPct };
    const forecastSteps = [
      { label: last.label, date: last.date, historical: last.historical, projected: last.historical },
      {
        label: `+${Math.max(1, Math.round(daysUntilFull / 2))}d`,
        date: 'Forecast mid-point',
        historical: undefined,
        projected: Math.min(99, Number((last.historical + (100 - last.historical) * 0.5).toFixed(1))),
      },
      {
        label: `+${Math.max(2, Math.round(daysUntilFull))}d (Full)`,
        date: 'Projected 100% capacity',
        historical: undefined,
        projected: 100,
      },
    ];

    return [...hist.slice(0, -1), ...forecastSteps];
  }, [history, daysUntilFull, diskPct]);

  return (
    <div className={cn('space-y-2', className)}>
      <div className="h-44 w-full">
        <ChartContainer
          config={{
            historical: { label: 'Historical Use %', color: '#f97316' },
            projected: { label: 'Projected Fill %', color: '#fbbf24' },
          }}
          className="h-full w-full"
        >
          <ComposedChart data={chartData} margin={{ top: 10, right: 15, left: -20, bottom: 0 }}>
            <CartesianGrid strokeDasharray="3 3" stroke="var(--wt-line)" vertical={false} opacity={0.4} />
            <XAxis dataKey="label" stroke="var(--wt-text-low)" fontSize={10} tickLine={false} />
            <YAxis domain={[0, 100]} stroke="var(--wt-text-low)" fontSize={10} tickLine={false} tickFormatter={(v) => `${v}%`} />
            <RechartsTooltip
              cursor={{ stroke: 'var(--wt-accent)', strokeWidth: 1, strokeDasharray: '3 3' }}
              content={({ active, payload }) => {
                if (!active || !payload || !payload.length) return null;
                const p = payload[0]?.payload;
                const val = payload[0]?.value;
                const isProj = payload[0]?.dataKey === 'projected';
                return (
                  <div className="rounded-none border border-border bg-[color:var(--wt-bg1)] p-2 font-mono text-xs shadow-md">
                    <p className="font-bold text-foreground">{p?.date || p?.label}</p>
                    <p className={cn('mt-0.5 font-semibold', isProj ? 'text-amber-400' : 'text-primary')}>
                      {isProj ? 'Projected: ' : 'Disk Used: '} {typeof val === 'number' ? `${val.toFixed(1)}%` : '—'}
                    </p>
                  </div>
                );
              }}
            />
            <Line
              type="monotone"
              dataKey="historical"
              stroke="#f97316"
              strokeWidth={2.5}
              dot={{ r: 3.5, fill: '#f97316', strokeWidth: 0 }}
              activeDot={{ r: 6, fill: '#f97316', stroke: 'var(--wt-bg0)', strokeWidth: 2 }}
              isAnimationActive
              animationDuration={500}
            />
            <Line
              type="monotone"
              dataKey="projected"
              stroke="#fbbf24"
              strokeWidth={2}
              strokeDasharray="4 4"
              dot={{ r: 3, fill: '#fbbf24', strokeWidth: 0 }}
              activeDot={{ r: 5, fill: '#fbbf24', stroke: 'var(--wt-bg0)', strokeWidth: 2 }}
              isAnimationActive
              animationDuration={500}
            />
          </ComposedChart>
        </ChartContainer>
      </div>
      <p className="font-mono text-[0.68rem] text-muted-foreground">
        Solid = last {historyDays} days · dashed = projected to fill in ~{daysUntilFull.toFixed(1)} days
      </p>
    </div>
  );
}
