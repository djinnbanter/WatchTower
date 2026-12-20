import { useEffect, useState } from 'react';
import { HISTORY } from './setupCopy';
import type { engineChoice } from './setupView';
import { customDays, lookbackPreset } from './wizardState';

type Props = {
  days: number;
  onDays: (n: number) => void;
  /** The own number is not a whole 1 to 30: Continue waits. */
  onInvalid: (bad: boolean) => void;
  engine: 'json' | 'sqlite';
  onEngine: (e: 'json' | 'sqlite') => void;
  /** The engine the server runs now. */
  current: string | undefined;
  choice: ReturnType<typeof engineChoice>;
};

/** Step 3: how far back the first check reads, and where WatchTower keeps its records. Nothing is written until Continue. */
/** SQLite is tagged Recommended only where it can start; where it cannot, plain files carry the Default tag. */
export function tagFor(id: 'json' | 'sqlite', tag: string, canPickSqlite: boolean): string {
  if (id === 'sqlite') return canPickSqlite ? tag : '';
  return canPickSqlite ? '' : HISTORY.jsonFallbackTag;
}

export default function StepHistory({ days, onDays, onInvalid, engine, onEngine, current, choice }: Props) {
  const [own, setOwn] = useState(lookbackPreset(days) === null);
  const [draft, setDraft] = useState(String(days));
  const bad = own && customDays(draft) === null;
  useEffect(() => {
    onInvalid(bad);
    return () => onInvalid(false);
  }, [bad, onInvalid]);
  const onSqlite = current === 'sqlite';
  return (
    <div className="su-stack su-enter">
      <fieldset className="su-fs">
        <legend className="su-leg">{HISTORY.lookback}</legend>
        <div className="su-cards su-cards-4" role="group" aria-label={HISTORY.lookback}>
          {HISTORY.presets.map(([n, label, sub]) => (
            <button
              key={n}
              type="button"
              className="su-card"
              aria-pressed={!own && days === n}
              onClick={() => {
                setOwn(false);
                setDraft(String(n));
                onDays(n);
              }}
            >
              <span className="su-card-name">{label}</span>
              <span className="su-card-sub su-mono">{sub}</span>
            </button>
          ))}
          <div className={`su-card su-card-own${own ? ' su-card-on' : ''}`}>
            <label className="su-custom">
              {HISTORY.custom}
              <span>
                <input
                  className="st-input su-num"
                  type="number"
                  min={1}
                  max={30}
                  inputMode="numeric"
                  value={draft}
                  aria-invalid={bad}
                  onFocus={() => setOwn(true)}
                  onChange={(e) => {
                    setOwn(true);
                    setDraft(e.target.value);
                    const n = customDays(e.target.value);
                    if (n !== null) onDays(n);
                  }}
                />
                days
              </span>
            </label>
          </div>
        </div>
        <p className="st-note su-after">
          {HISTORY.customNote}
        </p>
        {bad ? (
          <p className="st-err" role="alert">
            {HISTORY.badDays}
          </p>
        ) : null}
      </fieldset>
      <fieldset className="su-fs">
        <legend className="su-leg">{HISTORY.records}</legend>
        <div className="su-cards su-cards-2" role="group" aria-label={HISTORY.records}>
          {(['json', 'sqlite'] as const).map((id) => {
            const e = HISTORY.engines[id];
            const why = id === 'sqlite' ? [choice.why, choice.detail].filter(Boolean).join(' ') : onSqlite ? HISTORY.alreadySqlite : '';
            const off = why !== '';
            return (
              <button
                key={id}
                type="button"
                className="su-card su-eng"
                aria-pressed={engine === id}
                aria-disabled={off}
                onClick={() => !off && onEngine(id)}
              >
                <span className="su-dot" aria-hidden="true" />
                <span className="su-eng-body">
                  <span className="su-card-name">
                    {e.label}
                    {tagFor(id, e.tag, choice.canPickSqlite) ? <span className="su-tag">{tagFor(id, e.tag, choice.canPickSqlite)}</span> : null}
                  </span>
                  <span>{e.hint}</span>
                  {off ? <span className="su-card-why">{why}</span> : null}
                </span>
              </button>
            );
          })}
        </div>
        <p className="st-note su-after">
          {HISTORY.engineNote}
        </p>
      </fieldset>
    </div>
  );
}
