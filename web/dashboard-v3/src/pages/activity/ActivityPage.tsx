import { lazy, Suspense, useEffect, useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { getJson, postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireActivity } from '../../api/wire.gen';
import { activityParams, hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { errorText } from '../../kit/format';
import { Panel } from '../../kit/Panel';
import { Segmented } from '../../kit/Segmented';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { PageSkeleton } from '../../kit/Skeleton';
import { EmptyState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { useToast } from '../../kit/Toast';
import {
  AUDIT_HREF,
  DEFAULT_SELECTED_KINDS,
  FOOTER_NOTE,
  buildActivityView,
  buildDayColumns,
  dayOpenByDefault,
  onlyWhoLabel,
  rangeToHours,
  summarizeDayRows,
  type ActivityKind,
  type ActivityRange,
  type ActivityRow,
} from './view';
import './activity.css';

const ActivityChart = lazy(() => import('./ActivityChart'));

const RANGE_ITEMS: { id: ActivityRange; label: string }[] = [
  { id: '24h', label: '24 h' },
  { id: '7d', label: '7 days' },
  { id: '30d', label: '30 days' },
];

const FOLD_ITEMS = [
  { id: 'sessions', label: 'Sessions' },
  { id: 'one-by-one', label: 'One by one' },
];

function ActivityRowItem({
  row,
  activePlayer,
  onOnlyWho,
}: {
  row: ActivityRow;
  activePlayer: string;
  onOnlyWho: (who: string) => void;
}) {
  return (
    <li className="ac-row-item">
      <details className="ac-row-fold">
        <summary className="ac-row-summary">
          <span className="ac-row-clock">{row.clock}</span>
          <span className={`ac-row-tag ac-row-tag-${row.tone}`}>{row.tag}</span>
          <span className="ac-row-main">
            <span className={`ac-row-title${row.monoTitle ? ' ac-row-title-mono' : ''}`}>{row.title}</span>
            {row.note ? <span className="ac-row-note"> {row.note}</span> : null}
          </span>
          <span className="ac-row-right">{row.right ?? ''}</span>
        </summary>
        <div className="ac-row-detail">
          {row.lines.length > 0 ? <pre className="ac-pre">{row.lines.join('\n')}</pre> : null}
          <div className="ac-row-meta">
            <span>{row.sourceText}</span>
            {row.href && row.linkLabel ? (
              <Link href={row.href} className="ac-inline-link">
                {row.linkLabel}
              </Link>
            ) : null}
            {row.who && row.who !== activePlayer ? (
              <button type="button" className="ac-quiet-btn" onClick={() => onOnlyWho(row.who!)}>
                {onlyWhoLabel(row.who)}
              </button>
            ) : null}
          </div>
        </div>
      </details>
    </li>
  );
}

/** Plain row for the "Also this day" list: the board draws these without a fold. */
function RoutineRowItem({ row }: { row: ActivityRow }) {
  return (
    <li className="ac-routine-row">
      <span className="ac-row-clock">{row.clock}</span>
      <span className={`ac-row-tag ac-row-tag-${row.tone}`}>{row.tag}</span>
      <span className="ac-routine-main">
        {row.title}
        {row.note ? <span className="ac-row-note"> {row.note}</span> : null}
      </span>
      <span className="ac-row-right">{row.right ?? ''}</span>
    </li>
  );
}

/** Cross in the active filter chips (DeskActivity). */
function CloseX() {
  return (
    <svg className="ac-x" aria-hidden="true" width="12" height="12" viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="square">
      <path d="M5 5l10 10 M15 5L5 15" />
    </svg>
  );
}

/** Board chevron: 14 px square-capped arrow, turns a quarter when its row is open. */
function Chev() {
  return (
    <svg className="ac-chev" aria-hidden="true" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
      <path d="M6 3l5 5-5 5" />
    </svg>
  );
}

const DAY_TONE_CLASS = {
  serious: 'ac-day-sum-serious',
  needs: 'ac-day-sum-needs',
  neutral: '',
} as const;

export default function ActivityPage() {
  const search = useSearch();
  const { range } = activityParams(search);
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();

  const canWrite = Boolean(session?.can_write);
  const hours = rangeToHours(range);

  const [selectedKinds, setSelectedKinds] = useState<Record<ActivityKind, boolean>>(() => ({
    ...DEFAULT_SELECTED_KINDS,
  }));
  const [query, setQuery] = useState('');
  const [player, setPlayer] = useState('');
  const [dayKey, setDayKey] = useState<string | null>(null);
  const [foldSessions, setFoldSessions] = useState(true);
  const [openDays, setOpenDays] = useState<Record<string, boolean>>({});
  const [openRoutine, setOpenRoutine] = useState<Record<string, boolean>>({});
  const [storiesOpen, setStoriesOpen] = useState(true);

  const [scanning, setScanning] = useState(false);
  const [scanError, setScanError] = useState<string | null>(null);
  const [scanNote, setScanNote] = useState<string | null>(null);
  const [pinningId, setPinningId] = useState<string | null>(null);
  const [pinError, setPinError] = useState<string | null>(null);

  useEffect(() => {
    document.title = 'Activity, WatchTower';
  }, []);

  const activityQ = useQuery({
    queryKey: KEYS.activity(hours),
    queryFn: () => getJson<WireActivity>('/api/activity', { hours: String(hours) }),
    refetchInterval: POLL.page,
  });

  const now = useMemo(
    () => (import.meta.env.MODE === 'preview' ? new Date('2026-10-31T21:46:00Z') : new Date()),
    [],
  );

  const view = useMemo(
    () =>
      buildActivityView(
        activityQ.data,
        {
          range,
          selectedKinds,
          query,
          player,
          dayKey,
          foldSessions,
        },
        now,
        session?.ui_timezone,
      ),
    [activityQ.data, range, selectedKinds, query, player, dayKey, foldSessions, now, session?.ui_timezone],
  );

  const filtering = Boolean(query.trim() || player || dayKey);
  const dayColumns = useMemo(
    () => buildDayColumns(view.dailyBars, range, selectedKinds),
    [view.dailyBars, range, selectedKinds],
  );

  function pickRange(nextId: string) {
    const next: ActivityRange = nextId === '24h' || nextId === '30d' ? nextId : '7d';
    setDayKey(null);
    navigate(hrefFor('activity', { range: next }));
  }

  function toggleKind(kind: ActivityKind) {
    setSelectedKinds((prev) => ({ ...prev, [kind]: !prev[kind] }));
  }

  function toggleDayFilter(targetKey: string) {
    setDayKey((prev) => (prev === targetKey ? null : targetKey));
  }

  function clearAllFilters() {
    setQuery('');
    setPlayer('');
    setDayKey(null);
  }

  async function scanActivityNow() {
    if (!canWrite || scanning) return;
    setScanError(null);
    setScanNote(null);
    setScanning(true);
    try {
      const res = await postJson<{ new_count?: number }>('/api/activity/scan');
      await Promise.all([
        qc.invalidateQueries({ queryKey: KEYS.activity(hours) }),
        qc.invalidateQueries({ queryKey: KEYS.overviewMeta }),
      ]);
      const added = typeof res?.new_count === 'number' ? res.new_count : 0;
      setScanNote(
        added > 0
          ? `Read latest.log again. Found ${added} new ${added === 1 ? 'event' : 'events'}.`
          : 'Read latest.log again. Nothing new.',
      );
    } catch (err) {
      const msg = errorText(err);
      setScanError(`${msg.title} ${msg.detail}`);
    } finally {
      setScanning(false);
    }
  }

  async function pinStory(storyId: string, narrative: string) {
    if (!canWrite || pinningId) return;
    setPinError(null);
    setPinningId(storyId);
    try {
      await postJson('/api/incidents/pin', { note: narrative });
      toast.show({ id: `pin:${storyId}`, text: 'Incident pinned.' });
    } catch (err) {
      const msg = errorText(err);
      setPinError(`${msg.title} ${msg.detail}`);
    } finally {
      setPinningId(null);
    }
  }

  const loading = activityQ.isPending && !activityQ.data;

  return (
    <div className="page">
      <header className="t-head">
        <h1 className="t-title">Activity</h1>
        <div className="ac-head-controls">
          <Segmented label="Time window" items={RANGE_ITEMS} value={range} onChange={pickRange} />
          <Button
            kind="ghost"
            className="ac-scan-btn"
            disabled={!canWrite || scanning}
            aria-busy={scanning || undefined}
            title={!canWrite ? "Your role can't run an activity scan." : undefined}
            onClick={() => void scanActivityNow()}
          >
            {scanning ? 'Reading the log...' : 'Read the log now'}
          </Button>
        </div>
      </header>

      {scanError ? (
        <p className="ac-inline-error" role="alert">
          {scanError}
        </p>
      ) : null}

      {scanNote ? (
        <p className="ac-notice" role="status">
          {scanNote}
        </p>
      ) : null}

      {activityQ.isError && !activityQ.data ? <ErrorPanel page="activity" error={activityQ.error} onRetry={() => void activityQ.refetch()} /> : null}

      {loading ? <PageSkeleton page="activity" /> : null}

      {!loading && !(activityQ.isError && !activityQ.data) ? (
        <>
          <div className="ac-answer-block">
            <p className="t-lead" data-answer="1">{view.headline}</p>
            <p className="ac-answer-sub">{view.subline}</p>
          </div>

          <section aria-label="Types and days" className="ac-types-section">
            <div role="group" aria-label="Types to show" className="ac-toggles">
              {view.kindToggles.map((t) => (
                <button
                  key={t.kind}
                  type="button"
                  className="ac-type-btn"
                  aria-pressed={t.checked}
                  onClick={() => toggleKind(t.kind)}
                >
                  <span
                    className="ac-type-key"
                    aria-hidden="true"
                    style={{
                      background: t.checked ? t.fill : 'transparent',
                      borderColor: t.borderColor,
                    }}
                  />
                  <span>{t.label}</span>
                  <span className="ac-type-count">{t.count}</span>
                </button>
              ))}
            </div>

            {dayColumns.length > 0 ? (
              <Suspense fallback={<div className="ac-strip-hold" aria-hidden="true" />}>
                <ActivityChart days={dayColumns} selectedDayKey={dayKey} onSelectDay={toggleDayFilter} />
              </Suspense>
            ) : null}
          </section>

          {view.stories.length > 0 ? (
            <Panel
              title="Incident stories"
              note={`${view.stories.length} ${view.stories.length === 1 ? 'story' : 'stories'} in this window`}
            >
              <Disclosure
                summary={storiesOpen ? 'Hide incident stories' : 'Show incident stories'}
                open={storiesOpen}
                onToggle={setStoriesOpen}
              >
                <div className="ac-stories-list">
                  {pinError ? (
                    <p className="ac-inline-error" role="alert">
                      {pinError}
                    </p>
                  ) : null}
                  {view.stories.map((story) => (
                    <article key={story.id} className="ac-story">
                      <div className="ac-story-head">
                        <div className="ac-story-meta">
                          <span className="ac-story-span">{story.spanText}</span>
                          {story.domains.map((domain) => (
                            <Tag key={domain} tone={domain === 'crashes' ? 'serious' : 'neutral'}>
                              {domain}
                            </Tag>
                          ))}
                        </div>
                        <Button
                          kind="ghost"
                          small
                          disabled={!canWrite || pinningId === story.id}
                          aria-busy={pinningId === story.id || undefined}
                          title={!canWrite ? "Your role can't pin incidents." : undefined}
                          onClick={() => void pinStory(story.id, story.narrative)}
                        >
                          {pinningId === story.id ? 'Pinning...' : 'Pin incident'}
                        </Button>
                      </div>

                      <p className="ac-story-narrative">{story.narrative}</p>

                      {story.ruleMatches.length > 0 ? (
                        <div className="ac-story-rules">
                          {story.ruleMatches.map((rule) => (
                            <span key={rule}>{rule}</span>
                          ))}
                        </div>
                      ) : null}

                      {story.events.length > 0 ? (
                        <ul className="ac-story-events">
                          {story.events.map((ev, idx) => (
                            <li key={`${story.id}-ev-${idx}`} className="ac-story-ev">
                              <span className="ac-row-clock">{ev.clock}</span>
                              <span>{ev.detail}</span>
                              {ev.href && ev.linkLabel ? (
                                <Link href={ev.href} className="ac-inline-link">
                                  {ev.linkLabel}
                                </Link>
                              ) : null}
                            </li>
                          ))}
                        </ul>
                      ) : null}
                    </article>
                  ))}
                </div>
              </Disclosure>
            </Panel>
          ) : null}

          <div className="ac-feed-body">
          <div className="ac-filters" role="region" aria-label="Filter activity">
            <label className="ac-search-wrap">
              <span className="sr-only">Search activity</span>
              <input
                type="search"
                className="ac-field-input"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Player, command, mod or file"
              />
            </label>

            <label className="ac-select-wrap">
              <span className="sr-only">Player</span>
              <select
                className="ac-field-select"
                value={player}
                onChange={(e) => setPlayer(e.target.value)}
              >
                <option value="">Every player</option>
                {view.playersList.map((name) => (
                  <option key={name} value={name}>
                    {name}
                  </option>
                ))}
              </select>
              <svg className="ac-select-chev" aria-hidden="true" width="12" height="12" viewBox="0 0 12 12" fill="none" stroke="currentColor" strokeWidth="1.6">
                <path d="M2 4l4 4 4-4" />
              </svg>
            </label>

            <span className="ac-fold-ctrl">
              <span className="ac-fold-label">Joins and leaves</span>
              <Segmented
                label="Joins and leaves"
                items={FOLD_ITEMS}
                value={foldSessions ? 'sessions' : 'one-by-one'}
                onChange={(val) => setFoldSessions(val === 'sessions')}
              />
            </span>

            <Link href={hrefFor('players')} className="ac-players-link">
              Who was on, in Players
            </Link>
          </div>

          {filtering ? (
            <div className="ac-active-filters" role="region" aria-label="Active filters">
              <span className="ac-active-label">Showing only</span>
              {player ? (
                <button
                  type="button"
                  className="ac-filter-chip"
                  aria-label={`Stop showing only ${player}`}
                  onClick={() => setPlayer('')}
                >
                  <span>{player}</span>
                  <CloseX />
                </button>
              ) : null}
              {dayKey ? (
                <button
                  type="button"
                  className="ac-filter-chip"
                  aria-label={`Stop showing only ${view.activeDayLabel ?? dayKey}`}
                  onClick={() => setDayKey(null)}
                >
                  <span>{view.activeDayLabel ?? dayKey}</span>
                  <CloseX />
                </button>
              ) : null}
              {query.trim() ? (
                <button
                  type="button"
                  className="ac-filter-chip"
                  aria-label="Clear the search"
                  onClick={() => setQuery('')}
                >
                  <span>{`\u201c${query.trim()}\u201d`}</span>
                  <CloseX />
                </button>
              ) : null}
              <button type="button" className="ac-quiet-btn" onClick={clearAllFilters}>
                Clear all
              </button>
            </div>
          ) : null}

          {!view.anyKindSelected ? (
            <p role="status" className="ac-notice">
              No types picked, so every day is folded. Pick a type above to show it.
            </p>
          ) : null}

          {view.days.length > 0 ? (
            <div className="ac-feed">
              {view.days.map((day) => {
                const isOpen = openDays[day.dayKey] ?? dayOpenByDefault(day, filtering);
                const isRoutineOpen = openRoutine[day.dayKey] ?? Boolean(player || query.trim());
                const summary = summarizeDayRows(day.rows, foldSessions);

                return (
                  <section key={day.dayKey} aria-label={day.name} className="ac-day">
                    <button
                      type="button"
                      className="ac-day-btn"
                      aria-expanded={isOpen}
                      onClick={() => setOpenDays((prev) => ({ ...prev, [day.dayKey]: !isOpen }))}
                    >
                      <Chev />
                      <span className="ac-day-name">{day.name}</span>
                      <span className={`ac-day-sum ${DAY_TONE_CLASS[summary.tone]}`}>{summary.text}</span>
                    </button>

                    {isOpen ? (
                      <div>
                        {day.rows.length > 0 ? (
                          <ul className="ac-row-list">
                            {day.rows.map((row) => (
                              <ActivityRowItem
                                key={row.id}
                                row={row}
                                activePlayer={player}
                                onOnlyWho={setPlayer}
                              />
                            ))}
                          </ul>
                        ) : view.anyKindSelected ? (
                          <p className="ac-quiet-day">Nothing of the picked types this day.</p>
                        ) : null}

                        {day.routineRows.length > 0 ? (
                          <div className="ac-routine-wrap">
                            <button
                              type="button"
                              className="ac-routine-btn"
                              aria-expanded={isRoutineOpen}
                              onClick={() =>
                                setOpenRoutine((prev) => ({ ...prev, [day.dayKey]: !isRoutineOpen }))
                              }
                            >
                              <Chev />
                              <span>
                                {isRoutineOpen
                                  ? day.routineSummary.replace(/^Also this day:/, 'Hide the rest:')
                                  : day.routineSummary}
                              </span>
                            </button>

                            {isRoutineOpen ? (
                              <ul className="ac-row-list">
                                {day.routineRows.map((row) => (
                                  <RoutineRowItem key={row.id} row={row} />
                                ))}
                              </ul>
                            ) : null}
                          </div>
                        ) : null}
                      </div>
                    ) : null}
                  </section>
                );
              })}
            </div>
          ) : (
            <Panel>
              <EmptyState
                title={filtering ? 'Nothing in this window matches.' : 'No activity in this window.'}
                action={
                  filtering ? (
                    <Button kind="ghost" small onClick={clearAllFilters}>
                      Clear all
                    </Button>
                  ) : undefined
                }
              >
                {filtering
                  ? 'Try a longer window or clear the filters.'
                  : 'Try a longer window or click Read the log now.'}
              </EmptyState>
            </Panel>
          )}

          <p className="ac-footer-note">
            {FOOTER_NOTE}{' '}
            <Link href={AUDIT_HREF} className="ac-inline-link">
              Settings, Audit log
            </Link>
            .
          </p>
          </div>
        </>
      ) : null}
    </div>
  );
}
