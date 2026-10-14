import { useEffect, useState } from 'react';
import { cn } from '@/lib/utils';
import { toneColor } from './tone';
import type { Tone } from '../../fixtures';
import { usePrefersReducedMotion } from '@/ui/motion';

export type GaugeTone =
  | Tone
  | 'tps'
  | 'mspt'
  | 'cpu'
  | 'disk'
  | 'heap'
  | 'accent'
  | 'players';

const TONE_INK: Record<string, string> = {
  ok: '#10b981',
  tps: '#22c55e',
  warn: '#f59e0b',
  mspt: '#f97316',
  danger: '#ef4444',
  accent: '#0ea5e9',
  players: '#0284c7',
  cpu: '#7c3aed',
  disk: '#0284c7',
  heap: '#e11d48',
  info: '#0ea5e9',
  default: '#64748b',
};

/** Same notch count on every dial, any size. */
const TICK_COUNT = 36;
const TICK_RATIO = 0.58;
const ARC_START_DEG = 135;
const ARC_SWEEP_DEG = 270;

function polar(cx: number, cy: number, r: number, deg: number) {
  const rad = (deg * Math.PI) / 180;
  return { x: cx + r * Math.cos(rad), y: cy + r * Math.sin(rad) };
}

/** Horseshoe dial — 36 notches, solid fill. */
export function ArcGauge({
  value,
  max = 100,
  label,
  unit = '',
  tone = 'ok',
  ink,
  size = 144,
  className,
}: {
  value: number;
  max?: number;
  label?: string;
  unit?: string;
  tone?: GaugeTone;
  ink?: string;
  size?: number;
  className?: string;
}) {
  const reduced = usePrefersReducedMotion();
  const [mounted, setMounted] = useState(false);

  useEffect(() => {
    const raf = requestAnimationFrame(() => setMounted(true));
    return () => cancelAnimationFrame(raf);
  }, []);

  const rawPct = Math.min(1, Math.max(0, value / Math.max(max, 1e-6)));
  const displayPct = mounted || reduced ? rawPct : 0;

  const stroke = ink ?? TONE_INK[tone] ?? TONE_INK.ok;

  const cx = size / 2;
  const cy = size / 2;
  const r = size * 0.4;
  const strokeW = Math.max(8, size * 0.09);
  const inner = r - strokeW * 0.5;
  const outer = r + strokeW * 0.5;
  const arcLen = (ARC_SWEEP_DEG / 360) * 2 * Math.PI * r;
  const tickStroke = Math.max(2, (arcLen / (TICK_COUNT - 1)) * TICK_RATIO);
  const litCount = Math.round(displayPct * TICK_COUNT);

  return (
    <div
      className={cn('relative mx-auto flex flex-col items-center justify-center select-none', className)}
      style={{ width: size, height: size }}
    >
      <svg
        width={size}
        height={size}
        viewBox={`0 0 ${size} ${size}`}
        className="overflow-visible"
        role="img"
        aria-label={`${label ?? 'Metric'}: ${value}${unit}`}
      >
        {Array.from({ length: TICK_COUNT }, (_, i) => {
          const t = TICK_COUNT <= 1 ? 0 : i / (TICK_COUNT - 1);
          const deg = ARC_START_DEG + t * ARC_SWEEP_DEG;
          const a = polar(cx, cy, inner, deg);
          const b = polar(cx, cy, outer, deg);
          const lit = i < litCount;
          return (
            <line
              key={i}
              x1={a.x}
              y1={a.y}
              x2={b.x}
              y2={b.y}
              stroke={lit ? stroke : 'var(--wt-line)'}
              strokeWidth={tickStroke}
              strokeLinecap="butt"
            />
          );
        })}
      </svg>

      <div className="absolute inset-0 flex flex-col items-center justify-center text-center pointer-events-none">
        <div className="flex items-baseline justify-center">
          <span
            className="font-mono text-[1.45rem] sm:text-[1.55rem] font-extrabold tracking-tight tabular-nums leading-none"
            style={{ color: stroke }}
          >
            {Number.isInteger(value) ? Math.round(value) : value.toFixed(1)}
          </span>
          {unit ? (
            <span className="ml-0.5 font-mono text-[0.7rem] font-semibold text-muted-foreground">
              {unit}
            </span>
          ) : null}
        </div>
        {label ? (
          <div className="mt-1 flex items-center gap-1">
            <span
              className="inline-block h-1.5 w-1.5 shrink-0 wt-beacon"
              style={{
                backgroundColor: stroke,
                boxShadow: `0 0 4px ${stroke.startsWith('#') ? `${stroke}60` : 'transparent'}`,
              }}
            />
            <span className="wt-meta text-[0.68rem] font-bold uppercase tracking-wider text-muted-foreground">
              {label}
            </span>
          </div>
        ) : null}
      </div>
    </div>
  );
}

/** Dual linear meter (disk used/free, backup freshness). */
export function DualLinearGauge({
  value,
  label,
  tone = 'warn',
  ink,
}: {
  value: number;
  label?: string;
  tone?: Tone;
  ink?: string;
}) {
  const reduced = usePrefersReducedMotion();
  const [mounted, setMounted] = useState(false);

  useEffect(() => {
    const raf = requestAnimationFrame(() => setMounted(true));
    return () => cancelAnimationFrame(raf);
  }, []);

  const targetPct = Math.min(100, Math.max(0, value));
  const color = ink ?? toneColor(tone);

  return (
    <div>
      {label ? (
        <div className="mb-1 flex items-center justify-between text-xs text-muted-foreground">
          <span>{label}</span>
          <span className="font-mono tabular-nums">{Math.round(targetPct)}%</span>
        </div>
      ) : null}
      <div className="h-2.5 w-full overflow-hidden bg-muted/40 border border-border">
        <div
          className="h-full"
          style={{
            width: mounted || reduced ? `${targetPct}%` : '0%',
            backgroundColor: color,
            transition: reduced ? 'none' : 'width 0.4s cubic-bezier(0.16, 1, 0.3, 1)',
            willChange: 'width',
          }}
        />
      </div>
      <div className="mt-1 flex justify-between wt-meta text-muted-foreground">
        <span>used</span>
        <span>free</span>
      </div>
    </div>
  );
}
