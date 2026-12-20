import { timelineStrip, type TlInput } from './boardView';

/**
 * "Tick time while profiling" (DeskSpark): one bar per capture window, 116 px for 70 ms, a dashed line at 50 ms and
 * yellow bars over it. The bars grow once when the strip first appears; a new profile just changes the heights.
 */
export function SparkTimelineStrip({ rows, timeZone }: { rows: ReadonlyArray<TlInput>; timeZone?: string }) {
  const s = timelineStrip(rows, timeZone);
  if (s.bars.length === 0) return <p className="sp-sec-note">No timeline samples recorded in this capture.</p>;
  return (
    <div role="img" aria-label={s.aria} className="sp-tl">
      <div className="sp-tl-plot">
        <span className="sp-tl-line" style={{ bottom: s.budgetBottomPx }} />
        {s.bars.map((b, i) => (
          <span
            key={i}
            className={`sp-tl-bar${b.over ? ' sp-tl-bar-over' : ''}`}
            style={{ height: b.heightPx, animationDelay: `${i * 14}ms` }}
          />
        ))}
      </div>
      <div className="sp-tl-ends" aria-hidden="true">
        <span>{s.startLabel}</span>
        <span>{s.endLabel}</span>
      </div>
    </div>
  );
}
