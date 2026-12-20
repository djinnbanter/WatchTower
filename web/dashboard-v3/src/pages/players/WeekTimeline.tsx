import { timelineAria, type TimelineDay } from './view';

const pct = (min: number) => `${((min / 1440) * 100).toFixed(2)}%`;
const GRID = ['00:00', '06:00', '12:00', '18:00', '24:00'];

/** "Last 7 days": one 24 hour track per day, grid every 6 hours, a tick for a timeout or a refused join. */
export function WeekTimeline({ name, days }: { name: string; days: TimelineDay[] }) {
  return (
    <section aria-label="When they played, last 7 days" className="pl-tl">
      <div className="pl-tl-head">
        <h4 className="pl-tl-title">Last 7 days</h4>
        <ul aria-hidden="true" className="pl-key">
          <li><span className="pl-sw pl-sw-played" />Played</li>
          <li><span className="pl-sw pl-sw-live" />On now</li>
          <li><span className="pl-sw pl-sw-mark" />Timed out or turned away</li>
        </ul>
      </div>
      <div role="img" aria-label={timelineAria(name, days)} className="pl-tl-grid">
        {days.map((d) => (
          <div key={d.key} className="pl-tl-rowgroup">
            <span className={`pl-tl-lab${d.today ? ' pl-tl-lab-today' : ''}`}>{d.label}</span>
            <span className="pl-track">
              {d.blocks.map((b, i) => (
                <span
                  key={`b${i}`}
                  className={`pl-blk pl-blk-${b.kind}`}
                  style={{ left: pct(b.startMin), width: `max(2px, ${((b.endMin - b.startMin) / 1440 * 100).toFixed(2)}%)` }}
                />
              ))}
              {d.ticks.map((t, i) => (
                <span key={`t${i}`} className="pl-tick" style={{ left: pct(t.min) }} />
              ))}
              {d.nowMin !== undefined ? <span className="pl-nowline" style={{ left: pct(d.nowMin) }} /> : null}
            </span>
          </div>
        ))}
        <span />
        <span aria-hidden="true" className="pl-tl-axis">
          {GRID.map((g) => (
            <span key={g}>{g}</span>
          ))}
        </span>
      </div>
    </section>
  );
}
