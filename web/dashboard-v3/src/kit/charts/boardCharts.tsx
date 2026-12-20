import { useId } from 'react';
import type { CSSProperties } from 'react';
import { ChartTable } from './ChartTable';
import { useFirstDraw } from './frame';
import {
  areaAxis,
  areaPoints,
  ariaDayColumns,
  ariaTickBars,
  barHeight,
  budgetY,
  dayColumnPct,
  dayGap,
  fmtNum,
  segmentWidths,
  tickScale,
} from './boardChartsView';
import { toneVar } from './boardChartsView';
import type { BarTone, Segment, TickPoint } from './boardChartsView';
import { CHANNEL } from './theme';
import type { Channel } from './theme';
import './boardCharts.css';

const paint = (t: BarTone | undefined) => ({ background: toneVar(t) });
const withUnit = (n: number, unit: string) => (unit ? `${fmtNum(n)} ${unit}` : fmtNum(n));

type SegmentBarProps = {
  segments: Segment[];
  /** Unit written after each legend value, for example "s" or "GB". */
  unit: string;
  /** Spoken label. Build it with ariaSegments. */
  aria: string;
  /** Hide the swatch legend when the page draws its own. */
  legend?: boolean;
};

/** DeskOverview "Where the 142 s went": flex segments, 3 px gap, 2 px radius, 3 px minimum, grow in 80 ms steps. */
export function SegmentBar({ segments, unit, aria, legend = true }: SegmentBarProps) {
  const { animate, onEnd } = useFirstDraw(segments);
  const live = segments.filter((s) => Number.isFinite(s.value) && s.value > 0);
  const pct = segmentWidths(live.map((s) => s.value));
  return (
    <div>
      <div className="bc-seg" role="img" aria-label={aria}>
        {live.map((s, i) => (
          <span
            key={s.id ?? s.label}
            className={`bc-seg-i${animate ? ' bc-growx' : ''}`}
            style={{ ...paint(s.tone), flex: `${s.value} 1 0`, animationDelay: animate ? `${i * 80}ms` : undefined }}
            title={`${s.label} ${withUnit(s.value, unit)}, ${fmtNum(pct[i])}%`}
            onAnimationEnd={i === live.length - 1 ? onEnd : undefined}
          />
        ))}
      </div>
      {legend && live.length > 0 ? (
        <ul className="bc-legend">
          {live.map((s) => (
            <li key={s.id ?? s.label}>
              <span aria-hidden="true" className="bc-legend-key" style={paint(s.tone)} />
              <span className="bc-legend-name">{s.label}</span>
              <span className="bc-legend-val">{withUnit(s.value, unit)}</span>
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}

type TickBarsProps = {
  points: (TickPoint & { mark?: string })[];
  /** Spoken lead, for example "Average tick time per day in ms". */
  label: string;
  budget?: { value: number; unit: string };
  /** Plot height in px, without the value labels. The board uses 150. */
  plotHeight?: number;
  /** Colour of columns under budget. The board draws ink. */
  channel?: BarTone;
  table?: boolean;
};

/** DeskOverview "Average tick time per day": value above each column, dashed budget line at the true value. */
export function TickBars({ points, label, budget, plotHeight = 150, channel = 'ink', table = false }: TickBarsProps) {
  const { animate, onEnd } = useFirstDraw(points);
  const { max } = tickScale(points.map((p) => p.value), budget?.value);
  const aria = ariaTickBars(label, points, budget);
  const line = budget ? budgetY(budget.value, max, plotHeight) : 0;
  return (
    <div>
      <div role="img" aria-label={aria}>
        <div className="bc-tick" style={{ height: plotHeight + 24 }}>
          {budget ? (
            <>
              <span aria-hidden="true" className="bc-budget" style={{ bottom: line }} />
              <span aria-hidden="true" className="bc-budget-label" style={{ bottom: line + 4 }}>
                {withUnit(budget.value, budget.unit)} budget
              </span>
            </>
          ) : null}
          {points.map((p, i) => {
            const over = budget !== undefined && p.value > budget.value;
            return (
              <span key={p.label} className="bc-tick-col">
                <span aria-hidden="true" className={`bc-tick-val${over ? ' bc-tick-val-over' : ''}`}>
                  {fmtNum(p.value)}
                </span>
                <span
                  aria-hidden="true"
                  className={`bc-tick-bar${animate ? ' bc-grow' : ''}`}
                  style={{ ...paint(over ? 'needs-fill' : channel), height: barHeight(p.value, max, plotHeight), animationDelay: animate ? `${i * 50}ms` : undefined }}
                  onAnimationEnd={i === points.length - 1 ? onEnd : undefined}
                />
              </span>
            );
          })}
        </div>
        <div aria-hidden="true" className="bc-axis-x">
          {points.map((p) => (
            <span key={p.label} className={p.mark ? 'bc-flag' : undefined}>
              {p.mark ? `${p.label} ${p.mark}` : p.label}
            </span>
          ))}
        </div>
      </div>
      {table ? (
        <ChartTable
          caption={aria}
          columns={[{ key: 'label', header: 'Day' }, { key: 'value', header: budget?.unit ?? 'Value', numeric: true }]}
          rows={points.map((p) => ({ label: p.label, value: p.value }))}
        />
      ) : null}
    </div>
  );
}

export type DayColumn = {
  id: string;
  /** Short label under the column, "" to leave it blank on a month view. */
  label: string;
  /** Spoken name, defaults to label. */
  name?: string;
  parts: { id: string; value: number; tone: BarTone }[];
};

type DayColumnsProps = {
  days: DayColumn[];
  /** Spoken lead, for example "Events per day, oldest first". */
  label: string;
  plotHeight?: number;
  /** DeskActivity draws no bars: day name on top, the count under it, a 62 px tile. */
  flat?: boolean;
  /** Makes each column a button, as DeskActivity "Pick a day". */
  selectedId?: string | null;
  onPick?: (id: string) => void;
};

/** DeskActivity day strip: stacked columns, a baseline for a quiet day, value and label under each. */
export function DayColumns({ days, label, plotHeight = 96, flat = false, selectedId = null, onPick }: DayColumnsProps) {
  const { animate, onEnd } = useFirstDraw(days);
  const totals = days.map((d) => d.parts.reduce((a, p) => a + (p.value > 0 ? p.value : 0), 0));
  const max = Math.max(1, ...totals);
  const aria = ariaDayColumns(label, days.map((d, i) => ({ label: d.name ?? d.label, total: totals[i] })));
  const id = useId();
  return (
    <div>
      <span className="sr-only" id={id}>
        {aria}
      </span>
      <div
        role="group"
        aria-labelledby={id}
        className="bc-days"
        style={{ gridTemplateColumns: `repeat(${Math.max(1, days.length)}, minmax(0, 1fr))`, gap: dayGap(days.length) }}
      >
        {days.map((d, i) => {
          const body = (
            <>
              {flat ? (
                <span aria-hidden="true" className="bc-day-lab">
                  {d.label}
                </span>
              ) : null}
              {flat ? null : <span aria-hidden="true" className="bc-day-plot" style={{ height: plotHeight }}>
                {totals[i] > 0 ? (
                  <span
                    className={`bc-day-stack${animate ? ' bc-grow' : ''}`}
                    style={{ height: `${dayColumnPct(totals[i], max)}%`, animationDelay: animate ? `${i * 30}ms` : undefined }}
                    onAnimationEnd={i === days.length - 1 ? onEnd : undefined}
                  >
                    {d.parts
                      .filter((p) => p.value > 0)
                      .map((p) => (
                        <span key={p.id} className="bc-day-part" style={{ ...paint(p.tone), flex: `${p.value} 1 0` }} />
                      ))}
                  </span>
                ) : (
                  <span className="bc-day-none" />
                )}
              </span>}
              <span aria-hidden="true" className="bc-day-val">
                {fmtNum(totals[i])}
              </span>
              {flat ? null : (
                <span aria-hidden="true" className="bc-day-lab">
                  {d.label}
                </span>
              )}
            </>
          );
          return onPick ? (
            <button
              key={d.id}
              type="button"
              className="bc-day"
              aria-pressed={selectedId === d.id}
              aria-label={`${d.name ?? d.label}: ${fmtNum(totals[i])}. Show only this day.`}
              onClick={() => onPick(d.id)}
            >
              {body}
            </button>
          ) : (
            <div key={d.id} className="bc-day">
              {body}
            </div>
          );
        })}
      </div>
    </div>
  );
}

type AreaLineProps = {
  values: number[];
  /** Same length as values, used by the table view only. */
  labels?: string[];
  ariaLabel: string;
  unit: string;
  height?: number;
  budget?: { value: number; label: string };
  channel?: Channel | 'ink';
  /** Soft fill under the line. The Live board draws the line alone. */
  fill?: boolean;
  /** Pin the axis top. Live passes one so the axis does not jump as samples scroll. */
  max?: number;
  /** Set false for calm live polling redraws. */
  animate?: boolean;
  table?: boolean;
};

const VIEW_W = 600;
const VIEW_H = 220;

/** DeskLive chart: an svg that stretches (preserveAspectRatio none), 2 px line, hairline middle, dashed budget. */
export function AreaLine({
  values,
  labels,
  ariaLabel,
  unit,
  height = 220,
  budget,
  channel = 'ink',
  fill = false,
  max: pinned,
  animate = true,
  table = false,
}: AreaLineProps) {
  const first = useFirstDraw(values);
  const draw = animate && first.animate;
  const max = pinned ?? tickScale(values, budget?.value).max;
  const p = areaPoints(values, { max, width: VIEW_W, height: VIEW_H });
  const axis = areaAxis(max);
  const budgetFromTop = budget ? p.budget(budget.value) / VIEW_H : 0;
  const colour = { '--bc-c': channel === 'ink' ? 'var(--ink)' : CHANNEL[channel] } as CSSProperties;
  return (
    <div>
      <div className="bc-area" role="img" aria-label={ariaLabel}>
        <div aria-hidden="true" className="bc-area-y" style={{ height }}>
          <span style={{ top: -8 }}>{axis[0]}</span>
          <span style={{ top: height / 2 - 8 }}>{axis[1]}</span>
          <span style={{ bottom: -8 }}>{axis[2]}</span>
        </div>
        <div className="bc-area-plot" style={{ height }}>
          <svg aria-hidden="true" className="bc-area-svg" style={colour} viewBox={`0 0 ${VIEW_W} ${VIEW_H}`} preserveAspectRatio="none">
            <line className="bc-area-grid" x1="0" y1={VIEW_H / 2} x2={VIEW_W} y2={VIEW_H / 2} />
            {budget ? <line className="bc-area-budget" x1="0" y1={p.budget(budget.value)} x2={VIEW_W} y2={p.budget(budget.value)} /> : null}
            {fill && p.area ? <path className={`bc-area-fill${draw ? ' bc-area-draw' : ''}`} d={p.area} /> : null}
            {p.line ? (
              <polyline className={`bc-area-line${draw ? ' bc-area-draw' : ''}`} points={p.line} onAnimationEnd={first.onEnd} />
            ) : null}
          </svg>
          {budget ? (
            <span aria-hidden="true" className="bc-area-budget-label" style={{ bottom: `calc(${(1 - budgetFromTop) * 100}% + 4px)` }}>
              {budget.label}
            </span>
          ) : null}
        </div>
      </div>
      {table && labels ? (
        <ChartTable
          caption={ariaLabel}
          columns={[{ key: 'label', header: 'Time' }, { key: 'value', header: unit, numeric: true }]}
          rows={values.map((v, i) => ({ label: labels[i] ?? String(i + 1), value: v }))}
        />
      ) : null}
    </div>
  );
}
