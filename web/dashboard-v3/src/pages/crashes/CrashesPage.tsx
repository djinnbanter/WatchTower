import { useCallback, useEffect, useMemo, useReducer, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { getJson, postJson } from '../../api/client';
import { afterCrashWrite, KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireActivity, WireCrashes, WireCrashesAcks } from '../../api/wire.gen';
import { crashesParams, hrefFor } from '../../app/pages';
import { formatLastCheck } from '../../app/topStatus';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Panel } from '../../kit/Panel';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { PageSkeleton } from '../../kit/Skeleton';

import { Tabs } from '../../kit/Tabs';
import { useToast } from '../../kit/Toast';
import { CrashGroupCard } from './CrashGroupCard';
import { CrashesHistory } from './CrashesHistory';
import {
  ackAllBody,
  ackCrashBody,
  ackGroupBody,
  crashReviewErrorText,
  crashReviewReducer,
  crashRowHidden,
  crashScanErrorText,
  filesToMoveBack,
  isGroupStillReviewed,
  nextAfterCrashReview,
  nextCrashKey,
  shouldHandleCrashKey,
  shouldSendCrash,
} from './submit';
import {
  crashesSplit,
  crashHeadingCopy,
  resolveCrashDeepLink,
  type CrashGroupCard as CrashGroupCardData,
} from './view';
import './crashes.css';

const EMPTY_ACKS: WireCrashesAcks = { acknowledged_crashes: {}, acknowledged_groups: {} };
const NO_EVENTS: NonNullable<WireActivity['events']> = [];

type ScanReply = {
  scanned_at?: string;
  new_count?: number;
  unreviewed?: number;
  refreshing?: boolean;
};

export default function CrashesPage() {
  const search = useSearch();
  const { view, group: urlGroup, hasView } = crashesParams(search);
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();

  const isAdmin = session?.role === 'owner' || session?.role === 'admin';
  const canWrite = Boolean(session?.can_write);
  const canReviewAndWrite = Boolean(session?.can_review_crashes && session?.can_write);

  const crashesQ = useQuery({
    queryKey: KEYS.crashes,
    queryFn: () => getJson<WireCrashes>('/api/crashes'),
    refetchInterval: POLL.page,
  });
  const acksQ = useQuery({
    queryKey: KEYS.crashesAcks,
    queryFn: () => getJson<WireCrashesAcks>('/api/crashes/acks'),
    refetchInterval: POLL.page,
  });
  const activityQ = useQuery({
    queryKey: KEYS.activity(720),
    queryFn: () => getJson<WireActivity>('/api/activity', { hours: '720' }),
    refetchInterval: POLL.slow,
  });

  const [review, dispatchReview] = useReducer(crashReviewReducer, {});
  const reviewRef = useRef(review);
  reviewRef.current = review;

  const [ackErrors, setAckErrors] = useState<Record<string, string>>({});
  const [bulkBusy, setBulkBusy] = useState(false);
  const [bulkError, setBulkError] = useState<string | null>(null);
  const [scanBusy, setScanBusy] = useState(false);
  const [scanError, setScanError] = useState<string | null>(null);
  const [movePendingFp, setMovePendingFp] = useState<string | null>(null);
  const [moveError, setMoveError] = useState<{ fingerprint: string; message: string } | null>(null);

  const [openFp, setOpenFp] = useState<string | null>(null);
  const [histExpandedFp, setHistExpandedFp] = useState<string | null>(null);
  const [missingLink, setMissingLink] = useState(false);

  const h1Ref = useRef<HTMLHeadingElement>(null);
  const prevViewRef = useRef(view);
  const handledGroupRef = useRef<string | undefined>(undefined);
  const redirectedMissingRef = useRef(false);

  useEffect(() => {
    document.title = 'Crashes, WatchTower';
  }, []);

  useEffect(() => {
    if (prevViewRef.current !== view) {
      prevViewRef.current = view;
      h1Ref.current?.focus();
    }
  }, [view]);

  const crashes = crashesQ.data;
  const acks = acksQ.data ?? EMPTY_ACKS;

  const split = useMemo(
    () => crashesSplit(crashes, acks),
    [crashes, acks],
  );

  useEffect(() => {
    if (!crashes || !acksQ.isSuccess) return;
    if (urlGroup === handledGroupRef.current) return;
    handledGroupRef.current = urlGroup;
    if (!urlGroup) {
      if (redirectedMissingRef.current) {
        redirectedMissingRef.current = false;
      } else {
        setMissingLink(false);
      }
      return;
    }
    const res = resolveCrashDeepLink({ view, group: urlGroup }, split.needs, split.history);
    if (res.missing) {
      setMissingLink(true);
      if (view !== 'review') {
        redirectedMissingRef.current = true;
        navigate(hrefFor('crashes', { view: 'review' }), { replace: true });
      }
      return;
    }
    redirectedMissingRef.current = false;
    setMissingLink(false);
    if (res.view === 'reviewed') {
      if (!hasView && view !== 'reviewed') {
        navigate(hrefFor('crashes', { view: 'reviewed', group: res.fingerprint ?? urlGroup }), { replace: true });
      }
      if (res.fingerprint) {
        setHistExpandedFp(res.fingerprint);
        window.setTimeout(() => {
          document.getElementById(`crash-hist-${encodeURIComponent(res.fingerprint!)}`)?.scrollIntoView({ block: 'nearest' });
        }, 0);
      }
    } else if (res.fingerprint) {
      setOpenFp(res.fingerprint);
      window.setTimeout(() => {
        document.getElementById(`crash-${encodeURIComponent(res.fingerprint!)}`)?.scrollIntoView({ block: 'nearest' });
      }, 0);
    }
  }, [crashes, acksQ.isSuccess, urlGroup, hasView, view, split.needs, split.history]);

  const visibleNeeds = useMemo(
    () => split.needs.filter((c) => !crashRowHidden(review, c.fingerprint)),
    [split.needs, review],
  );
  const visibleFps = useMemo(() => visibleNeeds.map((c) => c.fingerprint), [visibleNeeds]);
  const totalNeedsReports = useMemo(
    () => visibleNeeds.reduce((sum, c) => sum + c.count, 0),
    [visibleNeeds],
  );

  useEffect(() => {
    if (visibleFps.length === 0) {
      if (openFp !== null) setOpenFp(null);
      return;
    }
    if (!openFp || !visibleFps.includes(openFp)) {
      setOpenFp(visibleFps[0] ?? null);
    }
  }, [visibleFps, openFp]);

  const stepCard = useCallback((dir: 1 | -1) => {
    setOpenFp((curr) => nextCrashKey(visibleFps, curr, dir));
  }, [visibleFps]);

  useEffect(() => {
    if (view !== 'review') return;
    function onKey(e: KeyboardEvent) {
      if (e.metaKey || e.ctrlKey || e.altKey) return;
      if (!shouldHandleCrashKey(e.target as HTMLElement | null)) return;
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
    setMissingLink(false);
    const target = nextView === 'reviewed' ? 'reviewed' : 'review';
    navigate(hrefFor('crashes', { view: target }));
  }

  async function scanNow() {
    if (!canWrite || scanBusy) return;
    setScanBusy(true);
    setScanError(null);
    try {
      const res = await postJson<ScanReply>('/api/crashes/scan');
      await afterCrashWrite(qc);
      const added = typeof res?.new_count === 'number' ? res.new_count : 0;
      const clock = formatLastCheck(res?.scanned_at);
      const timeLabel = clock ? ` at ${clock}` : '';
      toast.show({
        id: 'crashes-scan',
        text:
          added > 0
            ? `Checked crash-reports/${timeLabel}. Found ${added} new ${added === 1 ? 'report' : 'reports'}.`
            : `Checked crash-reports/${timeLabel}. No new reports.`,
      });
    } catch (err) {
      setScanError(crashScanErrorText(err));
    } finally {
      setScanBusy(false);
    }
  }

  async function undoGroup(card: CrashGroupCardData) {
    const latestAcks = qc.getQueryData<WireCrashesAcks>(KEYS.crashesAcks) ?? acksQ.data;
    const stillReviewed = isGroupStillReviewed(card, latestAcks);
    if (!shouldSendCrash(reviewRef.current, { type: 'undo', fingerprint: card.fingerprint, stillReviewed })) return;
    const files = filesToMoveBack(card);
    if (files.length === 0) return;

    dispatchReview({ type: 'undo', fingerprint: card.fingerprint, stillReviewed });
    try {
      for (const file of files) {
        await postJson('/api/crashes/ack', ackCrashBody(file, false));
      }
      dispatchReview({ type: 'undone', fingerprint: card.fingerprint });
      await afterCrashWrite(qc);
      setOpenFp(card.fingerprint);
      toast.show({ id: `undone:${card.fingerprint}`, text: 'Undone. Back under Needs you.' });
    } catch (err) {
      dispatchReview({ type: 'undo_failed', fingerprint: card.fingerprint });
      toast.show({ id: `undo-err:${card.fingerprint}`, text: crashReviewErrorText(err) });
    }
  }

  async function markOneReviewed(card: CrashGroupCardData) {
    if (!canReviewAndWrite) return;
    if (!shouldSendCrash(reviewRef.current, { type: 'start', fingerprint: card.fingerprint })) return;

    setAckErrors((prev) => {
      if (!(card.fingerprint in prev)) return prev;
      const next = { ...prev };
      delete next[card.fingerprint];
      return next;
    });
    const nextFp = nextAfterCrashReview(visibleFps, card.fingerprint);
    dispatchReview({ type: 'start', fingerprint: card.fingerprint });
    try {
      if (card.memberFiles.length > 1) {
        await postJson('/api/crashes/acknowledge-all', ackGroupBody(card.fingerprint));
      } else {
        await postJson('/api/crashes/ack', ackCrashBody(card.leadFile, true, card));
      }
      dispatchReview({ type: 'success', fingerprint: card.fingerprint });
      setOpenFp(nextFp);
      await afterCrashWrite(qc);
      toast.show({
        id: `ack:${card.fingerprint}`,
        text: `Marked reviewed: ${card.title}. It moved to History.`,
        undo: () => void undoGroup(card),
      });
    } catch (err) {
      dispatchReview({ type: 'fail', fingerprint: card.fingerprint });
      setAckErrors((prev) => ({ ...prev, [card.fingerprint]: crashReviewErrorText(err) }));
    }
  }

  async function undoBulk(cards: CrashGroupCardData[]) {
    const latestAcks = qc.getQueryData<WireCrashesAcks>(KEYS.crashesAcks) ?? acksQ.data;
    const toUndo = cards.filter((c) => isGroupStillReviewed(c, latestAcks));
    if (toUndo.length === 0) return;

    for (const c of toUndo) {
      if (shouldSendCrash(reviewRef.current, { type: 'undo', fingerprint: c.fingerprint, stillReviewed: true })) {
        dispatchReview({ type: 'undo', fingerprint: c.fingerprint, stillReviewed: true });
      }
    }
    try {
      for (const c of toUndo) {
        for (const file of filesToMoveBack(c)) {
          await postJson('/api/crashes/ack', ackCrashBody(file, false));
        }
        dispatchReview({ type: 'undone', fingerprint: c.fingerprint });
      }
      await afterCrashWrite(qc);
      setOpenFp(toUndo[0]?.fingerprint ?? null);
      toast.show({ id: 'undone-bulk-crashes', text: 'Undone. Back under Needs you.' });
    } catch (err) {
      for (const c of toUndo) {
        if (reviewRef.current[c.fingerprint] === 'undoing') {
          dispatchReview({ type: 'undo_failed', fingerprint: c.fingerprint });
        }
      }
      toast.show({ id: 'undo-bulk-crashes-err', text: crashReviewErrorText(err) });
    }
  }

  async function markAllReviewed() {
    if (!canReviewAndWrite || bulkBusy) return;
    const cards = visibleNeeds.filter((c) =>
      shouldSendCrash(reviewRef.current, { type: 'start', fingerprint: c.fingerprint }),
    );
    if (cards.length === 0) return;

    setBulkError(null);
    setBulkBusy(true);
    for (const c of cards) {
      dispatchReview({ type: 'start', fingerprint: c.fingerprint });
    }
    try {
      await postJson('/api/crashes/acknowledge-all', ackAllBody());
      for (const c of cards) {
        dispatchReview({ type: 'success', fingerprint: c.fingerprint });
      }
      await afterCrashWrite(qc);
      toast.show({
        id: 'ack-all-crashes',
        text: `Marked ${cards.length} crashes reviewed. They moved to History.`,
        undo: () => void undoBulk(cards),
      });
    } catch (err) {
      for (const c of cards) {
        dispatchReview({ type: 'fail', fingerprint: c.fingerprint });
      }
      setBulkError(crashReviewErrorText(err));
    } finally {
      setBulkBusy(false);
    }
  }

  async function moveBackToNeeds(card: CrashGroupCardData) {
    if (!canReviewAndWrite || movePendingFp) return;
    const files = filesToMoveBack(card);
    if (files.length === 0) return;

    setMoveError(null);
    setMovePendingFp(card.fingerprint);
    try {
      for (const file of files) {
        await postJson('/api/crashes/ack', ackCrashBody(file, false));
      }
      dispatchReview({ type: 'reset', fingerprint: card.fingerprint });
      await afterCrashWrite(qc);
      toast.show({ id: `move-back:${card.fingerprint}`, text: `Moved back to Needs you: ${card.title}.` });
    } catch (err) {
      setMoveError({ fingerprint: card.fingerprint, message: crashReviewErrorText(err) });
    } finally {
      setMovePendingFp(null);
    }
  }

  // The preview pins the clock to the board's, like the Activity page does.
  const nowMs = useMemo(
    () => (import.meta.env.MODE === 'preview' ? Date.parse('2026-10-31T21:46:00Z') : Date.now()),
    [],
  );
  const tz = session?.ui_timezone || Intl.DateTimeFormat().resolvedOptions().timeZone;
  const events = activityQ.data?.events ?? NO_EVENTS;
  const checkedClock = formatLastCheck(crashes?.scanned_at);
  const loadFailed = crashesQ.isError || acksQ.isError;
  const loading = (crashesQ.isPending || acksQ.isPending) && !crashes;
  const openIndex = openFp ? visibleFps.indexOf(openFp) : -1;

  return (
    <div className="page">
      <header className="cr-head">
        <div className="t-head">
          <h1 ref={h1Ref} tabIndex={-1} className="t-title">Crashes</h1>
          <div className="cr-head-actions">
            <Button
              kind="ghost"
              small
              disabled={!canWrite || scanBusy}
              aria-busy={scanBusy || undefined}
              title={!canWrite ? "Your role can't scan crash reports." : undefined}
              onClick={() => void scanNow()}
            >
              {scanBusy ? 'Checking crash-reports/' : 'Check crash-reports/ now'}
            </Button>
          </div>
        </div>
        {scanError ? <p className="cr-inline-error" role="alert">{scanError}</p> : null}

        <Tabs
          label="Show"
          idPrefix="crashes-view"
          value={view}
          onChange={setViewTab}
          items={[
            { id: 'review', label: 'Needs you', panelId: 'crashes-panel-review' },
            { id: 'reviewed', label: 'History', panelId: 'crashes-panel-reviewed' },
          ]}
        />
      </header>

      {loadFailed ? (
        <ErrorPanel
          page="crashes"
          error={crashesQ.error ?? acksQ.error}
          onRetry={() => {
            void crashesQ.refetch();
            void acksQ.refetch();
          }}
        />
      ) : null}

      {loading ? <PageSkeleton page="crashes" /> : null}

      {!loading && !loadFailed && view === 'review' ? (
        <div id="crashes-panel-review" role="tabpanel" aria-labelledby="crashes-view-tab-review" className="cr-stack">
          {missingLink ? (
            <div role="status" className="cr-notice">
              That crash group is no longer listed.
            </div>
          ) : null}

          <div className="cr-answer-block">
            <p className="t-answer cr-answer">{crashHeadingCopy(visibleNeeds.length, totalNeedsReports)}</p>
            <p className="cr-answer-sub">
              {visibleNeeds.length > 1
                ? 'Newest first. Open one at a time, follow the steps, then mark it reviewed.'
                : visibleNeeds.length === 1
                  ? 'Follow the steps, then mark it reviewed. It comes back here if the same crash happens again.'
                  : 'New crash reports show up here within a minute.'}
            </p>
          </div>

          {bulkError ? <p className="cr-inline-error" role="alert">{bulkError}</p> : null}

          <section aria-labelledby="sec-crash-needs" className="cr-section">
            <div className="cr-sec-head">
              <h2 id="sec-crash-needs" className="t-section">
                Needs you <span className="cr-sec-count">({visibleNeeds.length})</span>
              </h2>
              {visibleNeeds.length > 1 ? (
                <div className="cr-sec-right">
                  <span className="cr-sec-hint">Newest first. Open one at a time.</span>
                  <div className="cr-step-controls" aria-label="Step through crash cards">
                    <span className="cr-step-count">
                      {`${openIndex >= 0 ? openIndex + 1 : 1} of ${visibleFps.length}`}
                    </span>
                    <Button
                      kind="ghost"
                      small
                      disabled={openIndex <= 0}
                      onClick={() => stepCard(-1)}
                      aria-label="Previous crash (k)"
                    >
                      Prev
                    </Button>
                    <Button
                      kind="ghost"
                      small
                      disabled={openIndex < 0 || openIndex >= visibleFps.length - 1}
                      onClick={() => stepCard(1)}
                      aria-label="Next crash (j)"
                    >
                      Next
                    </Button>
                  </div>
                  <Button
                    kind="ghost"
                    small
                    disabled={!canReviewAndWrite || bulkBusy}
                    aria-busy={bulkBusy || undefined}
                    title={!canReviewAndWrite ? "Your role can't mark crashes reviewed." : undefined}
                    aria-label={`Mark all ${visibleNeeds.length} crashes reviewed`}
                    onClick={() => void markAllReviewed()}
                  >
                    {bulkBusy ? 'Marking reviewed' : `Mark all reviewed (${visibleNeeds.length})`}
                  </Button>
                </div>
              ) : null}
            </div>

            {visibleNeeds.length > 0 ? (
              <Panel flush>
                {visibleNeeds.map((card) => (
                  <CrashGroupCard
                    key={card.fingerprint}
                    domId={`crash-${encodeURIComponent(card.fingerprint)}`}
                    card={card}
                    open={openFp === card.fingerprint}
                    pending={review[card.fingerprint] === 'pending'}
                    ackError={ackErrors[card.fingerprint]}
                    canReviewAndWrite={canReviewAndWrite}
                    canWrite={canWrite}
                    isAdmin={isAdmin}
                    manyOpen={visibleNeeds.length > 1}
                    nowMs={nowMs}
                    tz={tz}
                    events={events}
                    onOpen={() => setOpenFp(card.fingerprint)}
                    onReview={() => void markOneReviewed(card)}
                  />
                ))}
              </Panel>
            ) : (
              <Panel>
                <p className="cr-empty-copy">
                  {checkedClock
                    ? `Nothing needs you, checked at ${checkedClock}. New crash reports show up here within a minute.`
                    : 'Nothing needs you. New crash reports show up here within a minute.'}
                </p>
              </Panel>
            )}
          </section>
        </div>
      ) : null}

      {!loading && !loadFailed && view === 'reviewed' ? (
        <div id="crashes-panel-reviewed" role="tabpanel" aria-labelledby="crashes-view-tab-reviewed">
          <CrashesHistory
            history={split.history}
            canReviewAndWrite={canReviewAndWrite}
            isAdmin={isAdmin}
            expandedFp={histExpandedFp}
            nowMs={nowMs}
            tz={tz}
            events={events}
            pendingFp={movePendingFp}
            moveError={moveError}
            onExpand={setHistExpandedFp}
            onMoveBack={(c) => void moveBackToNeeds(c)}
            checkedAt={checkedClock}
          />
        </div>
      ) : null}

      {loading || loadFailed ? null : (
        <p className="cr-footer-note">
          WatchTower only advises. It never restarts the server or changes world files.
        </p>
      )}
    </div>
  );
}
