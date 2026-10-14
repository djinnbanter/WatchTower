import { RingGauge } from '@/components/charts/RingGauge';
import { cn } from '@/lib/utils';

export function WtRing({
  value,
  max = 100,
  label,
  color = 'var(--wt-accent)',
  suffix = '%',
  className,
}: {
  value: number;
  max?: number;
  label: string;
  color?: string;
  suffix?: string;
  className?: string;
}) {
  const clamped = Math.min(max, Math.max(0, value));
  const pct = (clamped / Math.max(max, 1)) * 100;

  return (
    <div className={cn('mx-auto flex items-center justify-center', className)}>
      <RingGauge
        value={pct}
        max={100}
        label={label}
        color={color}
        unit={suffix}
        size={140}
      />
    </div>
  );
}

export function WtMultiRing({
  rings,
  className,
  centerLabel = 'Load',
  centerSuffix = '%',
}: {
  rings: { label: string; value: number; max?: number; color?: string }[];
  className?: string;
  centerLabel?: string;
  centerSuffix?: string;
}) {
  const first = rings[0] || { label: centerLabel, value: 0 };
  const pct = Math.min(100, Math.max(0, first.value));

  return (
    <div className={cn('mx-auto flex items-center justify-center', className)}>
      <RingGauge
        value={pct}
        max={100}
        label={first.label || centerLabel}
        color={first.color || 'var(--wt-accent)'}
        unit={centerSuffix}
        size={140}
      />
    </div>
  );
}
