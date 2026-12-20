import { useEffect, useMemo, useState } from 'react';
import { Button } from '../../kit/Button';
import { Panel } from '../../kit/Panel';
import { Segmented } from '../../kit/Segmented';
import { Tag } from '../../kit/Tag';
import { historyView, type ActivityEventLite, type HistoryRange } from './board';
import { CrashReportsList, crashTagTone, crashWhenLong } from './CrashGroupCard';
import { CrashVisual, HistoryChart } from './CrashVisuals';
import type { CrashGroupCard, CrashHistoryFilters, CrashKind, CrashSort } from './view';

type Props = {
  history: CrashGroupCard[];
  canReviewAndWrite: boolean;
  isAdmin: boolean;
  expandedFp: string | null;
  nowMs: number;
  tz: string;
  events: ReadonlyArray<ActivityEventLite>;
  pendingFp: string | null;
  moveError: { fingerprint: string; message: string } | null;
  onExpand: (fingerprint: string | null) => void;
  onMoveBack: (card: CrashGroupCard) => void;
  checkedAt?: string | null;
};

const RANGES: { id: string; label: string }[] = [
  { id: '7', label: '7 days' },
  { id: '30', label: '30 days' },
  { id: '90', label: '90 days' },
];

export function CrashesHistory({
  history,
  canReviewAndWrite,
  isAdmin,
  expandedFp,
  nowMs,
  tz,
  events,
  pendingFp,
  moveError,
  onExpand,
  onMoveBack,
  checkedAt,
}: Props) {
  const [q, setQ] = useState('');
  const [kind, setKind] = useState<CrashKind>('all');
  const [mod, setMod] = useState<string>('all');
  const [status, setStatus] = useState<CrashHistoryFilters['status']>('any');
  const [sort, setSort] = useState<CrashSort>('newest');
  const [range, setRange] = useState<HistoryRange>(30);

  const view = useMemo(
    () => historyView({ cards: history, events, now: nowMs, tz, range, kind, mod, q, status, sort, checkedAt }),
    [history, events, nowMs, tz, range, kind, mod, q, status, sort, checkedAt],
  );

  // A deep link to an older group opens on 90 days so the row is there to expand.
  useEffect(() => {
    if (!expandedFp || range === 90) return;
    if (history.some((c) => c.fingerprint === expandedFp) && !view.rows.some((r) => r.fingerprint === expandedFp)) {
      setRange(90);
      setKind('all');
      setMod('all');
      setQ('');
      setStatus('any');
    }
  }, [expandedFp, range, history, view.rows]);

  const modOptions = useMemo(() => {
    const seen = new Map<string, string>();
    for (const c of history) {
      const value = c.modId || c.modLabel;
      if (!value || value === 'Not reported') continue;
      if (!seen.has(value)) seen.set(value, c.modLabel);
    }
    return [...seen.entries()]
      .map(([value, label]) => ({ value, label }))
      .sort((a, b) => a.label.localeCompare(b.label));
  }, [history]);

  const hasFilters = q.trim() !== '' || kind !== 'all' || mod !== 'all' || status !== 'any';

  function clearFilters() {
    setQ('');
    setKind('all');
    setMod('all');
    setStatus('any');
  }

  return (
    <section aria-labelledby="crash-hist-heading" className="cr-history-section">
      <div className="cr-sec-head">
        <h2 id="crash-hist-heading" className="t-section">History</h2>
      </div>

      <Panel flush>
        <div className="cr-hist-range">
          <Segmented
            label="Time range"
            items={RANGES}
            value={String(range)}
            onChange={(id) => setRange(Number(id) as HistoryRange)}
          />
        </div>

        <div className="cr-hist-summary">
          <p className="cr-hist-headline">{view.headline}</p>
          <p className="cr-hist-sub">{view.subline}</p>
        </div>

        <div className="cr-hist-head-chart">
          <HistoryChart key={range} days={view.days} aria={view.chartAria} />
        </div>

        <div className="cr-hist-controls">
          <div role="group" aria-label="Show crash type" className="cr-chips">
            {view.chips.map((chip) => {
              const on = kind === chip.kind;
              return (
                <button
                  key={chip.kind}
                  type="button"
                  className="cr-chip"
                  aria-pressed={on}
                  onClick={() => setKind(on && chip.kind !== 'all' ? 'all' : chip.kind)}
                >
                  <span>{chip.label}</span>
                  <span className="cr-chip-n">{chip.n}</span>
                </button>
              );
            })}
          </div>

          <div className="cr-filter-row">
            <label className="cr-field">
              <span>Search crashes</span>
              <input
                type="search"
                className="cr-input"
                value={q}
                onChange={(e) => setQ(e.target.value)}
                placeholder="Search title, mod, or file"
              />
            </label>

            <label className="cr-field">
              <span>Mod</span>
              <select className="cr-select" value={mod} onChange={(e) => setMod(e.target.value)}>
                <option value="all">All mods</option>
                {modOptions.map((opt) => (
                  <option key={opt.value} value={opt.value}>{opt.label}</option>
                ))}
              </select>
            </label>

            <label className="cr-field">
              <span>Status</span>
              <select
                className="cr-select"
                value={status}
                onChange={(e) => setStatus(e.target.value as CrashHistoryFilters['status'])}
              >
                <option value="any">Any status</option>
                <option value="open">Still needs you</option>
                <option value="reviewed">Reviewed</option>
              </select>
            </label>

            <label className="cr-field">
              <span>Sort</span>
              <select className="cr-select" value={sort} onChange={(e) => setSort(e.target.value as CrashSort)}>
                <option value="newest">Newest first</option>
                <option value="oldest">Oldest first</option>
                <option value="often">Most often</option>
                <option value="down">Most downtime</option>
                <option value="kind">By type</option>
              </select>
            </label>
          </div>
        </div>

        <div className="cr-hist-head" aria-hidden="true">
          <span>Type</span>
          <span>What happened</span>
          <span>Mod</span>
          <span className="cr-hist-head-num">Times</span>
          <span className="cr-hist-head-num">Last</span>
          <span />
        </div>

        {view.rows.length > 0 ? (
          <ul className="cr-hist-list">
            {view.rows.map((row) => {
              const c = row.card;
              const isOpen = expandedFp === c.fingerprint;
              const isPending = pendingFp === c.fingerprint;
              return (
                <li
                  key={c.fingerprint}
                  id={`crash-hist-${encodeURIComponent(c.fingerprint)}`}
                  className={isOpen ? 'cr-hist-item cr-hist-item-open' : 'cr-hist-item'}
                >
                  <button
                    type="button"
                    className="cr-hist-btn"
                    aria-expanded={isOpen}
                    onClick={() => onExpand(isOpen ? null : c.fingerprint)}
                  >
                    <Tag tone={crashTagTone(c.tag, c.reviewed)}>{c.tag}</Tag>
                    <span className="cr-hist-title-cell">
                      <span className="cr-hist-title">{c.title}</span>
                      {row.needsYou ? <span className="cr-hist-open-badge">Needs you</span> : null}
                    </span>
                    <span className="cr-hist-mod">{c.modLabel}</span>
                    <span className="cr-hist-times">{row.times}</span>
                    <span className="cr-hist-when">{row.last}</span>
                    <span className="cr-fold-chev" aria-hidden="true" />
                  </button>

                  {isOpen ? (
                    <div className="cr-hist-detail">
                      <p className="cr-card-cause">{c.cause}</p>

                      {row.timesList.length > 0 ? (
                        <ul className="cr-times-list">
                          {row.timesList.map((t) => (
                            <li key={t.file} className="cr-times-item">
                              <span className="cr-times-when">{t.when}</span>
                              {t.back ? <span className="cr-times-back">{t.back}</span> : null}
                            </li>
                          ))}
                        </ul>
                      ) : null}

                      <CrashVisual card={c} events={events} now={nowMs} tz={tz} />

                      <p className={row.needsYou ? 'cr-hist-state-line cr-hist-state-needs' : 'cr-hist-state-line'}>
                        {row.needsYou
                          ? 'Needs you. The steps are under Needs you.'
                          : `${
                              c.reviewedBy && c.reviewedAt
                                ? `Reviewed by ${c.reviewedBy}, ${crashWhenLong(c.reviewedAt, tz)}.`
                                : c.reviewedAt
                                  ? `Reviewed ${crashWhenLong(c.reviewedAt, tz)}.`
                                  : c.reviewedBy
                                    ? `Reviewed by ${c.reviewedBy}.`
                                    : 'Marked reviewed.'
                            } It comes back if the same crash happens again.`}
                      </p>

                      {c.reviewed ? (
                        <div className="cr-actions">
                          <Button
                            kind="ghost"
                            small
                            disabled={!canReviewAndWrite || isPending}
                            aria-busy={isPending || undefined}
                            title={!canReviewAndWrite ? "Your role can't mark crashes reviewed." : undefined}
                            onClick={() => onMoveBack(c)}
                          >
                            {isPending ? 'Moving back' : 'Move back to Needs you'}
                          </Button>
                          {!canReviewAndWrite ? (
                            <span className="cr-hint">Your role can't mark crashes reviewed.</span>
                          ) : null}
                        </div>
                      ) : null}

                      {moveError && moveError.fingerprint === c.fingerprint ? (
                        <p className="cr-inline-error" role="alert">{moveError.message}</p>
                      ) : null}

                      <CrashReportsList card={c} events={events} tz={tz} isAdmin={isAdmin} />
                    </div>
                  ) : null}
                </li>
              );
            })}
          </ul>
        ) : (
          <p className="cr-hist-empty">{view.emptyText}</p>
        )}

        <div className="cr-hist-foot">
          <span>{view.listFoot}</span>
          {hasFilters ? (
            <Button kind="ghost" small onClick={clearFilters}>
              Clear filters
            </Button>
          ) : null}
        </div>
      </Panel>
    </section>
  );
}
