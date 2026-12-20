import { useCallback, useEffect, useMemo, useReducer, useRef, useState, type ReactNode } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { getJson, postJson } from '../../api/client';
import { afterIssueWrite, KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireActivity, WireIssuesAcks, WireIssuesPeek, WireLive, WireOpsCache, WireSamples } from '../../api/wire.gen';
import { hrefFor, issuesParams } from '../../app/pages';
import { formatLastCheck } from '../../app/topStatus';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Panel } from '../../kit/Panel';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { PageSkeleton } from '../../kit/Skeleton';

import { Tabs } from '../../kit/Tabs';
import { useToast } from '../../kit/Toast';
import {
  boardKindOf, clientBar, clockText, crashTimeline, hostMemory, isClientOnlyKey, joinRows, lagChart, lagClimbAt, metaLine, nearText, oldCrashMeta,
  restartAfter,
} from './board';
import { DownViz, JoinViz, LagViz, SplitViz } from './IssueViz';
import { HistoryList } from './HistoryList';
import { IssueCard } from './IssueCard';
import {
  isStillReviewed, issueAckErrorText, nextAfterReview, nextOpenKey, reviewState, rowHidden, shouldHandleKey,
  shouldSend, suppressErrorText,
} from './submit';
import {
  ackBody, crashesWaitingLine, filterBySeverity, issuesHistory, issuesNow, NEEDS_COPY, resolveDeepLink, searchCards,
  type IssueCard as IssueCardData, type Severity,
} from './view';
import './issues.css';

const EMPTY_ACKS: WireIssuesAcks = { acknowledged_issues: {} };

/** True when the open issue list holds a crash row, so the restart time is worth fetching. */
function nowModel_hasCrash(ops: WireOpsCache | undefined): boolean {
  return (ops?.issues_list ?? []).some((r) => r.kind === 'crash');
}
const ALL_HIST = { q: '', kind: 'all', status: 'any', sort: 'newest' } as const;

export default function IssuesPage() {
  const search = useSearch();
  const { view, issue: urlIssue, hasView } = issuesParams(search);
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();

  const canReview = Boolean(session?.can_review_crashes);
  const canWrite = Boolean(session?.can_write);

  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    refetchInterval: POLL.page,
  });
  const peekQ = useQuery({
    queryKey: KEYS.issuesPeek,
    queryFn: () => getJson<WireIssuesPeek>('/api/issues/peek'),
    refetchInterval: POLL.page,
  });
  const acksQ = useQuery({
    queryKey: KEYS.issuesAcks,
    queryFn: () => getJson<WireIssuesAcks>('/api/issues/acks'),
    refetchInterval: POLL.page,
  });

  const tz = session?.ui_timezone;
  const crashOpen = nowModel_hasCrash(opsQ.data);
  const samplesQ = useQuery({
    queryKey: KEYS.samples(60, 120),
    queryFn: () => getJson<WireSamples>('/api/samples', { minutes: '60', max_points: '120' }),
    refetchInterval: POLL.page,
  });
  const liveQ = useQuery({
    queryKey: KEYS.live,
    queryFn: () => getJson<WireLive>('/api/live'),
    refetchInterval: POLL.page,
  });
  const activityQ = useQuery({
    queryKey: KEYS.activity(168),
    queryFn: () => getJson<WireActivity>('/api/activity', { hours: '168' }),
    refetchInterval: POLL.slow,
    enabled: crashOpen,
  });

  const [review, dispatchReview] = useReducer(reviewState, {});
  const reviewRef = useRef(review);
  reviewRef.current = review;

  const [ackErrors, setAckErrors] = useState<Record<string, string>>({});
  const [suppressPendingKey, setSuppressPendingKey] = useState<string | null>(null);
  const [suppressErrors, setSuppressErrors] = useState<Record<string, string>>({});
  const [bulkBusy, setBulkBusy] = useState<'needs' | 'worth' | null>(null);
  const [bulkError, setBulkError] = useState<string | null>(null);
  const [movePendingKey, setMovePendingKey] = useState<string | null>(null);
  const [moveError, setMoveError] = useState<{ key: string; message: string } | null>(null);

  const [query, setQuery] = useState('');
  const [sev, setSev] = useState<'all' | Severity>('all');
  const [openKey, setOpenKey] = useState<string | null>(null);
  const [histExpandedKey, setHistExpandedKey] = useState<string | null>(null);
  const [missingLink, setMissingLink] = useState(false);

  const h1Ref = useRef<HTMLHeadingElement>(null);
  const prevViewRef = useRef(view);
  const handledIssueRef = useRef<string | undefined>(undefined);

  useEffect(() => {
    document.title = 'Issues, WatchTower';
  }, []);

  useEffect(() => {
    if (prevViewRef.current !== view) {
      prevViewRef.current = view;
      h1Ref.current?.focus();
    }
  }, [view]);

  const ops = opsQ.data;
  const acks = acksQ.data ?? EMPTY_ACKS;

  const nowModel = useMemo(
    () => (ops ? issuesNow(ops, acks, { forIssuesPage: true }) : { needs: [], worth: [], extraNote: undefined }),
    [ops, acks],
  );
  const crashLine = useMemo(() => crashesWaitingLine(ops), [ops]);
  const nowAll = useMemo(() => [...nowModel.needs, ...nowModel.worth], [nowModel]);
  const historyAll = useMemo(
    () => issuesHistory(acks, ALL_HIST, ops),
    [acks, ops],
  );

  useEffect(() => {
    if (!ops || !acksQ.isSuccess) return;
    if (urlIssue === handledIssueRef.current) return;
    handledIssueRef.current = urlIssue;
    if (!urlIssue) {
      setMissingLink(false);
      return;
    }
    const res = resolveDeepLink(urlIssue, nowAll, historyAll);
    if (res.missing) {
      setMissingLink(true);
      if (view !== 'active') navigate(hrefFor('issues', { view: 'active' }), { replace: true });
      return;
    }
    setMissingLink(false);
    if (res.view === 'reviewed') {
      if (!hasView && view !== 'reviewed') {
        navigate(hrefFor('issues', { view: 'reviewed', issue: res.key ?? urlIssue }), { replace: true });
      }
      if (res.key) {
        setHistExpandedKey(res.key);
        window.setTimeout(() => {
          document.getElementById(`hist-${encodeURIComponent(res.key!)}`)?.scrollIntoView({ block: 'nearest' });
        }, 0);
      }
    } else if (res.key) {
      setOpenKey(res.key);
      window.setTimeout(() => {
        document.getElementById(`issue-${encodeURIComponent(res.key!)}`)?.scrollIntoView({ block: 'nearest' });
      }, 0);
    }
  }, [ops, acksQ.isSuccess, urlIssue, hasView, view, nowAll, historyAll]);

  const visibleNeeds = useMemo(
    () => filterBySeverity(searchCards(nowModel.needs, query), sev).filter((c) => !rowHidden(review, c.key)),
    [nowModel.needs, query, sev, review],
  );
  const visibleWorth = useMemo(
    () => filterBySeverity(searchCards(nowModel.worth, query), sev).filter((c) => !rowHidden(review, c.key)),
    [nowModel.worth, query, sev, review],
  );
  const visibleAll = useMemo(() => [...visibleNeeds, ...visibleWorth], [visibleNeeds, visibleWorth]);
  const visibleKeys = useMemo(() => visibleAll.map((c) => c.key), [visibleAll]);

  useEffect(() => {
    if (visibleKeys.length === 0) {
      if (openKey !== null) setOpenKey(null);
      return;
    }
    if (!openKey || !visibleKeys.includes(openKey)) {
      setOpenKey(visibleKeys[0] ?? null);
    }
  }, [visibleKeys, openKey]);

  const stepCard = useCallback((dir: 1 | -1) => {
    setOpenKey((curr) => nextOpenKey(visibleKeys, curr, dir));
  }, [visibleKeys]);

  useEffect(() => {
    if (view !== 'active') return;
    function onKey(e: KeyboardEvent) {
      if (e.metaKey || e.ctrlKey || e.altKey) return;
      if (!shouldHandleKey(e.target as HTMLElement | null)) return;
      if (e.key === 'j') {
        e.preventDefault();
        stepCard(1);
      } else if (e.key === 'k') {
        e.preventDefault();
        stepCard(-1);
      }
    }
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [view, stepCard]);

  function setViewTab(nextView: string) {
    const target = nextView === 'reviewed' ? 'reviewed' : 'active';
    navigate(hrefFor('issues', { view: target }));
  }

  async function undoOne(key: string) {
    const latestAcks = qc.getQueryData<WireIssuesAcks>(KEYS.issuesAcks) ?? acksQ.data;
    const latestOps = qc.getQueryData<WireOpsCache>(KEYS.opsCache) ?? opsQ.data;
    const stillReviewed = isStillReviewed(key, latestAcks, latestOps);
    if (!shouldSend(reviewRef.current, { type: 'undo', key, stillReviewed })) return;
    dispatchReview({ type: 'undo', key, stillReviewed });
    try {
      await postJson('/api/issues/ack', ackBody(key, false));
      dispatchReview({ type: 'undone', key });
      await afterIssueWrite(qc);
      setOpenKey(key);
      toast.show({ id: `undone:${key}`, text: 'Undone. It is back where it was.' });
    } catch (err) {
      dispatchReview({ type: 'undo_failed', key });
      toast.show({ id: `undo-err:${key}`, text: issueAckErrorText(err) });
    }
  }

  async function markOneReviewed(card: IssueCardData, section: 'needs' | 'worth') {
    if (!canReview) return;
    if (!shouldSend(reviewRef.current, { type: 'start', key: card.key })) return;
    setAckErrors((prev) => {
      if (!(card.key in prev)) return prev;
      const next = { ...prev };
      delete next[card.key];
      return next;
    });
    const secKeys = (section === 'needs' ? visibleNeeds : visibleWorth).map((c) => c.key);
    const otherKeys = (section === 'needs' ? visibleWorth : visibleNeeds).map((c) => c.key);
    const nextKey = nextAfterReview(secKeys, card.key, otherKeys);
    dispatchReview({ type: 'start', key: card.key });
    try {
      await postJson('/api/issues/ack', ackBody(card.key, true));
      dispatchReview({ type: 'success', key: card.key });
      setOpenKey(nextKey);
      await afterIssueWrite(qc);
      toast.show({
        id: `ack:${card.key}`,
        text: `Marked reviewed: ${card.title}. It moved to History.`,
        undo: () => void undoOne(card.key),
      });
    } catch (err) {
      dispatchReview({ type: 'fail', key: card.key });
      setAckErrors((prev) => ({ ...prev, [card.key]: issueAckErrorText(err) }));
    }
  }

  async function undoBulk(keys: string[]) {
    const latestAcks = qc.getQueryData<WireIssuesAcks>(KEYS.issuesAcks) ?? acksQ.data;
    const latestOps = qc.getQueryData<WireOpsCache>(KEYS.opsCache) ?? opsQ.data;
    const toUndo = keys.filter((k) => isStillReviewed(k, latestAcks, latestOps));
    if (toUndo.length === 0) return;
    for (const key of toUndo) {
      if (shouldSend(reviewRef.current, { type: 'undo', key, stillReviewed: true })) {
        dispatchReview({ type: 'undo', key, stillReviewed: true });
      }
    }
    try {
      for (const key of toUndo) {
        await postJson('/api/issues/ack', ackBody(key, false));
        dispatchReview({ type: 'undone', key });
      }
      await afterIssueWrite(qc);
      setOpenKey(toUndo[0] ?? null);
      toast.show({ id: `undone-bulk:${toUndo[0]}`, text: 'Undone. It is back where it was.' });
    } catch (err) {
      for (const key of toUndo) {
        if (reviewRef.current[key] === 'undoing') dispatchReview({ type: 'undo_failed', key });
      }
      toast.show({ id: 'undo-bulk-err', text: issueAckErrorText(err) });
    }
  }

  async function markSectionReviewed(section: 'needs' | 'worth') {
    if (!canReview || bulkBusy) return;
    const list = section === 'needs' ? visibleNeeds : visibleWorth;
    const ids = list.map((c) => c.key).filter((k) => shouldSend(reviewRef.current, { type: 'start', key: k }));
    if (ids.length === 0) return;
    setBulkError(null);
    setBulkBusy(section);
    for (const key of ids) dispatchReview({ type: 'start', key });
    try {
      await postJson('/api/issues/acknowledge-all', { ids });
      for (const key of ids) dispatchReview({ type: 'success', key });
      await afterIssueWrite(qc);
      toast.show({
        id: `ack-all:${section}`,
        text: `Marked ${ids.length} issues reviewed. They moved to History.`,
        undo: () => void undoBulk(ids),
      });
    } catch (err) {
      for (const key of ids) dispatchReview({ type: 'fail', key });
      setBulkError(issueAckErrorText(err));
    } finally {
      setBulkBusy(null);
    }
  }

  async function suppressOne(card: IssueCardData) {
    if (!canWrite || !card.issueId || suppressPendingKey) return;
    setSuppressErrors((prev) => {
      if (!(card.key in prev)) return prev;
      const next = { ...prev };
      delete next[card.key];
      return next;
    });
    setSuppressPendingKey(card.key);
    try {
      await postJson('/api/issues/suppress', { issue_id: card.issueId });
      await afterIssueWrite(qc);
      toast.show({ id: `suppress:${card.key}`, text: `Rule suppressed: ${card.title}.` });
    } catch (err) {
      setSuppressErrors((prev) => ({ ...prev, [card.key]: suppressErrorText(err) }));
    } finally {
      setSuppressPendingKey(null);
    }
  }

  async function moveBackToNow(card: IssueCardData) {
    if (!canReview || movePendingKey) return;
    setMoveError(null);
    setMovePendingKey(card.key);
    try {
      await postJson('/api/issues/ack', ackBody(card.key, false));
      dispatchReview({ type: 'reset', key: card.key });
      await afterIssueWrite(qc);
      toast.show({ id: `move-back:${card.key}`, text: `Moved back to Open: ${card.title}.` });
    } catch (err) {
      setMoveError({ key: card.key, message: issueAckErrorText(err) });
    } finally {
      setMovePendingKey(null);
    }
  }

  const needsKeys = useMemo(() => new Set(nowModel.needs.map((c) => c.key)), [nowModel]);
  const now = new Date();
  const nowMs = now.getTime();
  const modNames = useMemo(() => new Map((ops?.running_mods?.mods ?? []).map((m) => [m.id, m.display_name])), [ops]);

  function boardOf(card: IssueCardData, quiet: boolean) {
    const kind = boardKindOf({ kind: card.kind, key: card.key, source: card.source, issueId: card.issueId });
    const whenMs = card.when ? Date.parse(card.when) : NaN;
    const near = Number.isFinite(whenMs) ? nearText(whenMs, nowMs, tz) : 'Recently';
    const climb = kind.id === 'lag' ? lagClimbAt(peekQ.data, undefined) : undefined;
    const live = kind.id === 'lag' && climb !== undefined;
    let viz: ReactNode;
    if (kind.id === 'lag') {
      const c = lagChart(samplesQ.data, climb, tz);
      if (c) viz = <LagViz chart={c} />;
    } else if (kind.id === 'crash' && Number.isFinite(whenMs)) {
      const t = crashTimeline({ crashMs: whenMs, restartMs: restartAfter(activityQ.data?.events, whenMs), tz, nowMs });
      if (t) viz = <DownViz t={t} />;
    } else if (kind.id === 'join') {
      const entries = ops?.join_clinic?.entries ?? [];
      const entry = entries.find((e) => card.title.includes(e.player)) ?? entries[0];
      const rows = joinRows(entry, modNames);
      if (rows.length) viz = <JoinViz rows={rows} player={entry?.player} />;
    } else if (isClientOnlyKey(card.key)) {
      const b = clientBar(ops?.modrinth_scan?.client_only_mods_summary, ops?.mods_inventory?.jar_count);
      if (b) viz = <SplitViz bar={b} />;
    } else if (kind.id === 'mem') {
      const b = hostMemory(liveQ.data?.latest);
      if (b) viz = <SplitViz bar={b} />;
    }
    return {
      tag: kind.label,
      tone: kind.id === 'crash' ? ('serious' as const) : quiet ? ('neutral' as const) : ('needs' as const),
      meta: (kind.id === 'crash' ? oldCrashMeta(whenMs, nowMs, tz) : undefined) ?? metaLine({ kindId: kind.id, source: card.kind === 'boot_warn' ? 'boot' : card.source, near, climbText: climb !== undefined ? clockText(climb, tz) : undefined }),
      last: live ? 'now' : Number.isFinite(whenMs) ? near : 'Recently',
      viz,
    };
  }
  const checkedClock = formatLastCheck(ops?.updated_at ?? ops?.status?.computed_at ?? peekQ.data?.status?.computed_at);
  const loadFailed = opsQ.isError || peekQ.isError || acksQ.isError;
  const loading = (opsQ.isPending || acksQ.isPending) && !ops;

  const openIndex = openKey ? visibleKeys.indexOf(openKey) : -1;
  const visibleNeedsCount = nowModel.needs.filter((c) => !rowHidden(review, c.key)).length;
  const visibleWorthCount = nowModel.worth.filter((c) => !rowHidden(review, c.key)).length;
  const allUnfilteredCount = nowModel.needs.length + nowModel.worth.length;

  const sevCounts = useMemo(() => {
    const items = nowAll.filter((c) => !rowHidden(review, c.key));
    return {
      all: items.length,
      critical: items.filter((c) => c.severity === 'critical').length,
      warning: items.filter((c) => c.severity === 'warning').length,
      info: items.filter((c) => c.severity === 'info').length,
    };
  }, [nowAll, review]);

  const hasNowFilter = sev !== 'all' || query.trim() !== '';

  return (
    <div className="page">
      <header className="is-head">
        <h1 ref={h1Ref} tabIndex={-1} className="t-title">Issues</h1>
        <Tabs
          label="Show"
          idPrefix="issues-view"
          value={view}
          onChange={setViewTab}
          items={[
            { id: 'active', label: 'Open', panelId: 'issues-panel-active' },
            { id: 'reviewed', label: 'History', panelId: 'issues-panel-reviewed' },
          ]}
        />
      </header>

      {loadFailed ? (
        <ErrorPanel
          page="issues"
          error={opsQ.error ?? peekQ.error ?? acksQ.error}
          onRetry={() => {
            void opsQ.refetch();
            void peekQ.refetch();
            void acksQ.refetch();
          }}
        />
      ) : null}

      {loading ? <PageSkeleton page="issues" /> : null}

      {!loading && view === 'active' ? (
        <div id="issues-panel-active" role="tabpanel" aria-labelledby="issues-view-tab-active" className="is-stack">
          {missingLink ? (
            <div role="status" className="is-notice">
              That issue is no longer listed.
            </div>
          ) : null}

          <div className="is-answer-block">
            <p className="t-answer is-answer">{NEEDS_COPY(visibleNeedsCount)}</p>
            <p className="is-answer-sub">
              {visibleNeedsCount > 0
                ? `Newest first. Open one, do the step, then mark it reviewed.${
                    visibleWorthCount > 0
                      ? ` ${visibleWorthCount} more ${visibleWorthCount === 1 ? 'is' : 'are'} worth knowing, none of them urgent.`
                      : ''
                  }`
                : 'WatchTower keeps watching and anything new lands here within a minute.'}
            </p>
            {nowModel.extraNote ? <p className="is-extra-note">{nowModel.extraNote}</p> : null}
            {crashLine ? (
              <p className="is-extra-note">
                <Link href={crashLine.href}>{crashLine.text}</Link>.
              </p>
            ) : null}
          </div>

          {allUnfilteredCount > 0 ? (
            <div className="is-toolbar" role="region" aria-label="Filter and step issues">
              <div role="group" aria-label="Filter by severity" className="is-chips">
                {(['all', 'critical', 'warning', 'info'] as const).map((s) => {
                  const label = s === 'all' ? 'All' : s === 'critical' ? 'Critical' : s === 'warning' ? 'Warning' : 'Info';
                  const on = sev === s;
                  return (
                    <button
                      key={s}
                      type="button"
                      className="is-chip"
                      aria-pressed={on}
                      onClick={() => setSev(s)}
                    >
                      <span>{label}</span>
                      <span className="is-chip-n">{sevCounts[s]}</span>
                    </button>
                  );
                })}
              </div>

              <div className="is-toolbar-right">
                <label className="is-search-wrap">
                  <span className="sr-only">Search open issues</span>
                  <input
                    type="search"
                    className="is-input"
                    value={query}
                    onChange={(e) => setQuery(e.target.value)}
                    placeholder="Search issues, cause, or key"
                  />
                </label>

                <div className="is-step-controls" aria-label="Step through open cards">
                  <span className="is-step-count">
                    {visibleKeys.length === 0 ? '0 of 0' : `${openIndex >= 0 ? openIndex + 1 : 1} of ${visibleKeys.length}`}
                  </span>
                  <Button
                    kind="ghost"
                    small
                    disabled={openIndex <= 0}
                    onClick={() => stepCard(-1)}
                    aria-label="Previous issue (k)"
                  >
                    Prev
                  </Button>
                  <Button
                    kind="ghost"
                    small
                    disabled={openIndex < 0 || openIndex >= visibleKeys.length - 1}
                    onClick={() => stepCard(1)}
                    aria-label="Next issue (j)"
                  >
                    Next
                  </Button>
                </div>
              </div>
            </div>
          ) : null}

          {bulkError ? <p className="is-inline-error" role="alert">{bulkError}</p> : null}

          <section aria-labelledby="sec-needs" className="is-section">
            <div className="is-sec-head">
              <h2 id="sec-needs" className="t-section">
                Needs you <span className="is-sec-count">({visibleNeeds.length})</span>
              </h2>
              {visibleNeeds.length > 1 ? (
                <div className="is-sec-right">
                  <span className="is-sec-hint">Newest first. Open one at a time.</span>
                  <Button
                    kind="ghost"
                    small
                    disabled={!canReview || bulkBusy !== null}
                    aria-busy={bulkBusy === 'needs' || undefined}
                    title={!canReview ? "Your role can't mark issues reviewed." : undefined}
                    aria-label={`Mark all ${visibleNeeds.length} that need you reviewed`}
                    onClick={() => void markSectionReviewed('needs')}
                  >
                    {bulkBusy === 'needs' ? 'Marking reviewed' : `Mark all reviewed (${visibleNeeds.length})`}
                  </Button>
                </div>
              ) : null}
            </div>

            {visibleNeeds.length > 0 ? (
              <Panel flush>
                {visibleNeeds.map((card) => (
                  <IssueCard
                    key={card.key}
                    domId={`issue-${encodeURIComponent(card.key)}`}
                    card={card}
                    open={openKey === card.key}
                    quiet={false}
                    pending={review[card.key] === 'pending'}
                    ackError={ackErrors[card.key]}
                    canReview={canReview}
                    canWrite={canWrite}
                    suppressPending={suppressPendingKey === card.key}
                    suppressError={suppressErrors[card.key]}
                    now={now}
                    board={boardOf(card, false)}
                    many={visibleAll.length > 1}
                    onOpen={() => setOpenKey(card.key)}
                    onReview={() => void markOneReviewed(card, 'needs')}
                    onSuppress={() => void suppressOne(card)}
                  />
                ))}
              </Panel>
            ) : (
              <Panel>
                <p className="is-empty-copy">
                  {hasNowFilter
                    ? 'No issues matching the current filter.'
                    : checkedClock
                      ? `Nothing needs you, checked at ${checkedClock}. WatchTower keeps watching and anything new lands here within a minute.`
                      : 'Nothing needs you. WatchTower keeps watching and anything new lands here within a minute.'}
                </p>
              </Panel>
            )}
          </section>

          <section aria-labelledby="sec-worth" className="is-section">
            <div className="is-sec-head">
              <h2 id="sec-worth" className="t-section">
                Worth knowing <span className="is-sec-count">({visibleWorth.length})</span>
              </h2>
              {visibleWorth.length > 1 ? (
                <div className="is-sec-right">
                  <span className="is-sec-hint">None of these are urgent.</span>
                  <Button
                    kind="ghost"
                    small
                    disabled={!canReview || bulkBusy !== null}
                    aria-busy={bulkBusy === 'worth' || undefined}
                    title={!canReview ? "Your role can't mark issues reviewed." : undefined}
                    aria-label={`Mark all ${visibleWorth.length} worth knowing reviewed`}
                    onClick={() => void markSectionReviewed('worth')}
                  >
                    {bulkBusy === 'worth' ? 'Marking reviewed' : `Mark all reviewed (${visibleWorth.length})`}
                  </Button>
                </div>
              ) : null}
            </div>

            {visibleWorth.length > 0 ? (
              <Panel flush>
                {visibleWorth.map((card) => (
                  <IssueCard
                    key={card.key}
                    domId={`issue-${encodeURIComponent(card.key)}`}
                    card={card}
                    open={openKey === card.key}
                    quiet
                    pending={review[card.key] === 'pending'}
                    ackError={ackErrors[card.key]}
                    canReview={canReview}
                    canWrite={canWrite}
                    suppressPending={suppressPendingKey === card.key}
                    suppressError={suppressErrors[card.key]}
                    now={now}
                    board={boardOf(card, true)}
                    many={visibleAll.length > 1}
                    onOpen={() => setOpenKey(card.key)}
                    onReview={() => void markOneReviewed(card, 'worth')}
                    onSuppress={() => void suppressOne(card)}
                  />
                ))}
              </Panel>
            ) : (
              <Panel>
                <p className="is-empty-copy">
                  {hasNowFilter
                    ? 'No issues matching the current filter.'
                    : checkedClock
                      ? `Nothing else to know, checked at ${checkedClock}.`
                      : 'Nothing else to know.'}
                </p>
              </Panel>
            )}
          </section>
        </div>
      ) : null}

      {!loading && view === 'reviewed' ? (
        <div id="issues-panel-reviewed" role="tabpanel" aria-labelledby="issues-view-tab-reviewed">
          <HistoryList
            acks={acks}
            ops={ops}
            canReview={canReview}
            expandedKey={histExpandedKey}
            now={now}
            tz={tz}
            needsKeys={needsKeys}
            pendingKey={movePendingKey}
            moveError={moveError}
            onExpand={setHistExpandedKey}
            onMoveBack={(c) => void moveBackToNow(c)}
            checkedAt={checkedClock}
          />
        </div>
      ) : null}

      {loading || loadFailed ? null : (
        <p className="is-footer-note">
          WatchTower only advises. It never restarts the server, changes world files or swaps mods for you.
        </p>
      )}
    </div>
  );
}
