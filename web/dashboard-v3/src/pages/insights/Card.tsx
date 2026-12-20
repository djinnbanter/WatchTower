import type { ReactNode } from 'react';

type Props = {
  title: string;
  note?: ReactNode;
  /** Tag or word at the right of the title row. */
  aside?: ReactNode;
  children: ReactNode;
  label?: string;
};

/** DeskInsights panel: 18 px title row, 14 px note under it, body 18 24 22. */
export function Card({ title, note, aside, children, label }: Props) {
  return (
    <section className="in-card" aria-label={label ?? title}>
      <div className="in-card-head">
        <div className="in-card-row">
          <h3>{title}</h3>
          {aside}
        </div>
        {note ? <p>{note}</p> : null}
      </div>
      <div className="in-card-body">{children}</div>
    </section>
  );
}

type TagProps = { tone: 'good' | 'needs' | 'serious' | 'neutral'; children: ReactNode };

/** Board tag: 13 px 600, 2 px corners, a word so colour never carries it alone. */
export function WordTag({ tone, children }: TagProps) {
  return <span className={`in-tag in-tag-${tone}`}>{children}</span>;
}

type KpiProps = {
  items: Array<{ label: string; value: string; note: string; tone?: 'good' | 'needs' | 'serious' | 'neutral' | 'better' | 'worse' | 'same' }>;
  /** Board sizes: Overview tiles 30 px over 150 px columns, other tabs 26 px over 200 px. */
  size?: 'big' | 'small';
  label?: string;
};

export function KpiBand({ items, size = 'small', label }: KpiProps) {
  return (
    <section className={`in-band in-band-${size}`} aria-label={label}>
      <dl>
        {items.map((k) => (
          <div key={k.label}>
            <dt>{k.label}</dt>
            <dd className="in-band-val">{k.value}</dd>
            <dd className={`in-band-note in-note-${k.tone ?? 'neutral'}`}>{k.note}</dd>
          </div>
        ))}
      </dl>
    </section>
  );
}
