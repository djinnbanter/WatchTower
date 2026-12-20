import { memo, useMemo } from 'react';
import { useFirstDraw } from '../../kit/charts/frame';
import { fmtNum } from '../../kit/charts/boardChartsView';
import { useChartDomain } from './clock';
import { bandPath, nearestRow, timeLine, timeTicks, xAt, type TimeAxis } from './timeAxis';
import { formatAxisLabel, type LiveChartCard } from './view';

const W = 600;
const H = 140;
const ZONES = 24;

const clampPct = (v: number, lo: number, hi: number) =>
  Math.round((1 - Math.min(Math.max((v - lo) / (hi - lo), 0), 1)) * 10000) / 100;

type Props = { card: LiveChartCard; axis: TimeAxis; timeZone?: string };

/**
 * DeskLive card chart: a stretching svg with the board's axis, soft fill, dotted second line, limit line, now dot and 24 hover zones.
 * Points sit where their time says. The right edge follows the clock in steps (see useChartDomain), so adding a reading
 * never moves the others. A bucket's peak, when the server sends one, shows as a faint band behind the line.
 */
function CardChartView({ card, axis, timeZone }: Props) {
  const domain = useChartDomain(axis);
  const { lo, hi } = card.axis;
  const [main, second] = card.series;
  const rows = card.rows;
  const box = useMemo(() => ({ lo, hi, width: W, height: H }), [lo, hi]);
  const line = useMemo(() => timeLine(rows, main!.key, domain, box), [rows, main, domain, box]);
  const line2 = useMemo(() => (second ? timeLine(rows, second.key, domain, box).line : ''), [rows, second, domain, box]);
  const band = useMemo(() => (card.hasPeaks ? bandPath(rows, main!.key, domain, box) : ''), [card.hasPeaks, rows, main, domain, box]);
  const firstVals = useMemo(() => rows.map((r) => (typeof r[main!.key] === 'number' ? (r[main!.key] as number) : NaN)), [rows, main]);
  const draw = useFirstDraw(firstVals);
  const refTop = card.budget ? clampPct(card.budget.value, lo, hi) : null;
  const lastIdx = rows.length - 1;
  const lastVal = lastIdx >= 0 ? firstVals[lastIdx]! : NaN;
  const lastMs = lastIdx >= 0 ? (rows[lastIdx]!.ms as number) : NaN;
  const dotLeft = Number.isFinite(lastMs) ? (xAt(lastMs, domain, W) / W) * 100 : 100;
  const axisText = [fmtNum(hi), fmtNum((lo + hi) / 2), fmtNum(lo)];
  const fade = draw.animate ? ' lv-fade' : '';
  const ticks = useMemo(
    () =>
      timeTicks(domain, 4)
        .map((ms) => ({ ms, pct: ((ms - domain[0]) / (domain[1] - domain[0])) * 100 }))
        .filter((t) => t.pct >= 5 && t.pct <= 95),
    [domain],
  );
  const zones = useMemo(() => {
    if (rows.length < 2) return [];
    return Array.from({ length: ZONES }, (_, k) => {
      const ms = domain[0] + ((k + 0.5) / ZONES) * (domain[1] - domain[0]);
      const i = nearestRow(rows, ms);
      const r = rows[i];
      if (!r || typeof r[main!.key] !== 'number') return null;
      // Skip a zone with no reading near it (a gap, or time past the newest point).
      const gap = Math.abs((r.ms as number) - ms);
      if (gap > (domain[1] - domain[0]) / ZONES) return null;
      const v = r[main!.key] as number;
      const peak = r[`${main!.key}_max`];
      const v2 = second ? r[second.key] : undefined;
      const text = `${fmtNum(v)}${second && typeof v2 === 'number' ? ` / ${fmtNum(v2)}` : ''} ${card.unit}`;
      const peakText = typeof peak === 'number' ? `peak ${fmtNum(peak)} ${card.unit}` : '';
      return { k, v, text, peakText, time: String(r.t) };
    });
  }, [rows, domain, main, second, card.unit]);
  return (
    <>
      <div className="lv-plot" role="img" aria-label={card.ariaLabel}>
        <div aria-hidden="true" className="lv-plot-y">
          <span style={{ top: -8 }}>{axisText[0]}</span>
          <span style={{ top: 'calc(50% - 8px)' }}>{axisText[1]}</span>
          <span style={{ bottom: -8 }}>{axisText[2]}</span>
        </div>
        <div aria-hidden="true" className="lv-plot-box">
          <svg className="lv-plot-svg" viewBox={`0 0 ${W} ${H}`} preserveAspectRatio="none">
            <line className="lv-plot-grid" x1="0" y1="0" x2={W} y2="0" />
            <line className="lv-plot-grid" x1="0" y1={H / 2} x2={W} y2={H / 2} />
            {line.area ? <path className={`lv-plot-fill${fade}`} style={{ fill: main!.color }} d={line.area} /> : null}
            {band ? <path className="lv-plot-band" style={{ fill: main!.color }} d={band} /> : null}
            {line2 ? <polyline className="lv-plot-line2" points={line2} /> : null}
            {line.line ? (
              <polyline className={`lv-plot-line${fade}`} style={{ stroke: main!.color }} points={line.line} onAnimationEnd={draw.onEnd} />
            ) : null}
          </svg>
          {refTop !== null ? (
            <>
              <span className="lv-plot-ref" style={{ top: `${refTop}%` }} />
              <span className="lv-plot-ref-label" style={{ top: refTop < 14 ? `calc(${refTop}% + 4px)` : `calc(${refTop}% - 18px)` }}>
                {card.budget!.label}
              </span>
            </>
          ) : null}
          {Number.isFinite(lastVal) && dotLeft >= 0 && dotLeft <= 100 ? (
            <span
              className={`lv-plot-dot${card.danger ? ' lv-plot-dot-danger' : card.warn ? ' lv-plot-dot-warn' : ''}`}
              style={{ left: `${dotLeft}%`, top: `${clampPct(lastVal, lo, hi)}%`, background: card.warn || card.danger ? undefined : main!.color }}
            />
          ) : null}
          {zones.map((z) =>
            z ? (
              <span key={z.k} className="lv-hz" style={{ left: `${(z.k / ZONES) * 100}%`, width: `${100 / ZONES}%` }}>
                <span className="lv-hz-line" />
                <span className="lv-hz-dot" style={{ top: `${clampPct(z.v, lo, hi)}%`, background: main!.color }} />
                <span className="lv-hz-tip" style={z.k >= ZONES / 2 ? { right: 'calc(50% + 8px)' } : { left: 'calc(50% + 8px)' }}>
                  {z.time}
                  <b>{z.text}</b>
                  {z.peakText ? <span>{z.peakText}</span> : null}
                </span>
              </span>
            ) : null,
          )}
        </div>
      </div>
      <p aria-hidden="true" className="lv-xaxis lv-xaxis-card">
        {ticks.map((t) => (
          <span key={t.ms} style={{ left: `${t.pct}%` }}>
            {formatAxisLabel(t.ms, axis.spanMs, timeZone)}
          </span>
        ))}
      </p>
    </>
  );
}

export const CardChart = memo(CardChartView);
