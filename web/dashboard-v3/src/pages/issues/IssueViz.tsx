import { barHeight, budgetY, segmentWidths, tickScale } from '../../kit/charts/boardChartsView';
import { useFirstDraw } from '../../kit/charts/frame';
import type { BarSeg, HistoryDay, JoinRow, LagChart, SplitBar, Timeline } from './board';

const TONE_VAR: Record<string, string> = {
  faint: 'var(--faint)',
  ink: 'var(--ink)',
  needs: 'var(--needs-fill)',
  serious: 'var(--serious-fill)',
  heap: 'var(--ch-heap)',
  other: 'var(--wash-disk-other)',
  free: 'transparent',
  dim: 'var(--hair)',
};

function Legend({ items }: { items: { label: string; tone: string }[] }) {
  return (
    <ul className="is-viz-legend">
      {items.map((l) => (
        <li key={l.label}>
          <i className="is-viz-key" style={{ background: TONE_VAR[l.tone] }} aria-hidden="true" />
          {l.label}
        </li>
      ))}
    </ul>
  );
}

function Head({ title, sub }: { title: string; sub: string }) {
  return (
    <div className="is-viz-head">
      <p className="is-viz-title">{title}</p>
      {sub ? <p className="is-viz-sub">{sub}</p> : null}
    </div>
  );
}

const PLOT = 110;

export function LagViz({ chart }: { chart: LagChart }) {
  const { animate, onEnd } = useFirstDraw(chart.bars);
  const max = tickScale(chart.bars.map((b) => b.value), chart.budget).max;
  const line = budgetY(chart.budget, max, PLOT);
  return (
    <figure className="is-viz">
      <Head title={chart.title} sub={chart.sub} />
      <div className="is-viz-plot" role="img" aria-label={chart.aria} style={{ height: PLOT + 22 }}>
        <div className="is-viz-budget" style={{ bottom: line + 22 }}>
          <span>{chart.budget}</span>
        </div>
        <div className="is-viz-bars" style={{ height: PLOT + 22 }}>
          {chart.bars.map((b, i) => (
            <div key={i} className="is-viz-col">
              <span className="is-viz-val">{b.value}</span>
              <span
                className={animate ? 'is-viz-bar is-viz-grow' : 'is-viz-bar'}
                style={{ height: barHeight(b.value, max, PLOT), background: TONE_VAR[b.tone], animationDelay: `${i * 30}ms` }}
                onAnimationEnd={i === chart.bars.length - 1 ? onEnd : undefined}
              />
              <span className="is-viz-lab">{i % chart.labelEvery === 0 || i === chart.bars.length - 1 ? b.label : ''}</span>
            </div>
          ))}
        </div>
      </div>
      <Legend items={chart.legend} />
    </figure>
  );
}

export function DownViz({ t }: { t: Timeline }) {
  const total = t.parts.reduce((a, p) => a + p.minutes, 0);
  const widths = segmentWidths(t.parts.map((p) => p.minutes), { trackPx: 600, gapPx: 2, minPx: 4 });
  const { animate, onEnd } = useFirstDraw(t.parts);
  let at = 0;
  return (
    <figure className="is-viz">
      <Head title={t.title} sub={t.sub} />
      <div className="is-viz-down" role="img" aria-label={t.aria}>
        {t.parts.map((p, i) => (
          <span
            key={i}
            className={animate ? 'is-viz-seg is-viz-wipe' : 'is-viz-seg'}
            style={{ width: `${widths[i]}%`, background: TONE_VAR[p.tone] }}
            onAnimationEnd={i === t.parts.length - 1 ? onEnd : undefined}
          />
        ))}
      </div>
      <div className="is-viz-ticks" aria-hidden="true">
        {t.ticks.map((label, i) => {
          const mins = i === 0 ? 0 : i === t.ticks.length - 1 ? total : (at += t.parts[i - 1]!.minutes);
          return <span key={i} style={{ left: `${(mins / total) * 100}%` }}>{label}</span>;
        })}
      </div>
      <Legend items={t.legend} />
    </figure>
  );
}

export function JoinViz({ rows, player }: { rows: JoinRow[]; player?: string }) {
  if (rows.length === 0) return null;
  return (
    <figure className="is-viz">
      <Head
        title={player ? `${player} could not join` : 'A player could not join'}
        sub={rows.length === 1 ? '1 mod does not match' : `${rows.length} mods do not match`}
      />
      <ul className="is-viz-join">
        {rows.map((r) => (
          <li key={r.name}>
            <span className="is-viz-join-name">{r.name}</span>
            <span>{r.server}</span>
            <span className={r.theirs === 'Theirs missing' ? 'is-viz-join-miss' : undefined}>{r.theirs}</span>
          </li>
        ))}
      </ul>
    </figure>
  );
}

export function SplitViz({ bar }: { bar: SplitBar }) {
  const { animate, onEnd } = useFirstDraw(bar.segments);
  const widths = segmentWidths(bar.segments.map((s: BarSeg) => s.value), { trackPx: 600, gapPx: 3, minPx: 4 });
  return (
    <figure className="is-viz">
      <Head title={bar.title} sub={bar.sub} />
      <div className="is-viz-split" role="img" aria-label={bar.aria}>
        {bar.segments.map((s, i) =>
          s.value > 0 ? (
            <span
              key={s.label}
              className={`${animate ? 'is-viz-wipe ' : ''}is-viz-seg${s.tone === 'free' ? ' is-viz-seg-out' : ''}`}
              style={{ width: `${widths[i]}%`, background: TONE_VAR[s.tone] }}
              onAnimationEnd={i === bar.segments.length - 1 ? onEnd : undefined}
            />
          ) : null,
        )}
      </div>
      <ul className="is-viz-legend">
        {bar.segments.map((s) => (
          <li key={s.label}>
            <i className={`is-viz-key${s.tone === 'free' ? ' is-viz-key-out' : ''}`} style={{ background: TONE_VAR[s.tone] }} aria-hidden="true" />
            {s.label} <b>{s.value}{bar.unit ? ` ${bar.unit}` : ''}</b>
          </li>
        ))}
      </ul>
    </figure>
  );
}

const SEG = 18;

export function DayColumns({ days, aria }: { days: HistoryDay[]; aria: string }) {
  const rows = Math.max(3, ...days.map((d) => d.segs.length));
  const h = rows * SEG + (rows - 1) * 2;
  const { animate, onEnd } = useFirstDraw(days);
  return (
    <div className="is-days" role="img" aria-label={aria}>
      <div className="is-days-cols" style={{ height: h + 4 }}>
        {days.map((d, i) => (
          <div key={d.key} className={d.today ? 'is-day is-day-today' : 'is-day'}>
            <div className="is-day-stack">
              {d.segs.map((s, j) => (
                <span
                  key={j}
                  className={animate ? 'is-day-seg is-viz-rise' : 'is-day-seg'}
                  style={{ height: SEG, background: TONE_VAR[s.tone] }}
                  onAnimationEnd={i === days.length - 1 && j === d.segs.length - 1 ? onEnd : undefined}
                />
              ))}
            </div>
          </div>
        ))}
      </div>
      <div className="is-days-labs" aria-hidden="true">
        {days.map((d) => (
          <span key={d.key} className="is-day-lab">{d.lab}</span>
        ))}
      </div>
      <ul className="is-viz-legend">
        <li><i className="is-viz-key" style={{ background: TONE_VAR.needs }} aria-hidden="true" />Still needs you</li>
        <li><i className="is-viz-key" style={{ background: TONE_VAR.ink }} aria-hidden="true" />Reviewed or worth knowing</li>
      </ul>
    </div>
  );
}
