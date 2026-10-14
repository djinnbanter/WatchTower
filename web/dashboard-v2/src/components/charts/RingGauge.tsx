'use client';

import { useLayoutEffect, useRef, useState } from 'react';
import {
  Label,
  PolarGrid,
  PolarAngleAxis,
  PolarRadiusAxis,
  RadialBar,
  RadialBarChart,
} from 'recharts';
import { ChartContainer, type ChartConfig } from '@/components/ui/chart';
import { cn } from '@/lib/utils';
import { usePrefersReducedMotion } from '@/ui/motion';

function useHalfSize(fallback = 80) {
  const ref = useRef<HTMLDivElement>(null);
  const [half, setHalf] = useState(fallback);
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    const update = () => {
      const s = Math.min(el.clientWidth, el.clientHeight);
      setHalf(Math.max(20, s / 2));
    };
    update();
    const ro = new ResizeObserver(update);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  return { ref, half };
}

export interface RingGaugeProps {
  /** 0–100 percentage (or pass value + max) */
  pct?: number;
  value?: number;
  max?: number;
  /** Primary accent color */
  ink?: string;
  color?: string;
  label?: string;
  sublabel?: string;
  centerValue?: number | string;
  unit?: string;
  suffix?: string;
  size?: number;
  className?: string;
  sizeClassName?: string;
  onClick?: () => void;
}

/** Disk / percent ring — radii scale to the container (no clipped PolarGrid). */
export function RingGauge({
  pct,
  value,
  max = 100,
  ink,
  color,
  label,
  sublabel,
  centerValue,
  unit,
  suffix = '%',
  size,
  className,
  sizeClassName,
  onClick,
}: RingGaugeProps) {
  const reduced = usePrefersReducedMotion();
  const resolvedColor = color || ink || 'var(--wt-accent, #f97316)';
  const rawVal = pct !== undefined ? pct : value !== undefined ? (value / Math.max(max, 1)) * 100 : 0;
  const targetClamped = Math.max(0, Math.min(100, rawVal));
  const clamped = targetClamped;
  const { ref, half } = useHalfSize(size ? size / 2 : 80);
  const outer = half * 0.96;
  const inner = half * 0.66;
  const polarOuter = half * 0.86;
  const polarInner = half * 0.74;
  const valueSize = half < 48 ? 16 : half < 64 ? 20 : 26;
  const chartData = [{ name: 'value', value: clamped, fill: resolvedColor }];
  const chartConfig = {
    value: { label: label ?? 'value' },
    ring: { label: label ?? 'value', color: resolvedColor },
  } satisfies ChartConfig;

  const displayVal =
    centerValue !== undefined
      ? centerValue
      : unit && unit !== '%'
        ? value !== undefined
          ? value
          : Math.round(clamped)
        : Math.round(clamped);

  const displayUnit = unit ?? suffix;

  return (
    <div
      ref={ref}
      onClick={onClick}
      className={cn(
        'w-full',
        size ? undefined : sizeClassName ?? 'mx-auto aspect-square max-h-[8.5rem] w-full',
        onClick ? 'cursor-pointer hover:opacity-90 transition-opacity' : undefined,
        className,
      )}
      style={size ? { width: size, height: size } : undefined}
    >
      <ChartContainer
        config={chartConfig}
        className="aspect-square h-full w-full"
        role="img"
        aria-label={label ? `${label} ${displayVal}${displayUnit}` : `${displayVal}${displayUnit}`}
      >
        <RadialBarChart
          data={chartData}
          startAngle={90}
          endAngle={-270}
          innerRadius={inner}
          outerRadius={outer}
        >
          <PolarAngleAxis type="number" domain={[0, 100]} tick={false} />
          <PolarGrid
            gridType="circle"
            radialLines={false}
            stroke="none"
            className="first:fill-muted last:fill-background"
            polarRadius={[polarOuter, polarInner]}
          />
          <RadialBar
            dataKey="value"
            background
            cornerRadius={0}
            isAnimationActive={!reduced}
            animationDuration={350}
            animationEasing="ease-out"
          />
          <PolarRadiusAxis tick={false} tickLine={false} axisLine={false}>
            <Label
              content={({ viewBox }) => {
                if (!viewBox || !('cx' in viewBox) || !('cy' in viewBox)) return null;
                const cx = viewBox.cx ?? 0;
                const cy = viewBox.cy ?? 0;
                return (
                  <text x={cx} y={cy} textAnchor="middle" dominantBaseline="middle">
                    <tspan
                      x={cx}
                      y={label ? cy - 4 : cy}
                      className="font-mono tabular-nums font-bold"
                      style={{ fill: resolvedColor, fontSize: valueSize }}
                    >
                      {displayVal}
                    </tspan>
                    {displayUnit ? (
                      <tspan
                        className="fill-muted-foreground font-mono"
                        style={{ fontSize: Math.max(10, valueSize * 0.45) }}
                        dx={2}
                      >
                        {displayUnit}
                      </tspan>
                    ) : null}
                    {label ? (
                      <tspan
                        x={cx}
                        y={cy + Math.max(14, valueSize * 0.7)}
                        className="fill-muted-foreground uppercase tracking-wide font-mono"
                        style={{ fontSize: 9 }}
                      >
                        {label}
                      </tspan>
                    ) : null}
                  </text>
                );
              }}
            />
          </PolarRadiusAxis>
        </RadialBarChart>
      </ChartContainer>
      {sublabel ? (
        <div className="text-center font-mono text-[0.68rem] text-muted-foreground -mt-1">
          {sublabel}
        </div>
      ) : null}
    </div>
  );
}
