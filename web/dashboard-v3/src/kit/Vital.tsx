import NumberFlow from '@number-flow/react';
import type { Tone } from './Tag';
import { NOT_REPORTED, roundVital, VITAL_SPEC } from './vitalFormat';
import type { VitalKind } from './vitalFormat';

type Props = {
  label: string;
  value: number | string | null | undefined;
  unit?: string;
  note?: string;
  tone?: Tone;
  /** Pick a kind to print the value the way formatVital does. Leave out unit when you pass a kind. */
  kind?: VitalKind;
  href?: string;
};

export function Vital({ label, value, unit, note, tone = 'neutral', kind, href }: Props) {
  const missing = value === null || value === undefined || (typeof value === 'number' && !Number.isFinite(value));
  const body = (
    <>
      <span className="k-vital-label">{label}</span>
      <span className={`k-vital-value k-vital-${tone}`}>
        {missing ? (
          <span role="img" aria-label={NOT_REPORTED}>-</span>
        ) : typeof value === 'number' && kind ? (
          <NumberFlow
            value={roundVital(kind, value)}
            format={{ minimumFractionDigits: VITAL_SPEC[kind].digits, maximumFractionDigits: VITAL_SPEC[kind].digits }}
            suffix={VITAL_SPEC[kind].suffix}
          />
        ) : typeof value === 'number' ? (
          <NumberFlow value={value} format={{ maximumFractionDigits: 1 }} />
        ) : (
          value
        )}
        {!missing && !kind && unit && <span className="k-vital-unit">{unit}</span>}
      </span>
      {note && <span className="k-vital-note">{note}</span>}
    </>
  );
  return href ? (
    <a className="k-vital k-vital-link" href={href}>{body}</a>
  ) : (
    <div className="k-vital">{body}</div>
  );
}
