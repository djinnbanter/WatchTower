import { useMemo, useState } from 'react';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { Panel } from '../../kit/Panel';
import { Tag } from '../../kit/Tag';
import { boardKindOf, foundBy, historyView, nearText, shortDate, type HistoryFilters as BoardFilters, type HistoryItem } from './board';
import { DayColumns } from './IssueViz';
import { issuesHistory, type IssueCard } from './view';
import type { WireIssuesAcks, WireOpsCache } from '../../api/wire.gen';

type Props = {
  acks: WireIssuesAcks;
  ops: WireOpsCache | undefined;
  canReview: boolean;
  expandedKey: string | null;
  now: Date;
  tz?: string;
  /** Keys of open issues that sit under "Needs you" on the Open tab. */
  needsKeys: Set<string>;
  pendingKey: string | null;
  moveError?: { key: string; message: string } | null;
  onExpand: (key: string | null) => void;
  onMoveBack: (card: IssueCard) => void;
  checkedAt?: string | null;
};

const RANGES = [7, 30, 90] as const;
const ALL = { q: '', kind: 'all', status: 'any', sort: 'newest' } as const;

function reviewer(acks: WireIssuesAcks, key: string): string | undefined {
  const rec = (acks.acknowledged_issues as Record<string, unknown>)[key];
  const by = rec && typeof rec === 'object' ? (rec as { by?: unknown }).by : undefined;
  return typeof by === 'string' && by ? by : undefined;
}

export function HistoryList({
  acks, ops, canReview, expandedKey, now, tz, needsKeys, pendingKey, moveError, onExpand, onMoveBack, checkedAt,
}: Props) {
  const [q, setQ] = useState('');
  const [kind, setKind] = useState('all');
  const [status, setStatus] = useState<BoardFilters['status']>('all');
  const [sort, setSort] = useState<BoardFilters['sort']>('new');
  const [range, setRange] = useState<BoardFilters['range']>(30);
  const nowMs = now.getTime();

  const cards = useMemo(() => issuesHistory(acks, ALL, ops), [acks, ops]);
  const byKey = useMemo(() => new Map(cards.map((c) => [c.key, c])), [cards]);
  const items = useMemo<HistoryItem[]>(
    () =>
      cards.map((c) => {
        const k = boardKindOf({ kind: c.kind, key: c.key, source: c.source, issueId: c.issueId });
        const at = Date.parse(c.lastSeen ?? c.when ?? c.reviewedAt ?? '');
        return {
          key: c.key,
          kindId: k.id,
          kindLabel: k.label,
          title: c.title,
          foundBy: foundBy(k.id, c.kind === 'boot_warn' ? 'boot' : c.source),
          atMs: Number.isFinite(at) ? at : undefined,
          state: c.reviewed ? 'reviewed' : needsKeys.has(c.key) ? 'needs' : 'worth',
          live: !c.reviewed && k.id === 'lag',
          text: c.cause,
        };
      }),
    [cards, needsKeys],
  );
  const view = useMemo(
    () => historyView(items, { range, kind, status, query: q, sort, nowMs, tz, checkedAt }),
    [items, range, kind, status, q, sort, nowMs, tz, checkedAt],
  );

  function clearFilters() {
    setQ('');
    setKind('all');
    setStatus('all');
  }

  return (
    <section aria-labelledby="hist-heading" className="is-history-section">
      <div className="is-sec-head">
        <h2 id="hist-heading" className="t-section">History</h2>
        <div role="group" aria-label="How far back" className="is-range">
          {RANGES.map((r) => (
            <button key={r} type="button" className="is-range-btn" aria-pressed={range === r} onClick={() => setRange(r)}>
              {r} days
            </button>
          ))}
        </div>
      </div>
      <Panel flush>
        <div className="is-hist-summary">
          <p className="is-hist-headline">{view.headline}</p>
          <p className="is-hist-sub">{view.subline}</p>
          <DayColumns days={view.days} aria={view.chartAria} />
        </div>

        <div className="is-hist-controls">
          <div role="group" aria-label="Show issue kind" className="is-chips">
            {view.kinds.map((c) => {
              const on = kind === c.id;
              return (
                <button key={c.id} type="button" className="is-chip" aria-pressed={on} onClick={() => setKind(on && c.id !== 'all' ? 'all' : c.id)}>
                  <span>{c.label}</span>
                  <span className="is-chip-n">{c.n}</span>
                </button>
              );
            })}
          </div>

          <div className="is-filter-row">
            <label className="is-field">
              <span>Search issues</span>
              <input type="search" className="is-input" value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search title, cause, or key" />
            </label>
            <label className="is-field">
              <span>Status</span>
              <select className="is-select" value={status} onChange={(e) => setStatus(e.target.value as BoardFilters['status'])}>
                <option value="all">Any status</option>
                <option value="open">Still open</option>
                <option value="reviewed">Reviewed</option>
              </select>
            </label>
            <label className="is-field">
              <span>Sort</span>
              <select className="is-select" value={sort} onChange={(e) => setSort(e.target.value as BoardFilters['sort'])}>
                <option value="new">Newest first</option>
                <option value="old">Oldest first</option>
                <option value="kind">By kind</option>
              </select>
            </label>
          </div>
        </div>

        {view.listed.length > 0 ? (
          <>
            <div className="is-hist-cols" aria-hidden="true">
              <span>Kind</span>
              <span>What happened</span>
              <span>Found by</span>
              <span>Last</span>
              <span />
            </div>
            <ul className="is-hist-list">
              {view.listed.map((row) => {
                const c = byKey.get(row.key);
                if (!c) return null;
                const isOpen = expandedKey === row.key;
                const isPending = pendingKey === row.key;
                const by = reviewer(acks, row.key);
                const rv = c.reviewedAt ? Date.parse(c.reviewedAt) : NaN;
                const head = row.state === 'reviewed'
                  ? `Reviewed${by ? ` by ${by}` : ''}${Number.isFinite(rv) ? ` · ${shortDate(rv, tz)}` : ''}.`
                  : row.state === 'needs' ? 'Needs you.' : 'Worth knowing.';
                const first = c.firstSeen ? Date.parse(c.firstSeen) : NaN;
                const last = c.lastSeen ? Date.parse(c.lastSeen) : NaN;
                return (
                  <li key={row.key} id={`hist-${encodeURIComponent(row.key)}`} className={isOpen ? 'is-hist-item is-hist-item-open' : 'is-hist-item'}>
                    <button type="button" className="is-hist-btn" aria-expanded={isOpen} onClick={() => onExpand(isOpen ? null : row.key)}>
                      <Tag tone={row.kindId === 'crash' ? 'serious' : row.state === 'needs' ? 'needs' : 'neutral'}>{row.kindLabel}</Tag>
                      <span className="is-hist-title-cell">
                        <span className="is-hist-title">{row.title}</span>
                        {row.stateLabel ? <span className={row.state === 'needs' ? 'is-hist-open-badge' : 'is-hist-open-badge is-hist-open-quiet'}>{row.stateLabel}</span> : null}
                      </span>
                      <span className="is-hist-source">{row.foundBy}</span>
                      <span className="is-hist-when">{row.lastText}</span>
                      <span className="is-fold-chev" aria-hidden="true" />
                    </button>
                    {isOpen ? (
                      <div className="is-hist-detail">
                        {c.cause ? <p className="is-card-cause">{c.cause}</p> : null}
                        {Number.isFinite(first) || Number.isFinite(last) ? (
                          <ul className="is-hist-times" aria-label="When WatchTower saw it">
                            {Number.isFinite(first) ? <li><span>{nearText(first, nowMs, tz)}</span>First seen</li> : null}
                            {Number.isFinite(last) && last !== first ? <li><span>{nearText(last, nowMs, tz)}</span>Last seen</li> : null}
                          </ul>
                        ) : null}
                        <p className="is-hist-state-line">
                          <b>{head}</b>{' '}
                          {row.state === 'reviewed' ? 'It comes back if WatchTower sees it again.' : 'The steps are under Open.'}
                        </p>
                        {row.state === 'reviewed' ? (
                          <div className="is-actions">
                            <Button kind="ghost" small disabled={!canReview || isPending} aria-busy={isPending || undefined} onClick={() => onMoveBack(c)}>
                              {isPending ? 'Moving back' : 'Move back to Open'}
                            </Button>
                            {!canReview ? <span className="is-hint">Your role can't mark issues reviewed.</span> : null}
                          </div>
                        ) : null}
                        {moveError && moveError.key === row.key ? <p className="is-inline-error" role="alert">{moveError.message}</p> : null}
                        {c.evidence.length > 0 ? (
                          <Disclosure summary={`How WatchTower knows this, from ${c.source}`}>
                            <pre className="is-pre">{c.evidence.join('\n')}</pre>
                          </Disclosure>
                        ) : null}
                      </div>
                    ) : null}
                  </li>
                );
              })}
            </ul>
          </>
        ) : (
          <p className="is-hist-empty">
            {view.emptyText}
          </p>
        )}

        <div className="is-hist-foot">
          <span>{view.listFoot}</span>
          {view.hasFilters ? <Button kind="ghost" small onClick={clearFilters}>Clear filters</Button> : null}
        </div>
      </Panel>
    </section>
  );
}
