import { useState } from 'react';
import { cn } from '@/lib/utils';
import { MetaButton } from '@/components/ui/desk';
import { Plate } from '@/components/Plate';
import { SeriesChart, type SeriesTrack } from './SeriesChart';

export type ChartMode = 'bar' | 'line';

export function ChartModeToggle({
  mode,
  onChange,
  ink,
}: {
  mode: ChartMode;
  onChange: (m: ChartMode) => void;
  ink?: string;
}) {
  return (
    <div className="flex border border-border" role="group" aria-label="Chart type">
      {(['bar', 'line'] as const).map((m) => (
        <MetaButton
          key={m}
          type="button"
          onClick={() => onChange(m)}
          className={cn(
            'rounded-none border-0 py-0.5 px-2 text-[0.65rem]',
            mode === m ? 'bg-[color:var(--wt-accent-soft)] text-primary font-semibold' : 'text-muted-foreground',
          )}
          style={mode === m && ink ? { background: `color-mix(in srgb, ${ink} 18%, transparent)`, color: ink } : undefined}
        >
          {m === 'bar' ? 'Bar' : 'Line'}
        </MetaButton>
      ))}
    </div>
  );
}

export type MetricChartReferenceLine = {
  y: number;
  label?: string;
  color?: string;
};

export function MetricChartPlate({
  label,
  hint,
  value,
  unit,
  ink,
  tracks,
  points,
  defaultMode = 'bar',
  className,
  windowMs,
  timestampsMs,
  xLabels,
  chartUnit,
  yDomain,
  referenceLines,
  showGrid = false,
  chartClassName,
}: {
  label: string;
  hint?: string;
  value: string;
  unit?: string;
  ink: string;
  tracks: SeriesTrack[];
  points: number;
  defaultMode?: ChartMode;
  className?: string;
  windowMs?: number;
  timestampsMs?: number[];
  xLabels?: string[];
  chartUnit?: string;
  yDomain?: [number, number];
  referenceLines?: MetricChartReferenceLine[];
  showGrid?: boolean;
  chartClassName?: string;
}) {
  const [mode, setMode] = useState<ChartMode>(defaultMode);

  return (
    <Plate className={cn('flex min-h-0 flex-col overflow-hidden', className)}>
      <div className="flex items-center justify-between gap-3 border-b border-border px-3.5 py-2.5 bg-[color:var(--wt-bg3)]">
        <div className="min-w-0 flex flex-col justify-center">
          <div className="flex items-center gap-2">
            <span className="inline-block h-2 w-2 rounded-full shrink-0" style={{ backgroundColor: ink }} />
            <h3 className="m-0 text-[0.875rem] font-bold text-foreground truncate">{label}</h3>
          </div>
          {hint ? <p className="mt-0.5 m-0 text-[0.68rem] text-muted-foreground truncate">{hint}</p> : null}
        </div>
        <div className="flex items-center gap-3 shrink-0">
          <p
            className="m-0 font-mono text-[1.65rem] font-extrabold tabular-nums leading-none tracking-tight"
            style={{ color: ink }}
          >
            {value}
            {unit ? <span className="ml-1 text-[0.7rem] font-normal text-muted-foreground">{unit}</span> : null}
          </p>
          <ChartModeToggle mode={mode} onChange={setMode} ink={ink} />
        </div>
      </div>
      <div className="px-3.5 py-2.5">
        <SeriesChart
          tracks={tracks}
          points={points}
          mode={mode}
          className={cn('min-h-[8rem]', chartClassName)}
          windowMs={windowMs}
          timestampsMs={timestampsMs}
          xLabels={xLabels}
          unit={chartUnit}
          yDomain={yDomain}
          referenceLines={referenceLines}
          showGrid={showGrid}
        />
      </div>
    </Plate>
  );
}
