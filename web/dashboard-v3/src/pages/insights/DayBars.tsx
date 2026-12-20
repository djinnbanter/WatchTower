import { useFirstDraw } from '../../kit/charts/frame';
import type { DayBoardChart } from './boardView';

/** One DeskInsights "by day" chart: fixed axis, dashed line at the true height, first draw grows in 50 ms steps. */
export function DayBarChart({ chart }: { chart: DayBoardChart }) {
  const { animate, onEnd } = useFirstDraw(chart.bars);
  const last = chart.bars.length - 1;
  return (
    <section className="in-card in-day" aria-label={chart.title}>
      <div className="in-card-head">
        <h3>{chart.title}</h3>
        <p>{chart.caption}</p>
      </div>
      <div className="in-day-body" role="img" aria-label={chart.aria}>
        <div className="in-day-plot">
          {chart.line ? <span aria-hidden="true" className="in-day-line" style={{ bottom: chart.line.bottom }} /> : null}
          {chart.bars.map((b, i) => (
            <span key={b.key} className="in-day-col">
              {b.showValue ? (
                <span aria-hidden="true" className={`in-day-val${b.bad ? ' in-over' : ''}`}>
                  {b.text}
                </span>
              ) : null}
              <span
                aria-hidden="true"
                className={`in-day-bar in-tone-${b.bad ? 'needs' : chart.tone}${animate ? ' in-grow' : ''}`}
                style={{ height: b.height, animationDelay: animate ? `${i * 50}ms` : undefined }}
                onAnimationEnd={i === last ? onEnd : undefined}
              />
            </span>
          ))}
        </div>
        <div aria-hidden="true" className="in-day-labels">
          {chart.bars.map((b) => (
            <span key={b.key}>{b.showLabel ? b.label : ''}</span>
          ))}
        </div>
        <p aria-hidden="true" className="in-day-legend">
          {chart.line ? (
            <span className="in-day-key">
              <span className="in-day-dash" />
              {chart.line.label}
            </span>
          ) : null}
          {chart.floorNote ? <span className="in-faint">{chart.floorNote}</span> : null}
        </p>
      </div>
    </section>
  );
}
