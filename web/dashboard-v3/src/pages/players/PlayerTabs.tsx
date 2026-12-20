import { useRef } from 'react';
import type { KeyboardEvent } from 'react';
import { nextTabIndex, TAB_KEYS } from '../../kit/tabkeys';

export type PlayerTab = { id: string; label: string; count: number; panelId: string };

/** The kit tab bar with the board's count: a muted mono number after the label. Same roles, ids and keys as kit/Tabs. */
export function PlayerTabs({ items, value, onChange, label, idPrefix }: { items: PlayerTab[]; value: string; onChange: (id: string) => void; label: string; idPrefix: string }) {
  const refs = useRef<(HTMLButtonElement | null)[]>([]);
  const current = Math.max(0, items.findIndex((t) => t.id === value));

  function onKeyDown(e: KeyboardEvent) {
    if (!TAB_KEYS.includes(e.key)) return;
    e.preventDefault();
    const next = nextTabIndex(current, e.key, items.length);
    refs.current[next]?.focus();
    onChange(items[next]!.id);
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
          id={`${idPrefix}-tab-${t.id}`}
          aria-controls={t.panelId}
          aria-selected={i === current}
          tabIndex={i === current ? 0 : -1}
          className="k-tab"
          onClick={() => onChange(t.id)}
        >
          {t.label}
          <span className="pl-tab-n">{t.count}</span>
        </button>
      ))}
    </div>
  );
}
