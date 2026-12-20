import { useRef } from 'react';
import type { KeyboardEvent } from 'react';
import { nextTabIndex, TAB_KEYS } from './tabkeys';

export type TabItem = { id: string; label: string; /** Id of the panel this tab controls. Leave out when the panel has no id. */ panelId?: string };

type Props = {
  items: TabItem[];
  value: string;
  onChange: (id: string) => void;
  label: string;
  /** When set, tabs get ids `${idPrefix}-tab-${id}`. */
  idPrefix?: string;
};

export function Tabs({ items, value, onChange, label, idPrefix }: Props) {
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
    <div role="tablist" aria-label={label} className="k-tabs" onKeyDown={onKeyDown}>
      {items.map((t, i) => (
        <button
          key={t.id}
          ref={(el) => {
            refs.current[i] = el;
          }}
          type="button"
          role="tab"
          id={idPrefix ? `${idPrefix}-tab-${t.id}` : undefined}
          aria-controls={t.panelId}
          aria-selected={i === current}
          tabIndex={i === current ? 0 : -1}
          className="k-tab"
          onClick={() => onChange(t.id)}
        >
          {t.label}
        </button>
      ))}
    </div>
  );
}
