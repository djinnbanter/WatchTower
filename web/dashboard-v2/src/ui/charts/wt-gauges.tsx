import { cn } from '@/lib/utils';
import { RingGauge } from '@/components/charts/RingGauge';

export type GaugeTone = 'ok' | 'warn' | 'danger' | 'accent' | 'thermal' | 'tps' | 'mspt' | 'cpu' | 'disk' | 'heap';

const TONE_COLORS: Record<GaugeTone, string> = {
  ok: 'var(--wt-ok, #34d399)',
  warn: 'var(--wt-warn, #f97316)',
  danger: 'var(--wt-danger, #e61919)',
  accent: 'var(--wt-accent, #f97316)',
  thermal: '#ef4444',
  tps: 'var(--wt-ch-tps, #4fb286)',
  mspt: 'var(--wt-ch-mspt, #e0a458)',
  cpu: 'var(--wt-ch-cpu, #a78bfa)',
  disk: 'var(--wt-accent, #f97316)',
  heap: 'var(--wt-ch-heap, #9b8bd9)',
};

function clampPct(n: number) {
  return Math.min(100, Math.max(0, n));
}

function toneForPct(pct: number, invert = false): GaugeTone {
  const p = invert ? 100 - pct : pct;
  if (p >= 85) return 'danger';
  if (p >= 65) return 'warn';
  return 'ok';
}

export function WtGauge({
  value,
  max = 100,
  label,
  sublabel,
  tone,
  suffix = '%',
  centerValue,
  className,
  size = 140,
  minWidth = 140,
  minHeight = 140,
}: {
  value: number;
  max?: number;
  label: string;
  sublabel?: string;
  tone?: GaugeTone;
  suffix?: string;
  centerValue?: number | string;
  className?: string;
  size?: number;
  minWidth?: number;
  minHeight?: number;
}) {
  const pct = clampPct((value / Math.max(max, 1)) * 100);
  const resolvedTone = tone ?? toneForPct(pct);
  const color = TONE_COLORS[resolvedTone];

  return (
    <div
      className={cn('flex flex-col items-center justify-center', className)}
      style={{ minWidth, minHeight }}
    >
      <RingGauge
        pct={pct}
        ink={color}
        label={label}
        sublabel={sublabel}
        centerValue={centerValue}
        suffix={suffix}
        size={size}
      />
    </div>
  );
}

export function WtTpsGauge({
  tps,
  value,
  targetTps = 20,
  size = 140,
  className,
}: {
  tps?: number;
  value?: number;
  targetTps?: number;
  size?: number;
  className?: string;
}) {
  const val = tps ?? value ?? 0;
  const valid = Number.isFinite(val) && val >= 0;
  const pct = valid ? clampPct((val / Math.max(targetTps, 1)) * 100) : 0;
  const tone: GaugeTone = !valid || val < 18 ? 'danger' : val < 19.5 ? 'warn' : 'tps';

  return (
    <WtGauge
      value={pct}
      label="TPS"
      sublabel={valid ? `${val.toFixed(1)} / ${targetTps}` : 'no data'}
      tone={tone}
      size={size}
      className={className}
    />
  );
}

export function WtMsptGauge({
  mspt,
  value,
  budgetMs = 50,
  size = 140,
  className,
}: {
  mspt?: number;
  value?: number;
  budgetMs?: number;
  size?: number;
  className?: string;
}) {
  const val = mspt ?? value ?? 0;
  const valid = Number.isFinite(val) && val >= 0;
  const pct = valid ? clampPct((val / Math.max(budgetMs, 1)) * 100) : 0;
  const tone: GaugeTone = !valid || val > budgetMs ? 'danger' : val > budgetMs * 0.75 ? 'warn' : 'ok';

  return (
    <WtGauge
      value={pct}
      label="MSPT"
      sublabel={valid ? `${val.toFixed(1)} ms` : 'no data'}
      tone={tone}
      size={size}
      className={className}
    />
  );
}

export function WtCpuGauge({
  pct,
  value,
  max,
  label = 'CPU',
  size = 140,
  className,
}: {
  pct?: number;
  value?: number;
  max?: number;
  label?: string;
  size?: number;
  className?: string;
}) {
  const raw = pct ?? value ?? 0;
  const val = max ? (raw / max) * 100 : raw;
  const valid = Number.isFinite(val) && val >= 0;
  const clamped = clampPct(val);
  const tone: GaugeTone = !valid || clamped >= 85 ? 'danger' : clamped >= 65 ? 'warn' : 'cpu';

  return (
    <WtGauge
      value={clamped}
      label={label}
      sublabel={valid ? `${clamped.toFixed(1)}%` : 'no data'}
      tone={tone}
      size={size}
      className={className}
    />
  );
}

export function WtDiskGauge({
  pct,
  value,
  freeGb,
  size = 140,
  className,
}: {
  pct?: number;
  value?: number;
  freeGb?: number;
  size?: number;
  className?: string;
}) {
  const val = pct ?? value ?? 0;
  const clamped = clampPct(val);
  const tone: GaugeTone = clamped >= 90 ? 'danger' : clamped >= 75 ? 'warn' : 'disk';
  const sub = freeGb !== undefined && Number.isFinite(freeGb) ? `${freeGb.toFixed(1)} GB free` : undefined;

  return (
    <WtGauge
      value={clamped}
      label="Disk"
      sublabel={sub}
      tone={tone}
      size={size}
      className={className}
    />
  );
}

export function WtDiskDualGauge({
  worldSharePct,
  totalDiskPct,
  value,
  freeGb,
  size = 140,
  className,
}: {
  worldSharePct?: number;
  totalDiskPct?: number;
  value?: number;
  freeGb?: number;
  size?: number;
  className?: string;
}) {
  const diskClamped = clampPct(totalDiskPct ?? value ?? 0);
  const worldClamped = clampPct(worldSharePct ?? 0);
  const tone: GaugeTone = diskClamped >= 90 ? 'danger' : diskClamped >= 75 ? 'warn' : 'disk';

  return (
    <div className={cn('flex flex-col items-center space-y-1', className)}>
      <RingGauge
        pct={diskClamped}
        ink={TONE_COLORS[tone]}
        label="Disk Used"
        sublabel={freeGb ? `${freeGb.toFixed(1)} GB free` : `World ${worldClamped.toFixed(0)}%`}
        size={size}
      />
    </div>
  );
}

export function WtLinearDualGauge({
  leftLabel,
  leftValue,
  leftMax = 100,
  rightLabel,
  rightValue,
  rightMax = 100,
  value,
  label,
  tone: _tone,
  showLabel: _showLabel,
  className,
}: {
  leftLabel?: string;
  leftValue?: number;
  leftMax?: number;
  rightLabel?: string;
  rightValue?: number;
  rightMax?: number;
  value?: number;
  label?: string;
  tone?: string;
  showLabel?: boolean;
  className?: string;
}) {
  const lVal = leftValue ?? value ?? 0;
  const lLabel = leftLabel ?? label ?? 'Left';
  const leftPct = clampPct((lVal / Math.max(leftMax, 1)) * 100);
  const rightPct = rightValue !== undefined ? clampPct((rightValue / Math.max(rightMax, 1)) * 100) : null;

  return (
    <div className={cn('space-y-2 font-mono text-xs', className)}>
      <div>
        <div className="flex justify-between text-[0.72rem] text-muted-foreground mb-1">
          <span>{lLabel}</span>
          <span className="font-bold text-foreground">{lVal}</span>
        </div>
        <div className="h-2 w-full bg-secondary overflow-hidden">
          <div
            className="h-full bg-primary transition-all duration-300"
            style={{ width: `${leftPct}%` }}
          />
        </div>
      </div>
      {rightPct !== null && rightLabel ? (
        <div>
          <div className="flex justify-between text-[0.72rem] text-muted-foreground mb-1">
            <span>{rightLabel}</span>
            <span className="font-bold text-foreground">{rightValue}</span>
          </div>
          <div className="h-2 w-full bg-secondary overflow-hidden">
            <div
              className="h-full bg-amber-500 transition-all duration-300"
              style={{ width: `${rightPct}%` }}
            />
          </div>
        </div>
      ) : null}
    </div>
  );
}

export function WtHeapGauge({
  usedMb,
  maxMb,
  size = 140,
  className,
}: {
  usedMb: number;
  maxMb: number;
  size?: number;
  className?: string;
}) {
  const valid = Number.isFinite(usedMb) && Number.isFinite(maxMb) && maxMb > 0;
  const pct = valid ? clampPct((usedMb / maxMb) * 100) : 0;
  const usedGb = (usedMb / 1024).toFixed(1);
  const maxGb = (maxMb / 1024).toFixed(1);

  return (
    <WtGauge
      value={pct}
      label="Heap"
      sublabel={valid ? `${usedGb} / ${maxGb} GB` : 'no data'}
      tone="heap"
      size={size}
      className={className}
    />
  );
}

export function WtThermalGauge({
  celsius,
  maxCelsius = 100,
  label,
  minC: _minC,
  maxC,
  size = 140,
  className,
}: {
  celsius: number;
  maxCelsius?: number;
  label?: string;
  minC?: number;
  maxC?: number;
  size?: number;
  className?: string;
}) {
  const maxLimit = maxC ?? maxCelsius;
  const valid = Number.isFinite(celsius) && celsius > 0;
  const pct = valid ? clampPct((celsius / maxLimit) * 100) : 0;
  const tone: GaugeTone = !valid || celsius >= 85 ? 'danger' : celsius >= 70 ? 'warn' : 'ok';

  return (
    <WtGauge
      value={pct}
      label={label ?? 'Thermal'}
      sublabel={valid ? `${celsius.toFixed(0)}°C` : 'N/A'}
      tone={tone}
      suffix="°C"
      size={size}
      className={className}
    />
  );
}
