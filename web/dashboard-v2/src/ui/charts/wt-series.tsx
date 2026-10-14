import {
  Area,
  AreaChart as RechartsAreaChart,
  Bar,
  BarChart as RechartsBarChart,
  CartesianGrid,
  Line,
  LineChart as RechartsLineChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { cn } from '@/lib/utils';

export type SeriesSpec = {
  dataKey: string;
  name?: string;
  label?: string;
  color?: string;
  unit?: string;
  type?: 'line' | 'area';
};

export function WtAreaChart({
  data,
  series,
  className,
  height = 180,
  showGrid = true,
  animationDuration,
  yDomainTweenDuration: _yDomainTweenDuration,
  aspectRatio,
  status: _status,
  loadingLabel: _loadingLabel,
  loadingStyle: _loadingStyle,
  xDomain: _xDomain,
  xDomainSlotCount: _xDomainSlotCount,
}: {
  data: Record<string, unknown>[];
  series: SeriesSpec[];
  className?: string;
  height?: number;
  showGrid?: boolean;
  animationDuration?: number;
  yDomainTweenDuration?: number;
  aspectRatio?: string;
  status?: string;
  loadingLabel?: string;
  loadingStyle?: string;
  xDomain?: any;
  xDomainSlotCount?: number;
}) {
  return (
    <div className={cn('w-full font-mono text-xs', className)} style={aspectRatio ? { aspectRatio } : undefined}>
      <ResponsiveContainer width="100%" height={height}>
        <RechartsAreaChart data={data} margin={{ top: 8, right: 12, left: -16, bottom: 4 }}>
          {showGrid ? (
            <CartesianGrid strokeDasharray="3 3" stroke="var(--wt-line)" vertical={false} opacity={0.4} />
          ) : null}
          <XAxis dataKey="label" stroke="var(--wt-text-low)" fontSize={10} tickLine={false} />
          <YAxis stroke="var(--wt-text-low)" fontSize={10} tickLine={false} />
          <Tooltip
            cursor={{ stroke: 'var(--wt-accent)', strokeWidth: 1, strokeDasharray: '3 3' }}
            content={({ active, payload }) => {
              if (!active || !payload || !payload.length) return null;
              return (
                <div className="rounded-none border border-border bg-[color:var(--wt-bg1)] p-2 font-mono text-xs shadow-md">
                  {payload.map((p, i) => (
                    <div key={i} className="flex items-center gap-2">
                      <span className="h-2 w-2 rounded-full" style={{ backgroundColor: p.color }} />
                      <span className="text-muted-foreground">{String(p.name || p.dataKey || '')}:</span>
                      <span className="font-bold text-foreground">{Number(p.value).toFixed(1)}</span>
                    </div>
                  ))}
                </div>
              );
            }}
          />
          {series.map((s) => (
            <Area
              key={s.dataKey}
              type="monotone"
              dataKey={s.dataKey}
              name={s.label || s.name || s.dataKey}
              stroke={s.color || 'var(--wt-accent)'}
              fill={s.color || 'var(--wt-accent)'}
              fillOpacity={0.18}
              strokeWidth={2}
              isAnimationActive
              animationDuration={animationDuration ?? 500}
            />
          ))}
        </RechartsAreaChart>
      </ResponsiveContainer>
    </div>
  );
}

export function WtLineChart({
  data,
  series,
  className,
  height = 180,
  showGrid = true,
  animationDuration,
  yDomainTweenDuration: _yDomainTweenDuration,
  aspectRatio,
  status: _status,
  loadingLabel: _loadingLabel,
  loadingStyle: _loadingStyle,
}: {
  data: Record<string, unknown>[];
  series: SeriesSpec[];
  className?: string;
  height?: number;
  showGrid?: boolean;
  animationDuration?: number;
  yDomainTweenDuration?: number;
  aspectRatio?: string;
  status?: string;
  loadingLabel?: string;
  loadingStyle?: string;
}) {
  return (
    <div className={cn('w-full font-mono text-xs', className)} style={aspectRatio ? { aspectRatio } : undefined}>
      <ResponsiveContainer width="100%" height={height}>
        <RechartsLineChart data={data} margin={{ top: 8, right: 12, left: -16, bottom: 4 }}>
          {showGrid ? (
            <CartesianGrid strokeDasharray="3 3" stroke="var(--wt-line)" vertical={false} opacity={0.4} />
          ) : null}
          <XAxis dataKey="label" stroke="var(--wt-text-low)" fontSize={10} tickLine={false} />
          <YAxis stroke="var(--wt-text-low)" fontSize={10} tickLine={false} />
          <Tooltip
            cursor={{ stroke: 'var(--wt-accent)', strokeWidth: 1, strokeDasharray: '3 3' }}
            content={({ active, payload }) => {
              if (!active || !payload || !payload.length) return null;
              return (
                <div className="rounded-none border border-border bg-[color:var(--wt-bg1)] p-2 font-mono text-xs shadow-md">
                  {payload.map((p, i) => (
                    <div key={i} className="flex items-center gap-2">
                      <span className="h-2 w-2 rounded-full" style={{ backgroundColor: p.color }} />
                      <span className="text-muted-foreground">{String(p.name || p.dataKey || '')}:</span>
                      <span className="font-bold text-foreground">{Number(p.value).toFixed(1)}</span>
                    </div>
                  ))}
                </div>
              );
            }}
          />
          {series.map((s) => (
            <Line
              key={s.dataKey}
              type="monotone"
              dataKey={s.dataKey}
              name={s.label || s.name || s.dataKey}
              stroke={s.color || 'var(--wt-accent)'}
              strokeWidth={2}
              dot={{ r: 3, fill: s.color || 'var(--wt-accent)' }}
              activeDot={{ r: 5, fill: s.color || 'var(--wt-accent)', stroke: 'var(--wt-bg0)', strokeWidth: 2 }}
              isAnimationActive
              animationDuration={animationDuration ?? 500}
            />
          ))}
        </RechartsLineChart>
      </ResponsiveContainer>
    </div>
  );
}

export function WtLiveChart({
  data,
  series,
  className,
  height = 180,
  ...rest
}: {
  data: Record<string, unknown>[];
  series: SeriesSpec[];
  className?: string;
  height?: number;
  [key: string]: any;
}) {
  return <WtAreaChart data={data} series={series} className={className} height={height} {...rest} />;
}

export function WtBarChart({
  data,
  series,
  dataKey,
  xDataKey = 'label',
  xKey,
  yKey,
  color = 'var(--wt-accent)',
  stacked = false,
  className,
  height = 180,
}: {
  data: Record<string, unknown>[];
  series?: Array<{ dataKey: string; color: string; label: string }>;
  dataKey?: string;
  xDataKey?: string;
  xKey?: string;
  yKey?: string;
  color?: string;
  stacked?: boolean;
  className?: string;
  height?: number;
}) {
  const xField = xKey ?? xDataKey ?? 'label';
  const effectiveDataKey = dataKey ?? yKey;
  const barSeries = series ?? (effectiveDataKey ? [{ dataKey: effectiveDataKey, color, label: effectiveDataKey }] : []);

  return (
    <div className={cn('w-full font-mono text-xs', className)}>
      <ResponsiveContainer width="100%" height={height}>
        <RechartsBarChart data={data} margin={{ top: 8, right: 12, left: -16, bottom: 4 }}>
          <CartesianGrid strokeDasharray="3 3" stroke="var(--wt-line)" vertical={false} opacity={0.4} />
          <XAxis dataKey={xField} stroke="var(--wt-text-low)" fontSize={10} tickLine={false} />
          <YAxis stroke="var(--wt-text-low)" fontSize={10} tickLine={false} />
          <Tooltip
            content={({ active, payload }) => {
              if (!active || !payload || !payload.length) return null;
              return (
                <div className="rounded-none border border-border bg-[color:var(--wt-bg1)] p-2 font-mono text-xs shadow-md">
                  {payload.map((p, i) => (
                    <div key={i} className="flex items-center gap-2">
                      <span className="h-2 w-2 rounded-full" style={{ backgroundColor: p.color }} />
                      <span className="text-muted-foreground">{String(p.name || p.dataKey || '')}:</span>
                      <span className="font-bold text-foreground">{Number(p.value).toFixed(1)}</span>
                    </div>
                  ))}
                </div>
              );
            }}
          />
          {barSeries.map((s) => (
            <Bar
              key={s.dataKey}
              dataKey={s.dataKey}
              name={s.label}
              fill={s.color}
              stackId={stacked ? 'stack' : undefined}
              radius={0}
              isAnimationActive
              animationDuration={450}
            />
          ))}
        </RechartsBarChart>
      </ResponsiveContainer>
    </div>
  );
}
