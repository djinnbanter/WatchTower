import { useRef } from 'react';
import type { KeyboardEvent } from 'react';
import { nextTabIndex, TAB_KEYS } from './tabkeys';

export type SegmentItem = { id: string; label: string };

type Props = {
  items: SegmentItem[];
  value: string;
  onChange: (id: string) => void;
  label: string;
};

export function Segmented({ items, value, onChange, label }: Props) {
  const refs = useRef<(HTMLButtonElement | null)[]>([]);
  const current = Math.max(0, items.findIndex((t) => t.id === value));

  function onKeyDown(e: KeyboardEvent) {
    if (!TAB_KEYS.includes(e.key)) return;
    e.preventDefault();
    const next = nextTabIndex(current, e.key, items.length);
    refs.current[next]?.focus();
    onChange(items[next].id);
  }

  return (
    <div role="radiogroup" aria-label={label} className="k-seg" onKeyDown={onKeyDown}>
      {items.map((s, i) => (
        <button
          key={s.id}
          ref={(el) => {
            refs.current[i] = el;
          }}
          type="button"
          role="radio"
          aria-checked={i === current}
          tabIndex={i === current ? 0 : -1}
          className="k-seg-btn"
          onClick={() => onChange(s.id)}
        >
          {s.label}
        </button>
      ))}
    </div>
  );
}
