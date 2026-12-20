import { meterPercent, NOT_REPORTED } from './vitalFormat';
import type { Tone } from './Tag';

export type MeterSegment = { label: string; value: number; tone?: Tone };
export type MeterAxisItem = { text: string; emphasis?: boolean };

type Props = {
  value: number | null | undefined;
  max: number | null | undefined;
  label: string;
  tone?: Tone;
  /** Split the bar into named parts. Used by Last start. */
  segments?: MeterSegment[];
  /** Hide the label and percent row, as the boards draw most bars. The label stays as the accessible name. */
  bare?: boolean;
  /** Mono axis row under the bar (DeskBackups age bar). */
  axis?: MeterAxisItem[];
  /** The 6px progress bar of DeskStates and DeskErrors. */
  thin?: boolean;
};

export function Meter({ value, max, label, tone = 'neutral', segments, bare = false, axis, thin = false }: Props) {
  const pct = meterPercent(value, max);
  const text = pct === null ? NOT_REPORTED : `${Math.round(pct)}%`;
  return (
    <div className={`k-meter${thin ? ' k-meter-thin' : ''}`}>
      {!bare && (
        <div className="k-meter-head">
          <span className="k-meter-label">{label}</span>
          <span className="k-meter-text">{text}</span>
        </div>
      )}
      <div
        className="k-meter-track"
        role="meter"
        aria-label={label}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={pct === null ? undefined : Math.round(pct)}
        aria-valuetext={text}
      >
        {pct === null ? null : segments ? (
          segments.map((s) => {
            const w = meterPercent(s.value, max);
            return w === null ? null : (
              <span key={s.label} className={`k-meter-fill k-meter-${s.tone ?? 'neutral'}`} style={{ width: `${w}%` }} title={s.label} />
            );
          })
        ) : (
          <span className={`k-meter-fill k-meter-${tone}`} style={{ width: `${pct}%` }} />
        )}
      </div>
      {axis && axis.length > 0 && (
        <div className="k-meter-axis" aria-hidden="true">
          {axis.map((a) => (
            <span key={a.text} className={a.emphasis ? 'k-meter-axis-on' : undefined}>
              {a.text}
            </span>
          ))}
        </div>
      )}
      {segments && pct !== null && (
        <ul className="k-meter-legend">
          {segments.map((s) => (
            <li key={s.label}>
              <span className={`k-meter-key k-meter-${s.tone ?? 'neutral'}`} aria-hidden="true" />
              {s.label} {s.value}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
