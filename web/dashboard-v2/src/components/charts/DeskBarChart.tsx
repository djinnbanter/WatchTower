import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { cn } from '@/lib/utils';
import { usePrefersReducedMotion } from '@/ui/motion';

export interface DeskBarChartProps {
  data: Array<{ name?: string; label?: string; value: number }>;
  color?: string;
  unit?: string;
  referenceLine?: {
    y: number;
    label: string;
    color?: string;
  };
  domain?: [number, number];
  height?: number;
  className?: string;
  onBarClick?: (item: { name: string; value: number }) => void;
  colors?: string[];
  showLegend?: boolean;
}

export function DeskBarChart({
  data,
  color = 'var(--primary)',
  unit = '',
  referenceLine,
  domain,
  height = 180,
  className,
  onBarClick,
  colors,
  showLegend = false,
}: DeskBarChartProps) {
  const reduced = usePrefersReducedMotion();

  const formattedData = data.map((d) => ({
    name: d.name ?? d.label ?? '',
    value: d.value,
  }));

  return (
    <div className={cn('w-full font-mono text-xs select-none', className)}>
      <ResponsiveContainer width="100%" height={height}>
        <BarChart
          data={formattedData}
          margin={{ top: 16, right: 12, left: -16, bottom: 4 }}
          barCategoryGap="20%"
        >
          <CartesianGrid
            strokeDasharray="2 2"
            stroke="var(--border)"
            vertical={false}
            opacity={0.6}
          />
          <XAxis
            dataKey="name"
            stroke="var(--muted-foreground)"
            fontSize={11}
            tickLine={false}
            axisLine={{ stroke: 'var(--border)' }}
            fontFamily="var(--font-mono, monospace)"
          />
          <YAxis
            stroke="var(--muted-foreground)"
            fontSize={10}
            tickLine={false}
            axisLine={{ stroke: 'var(--border)' }}
            domain={domain ?? ['auto', 'auto']}
            fontFamily="var(--font-mono, monospace)"
            tickFormatter={(v) => `${Math.round(v)}`}
          />
          <Tooltip
            cursor={false}
            content={({ active, payload }) => {
              if (!active || !payload || !payload.length) return null;
              const item = payload[0];
              const name = item?.payload?.name;
              const value = item?.value as number;
              return (
                <div className="border border-border bg-card p-2 shadow-none font-mono text-xs">
                  <div className="text-muted-foreground text-[0.68rem]">{name}</div>
                  <div className="font-bold text-foreground mt-0.5">
                    {typeof value === 'number' && (unit === ' TPS' ? value.toFixed(1) : `${value.toFixed(1)}${unit}`)}
                  </div>
                </div>
              );
            }}
          />
          {referenceLine && (
            <ReferenceLine
              y={referenceLine.y}
              stroke={referenceLine.color ?? 'var(--wt-danger)'}
              strokeDasharray="3 3"
              label={{
                value: referenceLine.label,
                fill: referenceLine.color ?? 'var(--wt-danger)',
                fontSize: 10,
                position: 'insideTopRight',
                fontFamily: 'var(--font-mono, monospace)',
              }}
            />
          )}
          <Bar
            dataKey="value"
            fill={color}
            radius={0}
            maxBarSize={48}
            isAnimationActive={!reduced}
            animationDuration={450}
            animationEasing="ease-out"
            activeBar={{ stroke: 'var(--foreground)', strokeWidth: 1, strokeOpacity: 0.25 }}
            onClick={(entry) => {
              if (entry && onBarClick) {
                onBarClick(entry as { name: string; value: number });
              }
            }}
          >
            {formattedData.map((entry, index) => {
              const named = colors?.[index];
              const isWarning =
                !named &&
                (unit.includes('ms') && entry.value > 45
                  ? true
                  : unit.includes('TPS') && entry.value < 19.5);
              const barColor = named ?? (isWarning ? 'var(--wt-danger)' : color);

              return <Cell key={`cell-${index}`} fill={barColor} />;
            })}
          </Bar>
        </BarChart>
      </ResponsiveContainer>
      {showLegend ? (
        <ul className="m-0 mt-2 flex flex-wrap gap-x-3 gap-y-1 list-none p-0 font-mono text-[10px] uppercase text-muted-foreground">
          {formattedData.map((row, index) => (
            <li key={row.name} className="flex items-center gap-1.5">
              <span
                className="h-2 w-2 shrink-0"
                style={{ background: colors?.[index] ?? color }}
                aria-hidden
              />
              <span>{row.name}</span>
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}
