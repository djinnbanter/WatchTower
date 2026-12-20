import { useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { ChartTable, type ChartColumn } from './ChartTable';
import { axisCaption, prefersReducedMotion, shouldAnimate } from './theme';
import type { Channel } from './theme';

export type ChartRow = Record<string, string | number>;

export type ChartProps = {
  data: ChartRow[];
  x: string;
  /** Header for the x column in the table view. Defaults to the key. */
  xLabel?: string;
  y: string;
  channel: Channel;
  budget?: { value: number; label: string };
  /** Pins the axis floor. Live passes one so the axis does not jump as samples scroll. */
  floor?: number;
  unit: string;
  ariaLabel: string;
  height?: number;
  /** Set false for calm live polling redraws without animation. */
  animate?: boolean;
  showTooltip?: boolean;
};

/** Animates the first non-empty draw only. The ref flips after a draw, so StrictMode double effects change nothing. */
export function useFirstDraw(data: unknown[]): { animate: boolean; onEnd: () => void } {
  const [ended, setEnded] = useState(false);
  const firstData = useRef<unknown[] | null>(null);
  const animate = shouldAnimate({
    reducedMotion: prefersReducedMotion(),
    firstData: firstData.current,
    data,
    ended,
  });
  useEffect(() => {
    if (firstData.current === null && data.length > 0) firstData.current = data;
  }, [data]);
  return { animate, onEnd: () => setEnded(true) };
}

type FrameProps = {
  ariaLabel: string;
  unit: string;
  x: string;
  xLabel?: string;
  y: string;
  columns?: ChartColumn[];
  data: ChartRow[];
  floor?: number;
  children: ReactNode;
  height: number;
};

export function ChartFrame({ ariaLabel, unit, x, xLabel, y, columns, data, floor = 0, children, height }: FrameProps) {
  const note = axisCaption(floor, unit);
  const tableColumns = columns ?? [
    { key: x, header: xLabel ?? x },
    { key: y, header: unit, numeric: true },
  ];
  return (
    <figure style={{ margin: 0 }}>
      <div role="img" aria-label={ariaLabel} style={{ width: '100%', height }}>
        {children}
      </div>
      {note ? (
        <figcaption style={{ marginTop: 6, fontFamily: 'var(--font-mono)', fontSize: 12, color: 'var(--mute)' }}>{note}</figcaption>
      ) : null}
      <ChartTable caption={ariaLabel} columns={tableColumns} rows={data} />
    </figure>
  );
}
